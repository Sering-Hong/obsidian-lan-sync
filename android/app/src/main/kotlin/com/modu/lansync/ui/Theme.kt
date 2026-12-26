package com.modu.lansync.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.modu.lansync.R

/** 色值与电脑面板 panel.html 一致。插画是白底的，所以只做浅色。 */
object Ink {
  val canvas = Color(0xFFFDFAFA)
  val ink = Color(0xFF2A1C21)
  val body = Color(0xFF5D4850)
  val muted = Color(0xFF735E66)
  val line = Color(0x262A1C21)
  val rose = Color(0xFFA43F5B)
  val tint = Color(0xFFF8E4E8)
  val petal = Color(0xB3EFB9C5)
  val warn = Color(0xFF8A5300)
}

/**
 * 思源宋体的子集（OFL 许可），只含界面源码里出现过的字，由 tools/subset_font.py 生成。
 * 只用于固定文案；设备名、文件名一律用系统字体。
 */
val Serif = FontFamily(Font(R.font.modu_serif, FontWeight.Medium))

private val scheme =
  lightColorScheme(
    primary = Ink.rose, onPrimary = Color.White, primaryContainer = Ink.tint, onPrimaryContainer = Ink.ink,
    secondary = Ink.body, onSecondary = Color.White, secondaryContainer = Ink.tint, onSecondaryContainer = Ink.ink,
    tertiary = Ink.warn, background = Ink.canvas, onBackground = Ink.ink, surface = Ink.canvas, onSurface = Ink.ink,
    surfaceVariant = Ink.tint, onSurfaceVariant = Ink.muted, surfaceContainerLow = Ink.canvas, surfaceContainer = Ink.canvas,
    surfaceContainerHigh = Ink.canvas, outline = Ink.muted, outlineVariant = Ink.line, error = Ink.warn, onError = Color.White,
  )

private fun serif(size: Int, line: Int, spacing: Double = 0.4) =
  TextStyle(fontFamily = Serif, fontWeight = FontWeight.Medium, fontSize = size.sp, lineHeight = line.sp, letterSpacing = spacing.sp, fontFeatureSettings = "tnum, lnum")

private val type =
  Typography(
    displayLarge = serif(46, 58), displayMedium = serif(34, 44), headlineSmall = serif(24, 32), titleSmall = serif(17, 24, 2.0),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 25.sp, fontFeatureSettings = "tnum"),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp, fontFeatureSettings = "tnum"),
    labelLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
  )

@Composable fun ModuTheme(content: @Composable () -> Unit) =
  MaterialTheme(colorScheme = scheme, typography = type) { CompositionLocalProvider(LocalContentColor provides Ink.ink, content = content) }
