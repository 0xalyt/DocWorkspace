package com.docworkspace.app

import com.docworkspace.app.core.OnboardingFlow
import com.docworkspace.app.core.OnboardingStep
import org.junit.Assert.assertEquals
import org.junit.Test

class OnboardingFlowTest {

    @Test
    fun firstLaunchStartsAtWelcome() {
        assertEquals(OnboardingStep.WELCOME, OnboardingFlow.resume(null, false, false))
    }

    @Test
    fun interruptedConnectResumesAtConnect() {
        assertEquals(OnboardingStep.CONNECT, OnboardingFlow.resume("connect", false, true))
    }

    @Test
    fun aPairedUserNeverSeesOnboarding() {
        assertEquals(OnboardingStep.DONE, OnboardingFlow.resume(null, true, false))
        assertEquals(OnboardingStep.DONE, OnboardingFlow.resume("welcome", true, false))
        assertEquals(OnboardingStep.DONE, OnboardingFlow.resume("ready", true, true))
    }

    @Test
    fun welcomeIsNotShownAgainAfterItWasLeft() {
        assertEquals(OnboardingStep.CONNECT, OnboardingFlow.resume(null, false, true))
        assertEquals(OnboardingStep.CONNECT, OnboardingFlow.resume("done", false, true))
    }

    @Test
    fun anInterruptedReadyStepReturnsToConnecting() {
        // The host is written only after a token is issued, so "ready" without a
        // host means pairing never completed. Do not show a false success page.
        assertEquals(OnboardingStep.CONNECT, OnboardingFlow.resume("ready", false, true))
    }

    @Test
    fun stepsRoundTripThroughStorage() {
        OnboardingStep.values().forEach { step ->
            val stored = OnboardingFlow.storedValue(step)
            if (step == OnboardingStep.READY) {
                assertEquals(OnboardingStep.CONNECT, OnboardingFlow.resume(stored, false, true))
            } else if (step == OnboardingStep.DONE) {
                assertEquals(OnboardingStep.DONE, OnboardingFlow.resume(stored, true, true))
            } else {
                assertEquals(step, OnboardingFlow.resume(stored, false, false))
            }
        }
    }
}
