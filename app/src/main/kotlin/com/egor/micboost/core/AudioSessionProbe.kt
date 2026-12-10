package com.egor.micboost.core

import android.content.Context
import android.media.AudioManager
import android.media.MediaRecorder
import com.egor.micboost.model.AudioSessionSnapshot
import com.egor.micboost.model.CuratedPackages

object AudioSessionProbe {
    private val TOP_ACTIVITY_REGEX = Regex(
        "(?:mResumedActivity|topResumedActivity|ResumedActivity).*?([A-Za-z0-9._]+)/[A-Za-z0-9._$]+"
    )
    private val RECORD_TRACK_PKG_REGEX = Regex(
        "(?:package(?:Name)?|pkg|pack|clientPackage)\\s*[=:]\\s*([A-Za-z0-9._]+)"
    )
    private val UID_REGEX = Regex("uid\\s*[=:(]\\s*(\\d+)")

    fun isCallMode(audioManager: AudioManager): Pair<Boolean, String?> {
        when (audioManager.mode) {
            AudioManager.MODE_IN_CALL -> return true to "AudioManager: MODE_IN_CALL"
            AudioManager.MODE_IN_COMMUNICATION -> return true to "AudioManager: MODE_IN_COMMUNICATION"
            AudioManager.MODE_RINGTONE -> return true to "AudioManager: MODE_RINGTONE"
        }
        val activeConfigs = runCatching { audioManager.activeRecordingConfigurations }.getOrDefault(emptyList())
        val hasVoiceComm = activeConfigs.any { cfg ->
            cfg.clientAudioSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION
        }
        if (hasVoiceComm) {
            return true to "Активна запись VOICE_COMMUNICATION"
        }
        return false to null
    }

    fun hasAnyActiveRecording(audioManager: AudioManager): Boolean {
        return runCatching { audioManager.activeRecordingConfigurations.isNotEmpty() }.getOrDefault(false)
    }

    fun parseForegroundPackage(dumpsysActivityOutput: String): String? {
        for (line in dumpsysActivityOutput.lineSequence()) {
            val match = TOP_ACTIVITY_REGEX.find(line)
            if (match != null) {
                return match.groupValues[1]
            }
        }
        return null
    }

    fun parseActiveRecordingOutput(
        dumpsysAudioOutput: String,
        uidToPackages: (Int) -> List<String>,
    ): Pair<Set<String>, Boolean> {
        val packages = linkedSetOf<String>()
        var hasVoiceComm = false

        for (rawLine in dumpsysAudioOutput.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.contains("release", ignoreCase = true) ||
                line.contains("stop", ignoreCase = true) ||
                line.contains("inactive", ignoreCase = true)
            ) {
                continue
            }

            val looksLikeActiveRecord = line.contains("active", ignoreCase = true) ||
                line.contains("RecordThread", ignoreCase = true) ||
                line.contains("rec start", ignoreCase = true) ||
                line.contains("rec update", ignoreCase = true) ||
                (line.contains("uid:", ignoreCase = true) && line.contains("src:", ignoreCase = true))

            if (!looksLikeActiveRecord) continue

            if (line.contains("VOICE_COMMUNICATION", ignoreCase = true) ||
                line.contains("VOICE_CALL", ignoreCase = true) ||
                line.contains("src:7", ignoreCase = true) ||
                line.contains("source=7", ignoreCase = true)
            ) {
                hasVoiceComm = true
            }

            RECORD_TRACK_PKG_REGEX.find(line)?.let { m ->
                packages += m.groupValues[1]
            }
            UID_REGEX.find(line)?.let { m ->
                val uid = m.groupValues[1].toIntOrNull()
                if (uid != null && uid >= 10000) {
                    packages += uidToPackages(uid)
                }
            }
        }
        return packages to hasVoiceComm
    }

    fun probeSnapshot(context: Context, session: PersistentRootSession): AudioSessionSnapshot {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val (modeCall, modeReason) = isCallMode(audioManager)
        if (modeCall) {
            return AudioSessionSnapshot(
                inCallMode = true,
                callReason = modeReason,
                foregroundPackage = null,
                recordingPackages = emptySet(),
                hasVoiceCommunicationTrack = true,
            )
        }

        val pm = context.packageManager
        val shellOut = session.exec(
            """
            dumpsys activity activities 2>/dev/null | grep -E 'mResumedActivity|topResumedActivity|ResumedActivity' | head -n 5
            echo "---AUDIO---"
            dumpsys media.audio_flinger 2>/dev/null | grep -A 8 -E 'RecordThread|Active tracks' | head -n 45
            """.trimIndent()
        )
        val parts = shellOut.stdout.split("---AUDIO---", limit = 2)
        val actPart = parts.getOrElse(0) { "" }
        val audioPart = parts.getOrElse(1) { "" }

        val fgPkg = parseForegroundPackage(actPart)
        val (recPkgs, hasVoiceComm) = parseActiveRecordingOutput(audioPart) { uid ->
            pm.getPackagesForUid(uid)?.toList().orEmpty()
        }

        val dialerActive = (fgPkg != null && fgPkg in CuratedPackages.DIALER_PACKAGES) ||
            recPkgs.any { it in CuratedPackages.DIALER_PACKAGES }
        val inCall = hasVoiceComm || dialerActive
        val reason = when {
            dialerActive -> "Активно приложение звонков"
            hasVoiceComm -> "Активен голосовой звонок (VOICE_COMMUNICATION)"
            else -> null
        }

        return AudioSessionSnapshot(
            inCallMode = inCall,
            callReason = reason,
            foregroundPackage = fgPkg,
            recordingPackages = recPkgs,
            hasVoiceCommunicationTrack = hasVoiceComm,
        )
    }
}
