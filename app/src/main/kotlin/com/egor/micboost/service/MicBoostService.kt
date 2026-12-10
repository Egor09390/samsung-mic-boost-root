package com.egor.micboost.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.egor.micboost.MainActivity
import com.egor.micboost.core.AlsaBridge
import com.egor.micboost.core.AudioSessionProbe
import com.egor.micboost.core.MicBoostCoordinator
import com.egor.micboost.core.PersistentRootSession
import com.egor.micboost.core.RootShell
import com.egor.micboost.model.AlsaTargetPlan
import com.egor.micboost.model.BoostRuntimeStatus
import com.egor.micboost.model.CuratedPackages
import com.egor.micboost.model.EngineMode
import com.egor.micboost.model.LiveState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MicBoostService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var monitorJob: Job? = null
    private val rootSession = PersistentRootSession()

    @Volatile
    private var stockSnapshot: List<AlsaTargetPlan> = emptyList()

    @Volatile
    private var currentlyBoosted = false

    @Volatile
    private var lastBoostDb = -1

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopBoostAndSelf()
                return START_NOT_STICKY
            }
        }

        val notification = buildNotification("Запуск мониторинга микрофона...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }

        MicBoostCoordinator.init(applicationContext)
        startMonitoring()
        return START_STICKY
    }

    override fun onDestroy() {
        restoreIfNeeded()
        monitorJob?.cancel()
        rootSession.close()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startMonitoring() {
        monitorJob?.cancel()
        monitorJob = serviceScope.launch {
            val probe = MicBoostCoordinator.probeHardware(applicationContext)
            if (!probe.hasRoot) {
                MicBoostCoordinator.publishRuntime(
                    BoostRuntimeStatus(
                        liveState = LiveState.NO_ROOT,
                        hasRoot = false,
                        statusDetail = "Root не выдан в KernelSU",
                        lastActionLog = probe.summaryLog,
                    )
                )
                stopSelf()
                return@launch
            }

            val initialSettings = MicBoostCoordinator.settings.value
            if (initialSettings.engineMode == EngineMode.HYBRID && initialSettings.boostDb > 0) {
                MicBoostCoordinator.applyXmlBoost(initialSettings)
            }

            val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            var wasRecording = false
            var lastNotificationText = ""

            while (isActive) {
                val settings = MicBoostCoordinator.settings.value
                if (!settings.enabled || settings.engineMode == EngineMode.XML_BIND_MOUNT) {
                    restoreIfNeeded()
                    stopSelf()
                    return@launch
                }

                // Capture clean stock baseline when NOT boosted, or recompute targets if boostDb changed
                if (!currentlyBoosted && (stockSnapshot.isEmpty() || lastBoostDb != settings.boostDb)) {
                    stockSnapshot = MicBoostCoordinator.getCurrentAlsaTargets(applicationContext, settings.boostDb)
                    lastBoostDb = settings.boostDb
                } else if (currentlyBoosted && lastBoostDb != settings.boostDb && stockSnapshot.isNotEmpty()) {
                    // Recompute boosted targets strictly from saved stockSnapshot (never double-boost)
                    stockSnapshot = stockSnapshot.map { plan ->
                        val origCtl = plan.control.copy(values = plan.originalValues)
                        plan.copy(boostedValues = AlsaBridge.computeTargetValues(origCtl, settings.boostDb))
                    }
                    lastBoostDb = settings.boostDb
                    AlsaBridge.applyPlan(applicationContext, stockSnapshot, useBoosted = true, session = rootSession)
                }

                val snap = AudioSessionProbe.probeSnapshot(applicationContext, rootSession)
                val isRecordingNow = AudioSessionProbe.hasAnyActiveRecording(audioManager) || snap.recordingPackages.isNotEmpty()

                val inCall = settings.callSafetyEnabled && snap.inCallMode
                val matchedPkg = when {
                    inCall -> null
                    !settings.perAppOnly -> snap.foregroundPackage ?: snap.recordingPackages.firstOrNull() ?: "system"
                    else -> {
                        val fgMatch = snap.foregroundPackage?.takeIf { it in settings.whitelistedPackages }
                        val recMatch = snap.recordingPackages.firstOrNull { it in settings.whitelistedPackages }
                        fgMatch ?: recMatch
                    }
                }

                val shouldBoost = !inCall && settings.boostDb > 0 && stockSnapshot.isNotEmpty() &&
                    (!settings.perAppOnly || matchedPkg != null)

                if (shouldBoost) {
                    val streamJustStarted = !wasRecording && isRecordingNow
                    if (!currentlyBoosted || streamJustStarted) {
                        val ok = AlsaBridge.applyPlan(applicationContext, stockSnapshot, useBoosted = true, session = rootSession)
                        currentlyBoosted = ok
                        if (streamJustStarted && ok) {
                            // Re-assert right after HAL startInput finishes configuring mixer routes
                            delay(160)
                            AlsaBridge.applyPlan(applicationContext, stockSnapshot, useBoosted = true, session = rootSession)
                        }
                    }
                } else if (currentlyBoosted) {
                    AlsaBridge.applyPlan(applicationContext, stockSnapshot, useBoosted = false, session = rootSession)
                    currentlyBoosted = false
                }

                wasRecording = isRecordingNow

                val liveState = when {
                    inCall -> LiveState.PAUSED_IN_CALL
                    stockSnapshot.isEmpty() -> LiveState.ERROR
                    shouldBoost && currentlyBoosted -> LiveState.ACTIVE_BOOSTING
                    else -> LiveState.STANDBY_WAITING_APP
                }
                val detail = when (liveState) {
                    LiveState.PAUSED_IN_CALL -> "Пауза для звонка (${snap.callReason ?: "Телефон"})"
                    LiveState.ERROR -> "Не найдены ALSA-регуляторы захвата (попробуй режим XML)"
                    LiveState.ACTIVE_BOOSTING -> {
                        val appLabel = matchedPkg?.let { CuratedPackages.curatedLabel(it) ?: it } ?: "Все приложения"
                        "Активно +${settings.boostDb} dB • $appLabel"
                    }
                    LiveState.STANDBY_WAITING_APP -> {
                        val cur = snap.foregroundPackage?.let { CuratedPackages.curatedLabel(it) ?: it }
                        if (cur != null) "Ожидание ИИ-приложения (сейчас: $cur)" else "Ожидание выбранного ИИ-приложения..."
                    }
                    else -> ""
                }

                MicBoostCoordinator.publishRuntime(
                    MicBoostCoordinator.runtime.value.copy(
                        liveState = liveState,
                        activePackage = matchedPkg,
                        statusDetail = detail,
                        hasRoot = true,
                        alsaTargetsCount = stockSnapshot.size,
                    )
                )

                if (detail != lastNotificationText) {
                    lastNotificationText = detail
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(NOTIF_ID, buildNotification(detail))
                }

                delay(settings.pollIntervalMs)
            }
        }
    }

    private fun restoreIfNeeded() {
        if (currentlyBoosted && stockSnapshot.isNotEmpty()) {
            AlsaBridge.applyPlan(applicationContext, stockSnapshot, useBoosted = false)
            currentlyBoosted = false
        }
    }

    private fun stopBoostAndSelf() {
        MicBoostCoordinator.updateSettings(applicationContext) { it.copy(enabled = false) }
        restoreIfNeeded()
        if (MicBoostCoordinator.settings.value.engineMode == EngineMode.HYBRID) {
            MicBoostCoordinator.resetAllToStock(applicationContext)
        } else {
            MicBoostCoordinator.publishRuntime(
                MicBoostCoordinator.runtime.value.copy(
                    liveState = LiveState.DISABLED,
                    activePackage = null,
                    statusDetail = "Усиление выключено",
                )
            )
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "MicBoost Монитор",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Отслеживает выбранные ИИ-приложения и отключает буст при звонках"
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = Intent(this, MicBoostService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("MicBoost Root")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openPi)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Выключить", stopPi)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "micboost_monitor"
        private const val NOTIF_ID = 4102
        const val ACTION_STOP = "com.egor.micboost.ACTION_STOP"

        fun start(context: Context) {
            val intent = Intent(context, MicBoostService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, MicBoostService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }
}
