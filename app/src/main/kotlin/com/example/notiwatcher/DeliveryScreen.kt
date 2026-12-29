package com.example.notiwatcher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal val DeliveryState.label: String
  get() = when (this) {
    DeliveryState.PENDING -> "待发送"
    DeliveryState.SENT -> "已发送"
    DeliveryState.FAILED -> "失败"
    DeliveryState.SKIPPED -> "未命中"
    DeliveryState.CANCELLED -> "已取消"
  }

@Composable
internal fun DeliveryScreen() {
  val watcher = LocalContext.current.watcher
  val logs by watcher.logs.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()
  var filter by rememberSaveable { mutableStateOf<DeliveryState?>(null) }
  var clearing by remember { mutableStateOf(false) }
  var cancelling by remember { mutableStateOf<DeliveryLog?>(null) }
  var error by remember { mutableStateOf<String?>(null) }

  fun perform(action: suspend () -> Unit) {
    scope.launch {
      try {
        action()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        error = if (e is IllegalStateException) e.message else "无法更新转发记录"
      }
    }
  }

  if (clearing) ConfirmAction(
    "清空已结束的记录？", "成功、失败和已取消的记录会被删除，失败的通知将无法重发。待发送任务会保留。",
    "清空记录", { clearing = false },
  ) { perform { watcher.clearFinished() } }
  cancelling?.let { log ->
    ConfirmAction(
      "取消发送？", "停止「${log.scriptName}」的这条任务及后续重试。已发出的请求无法撤回。",
      "取消发送", { cancelling = null },
    ) { perform { watcher.cancel(log.id) } }
  }
  error?.let { message ->
    androidx.compose.material3.AlertDialog(
      onDismissRequest = { error = null }, text = { Text(message) },
      confirmButton = { TextButton(onClick = { error = null }) { Text("知道了") } },
    )
  }

  LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp)) {
    item {
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("转发记录", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        if (logs.any { it.state != DeliveryState.PENDING }) {
          TextButton(onClick = { clearing = true }) { Text("清空已结束") }
        }
      }
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (state in listOf(null, DeliveryState.PENDING, DeliveryState.FAILED)) {
          val count = logs.count { state == null || it.state == state }
          FilterChip(
            selected = filter == state,
            onClick = { filter = state },
            label = { Text("${state?.label ?: "全部"} $count") },
          )
        }
      }
      Hint("保留所有待发送任务及最近 $LOG_LIMIT 条已结束记录。规则未命中的通知不计入记录。", Modifier.padding(bottom = 16.dp))
      if (logs.none { filter == null || it.state == filter }) {
        Text(if (filter == null) "暂无记录，可在「转发」页测试连接。" else "没有${filter?.label}的记录。")
      }
    }
    items(logs.filter { filter == null || it.state == filter }, key = { it.id }) { entry ->
      HorizontalDivider()
      Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
          Text(entry.scriptName, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
          val color = when (entry.state) {
            DeliveryState.FAILED -> MaterialTheme.colorScheme.error
            DeliveryState.SENT -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.onSurfaceVariant
          }
          Text(entry.state.label, color = color, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        }
        Hint("${entry.packageName} · ${timeLabel(entry.updatedAt)}")
        val detail = if (entry.state == DeliveryState.SENT && entry.attempts > 1) {
          "${entry.detail} · 第 ${entry.attempts} 次成功"
        } else entry.detail
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
          Text(detail, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
          Hint("#${entry.eventId.take(10)}")
        }
        if (entry.state == DeliveryState.PENDING || entry.state == DeliveryState.FAILED) {
          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val pending = entry.state == DeliveryState.PENDING
            val status = when {
              !pending -> "已尝试 ${entry.attempts} 次"
              entry.attempts == 0 -> "联网后自动处理"
              else -> "已尝试 ${entry.attempts} 次 · ${timeLabel(entry.dueAt)} 后重试"
            }
            Hint(status, Modifier.weight(1f))
            if (pending) {
              TextButton(onClick = { cancelling = entry }) { Text("取消") }
            } else {
              TextButton(onClick = { perform { watcher.retry(entry.id) } }) { Text("重新发送") }
            }
          }
        }
      }
    }
  }
}
