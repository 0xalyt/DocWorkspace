package com.docworkspace.app.core

enum class OnboardingStep { WELCOME, CONNECT, READY, DONE }

/**
 * First-run progress that survives the app being closed. The only rule that
 * matters: a returning user never sees the welcome page again, and someone who
 * already paired never sees onboarding at all.
 */
object OnboardingFlow {

    const val STEP_KEY = "onboarding_step"

    fun resume(stored: String?, hasHost: Boolean, introDone: Boolean): OnboardingStep {
        if (hasHost) return OnboardingStep.DONE
        return when (stored) {
            "connect" -> OnboardingStep.CONNECT
            "ready" -> OnboardingStep.CONNECT
            "done" -> OnboardingStep.CONNECT
            "welcome" -> OnboardingStep.WELCOME
            else -> if (introDone) OnboardingStep.CONNECT else OnboardingStep.WELCOME
        }
    }

    fun storedValue(step: OnboardingStep): String = when (step) {
        OnboardingStep.WELCOME -> "welcome"
        OnboardingStep.CONNECT -> "connect"
        OnboardingStep.READY -> "ready"
        OnboardingStep.DONE -> "done"
    }

    fun afterPairing(): OnboardingStep = OnboardingStep.READY

    fun finished(): OnboardingStep = OnboardingStep.DONE
}
