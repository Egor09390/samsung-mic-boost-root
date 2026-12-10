package com.egor.micboost.core

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Base64
import com.egor.micboost.data.SettingsStore
import com.egor.micboost.model.AlsaTargetPlan
import com.egor.micboost.model.AppEntry
import com.egor.micboost.model.BoostRuntimeStatus
import com.egor.micboost.model.CuratedPackages
import com.egor.micboost.model.EngineMode
import com.egor.micboost.model.HardwareProbeResult
import com.egor.micboost.model.LiveState
import com.egor.micboost.model.MicBoostSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object MicBoostCoordinator {
    private const val WORK_DIR = "/data/local/tmp/micboost"

    private val _settings = MutableStateFlow(MicBoostSettings())
    val settings: StateFlow<MicBoostSettings> = _settings.asStateFlow()

    private val _probe = MutableStateFlow<HardwareProbeResult?>(null)
    val probe: StateFlow<HardwareProbeResult?> = _probe.asStateFlow()

    private val _runtime = MutableStateFlow(BoostRuntimeStatus())
    val runtime: StateFlow<BoostRuntimeStatus> = _runtime.asStateFlow()

    @Volatile
    private var cachedAlsaPlan: List<AlsaTargetPlan> = emptyList()

    fun init(context: Context) {
        val loaded = SettingsStore.load(context)
        _settings.value = loaded
    }

    fun updateSettings(context: Context, transform: (MicBoostSettings) -> MicBoostSettings): MicBoostSettings {
        val next = transform(_settings.value)
        _settings.value = next
        SettingsStore.save(context, next)
        return next
    }

    fun probeHardware(context: Context): HardwareProbeResult {
        if (!RootShell.hasRoot()) {
            val res = HardwareProbeResult(
                hasRoot = false,
                cards = emptyList(),
                mixerFiles = emptyList(),
                mountedFiles = emptyList(),
                audioHalServices = emptyList(),
                dictationControlHints = emptySet(),
                callExclusiveControls = emptySet(),
                selectedAlsaTargets = emptyList(),
                summaryLog = "Root-доступ не получен.\nОткрой KernelSU Manager -> Суперюзер -> включи доступ для MicBoost Root."
            )
            _probe.value = res
            _runtime.value = BoostRuntimeStatus(
                liveState = LiveState.NO_ROOT,
                hasRoot = false,
                statusDetail = "Нет root-доступа в KernelSU",
                lastActionLog = res.summaryLog,
            )
            return res
        }

        val cards = AlsaBridge.probe(context, includeAll = false)
        val mixerFiles = XmlMixerEngine.discoverMixerFiles()
        val mountedFiles = XmlMixerEngine.getMountedMixerFiles()
        val halServices = XmlMixerEngine.discoverRunningAudioHalServices()

        val xmlContents = mutableListOf<String>()
        for (path in mixerFiles.take(6)) {
            val backup = backupPathFor(path)
            val cmd = "if [ -f \"$backup\" ]; then cat \"$backup\"; else cat \"$path\"; fi"
            val r = RootShell.run(cmd)
            if (r.ok && r.stdout.isNotBlank()) xmlContents += r.stdout
        }
        val (dictHints, callOnlyHints) = XmlMixerEngine.extractHints(xmlContents)
        val plan = AlsaBridge.buildTargetPlan(
            cards = cards,
            boostDb = _settings.value.boostDb.coerceAtLeast(1),
            xmlDictationControlHints = dictHints,
            xmlCallExclusiveControls = callOnlyHints,
        )
        cachedAlsaPlan = plan

        val log = buildString {
            appendLine("Root: OK (uid=0)")
            appendLine("ALSA карт: ${cards.size}, кандидатов захвата: ${cards.sumOf { it.controls.size }}, выбрано для буста: ${plan.size}")
            cards.forEach { c ->
                appendLine("  card ${c.card} [${c.id}] ${c.name} (${c.totalControls} всего)")
            }
            plan.take(12).forEach { t ->
                val tlvDesc = if (t.control.hasTlv && t.control.stepDbX100 > 0) {
                    "TLV ${t.control.stepDbX100 / 100.0} dB/шаг"
                } else {
                    "диапазон ${t.control.min}..${t.control.max}"
                }
                appendLine("  * ${t.control.name}: ${t.originalValues} -> ${t.boostedValues} ($tlvDesc, ${t.sourceReason})")
            }
            appendLine("XML-файлов микшера: ${mixerFiles.size}")
            mixerFiles.forEach { appendLine("  - $it") }
            if (mountedFiles.isNotEmpty()) {
                appendLine("Активные bind-mount подмены: ${mountedFiles.size}")
                mountedFiles.forEach { appendLine("  [MOUNT] $it") }
            }
            if (halServices.isNotEmpty()) {
                appendLine("Аудио HAL сервисы: ${halServices.joinToString()}")
            }
        }.trim()

        val result = HardwareProbeResult(
            hasRoot = true,
            cards = cards,
            mixerFiles = mixerFiles,
            mountedFiles = mountedFiles,
            audioHalServices = halServices,
            dictationControlHints = dictHints,
            callExclusiveControls = callOnlyHints,
            selectedAlsaTargets = plan,
            summaryLog = log,
        )
        _probe.value = result
        refreshRuntimeIdle(result)
        return result
    }

    fun getCurrentAlsaTargets(context: Context, boostDb: Int): List<AlsaTargetPlan> {
        val currentProbe = _probe.value ?: probeHardware(context)
        if (!currentProbe.hasRoot) return emptyList()
        val cards = AlsaBridge.probe(context, includeAll = false)
        val plan = AlsaBridge.buildTargetPlan(
            cards = cards,
            boostDb = boostDb,
            xmlDictationControlHints = currentProbe.dictationControlHints,
            xmlCallExclusiveControls = currentProbe.callExclusiveControls,
        )
        cachedAlsaPlan = plan
        return plan
    }

    fun applyXmlBoost(settings: MicBoostSettings): Pair<Boolean, String> {
        if (!RootShell.hasRoot()) {
            return false to "Нет root-доступа."
        }
        val files = XmlMixerEngine.discoverMixerFiles()
        if (files.isEmpty()) {
            return false to "Не найдено файлов mixer_gains.xml / mixer_paths*.xml в /vendor/etc и /odm/etc."
        }

        RootShell.run("mkdir -p $WORK_DIR && chmod 0755 $WORK_DIR")
        val gainsFirst = files.sortedByDescending { it.lowercase().contains("mixer_gains") }
        val log = StringBuilder()
        var patchedCount = 0
        val discoveredMicPaths = linkedSetOf<String>()

        for (origPath in gainsFirst) {
            val backupPath = backupPathFor(origPath)
            val patchedPath = patchedPathFor(origPath)

            val readOrig = """
                if [ ! -f "$backupPath" ]; then
                  nsenter -t 1 -m -- umount "$origPath" 2>/dev/null || umount "$origPath" 2>/dev/null || true
                  cp "$origPath" "$backupPath"
                fi
                cat "$backupPath"
            """.trimIndent()
            val readRes = RootShell.run(readOrig)
            if (!readRes.ok || readRes.stdout.isBlank()) {
                log.appendLine("Пропуск $origPath (ошибка чтения)")
                continue
            }

            val outcome = XmlMixerEngine.patchXml(
                xml = readRes.stdout,
                boostDb = settings.boostDb,
                includeGeneralMic = settings.includeGeneralMicXml,
                protectSharedPaths = settings.protectSharedXmlPaths,
            )
            discoveredMicPaths += outcome.availableMicPaths

            if (outcome.changes.isEmpty()) {
                if (outcome.skippedSharedPaths.isNotEmpty()) {
                    log.appendLine("Пропуск общих со звонками путей в $origPath: ${outcome.skippedSharedPaths.joinToString()}")
                }
                continue
            }

            val b64 = Base64.encodeToString(outcome.patchedXml.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            val writeAndMount = """
                printf '%s' '$b64' | base64 -d > "$patchedPath"
                chown 0:0 "$patchedPath" 2>/dev/null || true
                chmod 0644 "$patchedPath"
                chcon --reference="$origPath" "$patchedPath" 2>/dev/null || chcon u:object_r:vendor_configs_file:s0 "$patchedPath" 2>/dev/null || true
                nsenter -t 1 -m -- umount "$origPath" 2>/dev/null || umount "$origPath" 2>/dev/null || true
                nsenter -t 1 -m -- mount --bind "$patchedPath" "$origPath" || mount --bind "$patchedPath" "$origPath"
            """.trimIndent()
            val mountRes = RootShell.run(writeAndMount)
            if (!mountRes.ok) {
                log.appendLine("Ошибка bind-mount для $origPath: ${mountRes.stderr}")
                continue
            }

            patchedCount++
            log.appendLine("OK $origPath (${outcome.matchedPaths.size} профилей, ${outcome.changes.size} контролов)")
            outcome.changes.take(10).forEach { ch ->
                val tag = if (ch.isolatedFromCall) " [изолировано от звонков]" else ""
                log.appendLine("  [${ch.pathName}] ${ch.ctlName}: ${ch.oldValue} -> ${ch.newValue}$tag")
            }
            if (outcome.changes.size > 10) {
                log.appendLine("  ... и ещё ${outcome.changes.size - 10}")
            }
        }

        if (patchedCount == 0) {
            if (discoveredMicPaths.isNotEmpty()) {
                log.appendLine("Строгие профили диктовки (voice-rec) не найдены или защищены. Доступные пути микрофона в XML:")
                discoveredMicPaths.take(15).forEach { log.appendLine("  • $it") }
                log.appendLine("Совет: используй режим «ИИ-приложения (ALSA)» или включи «Разрешить общие профили XML» в Настройках.")
            } else {
                log.appendLine("Подходящих регуляторов усиления микрофона в XML не найдено.")
            }
            return false to log.toString().trim()
        }

        val halServices = XmlMixerEngine.discoverRunningAudioHalServices()
        XmlMixerEngine.restartAudioStack(halServices)
        log.appendLine("Аудиостек перезапущен (HAL: ${halServices.ifEmpty { listOf("audioserver") }.joinToString()}).")
        return true to log.toString().trim()
    }

    fun resetAllToStock(context: Context): String {
        val log = StringBuilder()
        if (cachedAlsaPlan.isNotEmpty()) {
            val ok = AlsaBridge.applyPlan(context, cachedAlsaPlan, useBoosted = false)
            log.appendLine(if (ok) "ALSA-контролы возвращены в исходное состояние." else "Не удалось сбросить часть ALSA-контролов.")
        }

        val mounted = XmlMixerEngine.getMountedMixerFiles()
        if (mounted.isNotEmpty()) {
            var unmounted = 0
            for (origPath in mounted) {
                val res = RootShell.run("nsenter -t 1 -m -- umount \"$origPath\" 2>/dev/null || umount \"$origPath\" 2>/dev/null")
                if (res.ok) {
                    unmounted++
                    log.appendLine("Снят bind-mount: $origPath")
                }
            }
            val halServices = XmlMixerEngine.discoverRunningAudioHalServices()
            XmlMixerEngine.restartAudioStack(halServices)
            log.appendLine("Аудиосервис перезапущен (восстановлено файлов: $unmounted).")
        } else {
            log.appendLine("XML-подмен не было.")
        }

        updateSettings(context) { it.copy(enabled = false) }
        val p = probeHardware(context)
        _runtime.value = _runtime.value.copy(
            liveState = if (p.hasRoot) LiveState.DISABLED else LiveState.NO_ROOT,
            activePackage = null,
            statusDetail = "Сброшено на заводские настройки",
            lastActionLog = log.toString().trim(),
        )
        return log.toString().trim()
    }

    fun publishRuntime(status: BoostRuntimeStatus) {
        _runtime.value = status
    }

    private fun refreshRuntimeIdle(probeResult: HardwareProbeResult) {
        val current = _runtime.value
        val s = _settings.value
        val state = when {
            !probeResult.hasRoot -> LiveState.NO_ROOT
            s.enabled && s.engineMode == EngineMode.XML_BIND_MOUNT && probeResult.mountedFiles.isNotEmpty() -> LiveState.XML_APPLIED
            s.enabled -> LiveState.STANDBY_WAITING_APP
            probeResult.mountedFiles.isNotEmpty() -> LiveState.XML_APPLIED
            else -> LiveState.DISABLED
        }
        val detail = when (state) {
            LiveState.NO_ROOT -> "Открой KernelSU Manager -> Суперюзер -> включи MicBoost Root"
            LiveState.XML_APPLIED -> "Подменено XML: ${probeResult.mountedFiles.size} • звонки защищены"
            LiveState.STANDBY_WAITING_APP -> "Ожидание выбранного ИИ-приложения..."
            LiveState.DISABLED -> "Root OK • ALSA контролов: ${probeResult.selectedAlsaTargets.size} • XML: ${probeResult.mixerFiles.size}"
            else -> current.statusDetail
        }
        _runtime.value = current.copy(
            liveState = state,
            hasRoot = probeResult.hasRoot,
            alsaCardsCount = probeResult.cards.size,
            alsaTargetsCount = probeResult.selectedAlsaTargets.size,
            mixerFilesCount = probeResult.mixerFiles.size,
            xmlMountedCount = probeResult.mountedFiles.size,
            statusDetail = detail,
            lastActionLog = if (current.lastActionLog.isBlank()) probeResult.summaryLog else current.lastActionLog,
        )
    }

    fun loadAppCatalog(context: Context, whitelist: Set<String>): List<AppEntry> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val installedLabels = mutableMapOf<String, String>()
        runCatching {
            pm.queryIntentActivities(intent, 0).forEach { info ->
                val pkg = info.activityInfo?.packageName ?: return@forEach
                if (pkg == context.packageName || pkg in CuratedPackages.DIALER_PACKAGES) return@forEach
                val label = info.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: pkg
                installedLabels[pkg] = label
            }
        }
        // Also check non-launcher curated voice services like com.google.android.tts / org.futo.voiceinput
        val allKnown = (installedLabels.keys + CuratedPackages.AI_PACKAGES.keys +
            CuratedPackages.VOICE_INPUT_PACKAGES.keys + CuratedPackages.BROWSER_PACKAGES.keys + whitelist)
            .filter { it !in CuratedPackages.DIALER_PACKAGES && it != context.packageName }
            .distinct()

        return allKnown.map { pkg ->
            val installed = pkg in installedLabels || isInstalledPackage(pm, pkg)
            val label = installedLabels[pkg]
                ?: CuratedPackages.curatedLabel(pkg)
                ?: pkg
            AppEntry(
                packageName = pkg,
                label = label,
                category = CuratedPackages.categoryFor(pkg),
                installed = installed,
                selected = pkg in whitelist,
            )
        }.sortedWith(
            compareByDescending<AppEntry> { it.selected }
                .thenByDescending { it.installed }
                .thenBy { it.category.ordinal }
                .thenBy { it.label.lowercase() }
        )
    }

    private fun isInstalledPackage(pm: PackageManager, pkg: String): Boolean =
        runCatching { pm.getPackageInfo(pkg, 0); true }.getOrDefault(false)

    private fun backupPathFor(origPath: String): String =
        "$WORK_DIR/orig_${origPath.trimStart('/').replace('/', '_')}"

    private fun patchedPathFor(origPath: String): String =
        "$WORK_DIR/patched_${origPath.trimStart('/').replace('/', '_')}"
}
