package com.example.notiwatcher

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ExampleScriptsTest {
  private val notification = ReceivedNotification("k", "co.benx.weverse", "标题", "你好\n🎁", 50)
  private val key = "mock-key"
  private fun example(name: String) =
    ForwardScript(name, name, requireNotNull(javaClass.getResource("/$name")).readText())

  private fun assertSigned(request: ForwardRequest, entry: ReceivedNotification, time: String) {
    val eventId = ForwardScripts.eventId(entry)
    assertEquals(time, request.headers["X-Timestamp"])
    assertEquals(eventId, request.headers["X-Event-Id"])
    val signed = "$time\n$eventId\n${ForwardScripts.sha256(request.body)}"
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key.encodeToByteArray(), "HmacSHA256"))
    assertEquals(mac.doFinal(signed.encodeToByteArray()).toHexString(), request.headers["X-Signature"])
  }

  @Test
  fun weverseFiltersAndResignsSameEvent() = runBlocking {
    val script = example("weverse.js")
    ForwardScripts.checkScript(script)
    assertNull(ForwardScripts.evaluate(script, notification.copy(packageName = "other"), key))
    val first = requireNotNull(ForwardScripts.evaluate(script, notification, key, 1_000))
    val retry = requireNotNull(ForwardScripts.evaluate(script, notification, key, 99_000))
    assertSigned(first, notification, "1")
    assertSigned(retry, notification, "99")
    assertEquals(first.body, retry.body)
    assertNotEquals(first.headers["X-Signature"], retry.headers["X-Signature"])
    assertEquals(notification.text, Json.parseToJsonElement(first.body).jsonObject["content"]?.jsonPrimitive?.content)
  }

  @Test
  fun xiaohongshuRequiresOrderWordingAndIncludesAvatar() = runBlocking {
    val script = example("xiaohongshu-order.js")
    val entry = notification.copy(packageName = "com.xingin.xhs", avatarBase64 = "YWJj")
    assertNull(ForwardScripts.evaluate(script, entry, key))
    assertNull(ForwardScripts.evaluate(script, notification.copy(text = "有人下单"), key))
    for (order in listOf(entry.copy(title = "有人下单"), entry.copy(text = "有人下单了"))) {
      val request = requireNotNull(ForwardScripts.evaluate(script, order, key, 1000))
      assertSigned(request, order, "1")
      assertEquals("YWJj", Json.parseToJsonElement(request.body).jsonObject["avatar"]?.jsonPrimitive?.content)
    }
  }

  @Test
  fun connectionTestHasExplicitTestFlagAndSignature() = runBlocking {
    val request = requireNotNull(ForwardScripts.evaluate(CONNECTION_TEST, notification, key, 2000))
    assertSigned(request, notification, "2")
    assertEquals("true", Json.parseToJsonElement(request.body).jsonObject["test"]?.jsonPrimitive?.content)
  }

  @Test
  fun missingFunctionCannotBeImported() {
    assertThrows(IllegalArgumentException::class.java) {
      runBlocking { ForwardScripts.checkScript(ForwardScript("id", "bad.js", "const answer = 42")) }
    }
  }

  @Test
  fun updatedNotificationChangesEventIdWithoutChangingKey() {
    val id = ForwardScripts.eventId(notification)
    assertNotEquals(id, ForwardScripts.eventId(notification.copy(text = "new")))
    assertNotEquals(id, ForwardScripts.eventId(notification.copy(postedAt = 51)))
    assertEquals(id, ForwardScripts.eventId(notification.copy(avatarBase64 = "abc")))
  }
}
