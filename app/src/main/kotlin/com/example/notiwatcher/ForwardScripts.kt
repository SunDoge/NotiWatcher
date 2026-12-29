package com.example.notiwatcher

import com.dokar.quickjs.binding.function
import com.dokar.quickjs.evaluate
import com.dokar.quickjs.quickJs
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal enum class ScriptExample(val file: String, val label: String, val description: String) {
  WEVERSE("weverse.js", "Weverse", "转发 co.benx.weverse 的通知"),
  XIAOHONGSHU("xiaohongshu-order.js", "小红书订单", "只转发标题或正文含「有人下单」的小红书通知"),
}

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
  private const val MAX_BODY_BYTES = 1024 * 1024
  // QuickJS 1.0.x uses JNI strings. Escape UTF-16 surrogate pairs in JSON at both ends
  // of the bridge, including inputs to hash functions. The signed bytes must match the HTTP body.
  private val bridge = """
    function encodeForJvm(value) {
      return JSON.stringify(value).replace(/[\uD800-\uDFFF]/g,
        c => '\\u' + c.charCodeAt(0).toString(16).padStart(4, '0'));
    }
    function sha256(value) { return nativeSha256(encodeForJvm(value)); }
    function hmacSha256(value) { return nativeHmacSha256(encodeForJvm(value)); }
  """.trimIndent()

  private fun String.escapeSurrogates(): String = buildString {
    for (c in this@escapeSurrogates) {
      if (c.isSurrogate()) append("\\u").append(c.code.toString(16)) else append(c)
    }
  }

  private val engine = Dispatchers.Default.limitedParallelism(1)

  fun eventId(notification: ReceivedNotification) = sha256(Json.encodeToString(listOf(
    notification.key, notification.postedAt.toString(), notification.title, notification.text,
  )))

  suspend fun checkScript(script: ForwardScript) = withContext(engine) {
    quickJs {
      memoryLimit = 16L * 1024 * 1024
      evaluationTimeoutMillis = 500
      evaluate<Any?>(bridge)
      evaluate<Any?>(script.source + "\n;void 0", filename = script.name)
      require(evaluate<Boolean>("typeof forward === 'function'")) { "请定义 forward 函数" }
    }
  }

  suspend fun evaluate(
    script: ForwardScript,
    notification: ReceivedNotification,
    secret: String,
    nowMillis: Long = System.currentTimeMillis(),
    mode: ForwardMode = ForwardMode.WORKER,
  ): ForwardRequest? = withContext(engine) {
    val input = Json.encodeToString(notification)
    val timestamp = (nowMillis / 1000).toString()
    val eventId = eventId(notification)
    val response = quickJs {
      memoryLimit = 16L * 1024 * 1024
      evaluationTimeoutMillis = 500
      function<String, String>("nativeSha256") { sha256(Json.decodeFromString<String>(it)) }
      function<String, String>("nativeHmacSha256") { encoded ->
        val value = Json.decodeFromString<String>(encoded)
        require(mode == ForwardMode.WORKER && secret.isNotEmpty()) { "尚未配置签名密钥" }
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.encodeToByteArray(), "HmacSHA256"))
        hex(mac.doFinal(value.encodeToByteArray()))
      }
      evaluate<Any?>(bridge)
      evaluate<Any?>(script.source + "\n;void 0", filename = script.name)
      evaluate<String>(
        """
        encodeForJvm(forward(JSON.parse(${Json.encodeToString(input).escapeSurrogates()}), Object.freeze({
          destination: "${mode.name.lowercase()}", timestamp: "$timestamp", eventId: "$eventId", sha256, hmacSha256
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
    require(request.headers.size <= 64 && request.headers.entries.sumOf { it.key.length + it.value.length } <= 16 * 1024) {
      "请求头过大"
    }
    val names = mutableSetOf<String>()
    for ((name, value) in request.headers) {
      require(names.add(name.lowercase()) && name.matches(Regex("[A-Za-z0-9!#$%&'*+.^_`|~-]+")) &&
        name.lowercase() !in setOf("host", "connection", "content-length", "transfer-encoding", "content-type") &&
        value.all { it in ' '..'~' }) { "无效的请求头" }
    }
  }

  fun sha256(value: String): String =
    hex(MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()))

  private fun hex(bytes: ByteArray): String = bytes.toHexString()
}

// Uses the same engine, transport and signing convention as the supplied example scripts.
// The probe never receives a real notification.
internal val CONNECTION_TEST = ForwardScript(
  id = "connection-test",
  name = "连接测试",
  enabled = true,
  source = """
    function forward(n, {destination, timestamp, eventId, sha256, hmacSha256}) {
      if (destination === "airpost") {
        return {body: JSON.stringify({title: n.title, body: n.text, tags: ["NotiWatcher", "test"]})};
      }
      const body = JSON.stringify({
        test: true, eventId, packageName: n.packageName, title: n.title, content: n.text, postedAt: n.postedAt
      });
      return {body, headers: {
        "X-Timestamp": timestamp,
        "X-Event-Id": eventId,
        "X-Signature": hmacSha256([timestamp, eventId, sha256(body)].join("\n"))
      }};
    }
  """.trimIndent(),
)
