package com.modu.lansync.ui

import android.provider.Settings
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.modu.lansync.R
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** 页面骨架：插画铺底，整体均匀调淡、线条保持清晰。横屏铺满、人物在右；竖屏在上半部。 */
@Composable
fun Stage(offline: Boolean, petals: Boolean, content: @Composable BoxScope.(wide: Boolean) -> Unit) {
  BoxWithConstraints(Modifier.fillMaxSize().background(Ink.canvas)) {
    val wide = maxWidth > maxHeight && maxWidth.value >= 640
    val art = ImageBitmap.imageResource(R.drawable.sakura)
    val saturation by animateFloatAsState(if (offline) 0.25f else 1f, tween(700), label = "saturation")
    Canvas(Modifier.fillMaxSize().clipToBounds().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) { sakura(art, wide, saturation) }
    if (petals) Petals(wide)
    content(wide)
  }
}

const val TALL_ART = 0.46f

private fun DrawScope.sakura(img: ImageBitmap, wide: Boolean, saturation: Float) {
  // 图是白底：乘上画布色，边缘就和页面完全接上
  val m = ColorMatrix().apply { setToSaturation(saturation) }
  val tint = floatArrayOf(Ink.canvas.red, Ink.canvas.green, Ink.canvas.blue)
  for (r in 0..2) for (c in 0..4) m[r, c] = m[r, c] * tint[r]

  val area = if (wide) size else Size(size.width, size.height * TALL_ART)
  val scale = max(area.width / img.width, area.height / img.height)
  val w = img.width * scale
  val h = img.height * scale
  val x = (area.width - w) * (if (wide) 0.08f else 0.56f)
  val y = (area.height - h) * 0.4f
  drawImage(
    img, dstOffset = IntOffset(x.roundToInt(), y.roundToInt()), dstSize = IntSize(w.roundToInt(), h.roundToInt()),
    alpha = 0.45f, colorFilter = ColorFilter.colorMatrix(m), filterQuality = FilterQuality.High,
  )
  val mask =
    if (wide) Brush.horizontalGradient(0.30f to Color.Black.copy(alpha = .40f), 0.62f to Color.Black)
    else Brush.verticalGradient(0.78f to Color.Black, 1f to Color.Transparent, endY = area.height)
  drawRect(mask, blendMode = BlendMode.DstIn)
}

private class Petal(var x: Float, var y: Float, val size: Float, val fall: Float, var angle: Float, val spin: Float)

/** 只在同步或等待配对时飘落，既是点缀也是“正在进行”的提示。系统关掉动画时不显示。 */
@Composable
private fun Petals(wide: Boolean) {
  val context = LocalContext.current
  val enabled = remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f }
  if (!enabled) return
  val list = remember { List(14) { newPetal(Random.nextFloat()) }.toMutableList() }
  var frame by remember { mutableLongStateOf(0L) }
  LaunchedEffect(Unit) {
    var last = withFrameNanos { it }
    while (true) {
      withFrameNanos { now ->
        val dt = ((now - last) / 1e9f).coerceAtMost(0.05f)
        last = now
        list.forEachIndexed { i, p ->
          p.y += p.fall * dt
          p.angle += p.spin * dt
          p.x -= (0.018f + 0.012f * sin(p.angle)) * dt
          if (p.y > 1.05f) list[i] = newPetal(-0.05f)
        }
        frame = now
      }
    }
  }
  val shape = remember {
    Path().apply { moveTo(0f, 18f); cubicTo(-14f, 8f, -14f, -12f, -5f, -20f); lineTo(0f, -14f); lineTo(5f, -20f); cubicTo(14f, -12f, 14f, 8f, 0f, 18f); close() }
  }
  Canvas(Modifier.fillMaxSize().clipToBounds()) {
    if (frame < 0) return@Canvas // 读取 frame，让每帧只重绘这一层
    val height = if (wide) size.height else size.height * TALL_ART
    for (p in list) {
      val k = p.size * density / 20f
      val fade = if (wide) 1f else ((1f - p.y) * 4f).coerceIn(0f, 1f)
      withTransform({
        translate(p.x * size.width, p.y * height)
        rotate(Math.toDegrees(p.angle.toDouble()).toFloat(), Offset.Zero)
        scale(k, k * (0.45f + 0.55f * abs(cos(p.angle * 0.8f))), Offset.Zero)
      }) { drawPath(shape, Ink.petal, alpha = fade) }
    }
  }
}

private fun newPetal(y: Float) =
  Petal(0.3f + Random.nextFloat() * 0.75f, y, 8f + Random.nextFloat() * 8f, 0.035f + Random.nextFloat() * 0.035f, Random.nextFloat() * 6.3f, 0.4f + Random.nextFloat() * 0.7f)
