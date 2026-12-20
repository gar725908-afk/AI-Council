package ai.hybrid.commandcenter.ui

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.pow
import kotlin.random.Random
import java.util.concurrent.atomic.AtomicReference

/** How much of the night city shows: all of it on the bridge, a dim hint behind a conversation. */
enum class BackdropScene { CITY, DIM, PLAIN }

private data class Building(
    val x: Float, val w: Float, val h: Float, val far: Boolean,
    val windows: List<Window>, val sign: Color?, val antenna: Boolean
)
private data class Window(val dx: Float, val dy: Float, val color: Color)

/** Deterministic skyline: x and width as fractions of the screen, height in dp. */
private fun skyline(seed: Int = 7): List<Building> {
    val rnd = Random(seed)
    val palette = listOf(Cyber.Cyan, Cyber.Magenta, Cyber.Yellow, Cyber.Violet, Color(0xFF9FD8FF), Cyber.Cyan)
    val out = ArrayList<Building>()
    for (layer in 0..1) {
        val far = layer == 0
        var x = -0.02f
        while (x < 1.02f) {
            val w = if (far) 0.03f + rnd.nextFloat() * 0.05f else 0.045f + rnd.nextFloat() * 0.085f
            val h = if (far) 34f + rnd.nextFloat() * 64f else 22f + rnd.nextFloat() * 96f
            val widthDp = w * 400f
            val cols = (widthDp / 5f).toInt().coerceAtLeast(1)
            val rows = (h / 7f).toInt().coerceAtLeast(1)
            val windows = ArrayList<Window>()
            val litChance = if (far) 0.14f else 0.22f
            val tint = palette[rnd.nextInt(palette.size)]
            for (r in 1 until rows) for (c in 0 until cols) {
                if (rnd.nextFloat() < litChance) {
                    val color = if (rnd.nextFloat() < 0.75f) tint else palette[rnd.nextInt(palette.size)]
                    windows += Window((c + 0.5f) / cols, (r + 0.2f) / rows, color)
                }
            }
            val sign = if (!far && rnd.nextFloat() < 0.22f) palette[rnd.nextInt(2)] else null
            val antenna = h > (if (far) 80f else 95f) && rnd.nextFloat() < 0.7f
            out += Building(x, w, h, far, windows, sign, antenna)
            x += w + (if (far) 0.003f else 0.008f) + rnd.nextFloat() * 0.012f
        }
    }
    return out
}

/**
 * The world behind NEXUS, chosen by the theme: the neon night city, deep space
 * with a ringed planet, or the anime sunset HQ. Motion (grid drift, twinkling
 * stars, petals) runs only in the bright effects mode; Static stays still.
 */
