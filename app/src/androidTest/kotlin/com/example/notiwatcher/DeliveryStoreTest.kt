package com.example.notiwatcher

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DeliveryStoreTest {
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val name = "test-${UUID.randomUUID()}.db"
  private var db = DeliveryStore(context, name)
  private val event = ReceivedNotification("key", "app", "标题", "敏感内容", 1234)
  private val script = ForwardScript("rule", "test.js", "function forward(n) { return {body: n.text} }", true)
  private val config = ForwardConfig(endpoint = "https://worker.example", scripts = listOf(script), sources = setOf("app"))

  @After
  fun close() {
    db.close()
    context.deleteDatabase(name)
    context.deleteSharedPreferences(name)
  }

  @Test
  fun restartsKeepPendingWorkAndDeduplicatePerScriptEvenAfterLogCleanup() {
    val other = script.copy(id = "second")
    val targets = listOf(script, other)
    assertTrue(db.record(event, config, targets, true, 1))
    db.close()
    db = DeliveryStore(context, name)
    assertFalse(db.record(event, config, targets, true, 2))
    assertEquals(2, db.logs().size)
    val rows = db.due(3, 3)
    assertEquals(2, rows.size)
    for (row in rows) {
      assertEquals(event, row.notification())
      assertFalse(row.payload.decodeToString().contains(event.text))
      db.finish(row.id, 1, Outcome(DeliveryState.SENT, "HTTP 201"), 4)
    }
    assertNull(db.next())
    assertEquals(listOf(event), db.history())
    db.clearFinished()
    assertFalse(db.record(event, config, targets, true, 5))
    val update = event.copy(text = "更改")
    assertTrue(db.record(update, config, targets, true, 6))
    assertEquals(listOf(update), db.history())
    db.clearHistory()
    assertTrue(db.history().isEmpty())
    assertEquals(2, db.logs().size)
  }

  @Test
  fun retryDueTimeFailureRecoveryAndCancellationSurviveStaleCompletions() {
    db.record(event, config, listOf(script), false, 1)
    val id = requireNotNull(db.next()).id
    db.finish(id, 1, Outcome(DeliveryState.PENDING, "HTTP 503", 30_000), 2)
    db.clearFinished()
    assertEquals(30_002L, db.next()?.dueAt)
    assertTrue(db.due(30_001, 1).isEmpty())
    assertEquals(1, db.due(30_002, 1).single().attempts)
    db.finish(id, 2, Outcome(DeliveryState.FAILED, "HTTP 403"), 30_003)
    assertNull(db.next())
    assertThrows(IllegalStateException::class.java) { db.retry(id, config.copy(endpoint = "https://other.example")) }
    db.retry(id, config, 30_004)
    assertEquals(0, db.due(30_004, 1).single().attempts)
    assertThrows(IllegalStateException::class.java) { db.retry(id, config, 30_005) }
    db.cancel(id)
    db.finish(id, 1, Outcome(DeliveryState.PENDING, "超时", 30_000))
    assertEquals(DeliveryState.CANCELLED, db.logs().single().state)
    assertNull(db.next())
    assertTrue(db.history().isEmpty())
  }

  @Test
  fun existingSelectionsBecomeTheAllowlistAndLegacyAllowAllIsIgnored() {
    val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    val settings = ForwardPreferences(prefs)
    assertFalse(settings.read().allows(event.packageName))
    for (legacyFilter in listOf(false, true)) {
      prefs.edit().putBoolean("restrictSources", legacyFilter).putStringSet("sources", setOf("app")).commit()
      assertTrue(settings.read().allows("app"))
      assertFalse(settings.read().allows("other"))
    }
    settings.sources(emptySet())
    assertFalse(ForwardPreferences(prefs).read().allows("app"))
  }

  @Test
  fun excludedSourcesAreRejectedBeforeReadingNotificationContent() = runBlocking {
    val watcher = context.watcher
    watcher.ready.await()
    val blocked = "org.example.blocked.${UUID.randomUUID()}"
    var read = false
    watcher.receive(blocked) {
      read = true
      event.copy(packageName = blocked)
    }?.join()
    assertFalse(read)
    assertTrue(NotificationHistory.recent.value.none { it.packageName == blocked })
    assertTrue(watcher.store.history().none { it.packageName == blocked })
    assertTrue(watcher.store.logs().none { it.packageName == blocked })
  }

  @Test
  fun changingRecipientDisablingScriptsOrRestrictingSourcesCancelsOfflineRows() {
    val newSettings = listOf(
      config.copy(endpoint = "https://other.example"),
      config.copy(scripts = emptyList()),
      config.copy(scripts = listOf(script.copy(enabled = false))),
      config.copy(sources = emptySet()),
    )
    for ((index, settings) in newSettings.withIndex()) {
      db.record(event.copy(postedAt = index.toLong()), config, config.scripts, false)
      assertNotNull(db.next())
      db.cancelUnavailable(settings)
      db.cancelUnavailable(config)
      assertNull(db.next())
    }
    assertTrue(db.logs().all { it.state == DeliveryState.CANCELLED })
  }

  @Test
  fun twoDrainsAndSlowHttpDoNotDuplicateOrBlockOtherRequests() = runBlocking(Dispatchers.IO) {
    val slow = CompletableDeferred<Unit>()
    val count = AtomicInteger()
    for (index in 0..5) db.record(event.copy(text = index.toString()), config, config.scripts, false)
    val runner = DeliveryRunner(db, { config }, { "" }, Transport { _, request, _ ->
      count.incrementAndGet()
      if (request.body == "0") slow.await()
      if (request.body == "5") slow.complete(Unit)
      HttpResponse(204)
    }) { _, _ -> }
    withTimeout(15_000) {
      listOf(launch { runner.drain() }, launch { runner.drain() }).joinAll()
    }
    assertEquals(6, count.get())
    assertEquals(6, db.logs().size)
    assertTrue(db.logs().all { it.state == DeliveryState.SENT })
  }

  @Test
  fun signingKeyMigrationReplacesPlaintextAndSupportsExplicitRemoval() {
    val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    prefs.edit().putString("secret", "mock-legacy").commit()
    val settings = ForwardPreferences(prefs)
    settings.migrateSecret()
    assertFalse(prefs.contains("secret"))
    assertFalse(prefs.all.values.contains("mock-legacy"))
    assertEquals("mock-legacy", settings.secret())
    settings.configure(config.endpoint, "new-key")
    settings.configure(config.endpoint, "")
    assertEquals("new-key", settings.secret())
    settings.configure(config.endpoint, "", clearSecret = true)
    assertFalse(settings.read().hasSecret)
    assertEquals("", settings.secret())
  }

  @Test
  fun historyAndFinishedRowsHaveSeparateBoundsWhilePendingSurvives() {
    for (index in 1..LOG_LIMIT + 2) {
      db.record(event.copy(key = index.toString()), config, config.scripts, true, index.toLong())
      db.finish(requireNotNull(db.next()).id, 1, Outcome(DeliveryState.SENT, "HTTP 200"))
    }
    db.record(event, config, config.scripts, false)
    assertEquals(HISTORY_LIMIT, db.history().size)
    assertEquals((LOG_LIMIT + 2).toString(), db.history().first().key)
    assertEquals(LOG_LIMIT + 1, db.logs().size)
    db.clearFinished()
    assertEquals(DeliveryState.PENDING, db.logs().single().state)
  }

  @Test
  fun changingAirpostTopicRequiresNewTokenAndNeverReusesTheWorkerKey() {
    val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    val settings = ForwardPreferences(prefs)
    val address = "https://example.org/api/push/default"
    val other = "https://example.org/api/push/other"
    settings.configure(address, "worker-key")
    settings.scripts(listOf(script))
    db.record(event, settings.read(), listOf(script), false)
    assertThrows(IllegalArgumentException::class.java) {
      settings.configure(address, "", mode = ForwardMode.AIRPOST)
    }
    settings.configure("https://example.org", "wpt_fixture", mode = ForwardMode.AIRPOST)
    val target = settings.read()
    assertEquals(address, target.endpoint)
    assertFalse(target.scripts.single().enabled)
    assertEquals("wpt_fixture", settings.secret())
    assertFalse(prefs.all.values.contains("wpt_fixture"))
    assertThrows(IllegalArgumentException::class.java) {
      settings.configure(other, "", mode = ForwardMode.AIRPOST)
    }
    assertEquals(target, settings.read())
    db.cancelUnavailable(target)
    assertNull(db.next())
    settings.configure(address, "", clearSecret = true, mode = ForwardMode.AIRPOST)
    assertFalse(settings.read().canDispatch)
    settings.configure(address, "")
    assertEquals("worker-key", settings.secret())
  }

  @Test
  fun largeOfflineBacklogHasNoChannelLimitAndDrainsAfterRestart() = runBlocking(Dispatchers.IO) {
    for (i in 1..120) assertTrue(db.record(event.copy(text = i.toString()), config, config.scripts, false))
    db.close()
    db = DeliveryStore(context, name)
    assertEquals(120, db.logs().size)
    val sent = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    val runner = DeliveryRunner(db, { config }, { "" }, Transport { _, request, _ ->
      assertTrue(sent.add(request.body))
      HttpResponse(200)
    }) { _, _ -> }
    runner.drain()
    assertEquals(120, sent.size)
    assertNull(db.next())
    assertEquals(120, db.logs().count { it.state == DeliveryState.SENT })
  }
}
