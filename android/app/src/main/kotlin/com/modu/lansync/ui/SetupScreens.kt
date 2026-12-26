package com.modu.lansync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.modu.lansync.core.FoundServer
import com.modu.lansync.data.FolderCheck
import com.modu.lansync.data.Folders

/** 正在配对的目标；fingerprint 来自广播或二维码，手动输入时为空。 */
data class PairTarget(val host: String, val port: Int, val name: String, val fingerprint: String)

data class PairState(val found: List<FoundServer> = emptyList(), val searchedLong: Boolean = false, val target: PairTarget? = null, val pin: String = "", val busy: Boolean = false, val error: String = "", val repair: Boolean = false, val scanned: Boolean = false)

sealed interface PairAction {
  data class Pick(val target: PairTarget) : PairAction
  data class Manual(val address: String) : PairAction
  data class Pin(val value: String) : PairAction
  data object Submit : PairAction
  data object Back : PairAction
}

@Composable
fun PairScreen(s: PairState, onAction: (PairAction) -> Unit) =
  Stage(offline = false, petals = s.target == null || s.busy) { wide ->
    TextColumn(wide) { if (s.target == null) FindPc(s, onAction) else EnterPin(s, s.target, onAction) }
  }

@Composable
private fun FindPc(s: PairState, onAction: (PairAction) -> Unit) {
  var manual by rememberSaveable { mutableStateOf(false) }
  Title(if (s.repair) "重新配对" else "连接电脑")
  Sub(
    when {
      s.found.isNotEmpty() -> "选一台电脑"
      s.searchedLong -> "还没找到。确认电脑上的墨渡已启动、已放行防火墙，并且和平板连着同一个 Wi-Fi。"
      else -> "正在同一个 Wi-Fi 里找，请先在电脑上打开墨渡"
    }
  )
  Column(Modifier.padding(top = 22.dp)) {
    for (f in s.found) {
      Rule()
      Line(f.device, "${f.host}:${f.port}", "连接", action = true, minHeight = 64.dp) { onAction(PairAction.Pick(PairTarget(f.host, f.port, f.device, f.fingerprint))) }
    }
    if (s.found.isNotEmpty()) Rule()
  }
  if (!manual) Link("手动输入地址", Modifier.offset(x = (-12).dp)) { manual = true }
  else {
    var text by rememberSaveable { mutableStateOf("") }
    Field(text, { text = it }, "电脑面板上的地址", "例如 192.168.1.8:27125", KeyboardType.Uri) { onAction(PairAction.Manual(text)) }
    if (s.error.isNotEmpty()) Sub(s.error, warn = true)
    Spacer(Modifier.height(14.dp))
    MainButton("下一步", text.isNotBlank()) { onAction(PairAction.Manual(text)) }
  }
}

@Composable
private fun EnterPin(s: PairState, t: PairTarget, onAction: (PairAction) -> Unit) {
  val focus = remember { FocusRequester() }
  Title("输入配对码", small = true)
  Sub(if (s.scanned) "已从二维码填好。确认是 ${t.name}，再点配对" else "在${t.name}的面板上点“配对新设备”，会显示 4 位数字")
  Spacer(Modifier.height(18.dp))
  PinField(s.pin, !s.busy, focus) { onAction(PairAction.Pin(it)) }
  Sub(if (s.busy) "正在配对" else s.error.ifEmpty { if (s.scanned) "" else "输满后自动配对" }, warn = !s.busy && s.error.isNotEmpty())
  Spacer(Modifier.height(16.dp))
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    if (s.pin.length == 4 && !s.busy) MainButton("配对") { onAction(PairAction.Submit) }
    Link("换一台电脑", Modifier.offset(x = if (s.pin.length == 4 && !s.busy) 0.dp else (-12).dp)) { onAction(PairAction.Back) }
  }
  LaunchedEffect(t.host) { if (s.pin.isEmpty()) runCatching { focus.requestFocus() } }
}

@Composable
fun PermissionScreen(onGrant: () -> Unit) =
  Stage(offline = false, petals = false) { wide ->
    TextColumn(wide) {
      Title("允许访问文件")
      Sub("笔记要放进平板的公共文件夹，Obsidian 才能打开。墨渡只会读写你接下来选的那一个文件夹。")
      Spacer(Modifier.height(26.dp))
      MainButton("去授权", onClick = onGrant)
    }
  }

@Composable
fun FolderScreen(path: String, check: FolderCheck, canCancel: Boolean, onPath: (String) -> Unit, onBrowse: () -> Unit, onConfirm: () -> Unit, onCancel: () -> Unit) =
  Stage(offline = false, petals = false) { wide ->
    TextColumn(wide) {
      Title("笔记放在哪")
      Sub("这个文件夹会和电脑保持一致，请不要放别的东西。")
      Spacer(Modifier.height(20.dp))
      Field(path, onPath, "镜像文件夹", "", KeyboardType.Uri, onConfirm)
      when (check) {
        is FolderCheck.HasFiles -> Sub("这里已经有 ${check.count} 个文件或文件夹。继续的话，电脑上没有的都会被删掉。", warn = true)
        is FolderCheck.Bad -> Sub(check.reason, warn = true)
        FolderCheck.Ok -> {}
      }
      Spacer(Modifier.height(20.dp))
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MainButton(if (check is FolderCheck.HasFiles) "清掉多余的并使用" else "用这个文件夹", check !is FolderCheck.Bad, onConfirm)
        Link("浏览", onClick = onBrowse)
        if (canCancel) Link("取消", onClick = onCancel)
      }
    }
  }

@Composable
private fun Field(value: String, onChange: (String) -> Unit, label: String, hint: String, type: KeyboardType, onDone: () -> Unit) =
  OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, placeholder = { Text(hint, color = Ink.muted) }, singleLine = true,
    textStyle = MaterialTheme.typography.bodyLarge, shape = RoundedCornerShape(8.dp),
    keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { onDone() }),
  )
