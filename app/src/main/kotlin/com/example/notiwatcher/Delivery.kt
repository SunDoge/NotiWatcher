package com.example.notiwatcher

import com.dokar.quickjs.QuickJsException
import com.dokar.quickjs.QuickJsInterruptedException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException

internal fun endpointUri(value: String): URI {
  val message = "请输入有效的 HTTPS Worker 地址"
  val uri = runCatching { URI(value) }.getOrNull()
  require(uri != null && uri.scheme.equals("https", ignoreCase = true) && uri.host != null &&
    uri.userInfo == null && uri.fragment == null && (uri.port == -1 || uri.port in 1..65535)
  ) { message }
  return uri
}

internal data class HttpResponse(val status: Int, val retryAfterSeconds: Long? = null, val recipients: Int? = null)

internal fun interface Transport {
  suspend fun post(endpoint: String, request: ForwardRequest, token: String?): HttpResponse
}

internal object HttpsTransport : Transport {
  override suspend fun post(endpoint: String, request: ForwardRequest, token: String?) = withContext(Dispatchers.IO) {
    val connection = endpointUri(endpoint).toURL().openConnection() as HttpsURLConnection
    try {
      connection.instanceFollowRedirects = false
      connection.connectTimeout = 10_000
      connection.readTimeout = 10_000
      connection.requestMethod = "POST"
      connection.doOutput = true
      connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
      if (token == null) {
        for ((name, value) in request.headers) connection.setRequestProperty(name, value)
      } else {
        connection.setRequestProperty("Authorization", "Bearer $token")
      }
      val bytes = request.body.encodeToByteArray()
      connection.setFixedLengthStreamingMode(bytes.size)
      connection.outputStream.use { it.write(bytes) }
      val status = connection.responseCode
      val recipients = if (token != null && status in 200..299) {
        // A broken acknowledgement after a successful POST must not trigger an automatic duplicate.
        runCatching { Airpost.recipients(connection.inputStream) }.getOrNull()
      } else null
      HttpResponse(status, connection.getHeaderField("Retry-After")?.trim()?.toLongOrNull(), recipients)
    } finally {
      connection.disconnect()
    }
  }
}

internal enum class DeliveryState { PENDING, SENT, FAILED, SKIPPED, CANCELLED }

internal data class Outcome(
  val state: DeliveryState,
  val detail: String,
  val retryInMillis: Long = 0,
)

internal const val MAX_ATTEMPTS = 6

/** Keep the event ID stable, but regenerate the body, timestamp and signature on every attempt. */
internal suspend fun deliver(
  endpoint: String,
  script: ForwardScript,
  notification: ReceivedNotification,
  secret: String,
  attempt: Int,
  transport: Transport,
  mode: ForwardMode = ForwardMode.WORKER,
  stillAllowed: suspend () -> Boolean,
): Outcome {
  fun retry(reason: String, seconds: Long? = null): Outcome {
    if (attempt >= MAX_ATTEMPTS) return Outcome(DeliveryState.FAILED, "已达重试上限 · $reason")
    val backoff = 30L shl (attempt - 1)
    val wait = maxOf(backoff, seconds?.coerceIn(0, 86400) ?: 0)
    return Outcome(DeliveryState.PENDING, reason, wait * 1000)
  }

  val airpost = mode == ForwardMode.AIRPOST
  val request = try {
    ForwardScripts.evaluate(script, notification, if (airpost) "" else secret, mode = mode)
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    // JS and JSON errors can contain notification content. Never persist the exception text.
    val reason = when (e) {
      is QuickJsInterruptedException -> "脚本执行超时"
      is SerializationException -> "脚本返回格式错误"
      is QuickJsException -> if (secret.isEmpty()) "脚本执行失败，请检查脚本或签名密钥" else "脚本执行失败"
      is IllegalArgumentException -> "请检查签名密钥、请求头或请求体"
      else -> "脚本错误 · ${e.javaClass.simpleName}"
    }
    return Outcome(DeliveryState.FAILED, reason)
  } ?: return Outcome(DeliveryState.SKIPPED, "规则未命中")

  if (!stillAllowed()) return Outcome(DeliveryState.CANCELLED, "配置已变更")
  val response = try {
    if (airpost && secret.isEmpty()) return Outcome(DeliveryState.FAILED, "请先设置 Airpost 推送 Token")
    transport.post(endpoint, request, secret.takeIf { airpost })
  } catch (_: SSLException) {
    return Outcome(DeliveryState.FAILED, "TLS 连接失败，请检查证书")
  } catch (_: SocketTimeoutException) {
    return retry("请求超时")
  } catch (_: UnknownHostException) {
    return retry("域名解析失败")
  } catch (_: IOException) {
    return retry("网络连接失败")
  }
  val reason = "HTTP ${response.status}"
  return when (response.status) {
    in 200..299 -> when {
      !airpost -> Outcome(DeliveryState.SENT, reason)
      response.recipients == null -> Outcome(DeliveryState.FAILED, "$reason · 未收到有效的 Airpost 确认")
      else -> Outcome(DeliveryState.SENT, "$reason · 匹配 ${response.recipients} 台设备")
    }
    401 -> Outcome(DeliveryState.FAILED, if (airpost) "HTTP 401 · 请检查推送 Token" else reason)
    403 -> Outcome(DeliveryState.FAILED, if (airpost) "HTTP 403 · 请检查 Token 的主题权限" else reason)
    -1, 408, 425, 429, in 500..599 -> retry(reason, response.retryAfterSeconds)
    else -> Outcome(DeliveryState.FAILED, reason)
  }
}
