package com.example.notiwatcher

import android.content.Context
import android.net.Uri
import com.dokar.quickjs.binding.function
import com.dokar.quickjs.evaluate
import com.dokar.quickjs.quickJs
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class ForwardScript(
  val id: String,
  val name: String,
  val source: String,
  val enabled: Boolean = false,
)

@Serializable
internal data class ForwardRequest(val body: String, val headers: Map<String, String> = emptyMap())

internal object ForwardScripts {
  private const val MAX_SOURCE_BYTES = 128 * 1024
  private const val MAX_BODY_BYTES = 1024 * 1024
  private val execution = Mutex()
  private val results = MutableStateFlow<Map<String, String>>(emptyMap())
  val statuses = results.asStateFlow()
  private val missed = MutableStateFlow(0)
  val droppedNotifications = missed.asStateFlow()

  fun recordDroppedNotification() {
    missed.update { it + 1 }
  }

  private fun prefs(context: Context) =
    context.getSharedPreferences("forwarding", Context.MODE_PRIVATE)

  fun endpoint(context: Context): String = prefs(context).getString("endpoint", "").orEmpty()
  fun hasSecret(context: Context): Boolean = secret(context).isNotEmpty()
  private fun secret(context: Context): String = prefs(context).getString("secret", "").orEmpty()

  fun configure(context: Context, endpoint: String, secret: String) {
    if (endpoint.isNotEmpty()) endpointUri(endpoint)
    check(prefs(context).edit().putString("endpoint", endpoint).apply {
      if (secret.isNotEmpty()) putString("secret", secret)
    }.commit()) { "无法保存转发配置" }
  }

  private fun endpointUri(value: String): URI = URI(value).also {
    require(it.scheme == "https" && it.host != null && it.userInfo == null && it.fragment == null) {
      "请输入有效的 HTTPS Worker 地址"
    }
  }

  fun scripts(context: Context): List<ForwardScript> =
    Json.decodeFromString(prefs(context).getString("scripts", "[]") ?: "[]")

  @Synchronized
  fun setEnabled(context: Context, id: String, enabled: Boolean) {
    save(context, scripts(context).map { if (it.id == id) it.copy(enabled = enabled) else it })
  }

  @Synchronized
  fun remove(context: Context, id: String) {
    save(context, scripts(context).filterNot { it.id == id })
    results.update { it - id }
  }

  suspend fun import(context: Context, uri: Uri): ForwardScript = withContext(Dispatchers.IO) {
    val name = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
      null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "forward.js"
    val source = requireNotNull(context.contentResolver.openInputStream(uri)).use { stream ->
      val output = java.io.ByteArrayOutputStream()
      val buffer = ByteArray(8192)
      var count = stream.read(buffer)
      while (count != -1) {
        require(output.size() + count <= MAX_SOURCE_BYTES) { "脚本不能超过 128 KB" }
        output.write(buffer, 0, count)
        count = stream.read(buffer)
      }
      output.toByteArray().decodeToString(throwOnInvalidSequence = true)
    }
    require(source.isNotBlank()) { "脚本为空" }
    ForwardScript(UUID.randomUUID().toString(), name, source.removePrefix("\uFEFF")).also {
      synchronized(this@ForwardScripts) { save(context, scripts(context) + it) }
    }
  }

  private fun save(context: Context, scripts: List<ForwardScript>) {
    check(prefs(context).edit().putString("scripts", Json.encodeToString(scripts)).commit()) {
      "无法保存脚本"
    }
  }

  suspend fun preview(context: Context, script: ForwardScript, notification: ReceivedNotification): String =
    execution.withLock {
      val request = evaluate(script, notification, secret(context))
      if (request == null) "规则未命中"
      else "请求体\n${request.body}\n\n请求头\n${request.headers.keys.joinToString()}"
    }

  suspend fun forward(context: Context, notification: ReceivedNotification) {
    execution.withLock {
      val endpoint = endpoint(context)
      if (endpoint.isEmpty()) return
      val secret = secret(context)
      for (script in scripts(context).filter { it.enabled }) {
        val status = try {
          val request = evaluate(script, notification, secret)
          if (request == null) "规则未命中" else send(endpoint, request)
        } catch (error: CancellationException) {
          throw error
        } catch (error: Exception) {
          "失败 · ${error.javaClass.simpleName}"
        }
        results.update { it + (script.id to status) }
      }
    }
  }

  internal suspend fun evaluate(
    script: ForwardScript,
    notification: ReceivedNotification,
    secret: String,
  ): ForwardRequest? = withContext(Dispatchers.Default) {
    val input = Json.encodeToString(notification)
    val timestamp = (System.currentTimeMillis() / 1000).toString()
    val eventId = sha256(Json.encodeToString(listOf(
      notification.key, notification.postedAt.toString(), notification.title, notification.text,
    )))
    val response = quickJs {
      memoryLimit = 16L * 1024 * 1024
      evaluationTimeoutMillis = 500
      function<String, String>("sha256", ::sha256)
      function<String, String>("hmacSha256") { value ->
        require(secret.isNotEmpty()) { "尚未配置签名密钥" }
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.encodeToByteArray(), "HmacSHA256"))
        hex(mac.doFinal(value.encodeToByteArray()))
      }
      evaluate<Any?>(script.source + "\n;void 0", filename = script.name)
      evaluate<String>(
        """
        JSON.stringify(forward(JSON.parse(${Json.encodeToString(input)}), Object.freeze({
          timestamp: "$timestamp", eventId: "$eventId", sha256, hmacSha256
        })) ?? null)
        """.trimIndent(),
      )
    }
    val request = Json.decodeFromString<ForwardRequest?>(response)
    if (request != null) validate(request)
    request
  }

  private fun validate(request: ForwardRequest) {
    require(request.body.encodeToByteArray().size <= MAX_BODY_BYTES) { "请求体不能超过 1 MB" }
    for ((name, value) in request.headers) {
      require(name.matches(Regex("[A-Za-z0-9!#$%&'*+.^_`|~-]+")) &&
        name.lowercase() !in setOf("host", "connection", "content-length", "transfer-encoding", "content-type") &&
        value.all { it in ' '..'~' }) { "无效的请求头" }
    }
  }

  private suspend fun send(endpoint: String, request: ForwardRequest): String = withContext(Dispatchers.IO) {
    val connection = endpointUri(endpoint).toURL().openConnection() as HttpsURLConnection
    try {
      connection.instanceFollowRedirects = false
      connection.connectTimeout = 10_000
      connection.readTimeout = 10_000
      connection.requestMethod = "POST"
      connection.doOutput = true
      connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
      for ((name, value) in request.headers) connection.setRequestProperty(name, value)
      val bytes = request.body.encodeToByteArray()
      connection.setFixedLengthStreamingMode(bytes.size)
      connection.outputStream.use { it.write(bytes) }
      val status = connection.responseCode
      if (status in 200..299) "发送成功 · HTTP $status" else "发送失败 · HTTP $status"
    } finally {
      connection.disconnect()
    }
  }

  private fun sha256(value: String): String =
    hex(MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()))

  private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
