package com.example.notiwatcher

import android.app.Application
import android.content.Context
import android.net.Uri
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class WatcherApplication : Application() {
  internal val runtime by lazy { WatcherRuntime(this) }

  override fun onCreate() {
    super.onCreate()
    runtime
  }
}

internal val Context.watcher get() = (applicationContext as WatcherApplication).runtime

/** The listener can be destroyed independently of the process. Keep pending writes at application scope. */
internal class WatcherRuntime(private val context: Context) {
  private val serial = Dispatchers.IO.limitedParallelism(1)
  private val scope = CoroutineScope(SupervisorJob() + serial)
  private val preferences = ForwardPreferences(context.getSharedPreferences("forwarding", Context.MODE_PRIVATE))
  val store = DeliveryStore(context)
  val scheduler = DeliveryScheduler(context, store)
  val config = MutableStateFlow(ForwardConfig())
  val issue = MutableStateFlow<String?>(null)
  val statuses = MutableStateFlow<Map<String, Outcome>>(emptyMap())
  val logs = store.changes.map {
    try {
      store.logs()
    } catch (e: android.database.SQLException) {
      report("无法读取转发记录", e)
      emptyList()
    }
  }
    .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())
  val runner = DeliveryRunner(store, { config.value }, preferences::secret, HttpsTransport) { id, result ->
    statuses.update { it + (id to result) }
  }

  val ready = scope.async {
    try {
      config.value = preferences.read()
      preferences.migrateSecret()
      store.cancelUnavailable(config.value)
      if (config.value.saveHistory) NotificationHistory.restore(store.history()) else store.clearHistory()
    } catch (e: Exception) {
      report("初始化失败，请检查本地数据", e)
    }
  }

  init {
    background { scheduler.schedule() }
  }

  fun report(message: String, error: Exception) {
    issue.value = "$message · ${error.javaClass.simpleName}"
  }

  private fun background(action: suspend () -> Unit) = scope.launch {
    ready.await()
    try {
      action()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      report("无法保存通知或调度转发，请检查存储空间", e)
    }
  }

  fun receive(packageName: String, read: () -> ReceivedNotification?): Job? {
    // A cold service may receive a callback before the saved allowlist has loaded.
    if (ready.isCompleted && !config.value.allows(packageName)) return null
    return background {
      val settings = config.value
      if (!settings.allows(packageName)) return@background
      val entry = read() ?: return@background
      NotificationHistory.record(entry)
      val targets = if (settings.canDispatch) settings.scripts.filter { it.enabled } else emptyList()
      if (store.record(entry, settings, targets, settings.saveHistory)) scheduler.schedule()
    }
  }

  fun clearHistory() = background {
    store.clearHistory()
    NotificationHistory.clear()
  }

  suspend fun setHistory(enabled: Boolean) = withContext(serial) {
    ready.await()
    preferences.history(enabled)
    config.value = preferences.read()
    if (!enabled) store.clearHistory()
  }

  private suspend fun change(action: (ForwardConfig) -> Unit) = withContext(serial) {
    ready.await()
    action(config.value)
    config.value = preferences.read()
    store.cancelUnavailable(config.value)
    scheduler.schedule()
  }

  suspend fun configure(endpoint: String, secret: String, clearSecret: Boolean, mode: ForwardMode) = change {
    preferences.configure(endpoint, secret, clearSecret, mode)
    if (it.mode != mode || it.endpoint != endpoint) statuses.value = emptyMap()
  }

  // Serialize individual taps against the latest selection, even when the user changes tabs.
  fun setSource(packageName: String, enabled: Boolean) = background {
    change { current ->
      preferences.sources(if (enabled) current.sources + packageName else current.sources - packageName)
    }
  }

  suspend fun import(uri: Uri): String = addScript(withContext(Dispatchers.IO) { readScript(context, uri) })

  suspend fun addExample(example: ScriptExample): String {
    val source = withContext(Dispatchers.IO) { context.assets.open(example.file).bufferedReader().use { it.readText() } }
    return addScript(ForwardScript(UUID.randomUUID().toString(), example.file, source))
  }

  private suspend fun addScript(script: ForwardScript): String {
    ForwardScripts.checkScript(script)
    change { settings ->
      require(settings.scripts.none { it.source == script.source }) { "相同脚本已导入" }
      preferences.scripts(settings.scripts + script)
    }
    return script.name
  }

  suspend fun setEnabled(id: String, enabled: Boolean) = change { settings ->
    preferences.scripts(settings.scripts.map { if (it.id == id) it.copy(enabled = enabled) else it })
    statuses.update { it - id }
  }

  suspend fun remove(id: String) = change { settings ->
    preferences.scripts(settings.scripts.filterNot { it.id == id })
    statuses.update { it - id }
  }

  suspend fun preview(script: ForwardScript, notification: ReceivedNotification): String {
    ready.await()
    val settings = config.value
    val secret = if (settings.mode == ForwardMode.AIRPOST) "" else withContext(serial) { preferences.secret(settings) }
    val request = ForwardScripts.evaluate(script, notification, secret, mode = settings.mode) ?: return "规则未命中"
    val body = request.body.take(4000) + if (request.body.length > 4000) "…" else ""
    return "请求体\n$body\n\n请求头\n${request.headers.keys.joinToString().ifEmpty { "无" }}"
  }

  suspend fun testConnection(endpoint: String) = withContext(serial) {
    ready.await()
    val settings = config.value
    check(settings.endpoint.isNotEmpty() && settings.endpoint == endpoint) { "请先保存 Worker 地址" }
    check(settings.hasSecret) { "请先保存凭据" }
    val sample = ReceivedNotification(
      UUID.randomUUID().toString(), context.packageName, "NotiWatcher 连接测试",
      "这是一条测试消息", System.currentTimeMillis(),
    )
    store.record(sample, settings, listOf(CONNECTION_TEST), saveHistory = false)
    scheduler.schedule()
  }

  suspend fun retry(id: Long) = withContext(serial) {
    ready.await()
    store.retry(id, config.value)
    scheduler.schedule()
  }

  suspend fun cancel(id: Long) = withContext(serial) {
    store.cancel(id)
    scheduler.schedule()
  }

  suspend fun clearFinished() = withContext(serial) { store.clearFinished() }
}
