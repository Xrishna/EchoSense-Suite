package com.echosense.suite.vision

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HandGeometryTest {

    @Test
    fun detectsOpenPalmAndPinchFrom21Landmarks() {
        // Construct upright open palm centered around (0.5, 0.5)
        val openPalm = MutableList(21) { 0.5f to 0.5f }
        openPalm[0] = 0.50f to 0.70f // wrist
        openPalm[4] = 0.32f to 0.52f // thumb tip spread out
        openPalm[5] = 0.42f to 0.48f
        openPalm[6] = 0.41f to 0.36f
        openPalm[8] = 0.40f to 0.24f // index tip extended
        openPalm[9] = 0.50f to 0.46f // middle MCP
        openPalm[10] = 0.50f to 0.34f
        openPalm[12] = 0.50f to 0.20f // middle tip extended
        openPalm[13] = 0.57f to 0.48f
        openPalm[14] = 0.58f to 0.36f
        openPalm[16] = 0.59f to 0.24f // ring tip extended
        openPalm[17] = 0.63f to 0.52f
        openPalm[18] = 0.65f to 0.42f
        openPalm[20] = 0.67f to 0.31f // pinky tip extended

        val palmPose = HandLandmarkGeometry.analyze(openPalm)!!
        assertThat(palmPose.isOpenPalm).isTrue()
        assertThat(palmPose.isPinching).isFalse()
        assertThat(palmPose.roiSuggestion.width).isAtLeast(0.18f)

        // Move thumb tip & index tip together to pinch
        val pinchHand = openPalm.toMutableList()
        pinchHand[4] = 0.42f to 0.35f
        pinchHand[8] = 0.43f to 0.36f
        val pinchPose = HandLandmarkGeometry.analyze(pinchHand)!!
        assertThat(pinchPose.isPinching).isTrue()
        assertThat(pinchPose.isOpenPalm).isFalse()
    }
}
