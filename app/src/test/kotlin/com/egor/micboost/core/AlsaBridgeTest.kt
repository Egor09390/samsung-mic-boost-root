package com.egor.micboost.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlsaBridgeTest {

    @Test
    fun `parses probe json and computes exact steps from TLV dB metadata`() {
        val json = """
            {
              "cards": [
                {
                  "card": 0,
                  "id": "exynos990",
                  "name": "Samsung Sound",
                  "totalControls": 350,
                  "controls": [
                    {
                      "numid": 42,
                      "name": "IN1L Digital Volume",
                      "candidate": true,
                      "min": 0,
                      "max": 191,
                      "step": 1,
                      "count": 1,
                      "values": [128],
                      "hasTlv": true,
                      "minDbX100": -6400,
                      "stepDbX100": 50,
                      "maxDbX100": 3150
                    },
                    {
                      "numid": 99,
                      "name": "Voice Call Gain",
                      "candidate": false,
                      "min": 0,
                      "max": 20,
                      "step": 1,
                      "count": 1,
                      "values": [10],
                      "hasTlv": false,
                      "minDbX100": 0,
                      "stepDbX100": 0,
                      "maxDbX100": 0
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val cards = AlsaBridge.parseProbeJson(json)
        assertEquals(1, cards.size)
        val plan = AlsaBridge.buildTargetPlan(
            cards = cards,
            boostDb = 10,
            xmlDictationControlHints = setOf("IN1L Digital Volume"),
            xmlCallExclusiveControls = setOf("Voice Call Gain"),
        )

        assertEquals(1, plan.size)
        assertEquals("IN1L Digital Volume", plan[0].control.name)
        assertEquals(listOf(128L), plan[0].originalValues)
        // +10 dB at 0.5 dB/step (stepDbX100 = 50) = +20 steps -> 148
        assertEquals(listOf(148L), plan[0].boostedValues)
        assertFalse(plan.any { it.control.name == "Voice Call Gain" })
    }

    @Test
    fun `falls back to candidate capture controls when XML hints are absent`() {
        val json = """
            {
              "cards": [
                {
                  "card": 0,
                  "id": "qcom",
                  "name": "Waipio",
                  "totalControls": 100,
                  "controls": [
                    {
                      "numid": 12,
                      "name": "TX DEC0 Volume",
                      "candidate": true,
                      "min": 0,
                      "max": 124,
                      "step": 1,
                      "count": 1,
                      "values": [84],
                      "hasTlv": true,
                      "minDbX100": -8400,
                      "stepDbX100": 100,
                      "maxDbX100": 4000
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val cards = AlsaBridge.parseProbeJson(json)
        val plan = AlsaBridge.buildTargetPlan(
            cards = cards,
            boostDb = 12,
            xmlDictationControlHints = emptySet(),
            xmlCallExclusiveControls = emptySet(),
        )
        assertEquals(1, plan.size)
        assertEquals(listOf(96L), plan[0].boostedValues)
        assertTrue(plan[0].sourceReason.contains("ALSA"))
    }
}
