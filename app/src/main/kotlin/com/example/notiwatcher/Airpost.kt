package com.example.notiwatcher

import java.io.InputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal enum class ForwardMode { WORKER, AIRPOST }

internal object Airpost {
  private val topic = Regex("/api/push/[^/]+")
  private val token = Regex("wpt_[A-Za-z0-9_-]+")

  fun endpoint(input: String): String {
    val uri = endpointUri(input)
    require(uri.rawQuery == null) { "Airpost 地址不能包含查询参数" }
    if (uri.path == "" || uri.path == "/") return "https://${uri.rawAuthority}/api/push/default"
    require(uri.path.matches(topic) && uri.path.substringAfterLast('/') !in setOf(".", "..")) {
      "请输入 Airpost 站点或 /api/push/主题 地址"
    }
    return input
  }

  fun validateToken(value: String) {
    require(token.matches(value)) { "请输入以 wpt_ 开头的 Airpost 推送 Token" }
  }

  // Only a small acknowledgement is expected. Never persist or display the raw server response.
  fun recipients(input: InputStream): Int? = input.bufferedReader().use { reader ->
    val buffer = CharArray(8192)
    var size = 0
    while (size < buffer.size) {
      val count = reader.read(buffer, size, buffer.size - size)
      if (count < 0) break
      size += count
    }
    if (size == buffer.size) return null
    runCatching {
      val ack = Json.parseToJsonElement(buffer.concatToString(0, size)).jsonObject
      if (ack["code"]?.jsonPrimitive?.content != "ok") return null
      ack["data"]?.jsonObject?.get("sent")?.jsonPrimitive?.intOrNull?.takeIf { it >= 0 }
    }.getOrNull()
  }
}
