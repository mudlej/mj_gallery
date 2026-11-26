package com.mudlej.mjgallery.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

data class MjChoice(val label: String, val selected: Boolean, val onClick: () -> Unit)

data class MjChoiceGroup(val title: String?, val choices: List<MjChoice>)

@Composable
fun MjChoiceMenu(
    glyph: MjIconGlyph,
    contentDescription: String,
    groups: List<MjChoiceGroup>,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        MjTopAppBarIconButton(glyph, contentDescription, onClick = { expanded = true })
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false },
            shape = MaterialTheme.shapes.extraLarge, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
            groups.forEachIndexed { index, group ->
                if (index > 0) HorizontalDivider(Modifier.padding(vertical = 4.dp))
                if (group.title != null) Text(
                    text = group.title,
                    style = MaterialTheme.typography.labelLargeEmphasized,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp).semantics { heading() },
                )
                group.choices.forEach { choice ->
                    DropdownMenuItem(
                        text = { Text(choice.label) },
                        leadingIcon = {
                            if (choice.selected) Icon(Icons.Rounded.Check, contentDescription = null)
                            else Spacer(Modifier.size(24.dp))
                        },
                        onClick = {
                            expanded = false
                            choice.onClick()
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp).clip(CircleShape)
                            .background(if (choice.selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                            .semantics {
                                role = Role.RadioButton
                                selected = choice.selected
                            },
                    )
                }
            }
        }
    }
}
