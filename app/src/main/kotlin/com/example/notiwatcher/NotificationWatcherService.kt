package com.example.notiwatcher

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Base64
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.createBitmap
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable

@Serializable
internal data class ReceivedNotification(
  val key: String,
  val packageName: String,
  val title: String,
  val text: String,
  val postedAt: Long,
  val avatarBase64: String? = null,
)

internal object NotificationHistory {
  private val entries = MutableStateFlow<List<ReceivedNotification>>(emptyList())
  val recent = entries.asStateFlow()

  private val connection = MutableStateFlow(false)
  val connected = connection.asStateFlow()

  fun setConnected(connected: Boolean) {
    connection.value = connected
  }

  fun record(entry: ReceivedNotification) {
    entries.update { previous ->
      (listOf(entry) + previous.filterNot { it.key == entry.key }).take(HISTORY_LIMIT)
    }
  }

  fun restore(history: List<ReceivedNotification>) {
    entries.value = history
  }

  fun clear() {
    entries.value = emptyList()
  }
}

class NotificationWatcherService : NotificationListenerService() {
  companion object {
    fun reconnect(context: Context): Boolean {
      if (NotificationHistory.connected.value ||
        context.packageName !in NotificationManagerCompat.getEnabledListenerPackages(context)
      ) return false
      return try {
        requestRebind(ComponentName(context, NotificationWatcherService::class.java))
        true
      } catch (_: SecurityException) {
        false
      }
    }
  }

  override fun onListenerConnected() {
    NotificationHistory.setConnected(true)
  }

  override fun onListenerDisconnected() {
    NotificationHistory.setConnected(false)
    reconnect(this)
  }

  override fun onDestroy() {
    NotificationHistory.setConnected(false)
    super.onDestroy()
  }

  override fun onNotificationPosted(sbn: StatusBarNotification) {
    val extras = sbn.notification.extras
    val notification = ReceivedNotification(
      key = sbn.key,
      packageName = sbn.packageName,
      title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty(),
      text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
        ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty(),
      postedAt = sbn.postTime,
      avatarBase64 = if (sbn.packageName == "com.xingin.xhs") senderAvatar(sbn.notification) else null,
    )
    watcher.receive(notification, sbn.packageName == packageName && sbn.tag == TestNotification.TAG)
  }

  private fun senderAvatar(notification: Notification): String? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
    return runCatching {
      val style = androidx.core.app.NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
      val icon = style?.messages?.lastOrNull()?.person?.icon ?: return null
      val drawable = icon.loadDrawable(this) ?: return null
      val bitmap = createBitmap(96, 96)
      try {
        drawable.setBounds(0, 0, bitmap.width, bitmap.height)
        drawable.draw(Canvas(bitmap))
        val output = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
      } finally {
        bitmap.recycle()
      }
    }.getOrNull()
  }
}
