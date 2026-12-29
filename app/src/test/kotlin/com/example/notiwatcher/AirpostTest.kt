package com.example.notiwatcher

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AirpostTest {
  private val endpoint = "https://example.org/api/push/default"
  private val notification = ReceivedNotification("k", "com.xingin.xhs", "下单提醒", "有人下单了 🎁", 1, "avatar")
  private val testToken = "wpt_fixture"

  @Test
  fun addressAcceptsOnlyHttpsSiteOrTopicPath() {
    assertEquals(endpoint, Airpost.endpoint("https://example.org"))
    assertEquals(endpoint, Airpost.endpoint("https://example.org/"))
    assertEquals(endpoint, Airpost.endpoint(endpoint))
    val other = "https://example.org/api/push/订单"
    assertEquals(other, Airpost.endpoint(other))
    for (bad in listOf("http://example.org", "https://example.org/admin", "$endpoint?token=x",
      "$endpoint/keys", "https://example.org/api/push/..", "https://example.org/api/push/a%2Fb")) {
      assertThrows(IllegalArgumentException::class.java) { Airpost.endpoint(bad) }
    }
    for (bad in listOf("wpt_", "other", "wpt_test\nfoo", "wpt_abc def")) {
      assertThrows(IllegalArgumentException::class.java) { Airpost.validateToken(bad) }
    }
  }

  @Test
  fun onlyValidAcknowledgementsReportRecipientCount() {
    fun read(json: String) = Airpost.recipients(json.byteInputStream())
    assertEquals(3, read("""{"code":"ok","data":{"id":"uuid","sent":3}}"""))
    assertEquals(0, read("""{"code":"ok","data":{"sent":0}}"""))
    assertNull(read("""{"code":"error","data":{"sent":3}}"""))
    assertNull(read("""{"code":"ok","data":{"sent":-1}}"""))
    assertNull(read("not json"))
    assertNull(read(" ".repeat(9000)))
  }

  @Test
  fun examplesFilterAndFormatAirpostWithoutCredentialsOrAvatars() = runBlocking {
    val entries = listOf(
      "weverse.js" to notification.copy(packageName = "co.benx.weverse"),
      "xiaohongshu-order.js" to notification,
    )
    for ((file, entry) in entries) {
      val script = ForwardScript(file, file, requireNotNull(javaClass.getResource("/$file")).readText())
      val result = deliver(endpoint, script, entry, testToken, 1, Transport { url, request, token ->
        assertEquals(endpoint, url)
        assertEquals(testToken, token)
        assertTrue(request.headers.isEmpty())
        assertFalse(request.body.contains("avatar"))
        assertFalse(request.body.contains(testToken))
        val message = Json.parseToJsonElement(request.body).jsonObject
        assertEquals(entry.title, message["title"]?.jsonPrimitive?.content)
        assertEquals(entry.text, message["body"]?.jsonPrimitive?.content)
        HttpResponse(200, recipients = 3)
      }, ForwardMode.AIRPOST) { true }
      assertEquals(Outcome(DeliveryState.SENT, "HTTP 200 · 匹配 3 台设备"), result)
      val other = entry.copy(packageName = "other")
      assertNull(ForwardScripts.evaluate(script, other, "", mode = ForwardMode.AIRPOST))
    }
  }

  @Test
  fun tokenIsNotAScriptSigningKeyAndMissingAckIsNotRetried() = runBlocking {
    val sign = ForwardScript("a", "test", "function forward(n,c){ return {body:c.hmacSha256('hi')} }")
    val result = deliver(endpoint, sign, notification, testToken, 1, Transport { _, _, _ ->
      error("script must not sign using the Airpost token")
    }, ForwardMode.AIRPOST) { true }
    assertEquals(DeliveryState.FAILED, result.state)
    val noAck = deliver(endpoint, CONNECTION_TEST, notification, testToken, 1, Transport { _, _, _ ->
      HttpResponse(200)
    }, ForwardMode.AIRPOST) { true }
    assertEquals(DeliveryState.FAILED, noAck.state)
    assertEquals(0L, noAck.retryInMillis)
  }
}
