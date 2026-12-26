package com.modu.lansync.sync

import android.content.Context
import com.modu.lansync.core.ApiClient
import com.modu.lansync.core.Phase
import com.modu.lansync.core.StateStore
import com.modu.lansync.core.SyncEngine
import com.modu.lansync.core.SyncException
import com.modu.lansync.core.SyncProgress
import com.modu.lansync.core.SyncResult
import com.modu.lansync.data.ConfigStore
import com.modu.lansync.data.Folders
import com.modu.lansync.data.RecentNote
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

enum class Trigger(val label: String) { MANUAL("手动"), OPEN("打开应用"), PERIODIC("定时"), WIFI("连上 Wi-Fi") }

data class RunState(val running: Boolean = false, val manual: Boolean = false, val progress: SyncProgress = SyncProgress(), val bytesPerSec: Long = 0)

/** 全应用唯一的同步入口：界面、定时任务、网络变化都走这里，同一时刻只跑一个。 */
class SyncRunner(private val context: Context, private val config: ConfigStore, private val lan: Lan) {
  private val mutex = Mutex()
  private val stateFile = File(context.filesDir, "mirror-state.json")
  private val _state = MutableStateFlow(RunState())
  val state: StateFlow<RunState> = _state

  /** null 表示还没探测过。 */
  val online = MutableStateFlow<Boolean?>(null)

  @Volatile private var current: Job? = null

  /** 停掉正在进行的同步，不管它是手动还是自动触发的。 */
  fun stop() { current?.cancel() }

  suspend fun probe() {
    if (!_state.value.running && config.value.paired) online.value = lan.locate() != null
  }

  suspend fun run(trigger: Trigger, allowMassDelete: Boolean = false) {
    val manual = trigger == Trigger.MANUAL
    if (!config.value.paired || config.value.folder.isEmpty()) return
    // 自动触发撞上正在跑的就算了；手动的等前一个收尾，保证点了一定有反应
    if (manual) withTimeoutOrNull(5000) { mutex.lock() } ?: return else if (!mutex.tryLock()) return
    try {
      if (trigger == Trigger.WIFI && System.currentTimeMillis() - config.value.lastSyncAt < 60_000) return
      if (manual) _state.value = RunState(running = true, manual = true)
      val api = lan.locate()
      online.value = api != null
      if (api == null) return // 电脑关机或不在同一 Wi-Fi：静默结束，不记日志、不重试
      if (!Folders.hasPermission(context)) return
      _state.value = RunState(running = true, manual = manual)
      coroutineScope {
        val job = launch { sync(trigger, api, allowMassDelete) }
        current = job
        job.join()
      }
    } finally {
      current = null
      _state.value = RunState()
      mutex.unlock()
    }
  }

  private suspend fun sync(trigger: Trigger, api: ApiClient, allowMassDelete: Boolean) {
    val c = config.value
    val meter = Meter()
    val engine =
      SyncEngine(File(c.folder), api, StateStore(stateFile), c.serverId) { p ->
        meter.offer(p)?.let { speed -> _state.value = _state.value.copy(progress = p, bytesPerSec = speed) }
      }
    try {
      val r = engine.sync(allowMassDelete)
      config.update {
        it.copy(lastSyncAt = System.currentTimeMillis(), lastTotal = r.total, heldDeletes = r.heldDeletes,
          recent = r.recent.map { f -> RecentNote(f.path, f.mtime * 1000) },
          problem = if (r.failed.isEmpty()) "" else "${r.failed.size} 个文件没同步成功，下次会再试")
      }
      // 自动同步没有变化时不留日志，免得把有用的记录挤掉
      if (trigger == Trigger.MANUAL || r.changed) config.log(trigger.label, r.summary(), r.failed.isEmpty())
    } catch (e: CancellationException) {
      config.log(trigger.label, "已停止，完成的部分会保留", true)
      throw e
    } catch (e: SyncException) {
      when (e) {
        is SyncException.Offline -> online.value = false
        is SyncException.ConnectionLost -> { online.value = false; config.log(trigger.label, e.message!!, false) }
        is SyncException.Unauthorized -> config.update { it.copy(needRepair = true) }
        is SyncException.NoSpace -> fail(trigger, "平板空间不够，还需要 ${e.needBytes / 1048576} MB")
        else -> fail(trigger, e.message!!)
      }
    } catch (e: Exception) {
      fail(trigger, "同步出错：${e.message ?: e.javaClass.simpleName}")
    }
  }

  private fun fail(t: Trigger, text: String) {
    config.update { it.copy(problem = text) }
    config.log(t.label, text, false)
  }

  /** 换文件夹或重新配对后，旧的比对记录作废。 */
  fun resetState() { stateFile.delete() }

  private val SyncResult.changed get() = downloaded + deleted + failed.size + heldDeletes > 0

  private fun SyncResult.summary(): String {
    val parts = buildList {
      if (downloaded > 0) add("更新 $downloaded 个（${size(bytes)}）")
      if (deleted > 0) add("删除 $deleted 个")
      if (heldDeletes > 0) add("$heldDeletes 个待确认删除")
      if (failed.isNotEmpty()) add("${failed.size} 个没成功")
    }
    return if (parts.isEmpty()) "没有变化" else parts.joinToString("，")
  }

  /** 把高频进度压到约 10 Hz，并算最近两秒左右的平均速度。 */
  private class Meter {
    private val samples = ArrayDeque<Pair<Long, Long>>()
    private var last = 0L
    private var phase: Phase? = null

    @Synchronized
    fun offer(p: SyncProgress): Long? {
      val now = System.nanoTime() / 1_000_000
      if (p.phase == phase && now - last < 100 && p.downloaded < p.toDownload) return null
      last = now
      phase = p.phase
      samples.addLast(now to p.bytesDone)
      while (samples.size > 2 && now - samples.first().first > 2000) samples.removeFirst()
      val (t0, b0) = samples.first()
      return if (now - t0 < 200) 0 else ((p.bytesDone - b0) * 1000 / (now - t0)).coerceAtLeast(0)
    }
  }

  companion object {
    fun size(b: Long): String =
      when {
        b >= 1L shl 30 -> "%.2f GB".format(b / 1073741824.0)
        b >= 10L shl 20 -> "${b shr 20} MB"
        b >= 1L shl 20 -> "%.1f MB".format(b / 1048576.0)
        else -> "${(b + 1023) shr 10} KB"
      }
  }
}
