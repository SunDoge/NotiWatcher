package com.example.notiwatcher

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Screen(val label: String) {
  Inbox("通知"), Sources("来源"), Scripts("转发")
}

@Composable
internal fun NotificationScreen() {
  val recent by NotificationHistory.recent.collectAsStateWithLifecycle()
  var screen by rememberSaveable { mutableStateOf(Screen.Inbox) }

  BackHandler(enabled = screen != Screen.Inbox) { screen = Screen.Inbox }
  Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
    Text(
      "NotiWatcher",
      style = MaterialTheme.typography.headlineMedium,
      fontWeight = FontWeight.SemiBold,
      modifier = Modifier.padding(start = 22.dp, top = 18.dp, bottom = 12.dp),
    )
    SecondaryTabRow(selectedTabIndex = screen.ordinal) {
      Screen.entries.forEach { tab ->
        Tab(selected = screen == tab, onClick = { screen = tab }, text = { Text(tab.label) })
      }
    }

    when (screen) {
      Screen.Inbox -> NotificationInbox(recent)
      Screen.Sources -> NotificationSources(recent.map { it.packageName }.distinct().sorted())
      Screen.Scripts -> LazyColumn(contentPadding = PaddingValues(20.dp)) {
        item { ForwardSettings(recent) }
      }
    }
  }
}

@Composable
private fun NotificationInbox(recent: List<ReceivedNotification>) {
  val context = LocalContext.current
  var authorized by remember { mutableStateOf(false) }
  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
    authorized = context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
  }
  val connected by NotificationHistory.connected.collectAsStateWithLifecycle()
  var expectedText by rememberSaveable { mutableStateOf<String?>(null) }
  var sentAfter by rememberSaveable { mutableLongStateOf(0L) }
  var feedback by rememberSaveable { mutableStateOf<String?>(null) }

  fun postTest() {
    try {
      sentAfter = System.currentTimeMillis()
      expectedText = TestNotification.post(context)
      feedback = "测试通知已发送，正在等待监听回调。"
    } catch (error: IllegalStateException) {
      feedback = error.message
    } catch (_: SecurityException) {
      feedback = "请在系统设置中允许 NotiWatcher 发送通知。"
    }
  }

  val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    if (granted) postTest() else feedback = "请在系统设置中允许 NotiWatcher 发送通知。"
  }
  val observed = expectedText != null && recent.any {
    it.packageName == context.packageName && it.text == expectedText && it.postedAt >= sentAfter
  }
  LaunchedEffect(expectedText, sentAfter, observed) {
    if (expectedText == null) return@LaunchedEffect
    if (observed) {
      feedback = "已收到测试通知，监听正常。"
    } else {
      delay(5_000)
      feedback = "暂未收到测试通知，请检查通知使用权后重试。"
    }
    expectedText = null
  }

  val colors = MaterialTheme.colorScheme
  LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp)) {
    item {
      Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = colors.surfaceContainerHigh,
        contentColor = colors.onSurface,
      ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Box(Modifier.size(8.dp).background(if (connected) colors.primary else colors.outline, CircleShape))
            Text(
              when {
                !authorized -> "需要通知使用权"
                !connected -> "等待系统连接"
                else -> "监听中"
              },
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.SemiBold,
            )
          }
          FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (authorized) {
              Button(onClick = {
                if (Build.VERSION.SDK_INT >= 33 &&
                  context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                  permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                  postTest()
                }
              }) { Text("发送测试通知") }
            }
            TextButton(onClick = {
              context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }) { Text(if (authorized) "管理授权" else "开启通知使用权") }
          }
          feedback?.let {
            Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
              style = MaterialTheme.typography.bodySmall)
          }
        }
      }
    }
    item {
      Row(
        Modifier.fillMaxWidth().padding(top = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text("最近通知", style = MaterialTheme.typography.titleLarge)
        if (recent.isNotEmpty()) TextButton(onClick = { context.watcher.clearHistory() }) { Text("清空") }
      }
      if (recent.isEmpty()) {
        Text("收到通知后会显示在这里。", modifier = Modifier.padding(top = 12.dp), color = colors.onSurfaceVariant)
      }
    }
    items(recent, key = { it.key }) { entry ->
      HorizontalDivider(color = colors.outlineVariant)
      Column(
        modifier = Modifier.padding(vertical = 13.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Text(entry.packageName, style = MaterialTheme.typography.labelMedium,
          color = colors.primary, fontFamily = FontFamily.Monospace)
        if (entry.title.isNotBlank()) Text(entry.title, style = MaterialTheme.typography.titleMedium)
        if (entry.text.isNotBlank()) Text(entry.text, style = MaterialTheme.typography.bodyMedium)
        Text(
          DateUtils.formatDateTime(context, entry.postedAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME),
          style = MaterialTheme.typography.labelSmall,
          color = colors.onSurfaceVariant,
        )
      }
    }
  }
}

@Composable
private fun NotificationSources(packageNames: List<String>) {
  val clipboard = LocalClipboard.current
  val scope = rememberCoroutineScope()
  var copiedPackage by remember { mutableStateOf<String?>(null) }

  LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp)) {
    item {
      Text("通知来源", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 12.dp))
      if (packageNames.isEmpty()) Text("收到通知后，来源应用的包名会显示在这里。")
    }
    items(packageNames, key = { it }) { packageName ->
      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
      Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Text(packageName, modifier = Modifier.weight(1f), fontFamily = FontFamily.Monospace,
          style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = {
          scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("应用包名", packageName)))
            copiedPackage = packageName
          }
        }) { Text(if (copiedPackage == packageName) "已复制" else "复制包名") }
      }
    }
  }
}
