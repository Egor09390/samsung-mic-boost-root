package com.egor.micboost

import android.content.Context
import android.util.Base64

data class DeviceScanState(
    val hasRoot: Boolean,
    val mixerFiles: List<String>,
    val mountedFiles: List<String>,
    val detailLog: String,
)

data class ApplyResult(
    val success: Boolean,
    val patchedFilesCount: Int,
    val changedControlsCount: Int,
    val log: String,
)

object MicBoostManager {
    private const val PREFS_NAME = "micboost_prefs"
    private const val KEY_BOOST_DB = "boost_db"
    private const val KEY_AUTO_BOOT = "auto_boot"
    private const val KEY_INCLUDE_GENERAL = "include_general"
    private const val KEY_ACTIVE = "active"

    private const val WORK_DIR = "/data/local/tmp/micboost"

    fun loadBoostDb(context: Context): Int =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getInt(KEY_BOOST_DB, 12)

    fun loadAutoBoot(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_BOOT, true)

    fun loadIncludeGeneral(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_INCLUDE_GENERAL, false)

    fun loadIsActive(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_ACTIVE, false)

    fun saveSettings(
        context: Context,
        boostDb: Int,
        autoBoot: Boolean,
        includeGeneral: Boolean,
        active: Boolean,
    ) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putInt(KEY_BOOST_DB, boostDb)
            .putBoolean(KEY_AUTO_BOOT, autoBoot)
            .putBoolean(KEY_INCLUDE_GENERAL, includeGeneral)
            .putBoolean(KEY_ACTIVE, active)
            .apply()
    }

    fun scanDevice(): DeviceScanState {
        if (!RootShell.hasRoot()) {
            return DeviceScanState(
                hasRoot = false,
                mixerFiles = emptyList(),
                mountedFiles = emptyList(),
                detailLog = "Root-доступ не получен. Открой KernelSU Manager -> Суперюзер -> включи MicBoost Root."
            )
        }
        val files = discoverMixerFiles()
        val mounted = getMountedFiles()
        val log = buildString {
            appendLine("Root: OK (uid=0)")
            appendLine("Найдено XML-файлов микшера: ${files.size}")
            files.forEach { appendLine("  - $it") }
            if (mounted.isNotEmpty()) {
                appendLine("Активные подмены (bind-mount): ${mounted.size}")
                mounted.forEach { appendLine("  OK $it") }
            } else {
                appendLine("Активных подмен нет (заводской конфиг).")
            }
        }
        return DeviceScanState(true, files, mounted, log.trim())
    }

    private fun discoverMixerFiles(): List<String> {
        val cmd = "find /vendor/etc /odm/etc -maxdepth 3 -type f \\( -iname '*mixer_gains*.xml' -o -iname '*mixer_paths*.xml' \\) 2>/dev/null | sort -u"
        val res = RootShell.run(cmd)
        if (!res.ok || res.stdout.isBlank()) return emptyList()
        return res.stdout.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("/") && it.endsWith(".xml") }
            .toList()
    }

    private fun getMountedFiles(): List<String> {
        val res = RootShell.run("nsenter -t 1 -m -- mount 2>/dev/null | grep -E 'mixer_(gains|paths)' || mount | grep -E 'mixer_(gains|paths)'")
        if (res.stdout.isBlank()) return emptyList()
        return res.stdout.lineSequence()
            .mapNotNull { line ->
                val parts = line.split(" ")
                val onIdx = parts.indexOf("on")
                if (onIdx >= 0 && onIdx + 1 < parts.size) parts[onIdx + 1] else null
            }
            .distinct()
            .toList()
    }

    fun applyBoost(
        context: Context,
        boostDb: Int,
        autoBoot: Boolean,
        includeGeneralMic: Boolean,
    ): ApplyResult {
        if (!RootShell.hasRoot()) {
            return ApplyResult(false, 0, 0, "Нет root-доступа. Включи суперпользователя для MicBoost Root в KernelSU.")
        }

        val files = discoverMixerFiles()
        if (files.isEmpty()) {
            return ApplyResult(false, 0, 0, "Не найдено файлов mixer_gains.xml / mixer_paths*.xml в /vendor/etc и /odm/etc.")
        }

        val log = StringBuilder()
        RootShell.run("mkdir -p $WORK_DIR && chmod 0755 $WORK_DIR")

        val gainsFiles = files.filter { it.lowercase().contains("mixer_gains") }
        val pathsFiles = files.filter { !it.lowercase().contains("mixer_gains") }
        val orderedCandidates = if (gainsFiles.isNotEmpty()) gainsFiles + pathsFiles else files

        var patchedFilesCount = 0
        var totalChanges = 0

        for (origPath in orderedCandidates) {
            val safeName = origPath.trimStart('/').replace('/', '_')
            val backupPath = "$WORK_DIR/orig_$safeName"
            val patchedPath = "$WORK_DIR/patched_$safeName"

            val readOriginalCmd = """
                if [ ! -f "$backupPath" ]; then
                  nsenter -t 1 -m -- umount "$origPath" 2>/dev/null || umount "$origPath" 2>/dev/null || true
                  cp "$origPath" "$backupPath"
                fi
                cat "$backupPath"
            """.trimIndent()
            val readRes = RootShell.run(readOriginalCmd)
            if (!readRes.ok || readRes.stdout.isBlank()) {
                log.appendLine("Пропуск $origPath (не удалось прочитать)")
                continue
            }

            var outcome = MixerPatcher.patch(readRes.stdout, boostDb, includeGeneralMic = false)
            if (outcome.changes.isEmpty() && includeGeneralMic) {
                outcome = MixerPatcher.patch(readRes.stdout, boostDb, includeGeneralMic = true)
            }
            if (outcome.changes.isEmpty()) {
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

            patchedFilesCount++
            totalChanges += outcome.changes.size
            log.appendLine("OK $origPath (${outcome.matchedPaths.size} профилей, ${outcome.changes.size} регуляторов)")
            outcome.changes.take(12).forEach { ch ->
                log.appendLine("  [${ch.pathName}] ${ch.ctlName}: ${ch.oldValue} -> ${ch.newValue}")
            }
            if (outcome.changes.size > 12) {
                log.appendLine("  ... и ещё ${outcome.changes.size - 12}")
            }
        }

        if (patchedFilesCount == 0 && !includeGeneralMic) {
            return applyBoost(context, boostDb, autoBoot, includeGeneralMic = true)
        }

        if (patchedFilesCount == 0) {
            return ApplyResult(
                false,
                0,
                0,
                "Подходящих регуляторов усиления микрофона не найдено.\n" + log.toString()
            )
        }

        restartAudioStack()
        saveSettings(context, boostDb, autoBoot, includeGeneralMic, active = true)
        log.appendLine("Аудиосервис перезапущен. Усиление +$boostDb dB применено (звонки не затронуты).")
        return ApplyResult(true, patchedFilesCount, totalChanges, log.toString().trim())
    }

    fun resetToStock(context: Context): ApplyResult {
        if (!RootShell.hasRoot()) {
            return ApplyResult(false, 0, 0, "Нет root-доступа.")
        }
        val files = discoverMixerFiles()
        var unmounted = 0
        val log = StringBuilder()
        for (origPath in files) {
            val res = RootShell.run("nsenter -t 1 -m -- umount \"$origPath\" 2>/dev/null || umount \"$origPath\" 2>/dev/null")
            if (res.ok) {
                unmounted++
                log.appendLine("OK восстановлен оригинал: $origPath")
            }
        }
        restartAudioStack()
        saveSettings(
            context,
            loadBoostDb(context),
            loadAutoBoot(context),
            loadIncludeGeneral(context),
            active = false,
        )
        log.appendLine("Заводские настройки возвращены (снято подмен: $unmounted).")
        return ApplyResult(true, unmounted, 0, log.toString().trim())
    }

    private fun restartAudioStack() {
        val cmd = """
            for svc in vendor.audio-hal vendor.audio-hal-aidl vendor.audio-hal-2-0 audio-hal-2-0 audio-hal-4-0-msd; do
              if getprop "init.svc.${'$'}svc" 2>/dev/null | grep -q running; then
                stop "${'$'}svc" 2>/dev/null || true
                start "${'$'}svc" 2>/dev/null || true
              fi
            done
            pkill -f 'android\.hardware\.audio' 2>/dev/null || true
            killall audioserver 2>/dev/null || pkill audioserver 2>/dev/null || true
        """.trimIndent()
        RootShell.run(cmd)
    }
}
