package com.example.notiwatcher

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.Collator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class SourceApp(val packageName: String, val label: String)

private val packagePattern = Regex("android|[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

private fun launcherApps(context: Context): List<SourceApp> {
  val manager = context.packageManager
  val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
  val collator = Collator.getInstance()
  return manager.queryIntentActivities(intent, 0)
    .map { it.activityInfo.applicationInfo }
    .filterNot { it.packageName == context.packageName }
    .distinctBy { it.packageName }
    .map { SourceApp(it.packageName, it.loadLabel(manager).toString().trim().ifBlank { it.packageName }) }
    .sortedWith(compareBy(collator) { it.label })
}

internal fun sourceChoices(
  installed: List<SourceApp>,
  known: Set<String>,
  selected: Set<String>,
  query: String,
  selectedOnly: Boolean,
): List<SourceApp> {
  val packages = installed.mapTo(mutableSetOf()) { it.packageName }
  val extra = (selected + known - packages).sorted().map { SourceApp(it, it) }
  val search = query.trim()
  return (installed + extra).filter {
    (!selectedOnly || it.packageName in selected) &&
      (it.label.contains(search, ignoreCase = true) || it.packageName.contains(search, ignoreCase = true))
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NotificationSources(known: Set<String>) {
  val context = LocalContext.current.applicationContext
  val watcher = context.watcher
  val config by watcher.config.collectAsStateWithLifecycle()
  val selected = config.sources
  val scope = rememberCoroutineScope()
  val clipboard = LocalClipboard.current
  val focus = LocalFocusManager.current
  val icons = remember { LruCache<String, ImageBitmap>(48) }
  var installed by remember { mutableStateOf<List<SourceApp>?>(null) }
  var copied by remember { mutableStateOf<String?>(null) }
  val search = rememberTextFieldState()
  val query = search.text.toString()
  var selectedOnly by rememberSaveable { mutableStateOf(false) }
  val list = rememberLazyListState()

  LaunchedEffect(search) {
    snapshotFlow { search.text }.drop(1).collect {
      if (list.canScrollBackward) list.scrollToItem(0)
    }
  }
  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
    scope.launch {
      installed = withContext(Dispatchers.IO) {
        try {
          launcherApps(context)
        } catch (error: RuntimeException) {
          watcher.report("无法读取应用列表，仍可输入包名", error)
          emptyList()
        }
      }
    }
  }
  LaunchedEffect(copied) {
    if (copied != null) {
      delay(1500)
      copied = null
    }
  }
  val apps = remember(installed, known, selected, query, selectedOnly) {
    sourceChoices(installed.orEmpty(), known - context.packageName, selected, query, selectedOnly)
  }
  val manual = query.trim().takeIf { name ->
    installed != null && !selectedOnly && name != context.packageName && name.matches(packagePattern) &&
      apps.none { it.packageName == name }
  }

  LazyColumn(Modifier.fillMaxSize(), state = list) {
    item {
      Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
          Text("通知来源", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
          FilterChip(
            selected = selectedOnly,
            label = { Text("只看已选 (${selected.size})") },
            onClick = { selectedOnly = !selectedOnly },
          )
        }
        if (!WindowInsets.isImeVisible) {
          Hint("只监听勾选的应用。移出白名单会取消该应用待发送的任务。长按应用可复制包名。")
        }
      }
    }
    stickyHeader {
      Surface(color = MaterialTheme.colorScheme.surface) {
        OutlinedTextField(
          state = search,
          modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
          shape = RoundedCornerShape(18.dp),
          lineLimits = TextFieldLineLimits.SingleLine,
          placeholder = { Text("搜索应用名或输入完整包名") },
          leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
          trailingIcon = if (query.isEmpty()) null else {
            {
              IconButton(onClick = { search.clearText(); focus.clearFocus() }) {
                Icon(painterResource(R.drawable.ic_clear), "清空搜索")
              }
            }
          },
          keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
          onKeyboardAction = { focus.clearFocus() },
        )
      }
    }
    when {
      installed == null -> item {
        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
          CircularProgressIndicator(Modifier.size(28.dp))
        }
      }
      manual != null -> item {
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Hint("未找到同名应用。确认包名正确后可手动添加。")
          Button(onClick = {
            watcher.setSource(manual, true)
            focus.clearFocus()
          }) { Text("添加到白名单") }
        }
      }
      apps.isEmpty() -> item {
        Hint(
          when {
            selectedOnly && selected.isEmpty() -> "白名单为空。关闭「只看已选」后选择要监听的应用。"
            selectedOnly -> "已选应用中没有匹配项。"
            else -> "未找到应用。没有桌面图标的应用可输入完整包名添加。"
          },
          Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
        )
      }
    }
    items(apps, key = { it.packageName }) { app ->
      val name = app.packageName
      val checked = name in selected
      Row(
        Modifier.fillMaxWidth().semantics { toggleableState = ToggleableState(checked) }
          .combinedClickable(
            role = Role.Checkbox,
            onClick = { watcher.setSource(name, !checked); focus.clearFocus() },
            onLongClickLabel = "复制包名",
            onLongClick = {
              scope.launch {
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("应用包名", name)))
                copied = name
              }
            },
          ).padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        AppIcon(name, icons)
        Column(Modifier.weight(1f)) {
          Text(app.label, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
          Text(
            when {
              copied == name -> "包名已复制"
              app.label == name -> "按包名监听"
              else -> name
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        Checkbox(checked = checked, onCheckedChange = null)
      }
    }
  }
}

@Composable
private fun AppIcon(packageName: String, icons: LruCache<String, ImageBitmap>) {
  val manager = LocalContext.current.packageManager
  val size = with(LocalDensity.current) { 40.dp.roundToPx() }
  val icon by produceState(icons[packageName], packageName, size) {
    if (value == null) value = withContext(Dispatchers.IO) {
      runCatching {
        manager.getApplicationIcon(packageName).toBitmap(size, size).asImageBitmap()
      }.getOrNull()?.also { icons.put(packageName, it) }
    }
  }
  val bitmap = icon
  if (bitmap != null) Image(bitmap, null, Modifier.size(40.dp))
  else Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
    Icon(painterResource(R.drawable.ic_sources), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}
