package com.echosense.suite.android16

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class Phase1UiLogicTest {

    @Test
    fun detectBlockedEdge_flagsFlushObstructionsAccurately() {
        assertThat(detectBlockedEdge(0.45f, 0.80f)).isEqualTo(BlockedEdgeSide.NONE)
        assertThat(detectBlockedEdge(0.09f, 0.90f)).isEqualTo(BlockedEdgeSide.LEFT)
        assertThat(detectBlockedEdge(0.85f, 0.11f)).isEqualTo(BlockedEdgeSide.RIGHT)
        assertThat(detectBlockedEdge(0.08f, 0.10f)).isEqualTo(BlockedEdgeSide.BOTH)
    }
}
