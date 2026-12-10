package com.echidna.mic

import android.content.Context
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

enum class TargetScope(val title: String, val subtitle: String) {
    DICTATION_ONLY(
        "Только диктовка и ИИ (рекомендуется)",
        "Усиливает voice-rec-mic / recognition. Звонки не затрагиваются."
    ),
    ALL_MICS_NO_CALLS(
        "Все микрофоны (кроме звонков)",
        "Усиливает диктовку, запись и камеру, не трогая разговорный динамик/звонки."
    ),
    ALL_MICS(
        "Вообще все микрофоны",
        "Поднимает усиление во всех микрофонных профилях системы."
    )
}

data class MixerFileInfo(
    val path: String,
    val isMounted: Boolean,
    val matchingPaths: List<String>,
)

data class ApplyOutcome(
    val success: Boolean,
    val message: String,
    val details: String = "",
)

object MixerPatcher {
    private const val WORK_DIR = "/data/local/tmp/echidna_mic"

    private val DICTATION_KEYWORDS = listOf(
        "voice-rec", "recognition", "rec-main", "rec-sub", "voice-recognition", "unprocessed"
    )

    private val ALL_NON_CALL_MIC_KEYWORDS = DICTATION_KEYWORDS + listOf(
        "main-mic", "sub-mic", "headset-mic", "camcorder", "adc", "dmic", "amic", "mic"
    )

    private val CALL_EXCLUSIONS = listOf(
        "handset", "incall", "voice-call", "call-mic", "earpiece", "bt-sco", "voip"
    )

    private val GAIN_CTL_KEYWORDS = listOf(
        "volume", "gain", "dec", "adc", "in1", "in2", "in3", "pga", "boost", "digital"
    )

    private val SKIP_CTL_KEYWORDS = listOf(
        "switch", "mux", "route", "mode", "enable", "select", "clock", "rate", "format"
    )

    fun discoverMixerFiles(): List<MixerFileInfo> {
        val res = RootShell.exec(
            "find /vendor/etc /odm/etc -maxdepth 3 -type f \( -iname '*mixer*gains*.xml' -o -iname '*mixer*paths*.xml' \) 2>/dev/null | sort"
        )
        if (!res.success || res.stdout.isBlank()) return emptyList()

        val mountsRes = RootShell.exec("cat /proc/mounts | grep echidna_mic || true")
        val mountedOutput = mountsRes.stdout

        return res.stdout.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { path ->
                val mounted = mountedOutput.contains(path)
                val paths = inspectXmlPaths(path)
                MixerFileInfo(path = path, isMounted = mounted, matchingPaths = paths)
            }
            .toList()
    }

