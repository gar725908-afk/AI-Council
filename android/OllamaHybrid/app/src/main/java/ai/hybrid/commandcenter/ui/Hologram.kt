package ai.hybrid.commandcenter.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

private val turn = (2 * PI).toFloat()

internal fun holoColors(state: NexState): Pair<Color, Color> = when (state) {
    NexState.STANDBY -> Cyber.Cyan to Cyber.Violet
    NexState.LISTENING -> Cyber.Magenta to Cyber.Cyan
    NexState.THINKING -> Cyber.Violet to Cyber.Magenta
    NexState.SUCCESS -> Cyber.Green to Cyber.Cyan
    NexState.ATTENTION -> Cyber.Amber to Cyber.Magenta
    NexState.ERROR -> Cyber.Red to Cyber.Magenta
    NexState.OFFLINE -> Color(0xFF8999B5) to Color(0xFF556784)
    NexState.SETUP -> Cyber.Yellow to Cyber.Amber
}

@Composable
private fun hologramPhase(mode: EffectsMode): State<Float> {
    if (!MotionPolicy.animates(mode)) return remember { mutableFloatStateOf(0.13f) }
    return rememberInfiniteTransition(label = "robot")
        .animateFloat(0f, 1f, infiniteRepeatable(tween(4200, easing = LinearEasing)), label = "cycle")
}

/** Robots use a common 100 by 100 drawing area so the stage and icons scale together. */
private inline fun DrawScope.drawRobot(crossinline draw: DrawScope.() -> Unit) {
    val unit = min(size.width, size.height) / 100f
    withTransform({
        translate((size.width - unit * 100f) / 2f, (size.height - unit * 100f) / 2f)
        scale(unit, unit, pivot = Offset.Zero)
    }) { draw() }
}

private fun bevel(left: Float, top: Float, right: Float, bottom: Float, cut: Float) = Path().apply {
    moveTo(left + cut, top)
    lineTo(right - cut, top)
    lineTo(right, top + cut)
    lineTo(right, bottom - cut)
    lineTo(right - cut, bottom)
    lineTo(left + cut, bottom)
    lineTo(left, bottom - cut)
    lineTo(left, top + cut)
    close()
}

private fun DrawScope.plate(shape: Path, tint: Color, panel: Color, shade: Color, top: Float, bottom: Float) {
    drawPath(shape, Brush.verticalGradient(listOf(lerp(panel, tint, 0.27f), shade), top, bottom))
    drawPath(shape, tint.copy(alpha = 0.64f), style = Stroke(1.4f))
}

