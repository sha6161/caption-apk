package com.ali.callcaptions

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

// Being an enabled accessibility service lets Android keep our mic open during calls.
class CallAccessService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
}
