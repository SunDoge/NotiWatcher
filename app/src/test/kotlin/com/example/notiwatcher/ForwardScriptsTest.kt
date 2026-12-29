package com.example.notiwatcher

import com.dokar.quickjs.QuickJsInterruptedException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ForwardScriptsTest {
  private val notification = ReceivedNotification("key", "test.app", "标题", "正文", 1)

  @Test
  fun timedOutScriptDoesNotPreventAnotherScriptFromSigning() {
    assertThrows(QuickJsInterruptedException::class.java) {
      runBlocking {
        ForwardScripts.evaluate(
          ForwardScript("bad", "bad.js", "function forward() { while (true) {} }"),
          notification,
          "key",
        )
      }
    }

    val result = runBlocking {
      ForwardScripts.evaluate(
        ForwardScript("good", "good.js", """
          function forward(notification, context) {
            return {
              body: JSON.stringify({ content: notification.text }),
              headers: { "X-Signature": context.hmacSha256("The quick brown fox jumps over the lazy dog") },
            };
          }
        """.trimIndent()),
        notification,
        "key",
      )
    }

    assertEquals("""{"content":"正文"}""", result?.body)
    assertEquals(
      "f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8",
      result?.headers?.get("X-Signature"),
    )
  }
}
