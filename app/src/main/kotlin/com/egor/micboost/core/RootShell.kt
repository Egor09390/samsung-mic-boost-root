package com.egor.micboost.core

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.UUID

data class ShellResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
) {
    val ok: Boolean get() = exitCode == 0
}

object RootShell {
    fun run(script: String): ShellResult {
        return try {
            val process = ProcessBuilder("su").start()
            process.outputStream.bufferedWriter().use { writer ->
                writer.write(script)
                writer.write("\nexit\n")
                writer.flush()
            }
            val out = BufferedReader(InputStreamReader(process.inputStream)).use { it.readText() }
            val err = BufferedReader(InputStreamReader(process.errorStream)).use { it.readText() }
            val code = process.waitFor()
            ShellResult(code, out.trim(), err.trim())
        } catch (e: Exception) {
            ShellResult(-1, "", e.message ?: "su execution failed")
        }
    }

    fun runCommandWithStdin(commandLine: String, stdinContent: String): ShellResult {
        val token = UUID.randomUUID().toString().replace("-", "").take(12)
        val eof = "__MICBOOST_EOF_${token}__"
        val fullScript = buildString {
            append(commandLine)
            append(" <<'").append(eof).append("'\n")
            append(stdinContent)
            if (!stdinContent.endsWith('\n')) append('\n')
            append(eof).append('\n')
        }
        return run(fullScript)
    }

    fun hasRoot(): Boolean {
        val res = run("id")
        return res.ok && res.stdout.contains("uid=0")
    }
}

/**
 * Reuses a single `su` shell for continuous monitoring so KernelSU is not flooded
 * with repeated `su` invocations every few hundred milliseconds.
 */
class PersistentRootSession {
    private val lock = Any()
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null

    fun exec(script: String): ShellResult = synchronized(lock) {
        for (attempt in 0..1) {
            try {
                ensureStarted()
                val w = writer ?: return@synchronized ShellResult(-1, "", "su writer unavailable")
                val r = reader ?: return@synchronized ShellResult(-1, "", "su reader unavailable")
                val token = UUID.randomUUID().toString().replace("-", "")
                val marker = "__MICBOOST_END_${token}__"
                w.write(script)
                w.write("\nprintf '\\n%s:%d\\n' '$marker' $?\n")
                w.flush()

                val out = StringBuilder()
                while (true) {
                    val line = r.readLine() ?: throw IllegalStateException("su EOF")
                    if (line.startsWith("$marker:")) {
                        val code = line.substringAfter("$marker:").trim().toIntOrNull() ?: 1
                        return@synchronized ShellResult(code, out.toString().trim(), "")
                    }
                    if (out.isNotEmpty()) out.append('\n')
                    out.append(line)
                }
            } catch (e: Exception) {
                closeLocked()
                if (attempt == 1) {
                    return@synchronized ShellResult(-1, "", e.message ?: "persistent su failed")
                }
            }
        }
        ShellResult(-1, "", "persistent su exhausted retries")
    }

    fun execCommandWithStdin(commandLine: String, stdinContent: String): ShellResult {
        val token = UUID.randomUUID().toString().replace("-", "").take(12)
        val eof = "__MICBOOST_EOF_${token}__"
        val fullScript = buildString {
            append(commandLine)
            append(" <<'").append(eof).append("'\n")
            append(stdinContent)
            if (!stdinContent.endsWith('\n')) append('\n')
            append(eof).append('\n')
        }
        return exec(fullScript)
    }

    fun close() = synchronized(lock) {
        closeLocked()
    }

    private fun ensureStarted() {
        val p = process
        if (p != null && p.isAlive) return
        closeLocked()
        val proc = ProcessBuilder("su").redirectErrorStream(true).start()
        process = proc
        writer = BufferedWriter(OutputStreamWriter(proc.outputStream))
        reader = BufferedReader(InputStreamReader(proc.inputStream))
    }

    private fun closeLocked() {
        runCatching { writer?.write("\nexit\n"); writer?.flush() }
        runCatching { writer?.close() }
        runCatching { reader?.close() }
        runCatching { process?.destroy() }
        writer = null
        reader = null
        process = null
    }
}
