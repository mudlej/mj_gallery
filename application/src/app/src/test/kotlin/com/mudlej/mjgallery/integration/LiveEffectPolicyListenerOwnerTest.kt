package com.mudlej.mjgallery.integration

import com.mudlej.mjgallery.design.MjEffectMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LiveEffectPolicyListenerOwnerTest {
    @Test
    fun `high contrast listener refreshes immediately and is removed with its owner`() {
        val accessibilitySource = FakePolicyChangeSource()
        val highContrastSource = FakePolicyChangeSource()
        var inputs = LiveEffectPolicyInputs(
            platformSupported = true,
            hardwareAccelerated = true,
            powerSaveEnabled = false,
            highContrastEnabled = false,
            frameBudgetMet = true,
        )
        var presentation = resolveNavigationEffectPresentation(
            effectMode = MjEffectMode.LIVE,
            policy = inputs,
            sampleAvailable = true,
        )
        val owner = LiveEffectPolicyListenerOwner.attach(
            sources = listOf(accessibilitySource, highContrastSource),
        ) {
            presentation = resolveNavigationEffectPresentation(
                effectMode = MjEffectMode.LIVE,
                policy = inputs,
                sampleAvailable = true,
            )
        }

        assertEquals(1, accessibilitySource.subscribeCount)
        assertEquals(1, highContrastSource.subscribeCount)
        assertEquals(NavigationEffectPresentation.LIVE_SAMPLED, presentation)

        inputs = inputs.copy(highContrastEnabled = true)
        highContrastSource.emitChange()
        assertEquals(NavigationEffectPresentation.FROSTED, presentation)

        inputs = inputs.copy(highContrastEnabled = false, powerSaveEnabled = true)
        highContrastSource.emitChange()
        assertEquals(NavigationEffectPresentation.FROSTED, presentation)

        inputs = inputs.copy(powerSaveEnabled = false, frameBudgetMet = false)
        highContrastSource.emitChange()
        assertEquals(NavigationEffectPresentation.FROSTED, presentation)

        inputs = inputs.copy(frameBudgetMet = true, hardwareAccelerated = false)
        highContrastSource.emitChange()
        assertEquals(NavigationEffectPresentation.FROSTED, presentation)

        inputs = inputs.copy(hardwareAccelerated = true, platformSupported = false)
        highContrastSource.emitChange()
        assertEquals(NavigationEffectPresentation.FROSTED, presentation)

        inputs = inputs.copy(platformSupported = true)
        highContrastSource.emitChange()
        assertEquals(NavigationEffectPresentation.LIVE_SAMPLED, presentation)

        owner.close()
        owner.close()
        assertEquals(1, accessibilitySource.unsubscribeCount)
        assertEquals(1, highContrastSource.unsubscribeCount)

        inputs = inputs.copy(highContrastEnabled = true)
        highContrastSource.emitChange()
        assertEquals(NavigationEffectPresentation.LIVE_SAMPLED, presentation)
    }

    private class FakePolicyChangeSource : LiveEffectPolicyChangeSource {
        var subscribeCount = 0
            private set
        var unsubscribeCount = 0
            private set
        private var listener: (() -> Unit)? = null

        override fun subscribe(onChanged: () -> Unit): () -> Unit {
            check(listener == null)
            subscribeCount += 1
            listener = onChanged
            return {
                unsubscribeCount += 1
                listener = null
            }
        }

        fun emitChange() {
            listener?.invoke()
        }
    }
}
