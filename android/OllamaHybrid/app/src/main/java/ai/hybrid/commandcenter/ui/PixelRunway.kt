package ai.hybrid.commandcenter.ui

import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

internal data class PixelPose(
    val position: Float,
    val direction: Float,
    val pace: Float,
    val jump: Float,
    val stride: Float
)

/** One cycle is the entire round trip. Ease in and out, pause to look back, then turn. */
internal fun pixelPose(cycle: Float): PixelPose {
    val back = cycle >= 0.5f
    val phase = if (back) cycle * 2f - 1f else cycle * 2f
    val t = (phase / 0.86f).coerceIn(0f, 1f)
    val ramp = 0.12f
    val pace = (minOf(t, 1f - t) / ramp).coerceIn(0f, 1f)
    val distance = when {
        t < ramp -> t * t / (2f * ramp)
        t > 1f - ramp -> 1f - ramp - (1f - t) * (1f - t) / (2f * ramp)
        else -> t - ramp / 2f
    } / (1f - ramp)
    val flight = ((distance - (if (back) 0.62f else 0.34f)) / 0.15f).coerceIn(0f, 1f)
    return PixelPose(
        position = (if (back) 1f - distance else distance).coerceIn(0f, 1f),
        direction = if (back xor (phase >= 0.93f)) -1f else 1f,
        pace = pace,
        jump = 4f * flight * (1f - flight),
        stride = distance * 10f * (2 * PI).toFloat()
    )
}

/** A separate, non-interactive canvas. No touch interception or per-frame screen composition. */
@Composable
internal fun PixelRunway() {
    val mode = LocalEffects.current.effective
    val clock = if (MotionPolicy.animates(mode)) {
        rememberInfiniteTransition(label = "pixel").animateFloat(
            initialValue = 0f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(11_600, easing = LinearEasing)),
            label = "run"
        )
    } else null
    val light = Cyber.Cyan
    val scarf = Cyber.Magenta
    val violet = Cyber.Violet
    val track = Brush.horizontalGradient(listOf(Color.Transparent, light, violet, scarf, Color.Transparent))
    Canvas(Modifier.fillMaxWidth().height(43.dp).graphicsLayer().clipToBounds().testTag("pixel-runway")) {
        val time = clock?.value ?: 0f
        val pose = pixelPose(time)
        val u = minOf(size.height / 50f, size.width / 80f)
        if (u <= 0f) return@Canvas
        val ground = size.height - 2.5f * u
        val x = 33 * u + (size.width - 66 * u) * pose.position
        drawLine(track, Offset(0f, ground), Offset(size.width, ground), u, alpha = 0.50f)
        for (i in 1 until 20) {
            val xi = size.width * i / 20
            val len = if (i % 5 == 0) 5f else 2f
            drawLine(violet.copy(alpha = 0.48f), Offset(xi, ground - len * u), Offset(xi, ground), u)
        }
        val point = Offset(x, ground)
        val glow = Brush.radialGradient(listOf(light.copy(alpha = 0.27f), Color.Transparent), point, 37f * u)
        drawCircle(glow, 37f * u, point)
        withTransform({
            translate(x, ground)
            scale(u * pose.direction, u, Offset.Zero)
        }) {
            drawOval(light.copy(alpha = 0.40f - 0.24f * pose.jump), Offset(-21f, -1.6f), Size(43f, 3f))
            val cycle = time * 2 * PI.toFloat()
            val bob = 2.6f * abs(sin(pose.stride)) * pose.pace + 6.5f * pose.jump
            val wag = sin(6f * cycle) * 2.5f + cos(pose.stride) * 2f
            val swing = cos(pose.stride) * pose.pace
            val ink = Color(0xFF090F2C)
            val shell = Color(0xFFE2F4FF)
            val steel = Color(0xFF92AADA)
            fun limb(hip: Float, step: Float, far: Boolean) {
                val lift = maxOf(0f, sin(pose.stride) * step) * pose.pace * 4f
                val knee = Offset(hip + swing * step * 4f, -6.5f - lift - bob)
                val paw = Offset(hip + swing * step * 8f + 1f, -2.7f - lift - 8f * pose.jump)
                drawLine(ink, Offset(hip, -12f - bob), knee, 7f, StrokeCap.Round)
                drawLine(if (far) steel else shell, knee, paw, 5f, StrokeCap.Round)
                drawLine(if (far) violet else light, paw, paw + Offset(2.6f, 0f), 3.8f, StrokeCap.Round)
            }
            limb(-11f, -1f, true)
            limb(6f, 1f, true)
            withTransform({ translate(0f, -bob) }) {
                // Three light streaks and a jointed, illuminated tail.
                repeat(3) { i ->
                    val end = Offset(-32f - 4f * i, -4f - i * 5f)
                    drawLine(if (i == 1) scarf else light, end, end - Offset(pose.pace * (18f - 4f * i), 0f),
                        1.5f, StrokeCap.Round, alpha = 0.7f * pose.pace)
                }
                val tip = Offset(-28f, -25f + wag)
                val tail = Path().apply {
                    moveTo(-12f, -12f)
                    cubicTo(-33f, -9f, -21f, -27f + wag, tip.x, tip.y)
                }
                drawPath(tail, ink, style = Stroke(6f, cap = StrokeCap.Round))
                drawPath(tail, steel, style = Stroke(3f, cap = StrokeCap.Round))
                drawCircle(light, 3f, tip)
                drawRoundRect(ink, Offset(-19f, -20f), Size(30f, 14f), CornerRadius(8f))
                drawRoundRect(shell, Offset(-17f, -19f), Size(26f, 11f), CornerRadius(7f))
                drawRoundRect(ink, Offset(-13f, -17f), Size(15f, 6f), CornerRadius(3f))
                drawCircle(light, 1.8f, Offset(-9f, -14f))
                drawLine(scarf, Offset(5f, -17f), Offset(-15f, -21f + wag * 0.6f), 4f, StrokeCap.Round)
                drawLine(scarf, Offset(5f, -17f), Offset(-9f, -25f + wag), 2f, StrokeCap.Round)
                withTransform({ rotate(swing * 4f - 7f * pose.jump, Offset(9f, -20f)) }) {
                    fun ear(x: Float) {
                        val path = Path().apply {
                            moveTo(x, -28f)
                            lineTo(x - 1f, -38f)
                            lineTo(x + 10f, -30f)
                            close()
                        }
                        drawPath(path, shell)
                        drawLine(scarf, Offset(x + 2f, -34f), Offset(x + 3f, -30f), 2.5f)
                    }
                    ear(-2f)
                    ear(14f)
                    drawRoundRect(shell, Offset(-5f, -32f), Size(31f, 19f), CornerRadius(8f))
                    drawRoundRect(ink, Offset(-1f, -30f), Size(26f, 15f), CornerRadius(7f))
                    drawCircle(violet, 4f, Offset(-3.2f, -22f))
                    drawCircle(ink, 2.1f, Offset(-3.2f, -22f))
                    val blink = abs((time * 5f % 1f) - 0.54f) < 0.024f
                    repeat(2) { index ->
                        val eye = 9f + 10f * index
                        drawLine(Color(0xFF5CFFF7), Offset(eye, if (blink) -22f else -25f), Offset(eye, -21f),
                            3.3f, StrokeCap.Round)
                    }
                }
            }
            limb(-11f, 1f, false)
            limb(6f, -1f, false)
        }
    }
}
