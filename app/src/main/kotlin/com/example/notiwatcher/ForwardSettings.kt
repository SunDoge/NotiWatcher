package com.example.notiwatcher

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dokar.quickjs.QuickJsException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// Keep edits across tab switches without putting the secret in saved instance state.
internal class ForwardDraft {
  var mode by mutableStateOf<ForwardMode?>(null)
  var endpoint by mutableStateOf<String?>(null)
  var secret by mutableStateOf("")
}

@Composable
internal fun ForwardSettings(recent: List<ReceivedNotification>, draft: ForwardDraft, showLogs: () -> Unit) {
  val watcher = LocalContext.current.watcher
  val scope = rememberCoroutineScope()
  val config by watcher.config.collectAsStateWithLifecycle()
  val statuses by watcher.statuses.collectAsStateWithLifecycle()
  val mode = draft.mode ?: config.mode
  val airpost = mode == ForwardMode.AIRPOST
  val switching = mode != config.mode
  val hasSecret = !switching && config.hasSecret
  val credential = if (airpost) "推送 Token" else "签名密钥"
  val endpoint = draft.endpoint ?: if (switching) "" else config.endpoint
  val changed = switching || endpoint.trim() != config.endpoint || draft.secret.isNotEmpty()
  var feedback by remember { mutableStateOf("") }
  var busy by remember { mutableStateOf(false) }
  var choosingExample by remember { mutableStateOf(false) }
  var confirmTest by remember { mutableStateOf(false) }
  var confirmClear by remember { mutableStateOf(false) }
  var confirmSave by remember { mutableStateOf(false) }
  var removing by remember { mutableStateOf<ForwardScript?>(null) }
  var choosing by remember { mutableStateOf<ForwardScript?>(null) }
  var preview by remember { mutableStateOf<String?>(null) }
  var errorMessage by remember { mutableStateOf<String?>(null) }

  fun perform(action: suspend () -> String) {
    if (busy) return
    busy = true
    scope.launch {
      try {
        feedback = action()
      } catch (error: CancellationException) {
        throw error
      } catch (error: Exception) {
        errorMessage = when (error) {
          is QuickJsException -> "请检查脚本语法、运行时间及签名密钥。"
          is IllegalArgumentException, is IllegalStateException -> error.message?.take(300)
          else -> null
        } ?: "操作失败 · ${error.javaClass.simpleName}"
      } finally {
        busy = false
      }
    }
  }

  fun save() = perform {
    watcher.configure(endpoint.trim(), draft.secret, clearSecret = false, mode = mode)
    draft.mode = null
    draft.endpoint = null
    draft.secret = ""
    "已保存转发配置"
  }

  fun requestSave() {
    val address = try {
      config.validateDestination(endpoint.trim(), draft.secret, mode)
    } catch (e: IllegalArgumentException) {
      errorMessage = e.message ?: "转发配置无效"
      return
    }
    val changesTarget = config.endpoint.isNotEmpty() && config.endpoint != address
    val switchesExistingRules = switching && (config.scripts.isNotEmpty() || config.endpoint.isNotEmpty())
    if (changesTarget || switchesExistingRules) confirmSave = true else save()
  }

  val importer = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
    if (uri != null) perform { "已导入 ${watcher.import(uri)}，默认停用" }
  }

  if (choosingExample) AlertDialog(
    onDismissRequest = { choosingExample = false },
    title = { Text("添加示例脚本") },
    text = {
      Column(Modifier.verticalScroll(rememberScrollState())) {
        Hint("添加后默认停用，可先选择通知试跑。")
        for (example in ScriptExample.entries) {
          Column(Modifier.fillMaxWidth().clickable {
            choosingExample = false
            perform { "已添加 ${watcher.addExample(example)}，默认停用" }
          }.padding(vertical = 16.dp)) {
            Text(example.label, style = MaterialTheme.typography.titleMedium)
            Hint(example.description)
          }
          HorizontalDivider()
        }
      }
    },
    confirmButton = { TextButton(onClick = { choosingExample = false }) { Text("关闭") } },
  )
  if (confirmSave) ConfirmAction(
    "更改转发目标？",
    if (switching) "切换模式会停用脚本并取消待发送任务。离开 Airpost 模式后将删除推送 Token。"
    else "旧地址的待发送任务将取消。已发出的请求无法撤回。",
    "保存更改", { confirmSave = false }, ::save,
  )
  if (confirmClear) ConfirmAction(
    "清除$credential？",
    if (airpost) "将取消待发送任务，自动转发暂停，直到你重新配置 Token。"
    else "依赖签名的脚本将无法发送，直到你重新配置。",
    "确认清除", { confirmClear = false },
  ) {
    perform {
      watcher.configure(config.endpoint, "", clearSecret = true, mode = mode)
      draft.secret = ""
      "已清除$credential"
    }
  }
  if (confirmTest) ConfirmAction(
    "发送连接测试？",
    "向 ${endpointUri(config.endpoint).host} 发送一条模拟消息，不包含真实通知。结果会显示在「记录」中。",
    "发送测试", { confirmTest = false },
  ) {
    perform {
      watcher.testConnection(config.endpoint)
      showLogs()
      ""
    }
  }
  removing?.let { script ->
    ConfirmAction(
      "移除脚本？", "「${script.name}」及其待发送任务将被移除。已结束的记录会保留。",
      "移除", { removing = null },
    ) { perform { watcher.remove(script.id); "已移除 ${script.name}" } }
  }
  choosing?.let { script ->
    SamplePicker(recent, { choosing = null }) { sample ->
      choosing = null
      perform {
        preview = watcher.preview(script, sample)
        ""
      }
    }
  }
  (preview ?: errorMessage)?.let { message ->
    val dismiss = { preview = null; errorMessage = null }
    AlertDialog(
      onDismissRequest = dismiss,
      title = { Text(if (preview != null) "试跑结果 · 未发送" else "操作失败") },
      text = {
        SelectionContainer { Text(message, Modifier.verticalScroll(rememberScrollState())) }
      },
      confirmButton = { TextButton(onClick = dismiss) { Text("关闭") } },
    )
  }

  LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp)) {
    item {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("转发目标", style = MaterialTheme.typography.titleLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          for (target in ForwardMode.entries) {
            FilterChip(
              selected = mode == target, enabled = !busy,
              label = { Text(if (target == ForwardMode.AIRPOST) "Airpost" else "自定义 Worker") },
              onClick = {
                if (mode != target) {
                  draft.mode = target
                  draft.secret = ""
                  draft.endpoint = null
                  feedback = ""
                }
              },
            )
          }
        }
        if (airpost) Hint("输入 HTTPS 站点地址将使用 default 主题，也可填写完整的 /api/push/主题 地址。Airpost 服务端能读取消息正文。")
        OutlinedTextField(
          value = endpoint, onValueChange = { draft.endpoint = it; feedback = "" },
          label = { Text(if (airpost) "Airpost HTTPS 地址" else "Worker HTTPS 地址") }, modifier = Modifier.fillMaxWidth(),
          singleLine = true, enabled = !busy, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        OutlinedTextField(
          value = draft.secret, onValueChange = { draft.secret = it; feedback = "" },
          label = { Text(if (hasSecret) "替换$credential" else credential) },
          modifier = Modifier.fillMaxWidth(), enabled = !busy,
          visualTransformation = PasswordVisualTransformation(), singleLine = true,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        if (hasSecret) {
          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Hint(if (airpost) "Token 已加密保存。更换地址需重新输入。" else "密钥已加密保存，留空则不更改。", Modifier.weight(1f))
            TextButton(enabled = !busy && !changed, onClick = { confirmClear = true }) { Text(if (airpost) "清除 Token" else "清除密钥") }
          }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Button(
            enabled = !busy && changed && (!switching || endpoint.isNotBlank()),
            onClick = ::requestSave,
          ) { Text("保存配置") }
          OutlinedButton(
            enabled = !busy && !changed && config.endpoint.isNotEmpty() && config.hasSecret,
            onClick = { confirmTest = true },
          ) { Text("测试连接") }
        }
        if (feedback.isNotEmpty()) {
          Text(feedback, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
        }
        when {
          changed -> Hint("保存后生效。清空地址并保存可停止转发。")
          airpost && !hasSecret -> Hint("请保存地址和推送 Token 以启用 Airpost。")
          config.endpoint.isEmpty() || !hasSecret -> Hint("保存地址和${credential}后可以测试连接。")
          config.restrictSources && config.sources.isEmpty() -> Hint("尚未选择允许转发的应用，请前往「来源」设置。")
        }
        HorizontalDivider(Modifier.padding(top = 8.dp))
        FlowRow(
          Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
          itemVerticalAlignment = Alignment.CenterVertically,
        ) {
          Text("转发脚本", style = MaterialTheme.typography.titleLarge)
          Row {
            TextButton(enabled = !busy, onClick = { choosingExample = true }) { Text("添加示例") }
            TextButton(enabled = !busy, onClick = { importer.launch("*/*") }) { Text("导入 JS") }
          }
        }
        Hint("只导入可信脚本。启用后，允许来源的通知会交给脚本处理，未命中规则时不会发送。")
        if (config.scripts.isEmpty()) Text("尚未导入脚本，自动转发未开启。")
      }
    }
    items(config.scripts, key = { it.id }) { script ->
      val last = statuses[script.id]
      SwitchSetting(
        script.name,
        when {
          !script.enabled -> "已停用"
          !config.canDispatch -> "已启用 · 等待配置转发目标"
          last == null -> "已启用"
          last.state == DeliveryState.SKIPPED -> "最近通知未命中"
          else -> "${last.state.label} · ${last.detail}"
        },
        script.enabled, !busy && !switching,
      ) { enabled ->
        perform {
          watcher.setEnabled(script.id, enabled)
          if (enabled) "已启用 ${script.name}" else "已停用 ${script.name}，已取消待发送任务"
        }
      }
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(enabled = !busy && !switching && recent.isNotEmpty(), onClick = { choosing = script }) { Text("选择通知试跑") }
        TextButton(enabled = !busy, onClick = { removing = script }) { Text("移除") }
      }
      HorizontalDivider()
    }
  }
}

@Composable
private fun SamplePicker(
  recent: List<ReceivedNotification>,
  dismiss: () -> Unit,
  select: (ReceivedNotification) -> Unit,
) {
  AlertDialog(
    onDismissRequest = dismiss,
    title = { Text("选择通知试跑") },
    text = {
      Column {
        Hint("仅在本机预览，不发送网络请求。")
        LazyColumn(Modifier.heightIn(max = 360.dp)) {
          items(recent, key = { it.key }) { sample ->
            Column(Modifier.fillMaxWidth().clickable { select(sample) }.padding(vertical = 14.dp)) {
              Hint("${sample.packageName} · ${timeLabel(sample.postedAt)}")
              Text(
                listOf(sample.title, sample.text).filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { "无正文" },
                maxLines = 2, overflow = TextOverflow.Ellipsis,
              )
            }
            HorizontalDivider()
          }
        }
      }
    },
    confirmButton = { TextButton(onClick = dismiss) { Text("取消") } },
  )
}
