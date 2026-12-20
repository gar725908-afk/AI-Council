package ai.hybrid.commandcenter.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp

/** The right-hand horizon stays beside the greeting, even on a tall display. */
internal fun DrawScope.skyFocus() = Offset(size.width * 0.79f, minOf(size.height * 0.37f, 280.dp.toPx()))

internal fun DrawScope.lightTrails(p: ThemePalette, opacity: Float) {
    val w = size.width
    val h = size.height
    val d = 1.dp.toPx()
    val light = Brush.horizontalGradient(listOf(
        p.primary.copy(alpha = 0.10f), p.primary, p.tertiary, p.secondary
    ))
    // Strands of light sweeping behind the skyline.
    repeat(8) { i ->
        val f = i / 7f
        val path = Path().apply {
            moveTo(-w * 0.12f, h * (0.32f + f * 0.22f))
            cubicTo(w * 0.32f, h * (0.03f + f * 0.06f),
                w * (0.64f + f * 0.23f), h * (0.46f - f * 0.21f),
                w * 1.12f, -h * 0.04f)
        }
        drawPath(path, light, alpha = 0.045f * opacity, style = Stroke((12f + i) * d))
        drawPath(path, light, alpha = (if (i == 1 || i == 6) 0.56f else 0.19f) * opacity,
            style = Stroke((if (i == 1) 1.5f else 0.65f) * d))
    }
    repeat(4) { i ->
        val path = Path().apply {
            moveTo(-w * 0.05f, h * (0.91f + i * 0.05f))
            cubicTo(w * 0.24f, h * 0.69f, w * 0.69f, h * (0.88f - i * 0.04f), w * 1.1f, h * 0.57f)
        }
        drawPath(path, light, alpha = 0.24f * opacity, style = Stroke(d))
    }
}

internal fun DrawScope.eclipse(p: ThemePalette, alpha: Float) {
    val c = skyFocus()
    val d = 1.dp.toPx()
    val r = minOf(size.width * 0.117f, size.height * 0.095f)
    if (r <= 0f) return
    drawCircle(Brush.radialGradient(listOf(p.primary, p.tertiary.copy(alpha = 0.38f), Color.Transparent),
        c, r * 2.8f), r * 2.8f, c, alpha = alpha * 0.84f)
    drawCircle(Brush.radialGradient(listOf(p.void, p.night, p.tertiary),
        c + Offset(0.35f * r, 0.22f * r), r * 1.40f), r, c, alpha)
    val rim = Brush.sweepGradient(listOf(p.tertiary, p.secondary, p.primary, Color.White, p.tertiary), c)
    drawCircle(rim, r, c, alpha, style = Stroke(1.7f * d))
    drawCircle(p.primarySoft, r * 1.18f, c, alpha * 0.48f, style = Stroke(0.7f * d))
    repeat(3) { i ->
        val radius = r * (1.36f + i * 0.14f)
        drawArc(rim, 128f + 84f * i, 102f, false, c - Offset(radius, radius),
            Size(2 * radius, 2 * radius), alpha, style = Stroke(d, cap = StrokeCap.Round))
    }
    rotate(-23f, c) {
        val orbit = Size(r * 4.7f, r * 0.78f)
        val top = c - Offset(orbit.width / 2f, orbit.height / 2f)
        drawArc(rim, 0f, 180f, false, top, orbit, alpha * 0.94f, style = Stroke(1.6f * d))
        drawArc(rim, 180f, 62f, false, top, orbit, alpha * 0.65f, style = Stroke(d))
        drawArc(rim, 298f, 62f, false, top, orbit, alpha * 0.65f, style = Stroke(d))
        val flare = c + Offset(-r * 1.76f, r * 0.26f)
        drawCircle(p.primary, 9f * d, flare, 0.22f * alpha)
        drawCircle(Color.White, 2.4f * d, flare, alpha)
    }
}

/** Cherry blossom bough with small five-petal flowers. */
internal fun DrawScope.blossom(alpha: Float) {
    val c = skyFocus()
    val w = size.width
    val d = 1.dp.toPx()
    val branch = Color(0xFF351331)
    val pink = Color(0xFFFFB7D8)
    val stem = Path().apply {
        moveTo(w * 1.03f, c.y - 115 * d)
        quadraticBezierTo(w * 0.92f, c.y - 53 * d, w * 0.68f, c.y - 49 * d)
        moveTo(w * 0.91f, c.y - 72 * d)
        quadraticBezierTo(w * 0.91f, c.y - 41 * d, w * 0.97f, c.y + 4 * d)
    }
    drawPath(stem, branch, alpha, style = Stroke(3f * d, cap = StrokeCap.Round))
    repeat(33) { i ->
        val f = i / 33f
        val spread = ((i * 43) % 17 - 8) * d
        val point = if (i % 3 == 0) {
            Offset(w * (0.91f + 0.06f * f) + spread, c.y + (f * 69 - 68) * d)
        } else {
            Offset(w * (0.68f + 0.34f * f), c.y - (48f + 54f * f * f) * d + spread)
        }
        val s = (1.7f + (i % 4) * 0.75f) * d
        repeat(5) { petal ->
            rotate(petal * 72f + i * 23f, point) {
                drawOval(if (i % 4 == 0) Color(0xFFFF719F) else pink,
                    point - Offset(s * 0.54f, 1.84f * s), Size(s * 1.08f, s * 1.92f), alpha)
            }
        }
        drawCircle(Color(0xFFFFF1CA), s * 0.45f, point, alpha)
    }
}
