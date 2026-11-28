package com.echosense.suite.android16

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Rich tactile feedback mapped to sonar reflector lock-on, calibration completion,
 * and near-field acoustic alerts.
 */
object HapticSonarFeedback {

    private fun getVibrator(context: Context): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    fun pulseClick(context: Context) {
        val v = getVibrator(context) ?: return
        if (!v.hasVibrator()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
        } else {
            v.vibrate(VibrationEffect.createOneShot(18L, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    fun pulseCalibrationComplete(context: Context) {
        val v = getVibrator(context) ?: return
        if (!v.hasVibrator()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val supported = v.arePrimitivesSupported(
                VibrationEffect.Composition.PRIMITIVE_QUICK_RISE,
                VibrationEffect.Composition.PRIMITIVE_CLICK,
            )
            if (supported.all { it }) {
                val comp = VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE, 0.7f)
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 1.0f, 35)
                    .compose()
                v.vibrate(comp)
                return
            }
        }
        v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 22, 40, 28), -1))
    }

    fun pulseProximityTick(context: Context, closeness01: Float) {
        val v = getVibrator(context) ?: return
        if (!v.hasVibrator()) return
        val amp = (60 + closeness01.coerceIn(0f, 1f) * 185f).toInt().coerceIn(1, 255)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            v.arePrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_LOW_TICK).firstOrNull() == true
        ) {
            val comp = VibrationEffect.startComposition()
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, (amp / 255f).coerceIn(0.2f, 1f))
                .compose()
            v.vibrate(comp)
        } else {
            v.vibrate(VibrationEffect.createOneShot(12L, amp))
        }
    }
}
