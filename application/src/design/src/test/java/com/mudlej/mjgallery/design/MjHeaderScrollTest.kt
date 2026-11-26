package com.mudlej.mjgallery.design

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MjHeaderScrollTest {
    private val titlePx = 100f
    private val blockHeight = 200f

    @Test
    fun `onPreScroll takes at most heightPx on an upward drag`() {
        val scroll = MjHeaderScroll(titlePx).also { it.resize(blockHeight) }
        scroll.bind { true }
        val used = scroll.onPreScroll(Offset(0f, -300f), NestedScrollSource.Drag)
        assertEquals(-blockHeight, used.y, 0.01f)
        assertEquals(blockHeight, scroll.collapsedPx, 0.01f)
    }

    @Test
    fun `onPreScroll takes nothing on a downward drag`() {
        val scroll = MjHeaderScroll(titlePx).also { it.resize(blockHeight) }
        scroll.bind { true }
        val used = scroll.onPreScroll(Offset(0f, 50f), NestedScrollSource.Drag)
        assertEquals(0f, used.y, 0.01f)
        assertEquals(0f, scroll.collapsedPx, 0.01f)
    }

    @Test
    fun `onPreScroll takes nothing while body is away from its top`() {
        val scroll = MjHeaderScroll(titlePx).also { it.resize(blockHeight) }
        scroll.bind { false }
        val used = scroll.onPreScroll(Offset(0f, -50f), NestedScrollSource.Drag)
        assertEquals(0f, used.y, 0.01f)
    }

    @Test
    fun `collapsedPx equals heightPx while body is away from its top`() {
        val scroll = MjHeaderScroll(titlePx).also { it.resize(blockHeight) }
        scroll.bind { false }
        scroll.onPreScroll(Offset(0f, -30f), NestedScrollSource.Drag)
        assertEquals(blockHeight, scroll.collapsedPx, 0.01f)

       
        scroll.bind { true }
        scroll.onPreScroll(Offset(0f, -50f), NestedScrollSource.Drag)
        assertEquals(50f, scroll.collapsedPx, 0.01f)
        scroll.bind { false }
        assertEquals(blockHeight, scroll.collapsedPx, 0.01f)
    }

    @Test
    fun `onPostScroll gives header back on a downward drag`() {
        val scroll = MjHeaderScroll(titlePx).also { it.resize(blockHeight) }
        scroll.bind { true }
        scroll.onPreScroll(Offset(0f, -80f), NestedScrollSource.Drag)
        val returned = scroll.onPostScroll(Offset(0f, 0f), Offset(0f, 40f), NestedScrollSource.Drag)
        assertEquals(40f, returned.y, 0.01f)
        assertEquals(40f, scroll.collapsedPx, 0.01f)
    }

    @Test
    fun `onPostScroll returns no more than was taken`() {
        val scroll = MjHeaderScroll(titlePx).also { it.resize(blockHeight) }
        scroll.bind { true }
        scroll.onPreScroll(Offset(0f, -30f), NestedScrollSource.Drag)
        val returned = scroll.onPostScroll(Offset(0f, 0f), Offset(0f, 100f), NestedScrollSource.Drag)
        assertEquals(30f, returned.y, 0.01f)
        assertEquals(0f, scroll.collapsedPx, 0.01f)
    }

    @Test
    fun `resize clamps taken and never goes below title height`() {
        val scroll = MjHeaderScroll(titlePx).also { it.resize(titlePx) }
        assertEquals(titlePx, scroll.heightPx, 0.01f)

        scroll.resize(titlePx / 2f)
        assertTrue(scroll.heightPx >= titlePx, "height must not go below title height")

        scroll.bind { true }
        scroll.onPreScroll(Offset(0f, -titlePx), NestedScrollSource.Drag)
        scroll.resize(titlePx * 3f)
        assertEquals(titlePx * 3f, scroll.heightPx, 0.01f)
        assertEquals(titlePx, scroll.collapsedPx, 0.01f)
    }

    @Test
    fun `settle atTop false hides header`() = runBlocking {
        val scroll = MjHeaderScroll(titlePx).also { it.resize(blockHeight) }
        scroll.bind { true }
        assertEquals(0f, scroll.collapsedPx, 0.01f)
        scroll.settle(atTop = false, scrollable = true)
        assertEquals(blockHeight, scroll.collapsedPx, 0.01f)
    }

    @Test
    fun `settle atTop true scrollable false keeps dragged amount`() = runBlocking {
        val scroll = MjHeaderScroll(titlePx).also { it.resize(blockHeight) }
        scroll.bind { true }
        scroll.onPreScroll(Offset(0f, -60f), NestedScrollSource.Drag)
        scroll.settle(atTop = true, scrollable = false)
        assertEquals(60f, scroll.collapsedPx, 0.01f)
    }

    @Test
    fun `unbind after hidden header shows it again`() {
        val scroll = MjHeaderScroll(titlePx).also { it.resize(blockHeight) }
        scroll.bind { true }
        scroll.onPreScroll(Offset(0f, -blockHeight), NestedScrollSource.Drag)
        assertEquals(blockHeight, scroll.collapsedPx, 0.01f)
        scroll.unbind()
        assertEquals(0f, scroll.collapsedPx, 0.01f)
    }
}
