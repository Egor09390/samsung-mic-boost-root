package com.egor.micboost.model

enum class EngineMode(val id: String, val label: String, val shortDesc: String) {
    LIVE_ALSA_PER_APP(
        id = "live_alsa",
        label = "ИИ-приложения (ALSA)",
        shortDesc = "Точечно по белому списку через ALSA без перезапуска звука и модулей"
    ),
    XML_BIND_MOUNT(
        id = "xml_bind",
        label = "Профиль диктовки (XML)",
        shortDesc = "Патчит только voice-rec в XML микшера (без фоновой службы)"
    ),
    HYBRID(
        id = "hybrid",
        label = "Гибрид (XML + ALSA)",
        shortDesc = "XML-профиль диктовки + живой дожим по белому списку ИИ"
    );

    companion object {
        fun fromId(id: String?): EngineMode =
            entries.firstOrNull { it.id == id } ?: LIVE_ALSA_PER_APP
    }
}

enum class LiveState {
    NO_ROOT,
    DISABLED,
    STANDBY_WAITING_APP,
    ACTIVE_BOOSTING,
    PAUSED_IN_CALL,
    XML_APPLIED,
    ERROR
}

enum class AppCategory(val title: String) {
    AI_SERVICE("ИИ-сервисы"),
    VOICE_INPUT("Клавиатуры и речь"),
    BROWSER("Браузеры"),
    OTHER("Другие")
}

data class AppEntry(
    val packageName: String,
    val label: String,
    val category: AppCategory,
    val installed: Boolean,
    val selected: Boolean,
)

data class MicBoostSettings(
    val enabled: Boolean = false,
    val boostDb: Int = 12,
    val engineMode: EngineMode = EngineMode.LIVE_ALSA_PER_APP,
    val perAppOnly: Boolean = true,
    val whitelistedPackages: Set<String> = CuratedPackages.DEFAULT_WHITELIST,
    val callSafetyEnabled: Boolean = true,
    val protectSharedXmlPaths: Boolean = true,
    val includeGeneralMicXml: Boolean = false,
    val autoStartOnBoot: Boolean = false,
    val pollIntervalMs: Long = 400L,
)

data class AlsaControlInfo(
    val numid: Int,
    val name: String,
    val candidate: Boolean,
    val min: Long,
    val max: Long,
    val step: Long,
    val count: Int,
    val values: List<Long>,
    val hasTlv: Boolean,
    val minDbX100: Int,
    val stepDbX100: Int,
    val maxDbX100: Int,
)

data class AlsaCardInfo(
    val card: Int,
    val id: String,
    val name: String,
    val totalControls: Int,
    val controls: List<AlsaControlInfo>,
)

data class AlsaTargetPlan(
    val card: Int,
    val control: AlsaControlInfo,
    val originalValues: List<Long>,
    val boostedValues: List<Long>,
    val sourceReason: String,
)

data class ControlChange(
    val pathName: String,
    val ctlName: String,
    val oldValue: Int,
    val newValue: Int,
    val isolatedFromCall: Boolean = false,
)

data class XmlPatchOutcome(
    val patchedXml: String,
    val changes: List<ControlChange>,
    val matchedPaths: Set<String>,
    val skippedSharedPaths: Set<String>,
    val availableMicPaths: List<String>,
    val dictationControlHints: Set<String>,
    val callExclusiveControls: Set<String>,
)

data class HardwareProbeResult(
    val hasRoot: Boolean,
    val cards: List<AlsaCardInfo>,
    val mixerFiles: List<String>,
    val mountedFiles: List<String>,
    val audioHalServices: List<String>,
    val dictationControlHints: Set<String>,
    val callExclusiveControls: Set<String>,
    val selectedAlsaTargets: List<AlsaTargetPlan>,
    val summaryLog: String,
)

data class AudioSessionSnapshot(
    val inCallMode: Boolean,
    val callReason: String?,
    val foregroundPackage: String?,
    val recordingPackages: Set<String>,
    val hasVoiceCommunicationTrack: Boolean,
)

data class BoostRuntimeStatus(
    val liveState: LiveState = LiveState.DISABLED,
    val activePackage: String? = null,
    val statusDetail: String = "Ожидание проверки root...",
    val hasRoot: Boolean = false,
    val alsaCardsCount: Int = 0,
    val alsaTargetsCount: Int = 0,
    val mixerFilesCount: Int = 0,
    val xmlMountedCount: Int = 0,
    val lastActionLog: String = "",
)

object CuratedPackages {
    val DIALER_PACKAGES = setOf(
        "com.samsung.android.dialer",
        "com.samsung.android.incallui",
        "com.google.android.dialer",
        "com.android.dialer",
        "com.android.phone",
        "com.android.server.telecom",
        "com.samsung.android.messaging",
    )

    val AI_PACKAGES = linkedMapOf(
        "com.openai.chatgpt" to "ChatGPT",
        "com.google.android.apps.bard" to "Gemini",
        "com.anthropic.claude" to "Claude",
        "ai.perplexity.app.android" to "Perplexity",
        "com.x.grok" to "Grok",
        "com.microsoft.copilot" to "Microsoft Copilot",
        "com.deepseek.chat" to "DeepSeek",
        "ru.yandex.searchplugin" to "Алиса / Яндекс",
    )

    val VOICE_INPUT_PACKAGES = linkedMapOf(
        "org.futo.voiceinput" to "FUTO Voice Input (Whisper)",
        "org.futo.inputmethod.latin" to "FUTO Keyboard",
        "com.google.android.tts" to "Речевые сервисы Google",
        "com.google.android.googlequicksearchbox" to "Google (голосовой поиск)",
        "com.samsung.android.bixby.agent" to "Bixby Voice",
        "com.samsung.android.honeyboard" to "Клавиатура Samsung",
        "com.google.android.inputmethod.latin" to "Gboard",
        "com.wispr.flow" to "Wispr Flow",
    )

    val BROWSER_PACKAGES = linkedMapOf(
        "com.android.chrome" to "Google Chrome",
        "com.sec.android.app.sbrowser" to "Samsung Internet",
        "org.mozilla.firefox" to "Firefox",
        "com.microsoft.emmx" to "Microsoft Edge",
        "com.brave.browser" to "Brave",
        "com.yandex.browser" to "Яндекс Браузер",
    )

    val DEFAULT_WHITELIST: Set<String> = AI_PACKAGES.keys + setOf(
        "org.futo.voiceinput",
        "org.futo.inputmethod.latin",
        "com.google.android.tts",
    )

    fun categoryFor(packageName: String): AppCategory = when {
        packageName in AI_PACKAGES -> AppCategory.AI_SERVICE
        packageName in VOICE_INPUT_PACKAGES -> AppCategory.VOICE_INPUT
        packageName in BROWSER_PACKAGES -> AppCategory.BROWSER
        else -> AppCategory.OTHER
    }

    fun curatedLabel(packageName: String): String? =
        AI_PACKAGES[packageName] ?: VOICE_INPUT_PACKAGES[packageName] ?: BROWSER_PACKAGES[packageName]
}
