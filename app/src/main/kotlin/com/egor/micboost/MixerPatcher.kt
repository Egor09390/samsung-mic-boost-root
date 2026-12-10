package com.egor.micboost

import kotlin.math.min
import kotlin.math.roundToInt

data class ControlChange(
    val pathName: String,
    val ctlName: String,
    val oldValue: Int,
    val newValue: Int,
)

data class PatchOutcome(
    val patchedXml: String,
    val changes: List<ControlChange>,
    val matchedPaths: Set<String>,
)

object MixerPatcher {
    private val PATH_OPEN_REGEX = Regex("<path\\s+[^>]*name\\s*=\\s*\"([^\"]+)\"[^>]*>")
    private val PATH_CLOSE_REGEX = Regex("</path>")
    private val SELF_CLOSING_PATH_REGEX = Regex("<path\\s+[^>]*/>")
    private val CTL_REGEX = Regex(
        "(<ctl\\s+[^>]*name\\s*=\\s*\")([^\"]+)(\"[^>]*value\\s*=\\s*\")(-?\\d+)(\"[^>]*/>)"
    )
    private val CTL_REV_REGEX = Regex(
        "(<ctl\\s+[^>]*value\\s*=\\s*\")(-?\\d+)(\"[^>]*name\\s*=\\s*\")([^\"]+)(\"[^>]*/>)"
    )

    private val FORBIDDEN_PATH_TOKENS = listOf(
        "call", "incall", "voice-call", "voip", "comm", "communication",
        "bt-", "bluetooth", "sco", "headset", "headphone", "earpiece",
        "ear-", "rcv", "receiver", "speaker-", "spk", "playback",
        "hdmi", "usb", "a2dp", "fm-", "loopback", "sidetone", "telephony",
        "dual-mic-call", "nb-", "wb-", "swb-", "fb-", "tty"
    )

    private val DICTATION_PATH_TOKENS = listOf(
        "voice-rec", "voicerec", "voice_rec",
        "recognition", "bixby", "hotword", "sva", "soundtrigger",
        "media-mic", "media-main-mic", "media-sub-mic", "media-2mic", "media-3mic",
        "rec-mic", "rec-main-mic", "rec-sub-mic", "rec-2mic", "recording",
        "camcorder", "interview", "dictation", "asr"
    )

    private val GENERAL_MIC_PATH_TOKENS = listOf(
        "handset-mic", "handset-dmic", "handset-tmic", "handset-qmic",
        "main-mic", "sub-mic", "dmic", "amic", "adc", "mic"
    )

    private val FORBIDDEN_CTL_TOKENS = listOf(
        "switch", "mux", "select", "mode", "enable", "route", "filter", "hpf",
        "clock", "rate", "slot", "format", "rx", "spk", "ear", "rcv",
        "headphone", "hp ", "out", "playback", "sidetone", "comp", "delay",
        "ramp", "threshold", "hold", "attack", "release", "biquad", "eq"
    )

    private val GAIN_CTL_TOKENS = listOf(
        "volume", "gain", "boost", "amp"
    )

    private fun isPathEligible(pathName: String, includeGeneralMic: Boolean): Boolean {
        val p = pathName.lowercase()
        if (FORBIDDEN_PATH_TOKENS.any { p.contains(it) }) return false
        if (DICTATION_PATH_TOKENS.any { p.contains(it) }) return true
        if (includeGeneralMic && GENERAL_MIC_PATH_TOKENS.any { p.contains(it) }) {
            if (!p.contains("out") && !p.contains("play") && !p.contains("ring")) {
                return true
            }
        }
        return false
    }

    private fun isGainControl(ctlName: String): Boolean {
        val c = ctlName.lowercase()
        if (FORBIDDEN_CTL_TOKENS.any { c.contains(it) }) return false
        return GAIN_CTL_TOKENS.any { c.contains(it) }
    }

    private fun computeBoostedValue(ctlName: String, oldVal: Int, boostDb: Int): Int {
        if (boostDb <= 0 || oldVal <= 0) return oldVal
        val c = ctlName.lowercase()
        return when {
            c.contains("digital") || oldVal in 125..191 -> min(oldVal + boostDb * 2, 191)
            c.contains("dec") || oldVal in 46..124 -> min(oldVal + boostDb, 124)
            c.contains("adc") && oldVal <= 20 -> min(oldVal + (boostDb * 0.6f).roundToInt(), 20)
            oldVal in 1..31 -> min(oldVal + (boostDb * 0.7f).roundToInt(), 31)
            else -> min(oldVal + boostDb, 255)
        }
    }

    fun patch(xml: String, boostDb: Int, includeGeneralMic: Boolean): PatchOutcome {
        val changes = mutableListOf<ControlChange>()
        val matchedPaths = linkedSetOf<String>()
        val sb = StringBuilder(xml.length + 1024)

        var currentPath: String? = null
        var pathEligible = false

        val lines = xml.split("\n")
        for (i in lines.indices) {
            var line = lines[i]
            val trimmed = line.trim()

            if (!SELF_CLOSING_PATH_REGEX.containsMatchIn(trimmed)) {
                val openMatch = PATH_OPEN_REGEX.find(trimmed)
                if (openMatch != null) {
                    currentPath = openMatch.groupValues[1]
                    pathEligible = isPathEligible(currentPath, includeGeneralMic)
                }
            }

            if (pathEligible && currentPath != null && boostDb > 0 && trimmed.contains("<ctl")) {
                var replaced = false
                line = CTL_REGEX.replace(line) { m ->
                    val ctlName = m.groupValues[2]
                    val oldVal = m.groupValues[4].toIntOrNull()
                    if (oldVal != null && isGainControl(ctlName)) {
                        val newVal = computeBoostedValue(ctlName, oldVal, boostDb)
                        if (newVal != oldVal) {
                            replaced = true
                            matchedPaths += currentPath!!
                            changes += ControlChange(currentPath!!, ctlName, oldVal, newVal)
                            "${m.groupValues[1]}$ctlName${m.groupValues[3]}$newVal${m.groupValues[5]}"
                        } else m.value
                    } else m.value
                }
                if (!replaced) {
                    line = CTL_REV_REGEX.replace(line) { m ->
                        val oldVal = m.groupValues[2].toIntOrNull()
                        val ctlName = m.groupValues[4]
                        if (oldVal != null && isGainControl(ctlName)) {
                            val newVal = computeBoostedValue(ctlName, oldVal, boostDb)
                            if (newVal != oldVal) {
                                matchedPaths += currentPath!!
                                changes += ControlChange(currentPath!!, ctlName, oldVal, newVal)
                                "${m.groupValues[1]}$newVal${m.groupValues[3]}$ctlName${m.groupValues[5]}"
                            } else m.value
                        } else m.value
                    }
                }
            }

            if (PATH_CLOSE_REGEX.containsMatchIn(trimmed)) {
                currentPath = null
                pathEligible = false
            }

            sb.append(line)
            if (i < lines.lastIndex) sb.append('\n')
        }

        return PatchOutcome(sb.toString(), changes, matchedPaths)
    }
}
