package com.mudlej.mjgallery.media.edit

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.test.core.app.ActivityScenario
import com.mudlej.mjgallery.media.PreviewPresentationActivity

internal class ShownSession(session: VideoEditSession) : AutoCloseable {
    private val scenario = ActivityScenario.launch(PreviewPresentationActivity::class.java).apply {
        onActivity { activity -> activity.setContentView(ComposeView(activity).apply { setContent { session.Frame(Modifier.fillMaxSize()) } }) }
    }

    override fun close() = scenario.close()
}
