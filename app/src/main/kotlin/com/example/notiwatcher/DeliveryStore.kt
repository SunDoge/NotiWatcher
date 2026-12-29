package com.example.notiwatcher

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json

internal data class DeliveryLog(
  val id: Long,
  val eventId: String,
  val scriptName: String,
  val packageName: String,
  val state: DeliveryState,
  val detail: String,
  val attempts: Int,
  val updatedAt: Long,
  val dueAt: Long,
)

internal data class PendingDelivery(
  val id: Long,
  val scriptId: String,
  val packageName: String,
  val endpointHash: String,
  val attempts: Int,
  val payload: ByteArray,
) {
  fun notification(): ReceivedNotification = Json.decodeFromString(LocalCipher.decrypt(payload, "notification"))

  fun script(config: ForwardConfig): ForwardScript? {
    if (config.endpoint.isEmpty() || ForwardScripts.sha256(config.endpoint) != endpointHash) return null
    if (scriptId == CONNECTION_TEST.id) return CONNECTION_TEST
    if (!config.allows(packageName)) return null
    return config.scripts.find { it.enabled && it.id == scriptId }
  }
}

internal data class Wakeup(val id: Long, val dueAt: Long, val attempts: Int) {
  val name get() = "delivery-$id-$dueAt-$attempts"
}

internal const val HISTORY_LIMIT = 100
internal const val LOG_LIMIT = 200
private const val DEDUP_WINDOW = 7L * 24 * 60 * 60 * 1000

