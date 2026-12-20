package ai.hybrid.commandcenter.ui.controls

import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.unit.dp
import ai.hybrid.commandcenter.ui.Cyber
import ai.hybrid.commandcenter.ui.HudShapes
import ai.hybrid.commandcenter.ui.glassKey
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/** Keep Material touch handling, ripple, enabled state and semantics on the tool screens. */
@Composable
internal fun OutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: ButtonColors = ButtonDefaults.outlinedButtonColors(),
    content: @Composable RowScope.() -> Unit
) {
    val shape = HudShapes.Control
    androidx.compose.material3.OutlinedButton(
        onClick = onClick,
        modifier = if (enabled) modifier.glassKey(shape, colors.contentColor) else modifier,
        enabled = enabled,
        shape = shape,
        colors = colors,
        border = if (enabled) null else BorderStroke(1.dp, Cyber.Line),
        content = content
    )
}

@Composable
internal fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit
) {
    val shape = HudShapes.Control
    androidx.compose.material3.Button(
        onClick = onClick,
        modifier = if (enabled) modifier.glassKey(shape, filled = true) else modifier,
        enabled = enabled,
        shape = shape,
        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, contentColor = Cyber.OnNeon),
        content = content
    )
}
