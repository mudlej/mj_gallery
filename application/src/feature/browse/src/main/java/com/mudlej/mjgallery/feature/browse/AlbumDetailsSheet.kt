package com.mudlej.mjgallery.feature.browse

import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.Icons
import android.provider.MediaStore
import android.text.format.Formatter
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mudlej.mjgallery.design.MjDetail
import com.mudlej.mjgallery.design.MjDetailsSection
import com.mudlej.mjgallery.design.MjDetailsSheet
import java.text.NumberFormat

@Composable
fun AlbumDetailsSheet(model: AlbumDetailsViewModel) {
    val state by model.state.collectAsStateWithLifecycle()
    val shown = state as? AlbumDetailsState.Shown ?: return
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val integers = NumberFormat.getIntegerInstance(locale)
    val dates = rememberDetailsDateFormat()
    val album = shown.album
    val storage = when (shown) {
        is AlbumDetailsState.Ready -> shown.storage
        is AlbumDetailsState.Failed -> shown.storage
        is AlbumDetailsState.Loading -> null
    }
    val primary = album.volumeName == MediaStore.VOLUME_EXTERNAL_PRIMARY
    val internalStorage = stringResource(R.string.browse_details_storage_internal)
    val fallbackStorage = stringResource(R.string.browse_album_volume_external)
    MjDetailsSheet(shown.title, onDismiss = model::dismiss) {
        if (shown is AlbumDetailsState.Loading) {
            val loading = stringResource(R.string.browse_details_loading)
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp)
                .semantics { contentDescription = loading })
        }
        if (shown is AlbumDetailsState.Failed) Text(stringResource(R.string.browse_album_details_unavailable),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite })
        MjDetailsSection(stringResource(R.string.browse_album_details_section_album), icon = Icons.Rounded.Folder, rows = listOf(
            MjDetail(stringResource(R.string.browse_details_folder), folderText(album.relativePath), ltr = true),
            MjDetail(stringResource(R.string.browse_details_storage),
                if (primary) internalStorage else if (shown is AlbumDetailsState.Loading) null else storage ?: fallbackStorage),
        ))
        val details = (shown as? AlbumDetailsState.Ready)?.details ?: return@MjDetailsSheet
        val range = albumDateRange(details.oldestInstant, details.newestInstant, dates)
        MjDetailsSection(stringResource(R.string.browse_album_details_section_contents), icon = Icons.Rounded.PhotoLibrary, rows = listOf(
            MjDetail(stringResource(R.string.browse_album_details_items), integers.format(details.items)),
            MjDetail(stringResource(R.string.browse_album_details_photos), details.photos.takeIf { it > 0 }?.let(integers::format)),
            MjDetail(stringResource(R.string.browse_album_details_videos), details.videos.takeIf { it > 0 }?.let(integers::format)),
            MjDetail(stringResource(R.string.browse_album_details_total_size),
                details.totalBytes.takeIf { details.items > 0 }?.let { Formatter.formatFileSize(context, it) }),
            MjDetail(stringResource(R.string.browse_album_details_date_range), range?.let { (oldest, newest) ->
                if (newest == null) oldest else stringResource(R.string.browse_album_details_date_range_value, oldest, newest)
            }),
        ))
    }
}
