package com.egor.micboost.core

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class MicLevelMetrics(
    val running: Boolean = false,
    val rmsDbfs: Float = -60f,
    val peakDbfs: Float = -60f,
    val error: String? = null,
)

class MicTester {
    private val _metrics = MutableStateFlow(MicLevelMetrics())
    val metrics: StateFlow<MicLevelMetrics> = _metrics.asStateFlow()

    @Volatile
    private var active = false
    private var worker: Thread? = null

    @SuppressLint("MissingPermission")
    fun start() {
        if (active) return
        active = true
        worker = thread(name = "micboost-level-test") {
            val sampleRate = 16000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuf <= 0) {
                active = false
                _metrics.value = MicLevelMetrics(running = false, error = "Не удалось открыть буфер AudioRecord")
                return@thread
            }
            val bufferSize = max(minBuf, 2048)
            val recorder = runCatching {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize,
                )
            }.getOrNull()

            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { recorder?.release() }
                active = false
                _metrics.value = MicLevelMetrics(running = false, error = "Нет доступа к микрофону")
                return@thread
            }

            val samples = ShortArray(1024)
            try {
                recorder.startRecording()
                _metrics.value = MicLevelMetrics(running = true)
                while (active) {
                    val read = recorder.read(samples, 0, samples.size)
                    if (read > 0) {
                        var sumSq = 0.0
                        var peak = 0
                        for (i in 0 until read) {
                            val s = samples[i].toInt()
                            sumSq += s.toDouble() * s.toDouble()
                            val a = abs(s)
                            if (a > peak) peak = a
                        }
                        val rmsNorm = sqrt(sumSq / read) / 32768.0
                        val peakNorm = peak / 32768.0
                        val rmsDb = (20.0 * log10(max(rmsNorm, 1e-4))).toFloat().coerceIn(-60f, 0f)
                        val peakDb = (20.0 * log10(max(peakNorm, 1e-4))).toFloat().coerceIn(-60f, 0f)
                        _metrics.value = MicLevelMetrics(running = true, rmsDbfs = rmsDb, peakDbfs = peakDb)
                    }
                }
            } catch (e: Exception) {
                _metrics.value = MicLevelMetrics(running = false, error = e.message ?: "Ошибка теста микрофона")
            } finally {
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
                active = false
                _metrics.value = _metrics.value.copy(running = false)
            }
        }
    }

    fun stop() {
        active = false
        worker = null
        _metrics.value = MicLevelMetrics(running = false)
    }
}
