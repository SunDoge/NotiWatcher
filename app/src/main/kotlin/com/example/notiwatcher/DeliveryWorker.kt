package com.example.notiwatcher

import android.content.Context
import android.os.SystemClock
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import java.security.GeneralSecurityException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException

/** One network-constrained wakeup for the earliest row, independent of the number of notifications. */
internal class DeliveryScheduler(private val context: Context, private val store: DeliveryStore) {
  private val scheduling = Mutex()

  suspend fun schedule() = scheduling.withLock {
    val next = store.next() ?: return@withLock
    val request = OneTimeWorkRequestBuilder<DeliveryWorker>()
      .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
      .setInitialDelay((next.dueAt - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
      .addTag(next.name)
      .build()
    WorkManager.getInstance(context)
      .enqueueUniqueWork(next.name, ExistingWorkPolicy.KEEP, request).await()
  }
}

class DeliveryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
    val watcher = applicationContext.watcher
    try {
      watcher.ready.await()
      watcher.runner.drain()
      // If the clock changed and the same row is still first, KEEP would discard its own wakeup.
      if (watcher.store.next()?.name in tags) return@withContext Result.retry()
      watcher.scheduler.schedule()
      Result.success()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      watcher.report("队列处理失败，将稍后重试", e)
      Result.retry()
    }
  }
}

internal class DeliveryRunner(
  private val store: DeliveryStore,
  private val config: () -> ForwardConfig,
  private val secret: (ForwardConfig) -> String,
  private val transport: Transport,
  private val onResult: (String, Outcome) -> Unit,
) {
  // A newer, earlier task can wake a second worker while the first one is draining.
  private val draining = Mutex()

  suspend fun drain() = draining.withLock {
    val deadline = SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(4)
    val claimed = mutableSetOf<Long>()
    val lanes = 3
    coroutineScope {
      repeat(lanes) {
        launch {
          while (SystemClock.elapsedRealtime() < deadline) {
            val row = synchronized(claimed) {
              store.due(System.currentTimeMillis(), lanes).firstOrNull { claimed.add(it.id) }
            } ?: break
            try {
              val result = attempt(row)
              store.finish(row.id, row.attempts + 1, result)
              onResult(row.scriptId, result)
            } finally {
              synchronized(claimed) { claimed.remove(row.id) }
            }
          }
        }
      }
    }
  }

  private suspend fun attempt(row: PendingDelivery): Outcome {
    val settings = config()
    val script = row.script(settings) ?: return Outcome(DeliveryState.CANCELLED, "配置已变更")
    return try {
      deliver(settings.endpoint, script, row.notification(), secret(settings), row.attempts + 1, transport, settings.mode) {
        store.isPending(row.id) && row.script(config()) != null
      }
    } catch (e: CancellationException) {
      throw e
    } catch (_: GeneralSecurityException) {
      Outcome(DeliveryState.FAILED, "无法解密通知或签名密钥")
    } catch (_: SerializationException) {
      Outcome(DeliveryState.FAILED, "无法读取通知内容")
    } catch (e: Exception) {
      Outcome(DeliveryState.FAILED, "处理失败 · ${e.javaClass.simpleName}")
    }
  }
}