/** Notification data stays out of WorkManager's input, logs and diagnostic messages. */
internal class DeliveryStore(context: Context, name: String = "watcher.db") :
  SQLiteOpenHelper(context, name, null, 1) {
  val changes = MutableStateFlow(0L)

  override fun onCreate(db: SQLiteDatabase) {
    db.execSQL("""
      CREATE TABLE deliveries (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        script_id TEXT NOT NULL, script_name TEXT NOT NULL, package_name TEXT NOT NULL,
        endpoint_hash TEXT NOT NULL, event_id TEXT NOT NULL, payload BLOB,
        state TEXT NOT NULL, detail TEXT NOT NULL, attempts INTEGER NOT NULL,
        updated_at INTEGER NOT NULL, due_at INTEGER NOT NULL,
        UNIQUE(script_id, event_id)
      )
    """.trimIndent())
    db.execSQL("CREATE INDEX delivery_schedule ON deliveries(state, due_at, id)")
    db.execSQL("""
      CREATE TABLE seen (
        script_id TEXT NOT NULL, event_id TEXT NOT NULL, recorded_at INTEGER NOT NULL,
        PRIMARY KEY(script_id, event_id)
      )
    """.trimIndent())
    db.execSQL("CREATE INDEX seen_age ON seen(recorded_at)")
    db.execSQL("CREATE TABLE history (id INTEGER PRIMARY KEY AUTOINCREMENT, key_hash TEXT UNIQUE, payload BLOB NOT NULL)")
  }

  override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
    error("缺少数据库升级路径 $oldVersion → $newVersion")

  /** Store all target scripts atomically. A second callback for an updated notification can reuse its key. */
  fun record(
    entry: ReceivedNotification,
    config: ForwardConfig,
    targets: List<ForwardScript>,
    saveHistory: Boolean,
    now: Long = System.currentTimeMillis(),
  ): Boolean {
    if (targets.isEmpty() && !saveHistory) return false
    val bytes = LocalCipher.encrypt(Json.encodeToString(entry), "notification")
    val event = ForwardScripts.eventId(entry)
    val destination = ForwardScripts.sha256(config.endpoint)
    var added = false
    writableDatabase.transaction {
      if (saveHistory) {
        replaceOrThrow("history", null, ContentValues().apply {
          put("key_hash", ForwardScripts.sha256(entry.key))
          put("payload", bytes)
        })
        execSQL("DELETE FROM history WHERE id NOT IN (SELECT id FROM history ORDER BY id DESC LIMIT $HISTORY_LIMIT)")
      }
      if (targets.isEmpty()) return@transaction
      delete("seen", "recorded_at < ?", arrayOf((now - DEDUP_WINDOW).toString()))
      for (script in targets) {
        val identity = ContentValues().apply {
          put("script_id", script.id)
          put("event_id", event)
        }
        val seen = ContentValues(identity).apply { put("recorded_at", now) }
        if (insertWithOnConflict("seen", null, seen, SQLiteDatabase.CONFLICT_IGNORE) == -1L) continue
        val values = ContentValues(identity).apply {
          put("script_name", script.name)
          put("package_name", entry.packageName)
          put("endpoint_hash", destination)
          put("payload", bytes)
          put("state", DeliveryState.PENDING.name)
          put("detail", "等待发送")
          put("attempts", 0)
          put("updated_at", now)
          put("due_at", now)
        }
        if (insertWithOnConflict("deliveries", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L) added = true
      }
    }
    if (added) changes.update { it + 1 }
    return added
  }

  private inline fun <T> query(sql: String, args: Array<String>?, read: (Cursor) -> T): T {
    val cursor = readableDatabase.rawQuery(sql, args)
    return cursor.use(read)
  }

  fun history(): List<ReceivedNotification> = query(
    "SELECT payload FROM history ORDER BY id DESC", null,
  ) { cursor ->
    buildList {
      while (cursor.moveToNext()) {
        add(Json.decodeFromString<ReceivedNotification>(LocalCipher.decrypt(cursor.getBlob(0), "notification")))
      }
    }
  }

  fun clearHistory() {
    writableDatabase.delete("history", null, null)
  }

  fun next(): Wakeup? = query(
    "SELECT id, due_at, attempts FROM deliveries WHERE state = 'PENDING' ORDER BY due_at, id LIMIT 1", null,
  ) { if (it.moveToFirst()) Wakeup(it.getLong(0), it.getLong(1), it.getInt(2)) else null }

  fun due(now: Long, limit: Int): List<PendingDelivery> = query(
    """SELECT id, script_id, package_name, endpoint_hash, attempts, payload FROM deliveries
       WHERE state = 'PENDING' AND due_at <= ? ORDER BY due_at, id LIMIT ?""",
    arrayOf(now.toString(), limit.toString()),
  ) { cursor -> buildList { while (cursor.moveToNext()) add(cursor.pending()) } }

  private fun Cursor.pending() =
    PendingDelivery(getLong(0), getString(1), getString(2), getString(3), getInt(4), getBlob(5))

  fun isPending(id: Long): Boolean = query(
    "SELECT 1 FROM deliveries WHERE id = ? AND state = 'PENDING'", arrayOf(id.toString()),
  ) { it.moveToFirst() }

  fun finish(id: Long, attempts: Int, outcome: Outcome, now: Long = System.currentTimeMillis()) {
    writableDatabase.transaction {
      val where = "id = ? AND state = 'PENDING'"
      val args = arrayOf(id.toString())
      if (outcome.state == DeliveryState.SKIPPED) {
        delete("deliveries", where, args)
      } else {
        update("deliveries", ContentValues().apply {
          put("state", outcome.state.name)
          put("attempts", attempts)
          put("detail", outcome.detail)
          put("updated_at", now)
          put("due_at", now + outcome.retryInMillis)
          if (outcome.state != DeliveryState.PENDING && outcome.state != DeliveryState.FAILED) putNull("payload")
        }, where, args)
        trimLogs()
      }
    }
    changes.update { it + 1 }
  }

  private fun SQLiteDatabase.trimLogs() {
    execSQL("""
      DELETE FROM deliveries WHERE id IN (
        SELECT id FROM deliveries WHERE state != 'PENDING'
        ORDER BY updated_at DESC, id DESC LIMIT -1 OFFSET $LOG_LIMIT
      )
    """.trimIndent())
  }

  fun retry(id: Long, config: ForwardConfig, now: Long = System.currentTimeMillis()) {
    writableDatabase.transaction {
      val args = arrayOf(id.toString())
      val failed = rawQuery(
        """SELECT id, script_id, package_name, endpoint_hash, attempts, payload FROM deliveries
           WHERE id = ? AND state = 'FAILED'""", args,
      ).use { if (it.moveToFirst()) it.pending() else null }
      check(failed != null) { "该记录已处理" }
      check(failed.script(config) != null) { "请恢复原地址、脚本及来源设置后重试" }
      update("deliveries", ContentValues().apply {
        put("state", DeliveryState.PENDING.name)
        put("attempts", 0)
        put("detail", "等待重新发送")
        put("updated_at", now)
        put("due_at", now)
      }, "id = ?", args)
    }
    changes.update { it + 1 }
  }

  // Also cancel offline rows immediately so a later re-enable cannot revive old work.
  fun cancelUnavailable(config: ForwardConfig) {
    val destination = ForwardScripts.sha256(config.endpoint)
    val enabled = config.scripts.filter { it.enabled }.map { it.id }.toSet()
    writableDatabase.transaction {
      val ids = query(
        "SELECT id, script_id, package_name, endpoint_hash FROM deliveries WHERE state = 'PENDING'", null,
      ) { cursor ->
        buildList {
          while (cursor.moveToNext()) {
            val script = cursor.getString(1)
            if (destination != cursor.getString(3) || config.endpoint.isEmpty() ||
              (script != CONNECTION_TEST.id && (script !in enabled || !config.allows(cursor.getString(2))))
            ) add(cursor.getLong(0))
          }
        }
      }
      for (id in ids) {
        execSQL("""UPDATE deliveries SET state = 'CANCELLED', payload = NULL, detail = '配置已变更',
          updated_at = ? WHERE id = ?""", arrayOf(System.currentTimeMillis(), id))
      }
      if (ids.isNotEmpty()) trimLogs()
    }
    changes.update { it + 1 }
  }

  fun cancel(id: Long) {
    writableDatabase.transaction {
      execSQL("""UPDATE deliveries SET state = 'CANCELLED', payload = NULL, detail = '手动取消',
        updated_at = ? WHERE id = ? AND state = 'PENDING'""", arrayOf(System.currentTimeMillis(), id))
      trimLogs()
    }
    changes.update { it + 1 }
  }

  fun clearFinished() {
    writableDatabase.delete("deliveries", "state != 'PENDING'", null)
    changes.update { it + 1 }
  }

  fun logs(): List<DeliveryLog> = query(
    """SELECT id, event_id, script_name, package_name, state, detail, attempts, updated_at, due_at
       FROM deliveries ORDER BY updated_at DESC, id DESC""", null,
  ) { cursor ->
    buildList {
      while (cursor.moveToNext()) {
        add(DeliveryLog(
          cursor.getLong(0), cursor.getString(1), cursor.getString(2), cursor.getString(3),
          DeliveryState.valueOf(cursor.getString(4)), cursor.getString(5), cursor.getInt(6),
          cursor.getLong(7), cursor.getLong(8),
        ))
      }
    }
  }
}
