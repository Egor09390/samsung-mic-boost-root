package com.egor.micboost.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSessionProbeTest {

    @Test
    fun `extracts foreground package from dumpsys activity activities`() {
        val sample = """
            mResumedActivity: ActivityRecord{a1b2c3 u0 com.openai.chatgpt/.MainActivity t123}
        """.trimIndent()
        assertEquals("com.openai.chatgpt", AudioSessionProbe.parseForegroundPackage(sample))
    }

    @Test
    fun `ignores released historical lines and detects active recording uid and voice comm`() {
        val sample = """
            12-10 12:00:01:000 rec release uid:10300 session:11 src:MIC pack:com.whatsapp
            RecordThread 0xb400007a active track uid:10250 src:VOICE_RECOGNITION pkg:com.openai.chatgpt
        """.trimIndent()

        val (pkgs, hasVoiceComm) = AudioSessionProbe.parseActiveRecordingOutput(sample) { emptyList() }
        assertEquals(setOf("com.openai.chatgpt"), pkgs)
        assertFalse(hasVoiceComm)

        val callSample = """
            RecordThread 0xb400007a active track uid:1000 src:VOICE_COMMUNICATION pkg:com.samsung.android.incallui
        """.trimIndent()
        val (_, callComm) = AudioSessionProbe.parseActiveRecordingOutput(callSample) { emptyList() }
        assertTrue(callComm)
    }
}
