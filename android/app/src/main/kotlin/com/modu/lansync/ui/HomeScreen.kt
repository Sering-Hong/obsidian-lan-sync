package com.modu.lansync.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.modu.lansync.core.Phase
import com.modu.lansync.data.Config
import com.modu.lansync.data.Folders
import com.modu.lansync.data.RecentNote
import com.modu.lansync.sync.RunState
import com.modu.lansync.sync.SyncRunner
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

data class HomeState(val config: Config, val run: RunState = RunState(), val online: Boolean? = null, val batteryFree: Boolean = true, val now: Long = System.currentTimeMillis())

sealed interface HomeAction {
  data object Sync : HomeAction
  data object Stop : HomeAction
  data object ConfirmDeletes : HomeAction
  data class Interval(val minutes: Int) : HomeAction
  data object Battery : HomeAction
  data object AppDetails : HomeAction
  data object ChangeFolder : HomeAction
  data object Repair : HomeAction
  data class OpenNote(val note: RecentNote) : HomeAction
}

data class Headline(val title: String, val sub: String, val warn: Boolean = false)

/** 首页说什么只由这一个函数决定，避免标题和实际状态对不上。 */
fun headline(s: HomeState): Headline {
  val c = s.config
  val p = s.run.progress
  if (s.run.running) return when (p.phase) {
    Phase.CONNECTING -> Headline("正在连接", c.serverName)
    Phase.COMPARING -> Headline("正在比对", "已扫描 ${p.scanned} / ${p.scanTotal} 个文件")
    Phase.DOWNLOADING -> Headline("正在同步 ${percent(s.run)}%", downloadText(s.run))
    Phase.CLEANING -> Headline("正在收尾", if (p.toDelete > 0) "正在删除 ${p.toDelete} 个多余文件" else "马上就好")
  }
  val last = if (c.lastSyncAt == 0L) "还没有同步过" else "上次同步是${time(c.lastSyncAt, s.now)}"
  return when {
    c.heldDeletes > 0 -> Headline("需要你确认", "电脑上少了 ${c.heldDeletes} 个文件。如果是你删的，点确认后平板也会删掉；如果不是，先检查电脑上的笔记库。", true)
    c.problem.isNotEmpty() -> Headline("没有同步完", c.problem, true)
    s.online == false -> Headline("电脑不在线", "$last。平板上的笔记照常能看。")
    c.lastSyncAt == 0L -> Headline("可以开始了", if (s.online == true) "已连上${c.serverName}" else "正在找${c.serverName}")
    else -> Headline("笔记已同步", "${time(c.lastSyncAt, s.now)}，共 %,d 个文件".format(c.lastTotal))
  }
}

fun percent(r: RunState): Int = with(r.progress) { if (bytesTotal > 0) (bytesDone * 100 / bytesTotal).toInt().coerceIn(0, 100) else if (toDownload > 0) downloaded * 100 / toDownload else 0 }

private fun downloadText(r: RunState): String =
  with(r.progress) { "已下载 $downloaded / $toDownload 个" + (if (toDelete > 0) "，需删除 $toDelete 个" else "") + (if (r.bytesPerSec > 0) "，${SyncRunner.size(r.bytesPerSec)}/s" else "") }

fun time(t: Long, now: Long): String {
  val a = Calendar.getInstance().apply { timeInMillis = t }
  val b = Calendar.getInstance().apply { timeInMillis = now }
  fun f(p: String) = SimpleDateFormat(p, Locale.CHINA).format(t)
  if (a[Calendar.YEAR] == b[Calendar.YEAR] && a[Calendar.DAY_OF_YEAR] == b[Calendar.DAY_OF_YEAR]) return "今天 ${f("HH:mm")}"
  b.add(Calendar.DAY_OF_YEAR, -1)
  if (a[Calendar.YEAR] == b[Calendar.YEAR] && a[Calendar.DAY_OF_YEAR] == b[Calendar.DAY_OF_YEAR]) return "昨天 ${f("HH:mm")}"
  return f("M月d日 HH:mm")
}

private enum class Sheet { NOTES, LOGS, SETTINGS }

