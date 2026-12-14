package com.prompter.camera

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * Does nothing by itself. While it is switched on, Android lets this app keep hearing the
 * microphone (VOICE_RECOGNITION source) while another app, such as the camera, is recording.
 * It reads no screen content and performs no actions.
 */
class PrompterA11y : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
}