/** NEX is a compact inspection robot with a single scanner behind its visor. */
@Composable
fun NexHologram(
    state: NexState,
    mode: EffectsMode,
    modifier: Modifier = Modifier,
    size: Dp = 280.dp,
    speaking: Boolean = false,
    level: Float = 0f,
    description: String = "Робот NEX. " + state.title,
    showPad: Boolean = true,
    headOnly: Boolean = false
) {
    val (accent, tint) = holoColors(state)
    val panel = Cyber.PanelHigh
    val shade = Cyber.Night
    val animated = MotionPolicy.animates(mode)
    val phase = hologramPhase(if (!headOnly || state == NexState.THINKING || speaking) mode else EffectsMode.STATIC)
    val micLevel = level.coerceIn(0f, 1f)
    Canvas(modifier.size(size).semantics { contentDescription = description }) {
        drawRobot {
            val t = phase.value
            val bob = if (!headOnly && animated) sin(t * turn) * 1.4f else 0f
            if (showPad && !headOnly) {
                val pad = Size(77f, 13f)
                drawOval(tint.copy(alpha = 0.17f), Offset(11.5f, 83f), pad)
                drawOval(accent.copy(alpha = 0.68f), Offset(11.5f, 83f), pad, style = Stroke(1.15f))
                drawOval(accent.copy(alpha = 0.25f), Offset(20f, 85f), Size(60f, 9f), style = Stroke(0.8f))
            }
            withTransform({ translate(top = bob + if (headOnly) 9f else 0f) }) {
                if (!headOnly) {
                    plate(bevel(41f, 62f, 59f, 79f, 3f), tint, panel, shade, 62f, 79f)
                    plate(bevel(21f, 72f, 79f, 86f, 7f), tint, panel, shade, 72f, 86f)
                    val core = Path().apply {
                        moveTo(50f, 74f)
                        lineTo(57f, 79f)
                        lineTo(50f, 84f)
                        lineTo(43f, 79f)
                        close()
                    }
                    drawPath(core, accent.copy(alpha = 0.65f), style = Stroke(1.2f))
                    drawCircle(accent, 2.1f, Offset(50f, 79f))
                }

                drawLine(accent.copy(alpha = 0.63f), Offset(50f, 13f), Offset(50f, 25f), 2f, StrokeCap.Round)
                drawCircle(accent.copy(alpha = 0.2f), 6f, Offset(50f, 12f))
                drawCircle(accent, 3.2f, Offset(50f, 12f))
                plate(bevel(9f, 37f, 25f, 57f, 4f), tint, panel, shade, 37f, 57f)
                plate(bevel(75f, 37f, 91f, 57f, 4f), tint, panel, shade, 37f, 57f)
                plate(bevel(17f, 23f, 83f, 69f, 9f), accent, panel, shade, 23f, 69f)
                val bezel = bevel(24f, 32f, 76f, 60f, 5f)
                drawPath(bezel, Brush.verticalGradient(listOf(shade, lerp(shade, tint, 0.15f)), 32f, 60f))
                drawPath(bezel, tint.copy(alpha = 0.65f), style = Stroke(1f))
                drawLine(tint.copy(alpha = 0.45f), Offset(29f, 46f), Offset(71f, 46f), 1.2f)
                val signal = when {
                    state == NexState.LISTENING -> micLevel
                    speaking -> if (animated) 0.35f + abs(sin(t * turn * 6f)) * 0.65f else 0.55f
                    else -> 0.2f
                }
                for (i in 0..4) {
                    val x = 35f + 7.5f * i
                    val height = 4f + signal * (13f - 3f * abs(i - 2))
                    drawRoundRect(
                        accent.copy(alpha = 0.90f - 0.13f * abs(i - 2)),
                        Offset(x - 1.25f, 46f - height / 2f),
                        Size(2.5f, height),
                        CornerRadius(1.25f)
                    )
                }
                if (state == NexState.THINKING) {
                    val x = 29f + 42f * if (animated) (0.5f - cos(t * turn) * 0.5f) else 0.38f
                    drawCircle(accent, 1.6f, Offset(x, 54f))
                }
                drawCircle(accent.copy(alpha = 0.75f), 1.25f, Offset(29f, 26.5f))
                drawCircle(tint.copy(alpha = 0.75f), 1.25f, Offset(34f, 26.5f))
            }
        }
    }
}

