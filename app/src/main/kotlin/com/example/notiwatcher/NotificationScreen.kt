package com.example.notiwatcher

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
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

private enum class Screen(val label: String, @get:DrawableRes val icon: Int) {
  Inbox("通知", R.drawable.ic_notification),
  Sources("来源", R.drawable.ic_sources),
  Scripts("转发", R.drawable.ic_forward),
  Deliveries("记录", R.drawable.ic_history),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NotificationScreen() {
  val watcher = LocalContext.current.watcher
  val issue by watcher.issue.collectAsStateWithLifecycle()
  val draft = remember { ForwardDraft() }
  val config by watcher.config.collectAsStateWithLifecycle()
  val history by NotificationHistory.recent.collectAsStateWithLifecycle()
  val recent = remember(history, config.sources) { history.filter { config.allows(it.packageName) } }
  var screen by rememberSaveable { mutableStateOf(Screen.Inbox) }
  val pages = rememberSaveableStateHolder()

  BackHandler(enabled = screen != Screen.Inbox) { screen = Screen.Inbox }
  val compact = LocalWindowInfo.current.containerSize.height < with(LocalDensity.current) { 480.dp.roundToPx() }
  Scaffold(
    modifier = if (compact) Modifier else Modifier.imePadding(),
    containerColor = MaterialTheme.colorScheme.surface,
    bottomBar = {
      NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Screen.entries.forEach { tab ->
          NavigationBarItem(
            selected = screen == tab,
            onClick = { screen = tab },
            icon = { Icon(painterResource(tab.icon), contentDescription = null) },
            label = { Text(tab.label) },
            colors = NavigationBarItemDefaults.colors(
              selectedIconColor = MaterialTheme.colorScheme.primary,
              selectedTextColor = MaterialTheme.colorScheme.primary,
            ),
          )
        }
      }
    },
  ) { insets ->
    Column(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding()) {
      if (!compact && !WindowInsets.isImeVisible) BrandHeader()
      issue?.let {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
          Text(it, Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
          TextButton(onClick = { watcher.issue.value = null }) { Text("关闭") }
        }
      }
      pages.SaveableStateProvider(screen) {
        when (screen) {
          Screen.Inbox -> NotificationInbox(recent, history.size - recent.size) { screen = Screen.Sources }
          Screen.Sources -> NotificationSources(history.map { it.packageName }.toSet())
          Screen.Scripts -> ForwardSettings(recent, draft) { screen = Screen.Deliveries }
          Screen.Deliveries -> DeliveryScreen()
        }
      }
    }
  }
}

@Composable
private fun BrandHeader() {
  Row(
    Modifier.padding(start = 20.dp, top = 12.dp, bottom = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Box(Modifier.size(36.dp).clip(RoundedCornerShape(9.dp))) {
      Image(painterResource(R.drawable.ic_launcher_background), null, Modifier.fillMaxSize().scale(1.5f))
      Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.fillMaxSize().scale(1.5f))
    }
    Text(
      stringResource(R.string.app_name),
      style = MaterialTheme.typography.headlineSmall,
      fontWeight = FontWeight.SemiBold,
    )
  }
}

