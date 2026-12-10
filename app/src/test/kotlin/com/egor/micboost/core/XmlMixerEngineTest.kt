package com.egor.micboost.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XmlMixerEngineTest {

    @Test
    fun `isolates shared main-mic subpath so voice-call stays untouched while voice-rec-mic is boosted`() {
        val sampleQualcommXml = """
            <?xml version="1.0" encoding="ISO-8859-1"?>
            <mixer>
                <path name="main-mic">
                    <ctl name="ADC1 Volume" value="12" />
                    <ctl name="DEC1 Volume" value="84" />
                </path>
                <path name="voice-call">
                    <path name="main-mic" />
                    <ctl name="RX1 Digital Volume" value="84" />
                </path>
                <path name="voice-rec-mic">
                    <path name="main-mic" />
                </path>
            </mixer>
        """.trimIndent()

        val outcome = XmlMixerEngine.patchXml(
            xml = sampleQualcommXml,
            boostDb = 10,
            includeGeneralMic = false,
            protectSharedPaths = true,
        )

        assertTrue(outcome.matchedPaths.contains("voice-rec-mic"))
        assertFalse(outcome.matchedPaths.contains("main-mic"))
        assertFalse(outcome.matchedPaths.contains("voice-call"))
        assertTrue(outcome.changes.any { it.pathName == "voice-rec-mic" && it.ctlName == "DEC1 Volume" && it.isolatedFromCall })

        // Verify main-mic remains at stock 12 and 84 inside the serialized XML
        val parsedBack = outcome.patchedXml
        assertTrue(parsedBack.contains("voice-rec-mic"))
        assertTrue(Regex("""<path name="main-mic">\s*<ctl name="ADC1 Volume" value="12"/>\s*<ctl name="DEC1 Volume" value="84"/>""").containsMatchIn(parsedBack.replace("\r\n", "\n")))
    }

    @Test
    fun `matches Samsung Exynos gain-record-mic and ignores gain-communication-handset`() {
        val exynosXml = """
            <mixer>
                <path name="gain-communication-handset">
                    <ctl name="IN1L Digital Volume" value="128" />
                </path>
                <path name="gain-record-mic">
                    <ctl name="IN1L Digital Volume" value="128" />
                </path>
                <path name="gain-recognition-mic">
                    <ctl name="IN1L Digital Volume" value="132" />
                </path>
            </mixer>
        """.trimIndent()

        val outcome = XmlMixerEngine.patchXml(
            xml = exynosXml,
            boostDb = 10,
            includeGeneralMic = false,
            protectSharedPaths = true,
        )

        assertEquals(setOf("gain-record-mic", "gain-recognition-mic"), outcome.matchedPaths)
        assertEquals(2, outcome.changes.size)
        assertEquals(148, outcome.changes[0].newValue)
        assertEquals(152, outcome.changes[1].newValue)
        assertTrue(outcome.patchedXml.contains("gain-communication-handset"))
    }

    @Test
    fun `never silently enables general mic fallback when includeGeneralMic is false`() {
        val onlyGeneralXml = """
            <mixer>
                <path name="handset-mic">
                    <ctl name="DEC1 Volume" value="84" />
                </path>
                <path name="voice-call">
                    <path name="handset-mic" />
                </path>
            </mixer>
        """.trimIndent()

        val outcome = XmlMixerEngine.patchXml(
            xml = onlyGeneralXml,
            boostDb = 10,
            includeGeneralMic = false,
            protectSharedPaths = true,
        )

        assertTrue(outcome.changes.isEmpty())
        assertTrue(outcome.availableMicPaths.contains("handset-mic"))
    }
}
