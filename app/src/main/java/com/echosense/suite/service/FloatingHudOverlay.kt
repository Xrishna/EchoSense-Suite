package com.echosense.suite.service

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.echosense.suite.gesture.ClutchPhase

class FloatingHudOverlay(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var container: LinearLayout? = null
    private var dotView: View? = null
    private var labelView: TextView? = null
    private var subView: TextView? = null
    private var isAttached = false

    fun show(label: String, detail: String = "", phase: ClutchPhase = ClutchPhase.AWAKE) {
        if (!Settings.canDrawOverlays(context)) return
        mainHandler.post {
            ensureViews()
            val accent = accentColorFor(phase, label)
            (dotView?.background as? GradientDrawable)?.setColor(accent)
            (container?.background as? GradientDrawable)?.setStroke(dp(1), blendBorder(accent))

            labelView?.text = label
            if (detail.isBlank()) {
                subView?.visibility = View.GONE
            } else {
                subView?.visibility = View.VISIBLE
                subView?.text = detail
            }

            if (!isAttached) {
                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    y = dp(32)
                }
                runCatching {
                    windowManager.addView(container, params)
                    isAttached = true
                }
            } else {
                container?.visibility = View.VISIBLE
            }
        }
    }

    fun hide() {
        mainHandler.post {
            if (isAttached && container != null) {
                runCatching { windowManager.removeViewImmediate(container) }
                isAttached = false
            }
        }
    }

    fun destroy() {
        hide()
        mainHandler.post {
            container = null
            dotView = null
            labelView = null
            subView = null
        }
    }

    private fun ensureViews() {
        if (container != null) return

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(24).toFloat()
            setColor(0xE018181B.toInt())
            setStroke(dp(1), 0x8022D3EE.toInt())
        }

        val dotDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xFF22D3EE.toInt())
        }

        val dot = View(context).apply {
            background = dotDrawable
            layoutParams = LinearLayout.LayoutParams(dp(9), dp(9)).apply {
                marginEnd = dp(10)
            }
        }

        val primaryText = TextView(context).apply {
            setTextColor(0xFFFAFAFA.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.04f
        }

        val secondaryText = TextView(context).apply {
            setTextColor(0xFFA1A1AA.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.SANS_SERIF
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = dp(10)
            }
            visibility = View.GONE
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = bg
            elevation = dp(10).toFloat()
            setPadding(dp(16), dp(9), dp(16), dp(9))
            addView(dot)
            addView(primaryText)
            addView(secondaryText)
        }

        container = root
        dotView = dot
        labelView = primaryText
        subView = secondaryText
    }

    private fun accentColorFor(phase: ClutchPhase, label: String): Int = when {
        label.contains("PAUSED", ignoreCase = true) || label.contains("SILENCED", ignoreCase = true) ->
            0xFFFB7185.toInt() // Rose
        phase == ClutchPhase.ARMING -> 0xFFFBBF24.toInt() // Amber
        phase == ClutchPhase.SCRUBBING || label.startsWith("SCRUB") -> 0xFFFBBF24.toInt()
        label.startsWith("VOL") || label.startsWith("BRT") || label.contains("PLAY") ->
            0xFF34D399.toInt() // Emerald
        else -> 0xFF22D3EE.toInt() // Cyan
    }

    private fun blendBorder(accent: Int): Int {
        val r = Color.red(accent)
        val g = Color.green(accent)
        val b = Color.blue(accent)
        return Color.argb(140, r, g, b)
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics,
        ).toInt()
}
