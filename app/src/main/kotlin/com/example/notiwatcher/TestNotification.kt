package com.example.notiwatcher

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.flow.MutableStateFlow

internal object TestNotification {
  const val TAG = "notiwatcher-listener-test"
  private const val CHANNEL = "listener-tests"
  val lastObserved = MutableStateFlow(0L)

  fun post(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java)
    check(manager.areNotificationsEnabled()) { "请在系统设置中允许 NotiWatcher 发送通知。" }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      manager.createNotificationChannel(
        NotificationChannel(CHANNEL, "监听测试", NotificationManager.IMPORTANCE_DEFAULT),
      )
      check(manager.getNotificationChannel(CHANNEL).importance != NotificationManager.IMPORTANCE_NONE) {
        "请在系统设置中开启「监听测试」通知类别。"
      }
    }

    val text = "本地测试 · ${DateFormat.getTimeInstance().format(Date())}"
    val notification = NotificationCompat.Builder(context, CHANNEL)
      .setSmallIcon(R.drawable.ic_notification)
      .setContentTitle("NotiWatcher 测试通知")
      .setContentText(text)
      .setOnlyAlertOnce(true)
      .build()
    manager.notify(TAG, 1, notification)
  }
}
