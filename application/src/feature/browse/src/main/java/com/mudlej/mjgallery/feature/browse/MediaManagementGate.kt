package com.mudlej.mjgallery.feature.browse

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mudlej.mjgallery.design.MjLayoutBounds
import com.mudlej.mjgallery.design.asShape
import com.mudlej.mjgallery.design.MjShape
import androidx.compose.material3.Icon
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.background

@Composable
fun MediaManagementGate(
    model: MediaManagementViewModel,
    contentRegion: @Composable (widthDp: Float, heightDp: Float) -> MjLayoutBounds? = { _, _ -> null },
    content: @Composable () -> Unit,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val retained = rememberSaveableStateHolder()
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        model.refresh()
    }
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose { }
    }
    if (!state.required) {
        retained.SaveableStateProvider("content", content)
        return
    }
    Surface(Modifier.fillMaxSize().testTag("media-management-gate")) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
            val region = contentRegion(maxWidth.value, maxHeight.value)
            val regionModifier = if (region == null) Modifier.fillMaxSize().safeDrawingPadding()
            else Modifier.absoluteOffset(region.leftDp.dp, region.topDp.dp)
                .width(region.widthDp.dp).height(region.heightDp.dp)
            Box(regionModifier.padding(24.dp), contentAlignment = Alignment.Center) {
                Column(Modifier.widthIn(max = 480.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    Box(Modifier.size(132.dp), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(120.dp).background(MaterialTheme.colorScheme.primaryContainer, MjShape.COOKIE9.asShape()))
                        Box(Modifier.align(Alignment.TopEnd).size(44.dp)
                            .background(MaterialTheme.colorScheme.tertiaryContainer, MjShape.FLOWER.asShape()))
                        Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(52.dp),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    Text(stringResource(R.string.browse_management_title),
                        style = MaterialTheme.typography.headlineMediumEmphasized, modifier = Modifier.semantics { heading() })
                    Text(stringResource(R.string.browse_management_message), style = MaterialTheme.typography.bodyLarge)
                    if (state.settingsUnavailable) Text(stringResource(R.string.browse_management_unavailable),
                        color = MaterialTheme.colorScheme.error)
                    Button(enabled = !state.openingSettings, shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.heightIn(min = 56.dp),
                        contentPadding = ButtonDefaults.contentPaddingFor(56.dp), onClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && model.beginRequest()) {
                            try {
                                launcher.launch(Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA,
                                    Uri.fromParts("package", context.packageName, null)))
                            } catch (_: ActivityNotFoundException) { model.launchFailed() }
                            catch (_: SecurityException) { model.launchFailed() }
                        }
                    }) { Text(stringResource(R.string.browse_management_allow), style = MaterialTheme.typography.titleMedium) }
                }
            }
        }
    }
}
