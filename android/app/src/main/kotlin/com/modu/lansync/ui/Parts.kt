package com.modu.lansync.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.modu.lansync.R

@Composable
fun Brand(modifier: Modifier = Modifier) =
  Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
    Icon(painterResource(R.drawable.ic_flower), null, Modifier.size(20.dp), tint = Ink.rose)
    Text("墨渡", style = MaterialTheme.typography.titleSmall)
  }

/** 文字栏。横屏靠左、上中下三段撑满高度；竖屏排在插画下方。内容放不下时可滚动。 */
@Composable
fun TextColumn(wide: Boolean, bottom: @Composable ColumnScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
  val screenH = LocalConfiguration.current.screenHeightDp.dp
  if (wide) {
    Column(Modifier.fillMaxHeight().width(500.dp).windowInsetsPadding(WindowInsets.safeDrawing).imePadding().padding(start = 56.dp, top = 32.dp, bottom = 24.dp)) {
      Brand()
      Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) { Spacer(Modifier.height(20.dp)); content(); Spacer(Modifier.height(20.dp)) }
      bottom()
    }
  } else {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 32.dp)) {
      Brand(Modifier.padding(top = 20.dp))
      Spacer(Modifier.height((screenH * TALL_ART - 60.dp).coerceAtLeast(120.dp)))
      Column(Modifier.widthIn(max = 620.dp)) { content(); Spacer(Modifier.height(20.dp)); bottom(); Spacer(Modifier.height(16.dp)) }
    }
  }
}

@Composable
fun Title(text: String, small: Boolean = false) =
  Text(text, style = if (small) MaterialTheme.typography.displayMedium else MaterialTheme.typography.displayLarge)

@Composable
fun Sub(text: String, warn: Boolean = false, modifier: Modifier = Modifier) =
  Text(text, modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyLarge, color = if (warn) Ink.warn else Ink.body)

@Composable
fun MainButton(text: String, enabled: Boolean = true, onClick: () -> Unit) =
  Button(onClick, Modifier.heightIn(min = 52.dp), enabled = enabled, shape = RoundedCornerShape(8.dp),
    elevation = ButtonDefaults.buttonElevation(defaultElevation = 3.dp, pressedElevation = 1.dp),
    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 30.dp)) { Text(text, style = MaterialTheme.typography.labelLarge) }

@Composable
fun Link(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) =
  TextButton(onClick, modifier.heightIn(min = 48.dp), shape = RoundedCornerShape(8.dp),
    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp)) { Text(text, style = MaterialTheme.typography.labelLarge) }

@Composable
fun Rule() = HorizontalDivider(thickness = 1.dp, color = Ink.line)

/** 一行：左边主文字和说明，右边可选附注，整行可点。 */
@Composable
fun Line(text: String, note: String? = null, end: String? = null, action: Boolean = false, minHeight: Dp = 56.dp, onClick: (() -> Unit)? = null) {
  Row(
    Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).heightIn(min = minHeight).padding(vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f)) {
      Text(text, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
      if (note != null) Text(note, style = MaterialTheme.typography.bodyMedium, color = Ink.muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
    if (end != null) Text(end, Modifier.padding(start = 16.dp), style = if (action) MaterialTheme.typography.labelLarge else MaterialTheme.typography.bodyMedium, color = if (action) Ink.rose else Ink.muted)
  }
}

/** 四格 PIN，样子和电脑上显示的一致。输满自动提交。 */
@Composable
fun PinField(value: String, enabled: Boolean, focus: FocusRequester, onChange: (String) -> Unit) {
  BasicTextField(
    value, { onChange(it.filter(Char::isDigit).take(4)) }, Modifier.focusRequester(focus), enabled = enabled, singleLine = true,
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
    decorationBox = {
      Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        repeat(4) { i ->
          Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.width(62.dp).heightIn(min = 84.dp), contentAlignment = Alignment.Center) {
              Text(value.getOrNull(i)?.toString() ?: "", style = MaterialTheme.typography.displayLarge.copy(fontSize = 64.sp, lineHeight = 80.sp), color = Ink.rose)
            }
            Box(Modifier.width(62.dp).height(2.dp).background(if (i == value.length && enabled) Ink.rose else Ink.muted.copy(alpha = .4f)))
          }
        }
      }
    },
  )
}