    private fun inspectXmlPaths(devicePath: String): List<String> {
        val raw = RootShell.exec("cat \"$devicePath\"")
        if (!raw.success || raw.stdout.isBlank()) return emptyList()
        return runCatching {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(raw.stdout.byteInputStream())
            val nodes = doc.getElementsByTagName("path")
            val result = mutableListOf<String>()
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as? Element ?: continue
                val name = el.getAttribute("name")
                if (name.isNotBlank() && matchesScope(name, TargetScope.ALL_MICS_NO_CALLS)) {
                    result.add(name)
                }
            }
            result.distinct()
        }.getOrDefault(emptyList())
    }

    private fun matchesScope(pathName: String, scope: TargetScope): Boolean {
        val low = pathName.lowercase()
        if (!low.contains("mic") && !low.contains("rec") && !low.contains("adc")) return false
        return when (scope) {
            TargetScope.DICTATION_ONLY ->
                DICTATION_KEYWORDS.any { low.contains(it) } &&
                    CALL_EXCLUSIONS.none { low.contains(it) }
            TargetScope.ALL_MICS_NO_CALLS ->
                ALL_NON_CALL_MIC_KEYWORDS.any { low.contains(it) } &&
                    CALL_EXCLUSIONS.none { low.contains(it) }
            TargetScope.ALL_MICS ->
                ALL_NON_CALL_MIC_KEYWORDS.any { low.contains(it) }
        }
    }

    fun applyBoost(
        context: Context,
        boostDb: Int,
        scope: TargetScope,
        restartAudio: Boolean = true,
    ): ApplyOutcome {
        val files = discoverMixerFiles()
        if (files.isEmpty()) {
            return ApplyOutcome(
                false,
                "Не найдены файлы mixer_gains.xml / mixer_paths.xml в /vendor/etc или /odm/etc."
            )
        }

        RootShell.exec("mkdir -p $WORK_DIR && chmod 0755 $WORK_DIR")

        var totalPatchedControls = 0
        var mountedFilesCount = 0
        val logLines = mutableListOf<String>()

        for (fileInfo in files) {
            val targetPath = fileInfo.path
            val safeName = targetPath.trimStart('/').replace('/', '_')
            val origBackup = "$WORK_DIR/$safeName.orig"
            val modTarget = "$WORK_DIR/$safeName.mod"

            val prepScript = listOf(
                "if [ ! -s \"$origBackup\" ]; then",
                "  umount -l \"$targetPath\" 2>/dev/null || true",
                "  cp \"$targetPath\" \"$origBackup\"",
                "fi",
                "cat \"$origBackup\""
            ).joinToString("
")

            val prep = RootShell.exec(prepScript)
            if (!prep.success || prep.stdout.isBlank()) {
                logLines.add("Пропуск $targetPath: не удалось прочитать")
                continue
            }

            val patchResult = patchXmlString(prep.stdout, boostDb, scope)
            if (patchResult == null) {
                logLines.add("Ошибка разбора XML: $targetPath")
                continue
            }
            val (modifiedXml, count, changesSummary) = patchResult
            if (count == 0) {
                logLines.add("$targetPath: подходящих путей (${scope.name}) не найдено")
                continue
            }

            val localTemp = File(context.cacheDir, "$safeName.tmp")
            localTemp.writeText(modifiedXml, Charsets.UTF_8)

            val mountCmd = listOf(
                "cp \"${localTemp.absolutePath}\" \"$modTarget\"",
                "chmod 0644 \"$modTarget\"",
                "chown root:root \"$modTarget\"",
                "chcon --reference=\"$origBackup\" \"$modTarget\" 2>/dev/null || chcon u:object_r:vendor_configs_file:s0 \"$modTarget\" 2>/dev/null || true",
                "umount -l \"$targetPath\" 2>/dev/null || true",
                "mount -o bind \"$modTarget\" \"$targetPath\""
            ).joinToString("
")

            val mountRes = RootShell.exec(mountCmd)
            localTemp.delete()

            if (mountRes.success) {
                totalPatchedControls += count
                mountedFilesCount++
                logLines.add("OK: $targetPath ($count параметров: $changesSummary)")
            } else {
                logLines.add("Ошибка mount для $targetPath: ${mountRes.stderr}")
            }
        }

        if (mountedFilesCount == 0) {
            return ApplyOutcome(
                false,
                "Не удалось применить усиление ни к одному файлу.",
                logLines.joinToString("
")
            )
        }

        if (restartAudio) {
            restartAudioHal()
        }

        return ApplyOutcome(
            true,
            "Усиление +${boostDb} дБ применено ($totalPatchedControls параметров в $mountedFilesCount файл.)",
            logLines.joinToString("
")
        )
    }

    fun restoreStock(restartAudio: Boolean = true): ApplyOutcome {
        val files = discoverMixerFiles()
        var unmounted = 0
        for (f in files) {
            val res = RootShell.exec("umount -l \"${f.path}\" 2>/dev/null || true")
            if (res.success) unmounted++
        }
        RootShell.exec("rm -f $WORK_DIR/*.mod 2>/dev/null || true")
        if (restartAudio) {
            restartAudioHal()
        }
        return ApplyOutcome(
            true,
            "Заводские настройки микрофона восстановлены (размонтировано: $unmounted)."
        )
    }

    fun restartAudioHal() {
        val cmd = listOf(
            "stop vendor.audio-hal 2>/dev/null || true",
            "stop vendor.audio-hal-aidl 2>/dev/null || true",
            "killall android.hardware.audio.service 2>/dev/null || true",
            "killall android.hardware.audio@7.0-service 2>/dev/null || true",
            "killall android.hardware.audio@6.0-service 2>/dev/null || true",
            "killall audioserver 2>/dev/null || true",
            "start vendor.audio-hal 2>/dev/null || true",
            "start vendor.audio-hal-aidl 2>/dev/null || true"
        ).joinToString("
")
        RootShell.exec(cmd, timeoutSec = 10)
    }

    private fun patchXmlString(
        xml: String,
        boostDb: Int,
        scope: TargetScope,
    ): Triple<String, Int, String>? {
        return runCatching {
            val factory = DocumentBuilderFactory.newInstance()
            val doc = factory.newDocumentBuilder().parse(xml.byteInputStream())
            val pathNodes = doc.getElementsByTagName("path")

            var patched = 0
            val summaryItems = mutableListOf<String>()

            for (i in 0 until pathNodes.length) {
                val pathEl = pathNodes.item(i) as? Element ?: continue
                val pathName = pathEl.getAttribute("name")
                if (pathName.isBlank() || !matchesScope(pathName, scope)) continue

                val ctls = pathEl.getElementsByTagName("ctl")
                for (j in 0 until ctls.length) {
                    val ctl = ctls.item(j) as? Element ?: continue
                    val ctlName = ctl.getAttribute("name")
                    val valStr = ctl.getAttribute("value").trim()
                    val numVal = valStr.toIntOrNull() ?: continue

                    val lowCtl = ctlName.lowercase()
                    if (SKIP_CTL_KEYWORDS.any { lowCtl.contains(it) }) continue
                    if (GAIN_CTL_KEYWORDS.none { lowCtl.contains(it) }) continue
                    if (numVal == 0 || numVal == 1) continue

                    val newVal = computeBoostedValue(lowCtl, numVal, boostDb)
                    if (newVal != numVal) {
                        ctl.setAttribute("value", newVal.toString())
                        patched++
                        if (summaryItems.size < 4) {
                            summaryItems.add("$pathName/$ctlName: $numVal→$newVal")
                        }
                    }
                }
            }

            val transformer = TransformerFactory.newInstance().newTransformer().apply {
                setOutputProperty(OutputKeys.INDENT, "yes")
                setOutputProperty(OutputKeys.ENCODING, "UTF-8")
            }
            val sw = java.io.StringWriter()
            transformer.transform(DOMSource(doc), StreamResult(sw))
            Triple(sw.toString(), patched, summaryItems.joinToString(", "))
        }.getOrNull()
    }

    private fun computeBoostedValue(ctlNameLower: String, current: Int, boostDb: Int): Int {
        return when {
            current in 70..105 && (ctlNameLower.contains("dec") || ctlNameLower.contains("adc") || ctlNameLower.contains("volume")) -> {
                (current + boostDb).coerceAtMost(124)
            }
            current in 2..45 -> {
                (current + boostDb).coerceAtMost(60)
            }
            current in 46..180 -> {
                (current + boostDb * 2).coerceAtMost(220)
            }
            else -> current
        }
    }
}
