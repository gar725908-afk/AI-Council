package ai.hybrid.commandcenter.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

/** The face, reflected light and rim are separate. Content always stays sharp. */
fun Modifier.crystal(
    shape: Shape,
    tint: Color = Cyber.Cyan,
    base: Color = Cyber.Panel,
    edge: Float = 0.32f,
    control: Boolean = false,
    fill: Brush? = null
): Modifier {
    val light = ThemeState.theme.isLight
    val lit = fill != null
    val shine = if (lit) 0.24f else if (control) 0.16f else 0.075f
    val strength = edge.coerceIn(0f, 1f)
    val gleam = if (light && !lit) tint else Color.White
    val rim = Brush.linearGradient(
        0f to gleam.copy(alpha = if (control) 0.67f else 0.42f),
        0.29f to tint.copy(alpha = strength * 0.72f),
        0.56f to tint.copy(alpha = strength * 0.28f),
        0.87f to tint.copy(alpha = strength),
        1f to gleam.copy(alpha = 0.44f)
    )
    return clip(shape)
        .background(fill ?: Brush.linearGradient(
            0f to lerp(base, tint, if (control) 0.22f else 0.10f).copy(alpha = 0.91f),
            0.56f to base.copy(alpha = if (control) 0.76f else 0.84f),
            1f to lerp(base, tint, if (control) 0.14f else 0.055f).copy(alpha = 0.89f)
        ))
        .drawWithCache {
            val w = size.width
            val h = size.height
            val depth = minOf(h, 108.dp.toPx())
            val reflection = Brush.verticalGradient(
                0f to Color.White.copy(alpha = shine),
                0.18f to Color.White.copy(alpha = shine * 0.34f),
                0.52f to Color.Transparent,
                1f to tint.copy(alpha = if (control) 0.09f else 0f),
                endY = depth.coerceAtLeast(1f)
            )
            val lip = Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(shine * 2f), Color.Transparent))
            onDrawBehind {
                drawRect(reflection, size = Size(w, depth))
                drawLine(lip, Offset(0f, 1.dp.toPx()), Offset(w * 0.8f, 1.dp.toPx()), 1.dp.toPx())
            }
        }
        .border(1.dp, rim, shape)
}

internal fun glassInk(tint: Color): Brush {
    val end = lerp(tint, Cyber.Violet, 0.40f)
    return Brush.linearGradient(listOf(tint, lerp(tint, Cyber.CyanSoft, 0.20f), end))
}

fun Modifier.glassKey(shape: Shape, tint: Color = Cyber.Cyan, filled: Boolean = false) =
    crystal(shape, tint, control = true, edge = 0.49f, fill = if (filled) glassInk(tint) else null)

/** Fine orbit and a single luminous satellite behind a navigation tile. */
internal fun Modifier.tileOrbit(accent: Color) = drawWithCache {
    val r = size.width * 0.38f
    val center = Offset(size.width * 0.91f, -r * 0.07f)
    val wash = Brush.radialGradient(listOf(accent.copy(alpha = 0.18f), Color.Transparent), center, r * 1.6f + 1f)
    val line = Stroke(0.9.dp.toPx())
    onDrawBehind {
        drawCircle(wash, r * 1.6f, center)
        drawCircle(accent.copy(alpha = 0.17f), r, center, style = line)
        drawCircle(accent.copy(alpha = 0.10f), r * 0.86f, center, style = line)
        val node = center + Offset(-r * 0.8f, r * 0.6f)
        drawCircle(accent.copy(alpha = 0.20f), 5.dp.toPx(), node)
        drawCircle(accent, 1.6.dp.toPx(), node)
    }
}

/** Folded N, drawn as two overlapping light ribbons. */
@Composable
fun NexusMark(modifier: Modifier) {
    val main = Cyber.Cyan
    val second = Cyber.Magenta
    val gradient = Cyber.Signature
    Canvas(modifier) {
        val s = size.minDimension
        fun p(x: Float, y: Float) = Offset(s * x, s * y)
        val outer = Path().apply {
            moveTo(s * 0.12f, s * 0.79f)
            lineTo(s * 0.29f, s * 0.18f)
            lineTo(s * 0.71f, s * 0.82f)
            lineTo(s * 0.88f, s * 0.21f)
        }
        drawPath(outer, gradient, alpha = 0.25f, style = Stroke(s * 0.25f))
        drawPath(outer, gradient, style = Stroke(s * 0.14f, cap = StrokeCap.Square))
        drawLine(main, p(0.28f, 0.87f), p(0.36f, 0.58f), s * 0.055f)
        drawLine(second, p(0.64f, 0.42f), p(0.72f, 0.13f), s * 0.055f)
        drawLine(Color.White.copy(alpha = 0.85f), p(0.29f, 0.12f), p(0.71f, 0.76f), s * 0.022f)
    }
}
