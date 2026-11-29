package com.mudlej.mjgallery.feature.settings

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource

@Composable
fun AboutRoute(
    appName: String,
    versionName: String,
    buildIdentifier: String,
    onBack: () -> Unit,
    onOpenLicenses: () -> Unit,
    onOpenDiagnostics: () -> Unit,
) {
    val context = LocalContext.current
    var linkFailure by rememberSaveable { mutableStateOf<AboutLink?>(null) }
    val copied = stringResource(R.string.settings_about_copied)
    val versionText = "$appName $versionName ($buildIdentifier)"
    AboutScreen(
        state = AboutState(appName, versionName, buildIdentifier, linkFailure),
        callbacks = AboutCallbacks(
            onBack = onBack,
            onOpenLicenses = onOpenLicenses,
            onOpenDiagnostics = onOpenDiagnostics,
            onOpenLink = { link ->
                linkFailure = if (context.open(link, subject = "$appName $versionName")) null else link
            },
            onCopyVersion = {
                context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText(appName, versionText))
                // Android 13+ shows its own copy confirmation.
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    Toast.makeText(context, copied, Toast.LENGTH_SHORT).show()
                }
            },
        ),
    )
}

internal fun aboutLinkIntent(link: AboutLink, subject: String): Intent =
    if (link == AboutLink.EMAIL) {
        Intent(Intent.ACTION_SENDTO, Uri.parse(link.address)).putExtra(Intent.EXTRA_SUBJECT, subject)
    } else {
        Intent(Intent.ACTION_VIEW, Uri.parse(link.address))
    }

private fun Context.open(link: AboutLink, subject: String): Boolean = try {
    findActivity().startActivity(aboutLinkIntent(link, subject))
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}
