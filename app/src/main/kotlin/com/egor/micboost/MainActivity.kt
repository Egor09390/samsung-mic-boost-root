package com.egor.micboost

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.egor.micboost.core.AlsaBridge
import com.egor.micboost.core.MicBoostCoordinator
import com.egor.micboost.core.MicTester
import com.egor.micboost.core.VoiceInputHelper
import com.egor.micboost.model.AppEntry
import com.egor.micboost.model.CuratedPackages
import com.egor.micboost.model.EngineMode
import com.egor.micboost.service.MicBoostService
import com.egor.micboost.ui.MicBoostTheme
import com.egor.micboost.ui.MicScreen
import com.egor.micboost.ui.SettingsScreen
import com.egor.micboost.ui.WhitelistSheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class MainTab(val title: String) {
    MIC("Микрофон"),
    SETTINGS("Настройки"),
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MicBoostCoordinator.init(applicationContext)
        enableEdgeToEdge()
        setContent {
            MicBoostTheme {
                MicBoostRootApp()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MicBoostRootApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val settings by MicBoostCoordinator.settings.collectAsStateWithLifecycle()
    val runtime by MicBoostCoordinator.runtime.collectAsStateWithLifecycle()
    val probe by MicBoostCoordinator.probe.collectAsStateWithLifecycle()

    val micTester = remember { MicTester() }
    val micMetrics by micTester.metrics.collectAsStateWithLifecycle()
    DisposableEffect(Unit) {
        onDispose { micTester.stop() }
    }

    var selectedTab by rememberSaveable { mutableStateOf(MainTab.MIC) }
    var busy by remember { mutableStateOf(false) }
    var showWhitelist by remember { mutableStateOf(false) }
    var appCatalog by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var voiceEnv by remember { mutableStateOf(VoiceInputHelper.inspect(context)) }

    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            micTester.start()
        } else {
            Toast.makeText(context, "Нужно разрешение микрофона только для теста уровня", Toast.LENGTH_SHORT).show()
        }
    }

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            MicBoostCoordinator.probeHardware(context)
            appCatalog = MicBoostCoordinator.loadAppCatalog(context, settings.whitelistedPackages)
        }
    }

    fun applyEnableState(nextEnabled: Boolean, nextMode: EngineMode = settings.engineMode) {
        scope.launch {
            busy = true
            val updated = MicBoostCoordinator.updateSettings(context) {
                it.copy(enabled = nextEnabled, engineMode = nextMode)
            }
            if (!nextEnabled) {
                MicBoostService.stop(context)
                withContext(Dispatchers.IO) {
                    MicBoostCoordinator.resetAllToStock(context)
                }
            } else {
                if (nextMode == EngineMode.XML_BIND_MOUNT) {
                    MicBoostService.stop(context)
                    val (ok, msg) = withContext(Dispatchers.IO) {
                        MicBoostCoordinator.applyXmlBoost(updated)
                    }
                    withContext(Dispatchers.IO) { MicBoostCoordinator.probeHardware(context) }
                    MicBoostCoordinator.publishRuntime(
                        MicBoostCoordinator.runtime.value.copy(lastActionLog = msg)
                    )
                    if (!ok) {
                        MicBoostCoordinator.updateSettings(context) { it.copy(enabled = false) }
                    }
                } else {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    MicBoostService.start(context)
                }
            }
            busy = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("MicBoost Root", fontWeight = FontWeight.SemiBold) }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == MainTab.MIC,
                    onClick = { selectedTab = MainTab.MIC },
                    icon = { Icon(Icons.Filled.Mic, contentDescription = null) },
                    label = { Text(MainTab.MIC.title) },
                )
                NavigationBarItem(
                    selected = selectedTab == MainTab.SETTINGS,
                    onClick = {
                        voiceEnv = VoiceInputHelper.inspect(context)
                        selectedTab = MainTab.SETTINGS
                    },
                    icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                    label = { Text(MainTab.SETTINGS.title) },
                )
            }
        }
    ) { padding ->
        Box(modifier = Modifier.padding(padding)) {
            when (selectedTab) {
                MainTab.MIC -> MicScreen(
                    settings = settings,
                    runtime = runtime,
                    micMetrics = micMetrics,
                    busy = busy,
                    onToggleMaster = { checked -> applyEnableState(checked) },
                    onBoostChange = { db ->
                        MicBoostCoordinator.updateSettings(context) { it.copy(boostDb = db) }
                    },
                    onModeChange = { mode ->
                        if (settings.enabled) {
                            applyEnableState(true, mode)
                        } else {
                            MicBoostCoordinator.updateSettings(context) { it.copy(engineMode = mode) }
                        }
                    },
                    onApplyXmlNow = { applyEnableState(true, EngineMode.XML_BIND_MOUNT) },
                    onOpenWhitelist = {
                        scope.launch {
                            appCatalog = withContext(Dispatchers.IO) {
                                MicBoostCoordinator.loadAppCatalog(context, settings.whitelistedPackages)
                            }
                            showWhitelist = true
                        }
                    },
                    onResetToStock = {
                        scope.launch {
                            busy = true
                            MicBoostService.stop(context)
                            withContext(Dispatchers.IO) { MicBoostCoordinator.resetAllToStock(context) }
                            busy = false
                        }
                    },
                    onToggleMicTest = {
                        if (micMetrics.running) {
                            micTester.stop()
                        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            micTester.start()
                        } else {
                            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                )

                MainTab.SETTINGS -> SettingsScreen(
                    settings = settings,
                    runtime = runtime,
                    probe = probe,
                    voiceEnv = voiceEnv,
                    busy = busy,
                    onUpdateSettings = { transform ->
                        MicBoostCoordinator.updateSettings(context, transform)
                    },
                    onRescanHardware = {
                        scope.launch {
                            busy = true
                            withContext(Dispatchers.IO) { MicBoostCoordinator.probeHardware(context) }
                            voiceEnv = VoiceInputHelper.inspect(context)
                            busy = false
                        }
                    },
                    onOpenVoiceInputSettings = {
                        VoiceInputHelper.openVoiceInputSettings(context)
                    },
                    onCopyDiagnostics = {
                        scope.launch {
                            val report = withContext(Dispatchers.IO) {
                                buildDiagnosticsReport(context, settings, runtime, voiceEnv)
                            }
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("MicBoost Diagnostics", report))
                            Toast.makeText(context, "Диагностика скопирована в буфер обмена", Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }
        }
    }

    if (showWhitelist) {
        WhitelistSheet(
            entries = appCatalog,
            onToggleApp = { pkg, checked ->
                if (pkg in CuratedPackages.DIALER_PACKAGES) return@WhitelistSheet
                val updated = MicBoostCoordinator.updateSettings(context) { s ->
                    val nextSet = if (checked) s.whitelistedPackages + pkg else s.whitelistedPackages - pkg
                    s.copy(whitelistedPackages = nextSet)
                }
                appCatalog = appCatalog.map { entry ->
                    if (entry.packageName == pkg) entry.copy(selected = checked) else entry
                }
                if (updated.whitelistedPackages != settings.whitelistedPackages) {
                    // Reload sorting subtly omitted during active toggling to keep list stable
                }
            },
            onAddCustomPackage = { pkg ->
                val updated = MicBoostCoordinator.updateSettings(context) { s ->
                    s.copy(whitelistedPackages = s.whitelistedPackages + pkg)
                }
                appCatalog = MicBoostCoordinator.loadAppCatalog(context, updated.whitelistedPackages)
            },
            onDismiss = { showWhitelist = false },
        )
    }
}

private fun buildDiagnosticsReport(
    context: Context,
    settings: com.egor.micboost.model.MicBoostSettings,
    runtime: com.egor.micboost.model.BoostRuntimeStatus,
    voiceEnv: com.egor.micboost.core.VoiceInputEnvironment,
): String {
    val probe = MicBoostCoordinator.probeHardware(context)
    val allCards = AlsaBridge.probe(context, includeAll = true)
    return buildString {
        appendLine("=== MicBoost Root Diagnostics ===")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (SDK ${Build.VERSION.SDK_INT})")
        appendLine("Mode: ${settings.engineMode.id}, enabled=${settings.enabled}, boost=+${settings.boostDb}dB, perApp=${settings.perAppOnly}, callSafety=${settings.callSafetyEnabled}")
        appendLine("Whitelist (${settings.whitelistedPackages.size}): ${settings.whitelistedPackages.joinToString()}")
        appendLine("IME: ${voiceEnv.defaultIme}, VoiceRecognizer: ${voiceEnv.voiceRecognizer}")
        appendLine("--- Probe Summary ---")
        appendLine(probe.summaryLog)
        appendLine("--- Last Runtime Log ---")
        appendLine(runtime.lastActionLog)
        appendLine("--- All Writable Integer ALSA Controls ---")
        allCards.forEach { card ->
            appendLine("Card ${card.card} (${card.id} / ${card.name}):")
            card.controls.take(120).forEach { ctl ->
                appendLine("  [${ctl.numid}] ${ctl.name}: val=${ctl.values} min=${ctl.min} max=${ctl.max} tlv=${ctl.hasTlv} stepDbX100=${ctl.stepDbX100} cand=${ctl.candidate}")
            }
        }
    }
}