@Composable
fun CyberBackdrop(
    modifier: Modifier = Modifier,
    scene: BackdropScene = BackdropScene.CITY,
    accent: Color = Cyber.Cyan,
    focalHeight: Dp = 280.dp,
    content: @Composable BoxScope.() -> Unit = {}
) {
    val mode = LocalEffects.current.effective
    val theme = ThemeState.theme
    val vivid = mode == EffectsMode.EXPERIMENTAL
    val sceneAlpha = when (scene) {
        BackdropScene.CITY -> 1f
        BackdropScene.DIM -> 0.48f
        BackdropScene.PLAIN -> 0.23f
    }
    val clock = if (vivid) {
        rememberInfiniteTransition(label = "scene").animateFloat(
            0f, 1f, infiniteRepeatable(tween(60_000, easing = LinearEasing)), label = "scene-clock"
        )
    } else remember { mutableFloatStateOf(0.035f) }
    val buildings = remember(theme) { skyline() }
    // Draw callbacks can be recorded by Android's render pipeline off the UI thread.
    // Keep animated snapshot reads in a coroutine and expose only atomic scalar values to drawing.
    val drawClock = remember(clock) { AtomicReference(clock.value) }
    LaunchedEffect(clock) {
        snapshotFlow { clock.value }.collect { drawClock.set(it) }
    }
    val stars = remember { starfield() }
    val petalList = remember { petals() }
    val measurer = rememberTextMeasurer()
    val watermark = remember(theme) {
        if (theme != NexusTheme.ANIME) null
        else measurer.measure(
            "ネ\nク\nサ\nス",
            TextStyle(fontFamily = JpFamily, fontWeight = FontWeight.Bold, fontSize = 64.sp, lineHeight = 70.sp, color = Cyber.Cyan)
        )
    }
    Box(modifier) {
        // Keep the scene in its own display list when child controls or progress indicators update.
        Box(Modifier.matchParentSize().graphicsLayer().drawWithCache {
            val w = size.width
            val h = size.height
            val p = theme.palette
            val focus = Offset(w * 0.79f, minOf(h * 0.37f, focalHeight.toPx()))
            val base = Brush.verticalGradient(listOf(p.void, p.night, p.void))
            val scan = Path().apply {
                var y = 0f
                val step = 3.dp.toPx()
                while (y < h) { moveTo(0f, y); lineTo(w, y); y += step }
            }
            val hexes = if (theme == NexusTheme.ANIME) buildHexLattice(w, h * 0.66f, 20.dp.toPx()) else null
            onDrawBehind {
                val t = drawClock.get()
                val drift = (t * 10f) % 1f
                when (theme) {
                    NexusTheme.NEON_CITY -> {
                        drawRect(base)
                        pool(Offset(w * 0.05f, h * 0.04f), w * 0.94f, accent, 0.19f)
                        pool(Offset(w * 0.95f, h * 0.22f), w * 0.81f, Color(0xFF6841FF), 0.55f)
                        pool(Offset(w * 0.95f, h * 0.44f), w * 0.74f, Cyber.Magenta, 0.24f)
                        pool(Offset(w * 0.1f, h * 0.94f), w * 0.94f, Color(0xFF274EFF), 0.32f)
                        for (s in stars) {
                            drawCircle(p.primarySoft, s.r * 0.72.dp.toPx(), Offset(s.x * w, s.y * h), 0.64f * sceneAlpha)
                        }
                        lightTrails(p, sceneAlpha)
                        eclipse(p, sceneAlpha, focus)
                        val horizon = minOf(h * 0.61f, focus.y + 151.dp.toPx())
                        drawCity(buildings, horizon, sceneAlpha * 0.86f)
                        drawGrid(horizon, sceneAlpha * 0.76f, drift)
                    }
                    NexusTheme.PEARL -> {
                        drawRect(base)
                        pool(Offset(w * 0.95f, h * 0.18f), w * 0.85f, Cyber.Violet, 0.28f)
                        pool(Offset(w * 0.06f, h * 0.69f), w * 0.76f, Cyber.Cyan, 0.18f)
                        lightTrails(p, sceneAlpha * 0.67f)
                        eclipse(p, 0.62f * sceneAlpha, focus)
                    }
                    NexusTheme.COSMOS -> drawSpaceScene(stars, sceneAlpha, t, vivid, focus)
                    NexusTheme.ORBIT -> {
                        drawSpaceScene(stars, sceneAlpha, t, vivid, focus)
                        pool(Offset(w * 0.81f, h * 0.27f), w * 0.95f, theme.palette.primary, 0.11f)
                    }
                    NexusTheme.TIDE -> {
                        val palette = theme.palette
                        drawRect(Brush.verticalGradient(listOf(palette.night, palette.void, palette.panel)))
                        pool(Offset(w * 0.76f, h * 0.12f), w, palette.primary, 0.32f)
                        lightTrails(p, sceneAlpha)
                        for (s in stars.take(64)) {
                            drawCircle(p.secondary, s.r * 3.dp.toPx(), Offset(s.x * w, s.y * h), 0.42f * sceneAlpha,
                                style = androidx.compose.ui.graphics.drawscope.Stroke(0.7.dp.toPx()))
                        }
                        repeat(6) { band ->
                            val y = h * (0.28f + band * 0.13f)
                            drawOval(palette.secondary.copy(alpha = 0.09f - band * 0.009f),
                                topLeft = Offset(-w * 0.36f, y), size = Size(w * 1.65f, h * 0.39f),
                                style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
                        }
                    }
                    NexusTheme.ANIME -> drawAnimeScene(
                        skylineDraw = { horizon, a -> drawCity(buildings, horizon, a, silhouette = true) },
                        gridDraw = { horizon, a -> drawGrid(horizon, a, drift, haze = Color(0xFF1C0709)) },
                        petalList = petalList, watermark = watermark, hexLattice = hexes,
                        sceneAlpha = sceneAlpha, t = t, vivid = vivid, focus = focus
                    )
                }
                if (!theme.isLight) {
                    drawRect(Brush.horizontalGradient(0f to p.void.copy(alpha = 0.64f),
                        0.51f to p.void.copy(alpha = 0.46f), 0.76f to Color.Transparent))
                }
                drawPath(
                    scan,
                    Color.Black.copy(alpha = when {
                        theme.isLight -> 0.006f
                        theme == NexusTheme.COSMOS -> 0.015f
                        else -> 0.025f
                    }),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(1f)
                )
                drawRect(
                    Brush.radialGradient(
                        0.55f to Color.Transparent,
                        1f to Color.Black.copy(alpha = if (theme.isLight) 0.025f else 0.22f),
                        center = Offset(w / 2f, h * 0.45f),
                        radius = maxOf(w, h) * 0.75f
                    )
                )
            }
        })
        content()
    }
}

private fun DrawScope.pool(center: Offset, radius: Float, color: Color, alpha: Float) {
    drawCircle(
        Brush.radialGradient(
            0f to color.copy(alpha = alpha),
            0.5f to color.copy(alpha = alpha * 0.35f),
            1f to Color.Transparent,
            center = center,
            radius = radius
        ),
        radius = radius,
        center = center
    )
}

private fun DrawScope.drawCity(buildings: List<Building>, horizon: Float, alpha: Float, silhouette: Boolean = false) {
    val w = size.width
    val d = 1.dp.toPx()
    // glow behind the skyline
    drawRect(
        Brush.verticalGradient(
            0f to Color.Transparent,
            0.65f to Cyber.Magenta.copy(alpha = 0.14f * alpha),
            1f to Cyber.Cyan.copy(alpha = 0.18f * alpha),
            startY = horizon - 170 * d, endY = horizon
        ),
        topLeft = Offset(0f, horizon - 170 * d),
        size = Size(w, 170 * d)
    )
    for (b in buildings) {
        val left = b.x * w
        val bw = b.w * w
        val bh = b.h * d
        val top = horizon - bh
        val body = when {
            silhouette && b.far -> Color(0xFF2A0C12)
            silhouette -> Color(0xFF0A0305)
            b.far -> Color(0xFF0C1433)
            else -> Color(0xFF050915)
        }
        drawRect(body.copy(alpha = alpha * (if (b.far) 0.9f else 1f)), topLeft = Offset(left, top), size = Size(bw, bh))
        if (b.far) {
            // haze: far towers fade into the glow
            drawRect(
                Brush.verticalGradient(listOf(Color.Transparent, Cyber.Violet.copy(alpha = 0.10f * alpha)), startY = top, endY = horizon),
                topLeft = Offset(left, top), size = Size(bw, bh)
            )
        }
        drawLine(
            (if (b.far) Cyber.Violet else Cyber.Cyan).copy(alpha = (if (b.far) 0.25f else 0.22f) * alpha),
            Offset(left, top), Offset(left + bw, top), 1f
        )
        val ww = if (b.far) 1.4f * d else 1.8f * d
        val wh = if (b.far) 1.6f * d else 2.4f * d
        for (win in b.windows) {
            drawRect(
                win.color.copy(alpha = (if (b.far) 0.30f else 0.62f) * alpha * (if (silhouette) 0.45f else 1f)),
                topLeft = Offset(left + win.dx * bw - ww / 2f, top + win.dy * bh),
                size = Size(ww, wh)
            )
        }
        if (b.antenna) {
            val ax = left + bw * 0.5f
            drawLine(body.copy(alpha = alpha), Offset(ax, top), Offset(ax, top - 16 * d), 1.5f * d)
            drawCircle(Cyber.Red.copy(alpha = 0.85f * alpha), radius = 1.6f * d, center = Offset(ax, top - 16 * d))
            drawCircle(Cyber.Red.copy(alpha = 0.18f * alpha), radius = 5f * d, center = Offset(ax, top - 16 * d))
        }
        if (b.sign != null) {
            val sx = left + bw * 0.5f - 2 * d
            val sh = bh * 0.38f
            drawRect(b.sign.copy(alpha = 0.16f * alpha), topLeft = Offset(sx - 5 * d, top + 6 * d), size = Size(14 * d, sh + 8 * d))
            drawRect(b.sign.copy(alpha = 0.92f * alpha), topLeft = Offset(sx, top + 10 * d), size = Size(4 * d, sh))
        }
    }
    drawRect(
        Brush.horizontalGradient(listOf(Cyber.Magenta.copy(alpha = 0.0f), Cyber.Magenta.copy(alpha = 0.8f * alpha), Cyber.Cyan.copy(alpha = 0.8f * alpha), Cyber.Cyan.copy(alpha = 0f))),
        topLeft = Offset(0f, horizon - 1 * d), size = Size(w, 2 * d)
    )
}

private fun DrawScope.drawGrid(horizon: Float, alpha: Float, drift: Float, haze: Color = Color(0xFF0A0A22)) {
    val w = size.width
    val h = size.height
    val vp = Offset(w / 2f, horizon)
    val depth = h - horizon
    // receding horizontals
    val rows = 14
    for (i in 0 until rows) {
        val f = ((i + drift) / rows).coerceIn(0f, 1f)
        val y = horizon + depth * f.pow(2.2f)
        drawLine(Cyber.Magenta.copy(alpha = (0.06f + 0.32f * f) * alpha), Offset(0f, y), Offset(w, y), 1.dp.toPx())
    }
    // converging verticals
    val cols = 22
    for (i in -cols..cols) {
        val xb = w / 2f + i * (w / cols) * 1.6f
        drawLine(
            Cyber.Cyan.copy(alpha = 0.16f * alpha),
            vp, Offset(xb, h), 1.dp.toPx()
        )
    }
    // fade the grid into the horizon haze
    drawRect(
        Brush.verticalGradient(
            0f to haze.copy(alpha = 0.95f * alpha),
            0.35f to haze.copy(alpha = 0.0f),
            startY = horizon, endY = h
        ),
        topLeft = Offset(0f, horizon), size = Size(w, depth)
    )
}
