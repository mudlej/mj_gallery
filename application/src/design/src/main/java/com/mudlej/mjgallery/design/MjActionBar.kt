package com.mudlej.mjgallery.design

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

data class MjBarAction(
    val glyph: MjIconGlyph,
    val label: String,
    val enabled: Boolean = true,
    val destructive: Boolean = false,
    val testTag: String? = null,
    val onClick: () -> Unit,
)

@Stable
class MjActionBarObstruction {
    internal class Token

    private val heights = mutableMapOf<Token, Int>()

    var heightPx by mutableIntStateOf(0)
        private set

    internal fun registerBar(token: Token) {
        if (token !in heights) heights[token] = 0
    }

    internal fun updateBar(token: Token, height: Int) {
        if (heights[token] != height) {
            heights[token] = height
            publishHeight()
        }
    }

    internal fun unregisterBar(token: Token) {
        if (heights.remove(token) != null) publishHeight()
    }

    private fun publishHeight() {
        heightPx = heights.values.maxOrNull() ?: 0
    }
}

val LocalMjActionBarObstruction = staticCompositionLocalOf { MjActionBarObstruction() }

@Composable
fun MjActionBar(actions: List<MjBarAction>, modifier: Modifier = Modifier) {
    val obstruction = LocalMjActionBarObstruction.current
    val token = remember(obstruction) { MjActionBarObstruction.Token() }
    DisposableEffect(obstruction, token) {
        obstruction.registerBar(token)
        onDispose { obstruction.unregisterBar(token) }
    }
    Surface(
        modifier.fillMaxWidth().onSizeChanged { obstruction.updateBar(token, it.height) }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Row(Modifier.padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            actions.forEach { action ->
                val base = if (action.destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                val color = if (action.enabled) base else base.copy(alpha = 0.38f)
                Column(
                    Modifier.weight(1f).heightIn(min = 56.dp).clip(MaterialTheme.shapes.large)
                        .then(action.testTag?.let { Modifier.testTag(it) } ?: Modifier)
                        .clickable(enabled = action.enabled, role = Role.Button, onClick = action.onClick)
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                ) {
                    MjIcon(action.glyph, color)
                    Text(action.label, color = color, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                }
            }
        }
    }
}
