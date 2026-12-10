package com.echidna.mic

import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

data class CmdResult(
    val success: Boolean,
    val stdout: String,
    val stderr: String,
    val exitCode: Int,
)

object RootShell {
    fun exec(script: String, timeoutSec: Long = 15): CmdResult {
        return try {
            val process = ProcessBuilder("su", "-c", "sh")
                .redirectErrorStream(false)
                .start()
            process.outputStream.bufferedWriter().use { writer ->
                writer.write(script)
                writer.newLine()
                writer.write("exit $?")
                writer.newLine()
                writer.flush()
            }
            val finished = process.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return CmdResult(false, "", "Timeout after ${timeoutSec}s", -1)
            }
            val out = BufferedReader(InputStreamReader(process.inputStream)).use { it.readText() }
            val err = BufferedReader(InputStreamReader(process.errorStream)).use { it.readText() }
            val code = process.exitValue()
            CmdResult(code == 0, out.trim(), err.trim(), code)
        } catch (e: Exception) {
            CmdResult(false, "", e.message ?: "su failed", -1)
        }
    }

    fun checkRoot(): Pair<Boolean, String> {
        val res = exec("id && (command -v ksud >/dev/null 2>&1 && echo 'KernelSU' || (command -v magisk >/dev/null 2>&1 && echo 'Magisk' || echo 'Root'))")
        return if (res.success && res.stdout.contains("uid=0")) {
            val mgr = res.stdout.lineSequence().lastOrNull()?.trim() ?: "Root"
            true to mgr
        } else {
            false to (res.stderr.ifBlank { "Root не выдан" })
        }
    }
}
