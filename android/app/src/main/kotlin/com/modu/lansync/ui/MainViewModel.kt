package com.modu.lansync.ui

import android.app.Application
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.modu.lansync.App
import com.modu.lansync.core.PairFailed
import com.modu.lansync.core.SyncEngine
import com.modu.lansync.core.SyncException
import com.modu.lansync.data.Folders
import com.modu.lansync.sync.Scheduler
import com.modu.lansync.sync.Trigger
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MainViewModel(app: Application) : AndroidViewModel(app) {
  private val a = app as App
  val config = a.config.state
  val pair = MutableStateFlow(PairState())
  val permitted = MutableStateFlow(Folders.hasPermission(app))
  private val battery = MutableStateFlow(true)
  /** 非空表示正在选文件夹。 */
  val folderDraft = MutableStateFlow<String?>(null)
  private val clock = MutableStateFlow(System.currentTimeMillis())
  private var foreground: Job? = null

  val home =
    combine(config, a.runner.state, a.runner.online, battery, clock) { c, r, o, b, t -> HomeState(c, r, o, b, maxOf(t, c.lastSyncAt)) }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HomeState(config.value))

  fun onForeground() {
    permitted.value = Folders.hasPermission(a)
    battery.value = a.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(a.packageName)
    foreground?.cancel()
    foreground = viewModelScope.launch(Dispatchers.IO) {
      if (ready()) Scheduler.now(a, Trigger.OPEN)
      while (isActive) {
        clock.value = System.currentTimeMillis()
        if (!config.value.paired) { if (pair.value.target == null) search() else delay(1000) }
        else { delay(5000); a.runner.probe() }
      }
    }
  }

  fun onBackground() { foreground?.cancel() }

  private fun ready() = config.value.paired && config.value.folder.isNotEmpty() && permitted.value

  // —— 配对 ——
  private var searchStart = System.currentTimeMillis()

  private suspend fun search() {
    pair.update { it.copy(repair = config.value.needRepair) }
    a.lan.search(2500) { f ->
      pair.update { p -> p.copy(found = (p.found.filter { it.id != f.id } + f).sortedBy { it.device }) }
      pair.value.target != null || config.value.paired
    }
    if (System.currentTimeMillis() - searchStart > 8000) pair.update { it.copy(searchedLong = true) }
    delay(300)
  }

  fun onPair(action: PairAction) {
    when (action) {
      is PairAction.Pick -> pair.update { it.copy(target = action.target, pin = "", error = "") }
      is PairAction.Manual -> manual(action.address)
      is PairAction.Pin -> {
        val before = pair.value.pin
        pair.update { it.copy(pin = action.value, error = if (action.value.length < 4 && action.value.isNotEmpty()) "" else it.error) }
        if (action.value.length == 4 && before.length < 4) submit()
      }
      PairAction.Submit -> submit()
      PairAction.Back -> { searchStart = System.currentTimeMillis(); pair.value = PairState(repair = pair.value.repair) }
    }
  }

  private fun manual(address: String) {
    val text = address.trim().removePrefix("https://").removePrefix("http://").trimEnd('/').replace('：', ':')
    val host = text.substringBefore(':')
    val port = if (':' in text) text.substringAfter(':').toIntOrNull() else 27125
    if (host.isEmpty() || port == null || port !in 1..65535 || host.any { it.isWhitespace() || it == '/' }) {
      pair.update { it.copy(error = "地址不对，应该像 192.168.1.8:27125") }
      return
    }
    viewModelScope.launch {
      pair.update { it.copy(error = "正在连接") }
      val ping = a.lan.client(host, port).ping()
      pair.update { if (ping == null) it.copy(error = "这个地址连不上") else it.copy(target = PairTarget(host, port, ping.device, ""), pin = "", error = "") }
    }
  }

  /** 扫码只负责填好地址和 PIN，仍要用户自己点“配对”，免得被别的网页或应用悄悄触发。 */
  fun onDeepLink(uri: Uri) {
    if (config.value.paired) return
    val host = uri.getQueryParameter("host") ?: return
    val port = uri.getQueryParameter("port")?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return
    val pin = uri.getQueryParameter("pin").orEmpty().filter(Char::isDigit).take(4)
    pair.value = PairState(target = PairTarget(host, port, host, uri.getQueryParameter("fp").orEmpty()), pin = pin, scanned = pin.length == 4)
  }

  private fun submit() {
    val s = pair.value
    val t = s.target ?: return
    if (s.busy || s.pin.length != 4) return
    pair.update { it.copy(busy = true, error = "") }
    viewModelScope.launch {
      try {
        val model = listOf(Build.MANUFACTURER, Build.MODEL).distinct().joinToString(" ")
        val r = a.lan.client(t.host, t.port, fingerprint = t.fingerprint.ifEmpty { null }).pair(s.pin, model)
        val samePc = config.value.serverId == r.serverId
        if (!samePc) a.runner.resetState()
        a.config.update {
          it.copy(host = t.host, port = t.port, token = r.token, fingerprint = r.fingerprint, serverId = r.serverId, serverName = r.device,
            needRepair = false, problem = "", heldDeletes = 0, folder = if (samePc) it.folder else "", lastSyncAt = if (samePc) it.lastSyncAt else 0)
        }
        a.runner.online.value = true
        pair.value = PairState()
        if (ready()) startSyncing()
      } catch (e: CancellationException) {
        throw e
      } catch (e: PairFailed) {
        val left = e.attemptsLeft
        pair.update { it.copy(busy = false, pin = "", scanned = false, error = if (left != null) "配对码不对，还能试 $left 次" else e.message!!) }
      } catch (_: IOException) {
        pair.update { it.copy(busy = false, error = "连不上电脑，确认两边在同一个 Wi-Fi") }
      } catch (_: IllegalArgumentException) {
        pair.update { it.copy(busy = false, error = "对方不是墨渡，换一台试试") }
      }
    }
  }

  // —— 文件夹 ——
  fun checkFolder(path: String) = Folders.check(path, config.value.serverId)

  fun confirmFolder(path: String) {
    if (checkFolder(path) is com.modu.lansync.data.FolderCheck.Bad) return
    val dir = File(path.trim()).canonicalFile
    try {
      SyncEngine.claim(dir, config.value.serverId)
    } catch (e: SyncException) {
      a.config.update { it.copy(problem = e.message!!) }
      return
    }
    if (dir.path != config.value.folder) a.runner.resetState()
    a.config.update { it.copy(folder = dir.path, problem = "", heldDeletes = 0) }
    folderDraft.value = null
    startSyncing()
  }

  private fun startSyncing() {
    Scheduler.apply(a, config.value.intervalMin)
    // 刚选定文件夹（用户已确认过里面的内容），首次镜像允许清理多余文件
    Scheduler.now(a, Trigger.MANUAL, allowMassDelete = config.value.lastSyncAt == 0L)
  }

  // —— 首页 ——
  fun sync() = Scheduler.now(a, Trigger.MANUAL)
  fun confirmDeletes() = Scheduler.now(a, Trigger.MANUAL, allowMassDelete = true)
  fun stop() = a.runner.stop()

  fun setInterval(m: Int) {
    a.config.update { it.copy(intervalMin = m) }
    Scheduler.apply(a, m)
  }

  fun repair() {
    searchStart = System.currentTimeMillis()
    pair.value = PairState(repair = true)
    a.config.update { it.copy(needRepair = true) }
  }
}