@Composable
private fun NotificationInbox(recent: List<ReceivedNotification>, hiddenCount: Int, chooseApps: () -> Unit) {
  val context = LocalContext.current
  val watcher = context.watcher
  val config by watcher.config.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()
  var clearing by remember { mutableStateOf(false) }
  if (clearing) ConfirmAction(
    "清空最近通知？", "将删除所有应用的通知历史，包括已移出白名单的应用。转发任务和记录不受影响。", "清空通知", { clearing = false },
  ) { watcher.clearHistory() }
  var authorized by remember { mutableStateOf(false) }
  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
    authorized = context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
    if (authorized) NotificationWatcherService.reconnect(context)
  }
  val connected by NotificationHistory.connected.collectAsStateWithLifecycle()
  val lastObserved by TestNotification.lastObserved.collectAsStateWithLifecycle()
  var sentAfter by rememberSaveable { mutableLongStateOf(0L) }
  var feedback by remember { mutableStateOf<String?>(null) }

  fun postTest() {
    try {
      val start = System.currentTimeMillis()
      TestNotification.post(context)
      sentAfter = start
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
  LaunchedEffect(sentAfter, lastObserved) {
    if (sentAfter == 0L) return@LaunchedEffect
    if (lastObserved >= sentAfter) {
      feedback = "已收到测试通知，监听正常。"
    } else {
      delay(5_000)
      feedback = "暂未收到测试通知，请检查通知使用权后重试。"
    }
    sentAfter = 0L
  }

  val colors = MaterialTheme.colorScheme
  LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp)) {
    item {
      Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = colors.secondaryContainer,
        contentColor = colors.onSurface,
      ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            val listening = authorized && connected && config.sources.isNotEmpty()
            Box(Modifier.size(9.dp).background(if (listening) colors.primary else colors.onSurfaceVariant, CircleShape))
            Text(
              when {
                !authorized -> "需要通知使用权"
                !connected -> "等待系统连接"
                config.sources.isEmpty() -> "尚未选择监听应用"
                else -> "正在监听 ${config.sources.size} 个应用"
              },
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.SemiBold,
            )
          }
          if (config.sources.isEmpty()) Hint("只接收白名单内的应用通知，未选择时暂停监听。")
          FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (authorized && config.sources.isEmpty()) Button(onClick = chooseApps) { Text("选择应用") }
            if (authorized) {
              TextButton(onClick = {
                if (Build.VERSION.SDK_INT >= 33 &&
                  context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                  permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                  postTest()
                }
              }) { Text("发送测试通知") }
              if (!connected) {
                TextButton(onClick = {
                  feedback = if (NotificationWatcherService.reconnect(context)) "已请求重新连接。" else "请检查通知使用权。"
                }) { Text("重新连接") }
              }
            }
            val manageAccess = {
              try {
                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
              } catch (_: android.content.ActivityNotFoundException) {
                feedback = "请在系统设置中搜索「通知使用权」，并允许 NotiWatcher。"
              }
            }
            if (authorized) {
              TextButton(onClick = manageAccess) { Text("管理授权") }
            } else {
              Button(onClick = manageAccess) { Text("开启通知使用权") }
              TextButton(onClick = chooseApps) { Text(if (config.sources.isEmpty()) "选择应用" else "管理应用") }
            }
          }
          feedback?.let {
            Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
              style = MaterialTheme.typography.bodySmall)
          }
        }
      }
    }
    item {
      SwitchSetting(
        "本地保存最近通知",
        if (config.saveHistory) "从开启时起加密保存最近 $HISTORY_LIMIT 条，关闭后删除已存历史。"
        else "仅在内存中保留通知。转发队列单独保存。",
        config.saveHistory,
      ) { enabled ->
        scope.launch {
          try {
            watcher.setHistory(enabled)
          } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
          } catch (e: Exception) {
            watcher.report("无法更新本地历史", e)
          }
        }
      }
      Row(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text("最近通知", style = MaterialTheme.typography.titleLarge)
        if (recent.isNotEmpty() || hiddenCount > 0) TextButton(onClick = { clearing = true }) { Text("清空") }
      }
      if (hiddenCount > 0) {
        Hint("已隐藏来自未选应用的 ${hiddenCount} 条历史通知，重新勾选后可查看。", Modifier.padding(vertical = 8.dp))
      } else if (recent.isEmpty()) {
        Text("白名单应用的通知会显示在这里。", modifier = Modifier.padding(top = 12.dp), color = colors.onSurfaceVariant)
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
          timeLabel(entry.postedAt),
          style = MaterialTheme.typography.labelSmall,
          color = colors.onSurfaceVariant,
        )
      }
    }
  }
}
