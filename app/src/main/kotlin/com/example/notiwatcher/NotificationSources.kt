package com.example.notiwatcher

import android.content.ClipData
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun NotificationSources(packageNames: List<String>) {
  val watcher = LocalContext.current.watcher
  val config by watcher.config.collectAsStateWithLifecycle()
  val clipboard = LocalClipboard.current
  val scope = rememberCoroutineScope()
  var copied by remember { mutableStateOf<String?>(null) }
  var newPackage by remember { mutableStateOf("") }
  var busy by remember { mutableStateOf(false) }
  var confirmAll by remember { mutableStateOf(false) }
  val selected = config.sources
  val restricted = config.restrictSources
  val packages = (packageNames + selected).distinct().sortedWith(
    compareByDescending<String> { it in selected }.thenBy { it },
  )

  fun save(restrict: Boolean, selection: Set<String>) {
    busy = true
    scope.launch {
      try {
        watcher.sources(restrict, selection)
        newPackage = ""
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        watcher.report("来源设置保存失败", e)
      } finally {
        busy = false
      }
    }
  }

  if (confirmAll) ConfirmAction(
    "允许所有来源？", "所有应用的新通知都将交给已启用的脚本处理。已选择的包名会保留。",
    "允许全部", { confirmAll = false },
  ) { save(false, selected) }

  LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp)) {
    item {
      Text("通知来源", style = MaterialTheme.typography.titleLarge)
      SwitchSetting(
        "仅转发选中应用",
        if (restricted) "已选择 ${selected.size} 个应用。移除来源会取消该应用待发送的任务。"
        else "当前允许所有应用的通知进入转发脚本。此设置不影响本地通知列表。",
        restricted, !busy,
      ) { if (it) save(true, selected) else confirmAll = true }
      if (restricted) {
        if (selected.isEmpty()) Text("未选择应用，已暂停自动转发。", color = MaterialTheme.colorScheme.error)
        Row(
          Modifier.fillMaxWidth().padding(vertical = 12.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
          OutlinedTextField(
            newPackage, { newPackage = it.trim() }, Modifier.weight(1f),
            singleLine = true, label = { Text("输入应用包名") },
          )
          TextButton(
            enabled = !busy && newPackage.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*")) &&
              newPackage !in selected,
            onClick = { save(true, selected + newPackage) },
          ) { Text("添加") }
        }
      }
      if (packages.isEmpty()) Hint("收到通知后，来源应用的包名会显示在这里。")
    }
    items(packages, key = { it }) { packageName ->
      HorizontalDivider()
      Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (restricted) {
          Checkbox(
            checked = packageName in selected,
            enabled = !busy,
            onCheckedChange = { save(true, if (it) selected + packageName else selected - packageName) },
            modifier = Modifier.semantics { contentDescription = "允许转发 $packageName" },
          )
        }
        Column(Modifier.weight(1f)) {
          Text(packageName, style = MaterialTheme.typography.bodyMedium)
          if (packageName !in packageNames) Hint("已保存的来源")
        }
        TextButton(onClick = {
          scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("应用包名", packageName)))
            copied = packageName
          }
        }) { Text(if (copied == packageName) "已复制" else "复制包名") }
      }
    }
  }
}
