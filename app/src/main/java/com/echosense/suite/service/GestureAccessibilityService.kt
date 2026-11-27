package com.echosense.suite.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class GestureAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: GestureAccessibilityService? = null
            private set

        private val _enabled = MutableStateFlow(false)
        val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _enabled.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Passive input dispatcher; no screen content scraping required.
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        _enabled.value = false
        super.onDestroy()
    }

    fun dispatchDoubleTapSeek(forward: Boolean): Boolean {
        val bounds = getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        val x = if (forward) bounds.width() * 0.78f else bounds.width() * 0.22f
        val y = bounds.height() * 0.50f

        val tap1 = Path().apply { moveTo(x, y) }
        val tap2 = Path().apply { moveTo(x, y) }

        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(tap1, 0L, 45L))
            .addStroke(GestureDescription.StrokeDescription(tap2, 95L, 45L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun dispatchHorizontalScroll(forward: Boolean): Boolean {
        val bounds = getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        val startX = if (forward) bounds.width() * 0.72f else bounds.width() * 0.28f
        val endX = if (forward) bounds.width() * 0.28f else bounds.width() * 0.72f
        val y = bounds.height() * 0.50f

        val swipe = Path().apply {
            moveTo(startX, y)
            lineTo(endX, y)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(swipe, 0L, 220L))
            .build()
        return dispatchGesture(gesture, null, null)
    }
}
