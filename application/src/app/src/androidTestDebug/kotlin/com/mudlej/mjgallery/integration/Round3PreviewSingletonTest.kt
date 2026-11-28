package com.mudlej.mjgallery.integration

import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.MainActivity
import com.mudlej.mjgallery.MjGalleryApplication
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.IdentityHashMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Round3PreviewSingletonTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)

    @Test
    fun rendererPrefetchLifecycleAndTrimControllerShareOneProcessImageLoader() {
        activity.scenario.onActivity { mainActivity ->
            val loaderType = Class.forName("coil3.ImageLoader")
            val cacheController = (mainActivity.application as MjGalleryApplication)
                .previewCacheController
            val owners = listOf(
                mainActivity.previewRenderer,
                mainActivity.previewPrefetchLifecycle,
                cacheController,
            )
            val loadersByOwner = owners.map { owner ->
                reachableInstances(owner, loaderType, maximumDepth = 5)
            }

            loadersByOwner.forEach { loaders -> assertEquals(1, loaders.size) }
            assertSame(loadersByOwner[0].single(), loadersByOwner[1].single())
            assertSame(loadersByOwner[0].single(), loadersByOwner[2].single())
        }
    }

    private fun reachableInstances(
        root: Any,
        targetType: Class<*>,
        maximumDepth: Int,
    ): List<Any> {
        val visited = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        val matches = mutableListOf<Any>()
        val pending = ArrayDeque<Pair<Any, Int>>().apply { add(root to 0) }
        while (pending.isNotEmpty()) {
            val (current, depth) = pending.removeFirst()
            if (!visited.add(current)) continue
            if (targetType.isInstance(current)) {
                matches += current
                continue
            }
            if (depth >= maximumDepth || current.javaClass.isTraversalLeaf()) continue
            current.javaClass.declaredFields
                .asSequence()
                .filterNot { field -> Modifier.isStatic(field.modifiers) || field.type.isPrimitive }
                .forEach { field ->
                    field.isAccessible = true
                    field.get(current)?.let { value -> pending.add(value to depth + 1) }
                }
        }
        return matches
    }

    private fun Class<*>.isTraversalLeaf(): Boolean =
        name.startsWith("android.") ||
            name.startsWith("java.") ||
            name.startsWith("kotlin.") ||
            name.startsWith("kotlinx.")
}
