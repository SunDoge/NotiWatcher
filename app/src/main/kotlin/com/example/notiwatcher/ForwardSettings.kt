package com.example.notiwatcher

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ForwardSettings(recent: List<ReceivedNotification>) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val watcher = context.watcher
  val config by watcher.config.collectAsStateWithLifecycle()
  val statuses by watcher.statuses.collectAsStateWithLifecycle()
  val scripts = config.scripts
  var endpoint by remember(config.endpoint) { mutableStateOf(config.endpoint) }
  var secret by remember { mutableStateOf("") }
  var message by remember { mutableStateOf("") }
  var busy by remember { mutableStateOf(false) }

  fun perform(action: suspend () -> String) {
    busy = true
    scope.launch {
      try {
        message = action()
      } catch (error: CancellationException) {
        throw error
      } catch (error: Exception) {
        message = error.message ?: "操作失败"
      } finally {
        busy = false
      }
    }
  }

  val import = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
    if (uri != null) perform {
      val name = watcher.import(uri)
      "已导入 $name，默认停用"
    }
  }

  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text("转发脚本", style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(
      value = endpoint,
      onValueChange = { endpoint = it },
      label = { Text("Worker HTTPS 地址") },
      modifier = Modifier.fillMaxWidth(),
      singleLine = true,
    )
    OutlinedTextField(
      value = secret,
      onValueChange = { secret = it },
      label = { Text(if (config.hasSecret) "替换签名密钥" else "签名密钥") },
      modifier = Modifier.fillMaxWidth(),
      visualTransformation = PasswordVisualTransformation(),
      singleLine = true,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Button(enabled = !busy, onClick = {
        perform {
          watcher.configure(endpoint.trim(), secret, false)
          secret = ""
          "已保存转发配置"
        }
      }) { Text("保存配置") }
      TextButton(enabled = !busy, onClick = { import.launch("*/*") }) { Text("导入 JS") }
    }
    if (message.isNotEmpty()) Text(message)
    for (script in scripts) {
      HorizontalDivider()
      Text(script.name, style = MaterialTheme.typography.titleSmall)
      Text(if (script.enabled) "已启用" else "已停用")
      statuses[script.id]?.let { Text(it.detail) }
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(enabled = !busy, onClick = {
          perform {
            watcher.setEnabled(script.id, !script.enabled)
            if (script.enabled) "已停用 ${script.name}" else "已启用 ${script.name}"
          }
        }) { Text(if (script.enabled) "停用" else "启用") }
        TextButton(enabled = !busy && recent.isNotEmpty(), onClick = {
          val sample = recent.first()
          perform { watcher.preview(script, sample).take(4000) }
        }) { Text("试跑最近通知") }
        TextButton(enabled = !busy, onClick = {
          perform {
            watcher.remove(script.id)
            "已移除 ${script.name}"
          }
        }) { Text("移除") }
      }
    }
  }
}
