package com.example.notiwatcher

import android.app.Notification
import android.os.Bundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationReaderTest {
  private fun sample(summary: Boolean = false, fields: Bundle.() -> Unit): ReceivedNotification? =
    Notification().apply {
      if (summary) flags = flags or Notification.FLAG_GROUP_SUMMARY
      extras = Bundle().apply(fields)
    }.readEntry("key", "app", 50)

  @Test
  fun emptyGroupSummariesAreIgnoredButUsefulOnesRemain() {
    assertNull(sample(summary = true) {})
    val result = sample(summary = true) {
      putCharSequence(Notification.EXTRA_TITLE_BIG, "汇总")
      putCharSequenceArray(Notification.EXTRA_TEXT_LINES, arrayOf("第一条", "第二条"))
    }
    assertEquals(ReceivedNotification("key", "app", "汇总", "第一条\n第二条", 50), result)
  }

  @Test
  fun expandedTextTakesPrecedenceUnlessBlank() {
    val long = sample {
      putCharSequence(Notification.EXTRA_TEXT, "摘要")
      putCharSequence(Notification.EXTRA_BIG_TEXT, "完整内容 🎁")
    }
    val brief = sample {
      putCharSequence(Notification.EXTRA_TEXT, "摘要")
      putCharSequence(Notification.EXTRA_BIG_TEXT, " ")
    }
    assertEquals("完整内容 🎁", long?.text)
    assertEquals("摘要", brief?.text)
  }
}