@Composable
fun HomeScreen(s: HomeState, onAction: (HomeAction) -> Unit) {
  var sheet by rememberSaveable { mutableStateOf<Sheet?>(null) }
  val h = headline(s)
  Stage(offline = s.online == false && !s.run.running, petals = s.run.running) { wide ->
    TextColumn(
      wide,
      bottom = {
        Row(Modifier.offset(x = (-12).dp)) {
          Link("同步记录") { sheet = Sheet.LOGS }
          Link("设置") { sheet = Sheet.SETTINGS }
        }
      },
    ) {
      Title(h.title)
      if (s.run.running) Progress(s.run)
      Sub(h.sub, h.warn)
      Spacer(Modifier.height(26.dp))
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        when {
          s.run.running -> MainButton("停止") { onAction(HomeAction.Stop) }
          s.config.heldDeletes > 0 -> { MainButton("确认删除") { onAction(HomeAction.ConfirmDeletes) }; Link("重新检查") { onAction(HomeAction.Sync) } }
          else -> MainButton("立即同步") { onAction(HomeAction.Sync) }
        }
      }
      val notes = s.config.recent.take(if (wide) 3 else 4)
      if (notes.isNotEmpty() && !s.run.running) {
        Row(Modifier.padding(top = 30.dp), verticalAlignment = Alignment.CenterVertically) {
          Text("最近更新", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Ink.muted)
          Link("更多", Modifier.offset(x = 12.dp)) { sheet = Sheet.NOTES }
        }
        for (n in notes) { Rule(); Line(noteName(n.path), end = time(n.time, s.now), minHeight = 52.dp) { onAction(HomeAction.OpenNote(n)) } }
        Rule()
      }
    }
  }
  sheet?.let { which ->
    BottomPanel({ sheet = null }) {
      when (which) {
        Sheet.NOTES -> NotesPanel(s, onAction)
        Sheet.LOGS -> LogsPanel(s)
        Sheet.SETTINGS -> SettingsPanel(s) { sheet = null.takeIf { _ -> it is HomeAction.ChangeFolder || it is HomeAction.Repair } ?: sheet; onAction(it) }
      }
    }
  }
}

fun noteName(path: String) = path.substringAfterLast('/').substringBeforeLast('.')

@Composable
private fun Progress(r: RunState) {
  val f = if (r.progress.phase == Phase.DOWNLOADING) percent(r) / 100f else if (r.progress.phase == Phase.CLEANING) 1f else 0f
  Box(Modifier.padding(top = 18.dp, bottom = 4.dp).fillMaxWidth().height(3.dp).background(Ink.line)) {
    Box(Modifier.fillMaxWidth(f).height(3.dp).background(Ink.rose))
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BottomPanel(onClose: () -> Unit, content: @Composable () -> Unit) =
  ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Ink.canvas,
    shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp), sheetMaxWidth = 640.dp) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 32.dp, end = 32.dp, bottom = 28.dp)) { content() }
  }

@Composable
private fun PanelTitle(text: String) = Text(text, Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.headlineSmall)

@Composable
fun NotesPanel(s: HomeState, onAction: (HomeAction) -> Unit) = Column {
  PanelTitle("最近更新")
  for (n in s.config.recent) {
    Rule()
    Line(noteName(n.path), n.path.substringBeforeLast('/', "").replace("/", " / ").ifEmpty { null }, time(n.time, s.now)) { onAction(HomeAction.OpenNote(n)) }
  }
}

@Composable
fun LogsPanel(s: HomeState) = Column {
  PanelTitle("同步记录")
  if (s.config.logs.isEmpty()) Text("还没有记录", color = Ink.muted, style = MaterialTheme.typography.bodyLarge)
  for (l in s.config.logs) {
    Rule()
    Row(Modifier.fillMaxWidth().padding(vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f)) {
        Text(l.text, style = MaterialTheme.typography.bodyLarge, color = if (l.ok) Ink.ink else Ink.warn)
        Text(l.trigger, style = MaterialTheme.typography.bodyMedium, color = Ink.muted)
      }
      Text(time(l.time, s.now), Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.muted)
    }
  }
}

@Composable
fun SettingsPanel(s: HomeState, onAction: (HomeAction) -> Unit) = Column {
  PanelTitle("设置")
  Rule()
  Text("自动同步", Modifier.padding(top = 14.dp), style = MaterialTheme.typography.bodyLarge)
  Text("只在 Wi-Fi 下运行，找不到电脑就安静跳过", style = MaterialTheme.typography.bodyMedium, color = Ink.muted)
  Row(Modifier.padding(vertical = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    for ((m, label) in listOf(15 to "15 分钟", 30 to "30 分钟", 60 to "60 分钟", 0 to "关闭")) {
      FilterChip(s.config.intervalMin == m, { onAction(HomeAction.Interval(m)) }, { Text(label, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyLarge) }, shape = RoundedCornerShape(8.dp))
    }
  }
  Rule()
  Line("省电限制", if (s.batteryFree) "已允许在后台运行" else "现在可能会被系统清理，点这里放开", if (s.batteryFree) null else "去设置", action = true) { onAction(HomeAction.Battery) }
  Rule()
  Line("自启动", "小米、华为、OPPO、vivo 的平板还要在应用信息里允许自启动", "去设置", action = true) { onAction(HomeAction.AppDetails) }
  Rule()
  Line("镜像文件夹", Folders.pretty(s.config.folder), "更改", action = true, onClick = { onAction(HomeAction.ChangeFolder) }.takeIf { !s.run.running })
  Rule()
  Line("电脑", "${s.config.serverName}，${s.config.host}:${s.config.port}", "重新配对", action = true, onClick = { onAction(HomeAction.Repair) }.takeIf { !s.run.running })
  Rule()
}
