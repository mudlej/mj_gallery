package com.mudlej.mjgallery.feature.viewer

import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.ViewerFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ViewerStillState(val frame: ViewerFrame? = null, val ready: Boolean = false, val failed: Boolean = false)

internal class ViewerStillAdmission(private val images: PreviewLoader, private val scope: CoroutineScope) {
    private val mutableState = MutableStateFlow(ViewerStillState())
    val state = mutableState.asStateFlow()
    private var source: MediaTile? = null
    private var width = 1
    private var height = 1
    private var epoch = 0L
    private var work: Job? = null
    private var deadline: Job? = null
    private var attached = false
    private var terminalFailure = false

    fun begin(source: MediaTile, width: Int, height: Int, handoff: ViewerFrame? = null, alreadyPresented: Boolean = false) {
        suspendAdmission()
        attached = true
        terminalFailure = false
        this.source = source
        this.width = width
        this.height = height
        val retained = (state.value.frame?.takeIf { it.matches(source) }
            ?: handoff?.takeIf { it.matches(source) })
        mutableState.value = ViewerStillState(retained, ready = alreadyPresented && retained?.fits(width, height) == true)
        startDeadline()
    }

    fun confirm(current: MediaTile, available: Boolean) {
        if (!attached) return
        val selected = source ?: return
        if (selected.key != current.key || selected.generationModified != current.generationModified || selected.size != current.size) {
            begin(current, width, height)
        }
        if (!available) { fail(); return }
        if (terminalFailure) return
        val retained = state.value.frame?.takeIf { it.matches(current) }
        mutableState.value = state.value.copy(frame = retained, ready = state.value.ready && retained?.fits(width, height) == true,
            failed = false)
        if (state.value.ready) { deadline?.cancel(); return }
        if (work?.isActive == true) return
        if (deadline?.isActive != true) startDeadline()
        val frame = state.value.frame?.takeIf { it.matches(current) && it.fits(width, height) }
            ?: images.cached(current, width, height)?.takeIf { it.matches(current) && it.fits(width, height) }
        if (frame != null) {
            deadline?.cancel()
            mutableState.value = ViewerStillState(frame, ready = true)
            return
        }
        val generation = epoch
        work = scope.launch {
            val result = images.prepare(current, width, height).getOrNull()
            ensureActive()
            if (generation != epoch) return@launch
            if (result == null || !result.matches(current) || !result.fits(width, height)) fail()
            else {
                deadline?.cancel()
                mutableState.value = ViewerStillState(result, ready = true)
            }
        }
    }

    fun invalidateAuthority() {
        if (!attached) return
        epoch++
        work?.cancel()
        work = null
        mutableState.value = state.value.copy(ready = false, failed = true)
        if (!terminalFailure && deadline?.isActive != true) startDeadline()
    }

    private fun startDeadline() {
        deadline = scope.launch {
            delay(10_000)
            fail()
        }
    }

    private fun fail() {
        suspendAdmission()
        attached = true
        terminalFailure = true
        mutableState.value = state.value.copy(ready = false, failed = true)
    }

    fun suspendAdmission() {
        attached = false
        epoch++
        work?.cancel()
        deadline?.cancel()
        work = null
        deadline = null
        mutableState.value = state.value.copy(ready = false)
    }

    fun clear() { suspendAdmission(); source = null; mutableState.value = ViewerStillState() }
}