/** A small cat-shaped rover that reacts to the pet's current mood. */
@Composable
internal fun NexPetRobot(
    accent: Color,
    mode: EffectsMode,
    sleeping: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp
) {
    val panel = Cyber.PanelHigh
    val shade = Cyber.Night
    val animated = !sleeping && MotionPolicy.animates(mode)
    val phase = hologramPhase(if (animated) mode else EffectsMode.STATIC)
    Canvas(modifier.size(size)) {
        drawRobot {
            val t = phase.value
            val sway = if (animated) sin(t * turn) * 4f else 0f
            drawOval(accent.copy(alpha = 0.20f), Offset(14f, 83f), Size(68f, 9f))
            val tail = Path().apply {
                moveTo(70f, 72f)
                cubicTo(85f, 73f, 91f, 57f, 83f + sway, 52f)
            }
            drawPath(tail, accent.copy(alpha = 0.78f), style = Stroke(5f, cap = StrokeCap.Round))
            drawCircle(accent, 3f, Offset(83f + sway, 52f))
            plate(bevel(31f, 61f, 69f, 86f, 7f), accent, panel, shade, 61f, 86f)
            plate(bevel(27f, 79f, 45f, 88f, 3f), accent, panel, shade, 79f, 88f)
            plate(bevel(55f, 79f, 73f, 88f, 3f), accent, panel, shade, 79f, 88f)

            val shell = Path().apply {
                moveTo(19f, 32f)
                lineTo(21f, 14f)
                quadraticTo(22f, 10f, 26f, 14f)
                lineTo(39f, 27f)
                lineTo(61f, 27f)
                lineTo(74f, 14f)
                quadraticTo(78f, 10f, 79f, 14f)
                lineTo(81f, 32f)
                lineTo(84f, 52f)
                quadraticTo(84f, 69f, 68f, 69f)
                lineTo(32f, 69f)
                quadraticTo(16f, 69f, 16f, 52f)
                close()
            }
            plate(shell, accent, panel, shade, 12f, 70f)
            drawLine(accent.copy(alpha = 0.48f), Offset(26f, 21f), Offset(32f, 27f), 1.6f, StrokeCap.Round)
            drawLine(accent.copy(alpha = 0.48f), Offset(74f, 21f), Offset(68f, 27f), 1.6f, StrokeCap.Round)
            drawRoundRect(shade, Offset(24f, 36f), Size(52f, 24f), CornerRadius(8f))
            drawRoundRect(accent.copy(alpha = 0.42f), Offset(24f, 36f), Size(52f, 24f), CornerRadius(8f), style = Stroke(1.25f))
            val blink = sleeping || (animated && t > 0.955f)
            for (x in listOf(37f, 63f)) {
                if (blink) {
                    drawLine(accent, Offset(x - 4f, 48f), Offset(x + 4f, 48f), 2.7f, StrokeCap.Round)
                } else {
                    drawRoundRect(accent, Offset(x - 3.2f, 43f), Size(6.4f, 10f), CornerRadius(3.2f))
                }
            }
            drawCircle(accent.copy(alpha = 0.28f), 6f, Offset(50f, 76f))
            drawCircle(accent, 2.8f, Offset(50f, 76f))
        }
    }
}

@Composable
fun HudReticle(state: NexState, mode: EffectsMode, modifier: Modifier = Modifier) {
    val (accent, tint) = holoColors(state)
    val phase = hologramPhase(mode)
    Canvas(modifier) {
        val radius = min(size.width, size.height) * 0.47f
        val spin = if (MotionPolicy.animates(mode)) phase.value * 360f else 18f
        drawCircle(accent.copy(alpha = 0.18f), radius, style = Stroke(1.dp.toPx()))
        for (i in 0 until 36) {
            val angle = turn * i / 36f
            val direction = Offset(cos(angle), sin(angle))
            val length = (if (i % 3 == 0) 4.dp else 2.dp).toPx()
            drawLine(accent.copy(alpha = 0.36f), center + direction * radius, center + direction * (radius - length), 1.dp.toPx())
        }
        val inner = radius * 0.91f
        val corner = center - Offset(inner, inner)
        val diameter = Size(inner * 2f, inner * 2f)
        drawArc(accent.copy(alpha = 0.77f), 185f + spin, 68f, false, corner, diameter, style = Stroke(1.8.dp.toPx()))
        drawArc(tint.copy(alpha = 0.67f), 14f + spin, 47f, false, corner, diameter, style = Stroke(1.2.dp.toPx()))
    }
}

@Composable
fun NexHoloStage(
    state: NexState,
    mode: EffectsMode,
    modifier: Modifier = Modifier,
    size: Dp = 300.dp,
    speaking: Boolean = false,
    level: Float = 0f,
    overlay: @Composable BoxScope.() -> Unit = {}
) {
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        HudReticle(state, mode, Modifier.size(size))
        NexHologram(state, mode, size = size * 0.86f, speaking = speaking, level = level)
        overlay()
    }
}

@Composable
fun NexHoloAvatar(
    state: NexState,
    mode: EffectsMode,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    speaking: Boolean = false
) {
    NexHologram(state, mode, modifier, size, speaking, showPad = false, headOnly = true)
}

fun holoColorsFor(state: NexState): Pair<Color, Color> = holoColors(state)
