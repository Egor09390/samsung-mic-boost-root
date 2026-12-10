package com.egor.micboost.core

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings

data class VoiceInputEnvironment(
    val defaultIme: String,
    val voiceRecognizer: String,
    val futoInstalled: Boolean,
    val whisperOrMultilingualDetected: Boolean,
    val installedAiApps: List<String>,
)

object VoiceInputHelper {
    fun inspect(context: Context): VoiceInputEnvironment {
        val resolver = context.contentResolver
        val ime = runCatching {
            Settings.Secure.getString(resolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        }.getOrNull().orEmpty()
        val recognizer = runCatching {
            Settings.Secure.getString(resolver, "voice_recognition_service")
        }.getOrNull().orEmpty()

        val pm = context.packageManager
        val futoVoice = isPackageInstalled(pm, "org.futo.voiceinput")
        val futoKb = isPackageInstalled(pm, "org.futo.inputmethod.latin")
        val wispr = isPackageInstalled(pm, "com.wispr.flow")

        val installedAi = listOf(
            "com.openai.chatgpt" to "ChatGPT",
            "com.google.android.apps.bard" to "Gemini",
            "com.anthropic.claude" to "Claude",
            "ai.perplexity.app.android" to "Perplexity",
            "com.x.grok" to "Grok",
        ).filter { isPackageInstalled(pm, it.first) }.map { it.second }

        val multilingual = futoVoice || futoKb || wispr ||
            ime.contains("futo", ignoreCase = true) ||
            recognizer.contains("futo", ignoreCase = true)

        return VoiceInputEnvironment(
            defaultIme = ime.ifBlank { "не определено" },
            voiceRecognizer = recognizer.ifBlank { "не определено" },
            futoInstalled = futoVoice || futoKb,
            whisperOrMultilingualDetected = multilingual,
            installedAiApps = installedAi,
        )
    }

    fun openVoiceInputSettings(context: Context) {
        val candidates = listOf(
            Intent("android.settings.VOICE_INPUT_SETTINGS"),
            Intent(Settings.ACTION_INPUT_METHOD_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intent.resolveActivity(context.packageManager) != null) {
                context.startActivity(intent)
                return
            }
        }
    }

    private fun isPackageInstalled(pm: PackageManager, pkg: String): Boolean {
        return runCatching {
            pm.getPackageInfo(pkg, 0)
            true
        }.getOrDefault(false)
    }
}
