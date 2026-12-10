package com.echidna.mic

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val dark = isSystemInDarkTheme()
            val scheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (dark) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)
            } else {
                if (dark) darkColorScheme() else lightColorScheme()
            }
            MaterialTheme(colorScheme = scheme) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    EchidnaMicApp()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EchidnaMicApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var tab by remember { mutableIntStateOf(0) }
    var rootGranted by remember { mutableStateOf<Boolean?>(null) }
    var rootManagerName by remember { mutableStateOf("Проверка...") }
    var mixerFiles by remember { mutableStateOf<List<MixerFileInfo>>(emptyList()) }

    var boostDb by remember { mutableIntStateOf(PrefsStore.getBoostDb(context)) }
    var targetScope by remember { mutableStateOf(PrefsStore.getScope(context)) }
    var applyOnBoot by remember { mutableStateOf(PrefsStore.isApplyOnBoot(context)) }
    var busy by remember { mutableStateOf(false) }
    var statusBanner by remember { mutableStateOf<ApplyOutcome?>(null) }

    fun refreshAll() {
        scope.launch {
            busy = true
            val (ok, mgr) = withContext(Dispatchers.IO) { RootShell.checkRoot() }
            rootGranted = ok
            rootManagerName = mgr
            mixerFiles = if (ok) {
                withContext(Dispatchers.IO) { MixerPatcher.discoverMixerFiles() }
            } else {
                emptyList()
            }
            busy = false
        }
    }

    LaunchedEffect(Unit) {
        refreshAll()
    }

    val isMountedActive = mixerFiles.any { it.isMounted }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (tab == 0) "Echidna Mic" else "Настройки") }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Icon(Icons.Filled.Mic, contentDescription = null) },
                    label = { Text("Микрофон") }
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                    label = { Text("Настройки") }
                )
            }
        }
    ) { innerPadding ->
        if (tab == 0) {
            MicMainScreen(
                modifier = Modifier.padding(innerPadding),
                rootGranted = rootGranted,
                rootManagerName = rootManagerName,
                isMountedActive = isMountedActive,
                mixerFiles = mixerFiles,
                boostDb = boostDb,
                targetScope = targetScope,
                busy = busy,
                statusBanner = statusBanner,
                onBoostChange = {
                    boostDb = it
                    PrefsStore.setBoostDb(context, it)
                },
                onScopeChange = {
                    targetScope = it
                    PrefsStore.setScope(context, it)
                },
                onApply = {
                    scope.launch {
                        busy = true
                        val outcome = withContext(Dispatchers.IO) {
                            MixerPatcher.applyBoost(context, boostDb, targetScope, restartAudio = true)
                        }
                        statusBanner = outcome
                        if (outcome.success) {
                            PrefsStore.setActive(context, true)
                        }
                        mixerFiles = withContext(Dispatchers.IO) { MixerPatcher.discoverMixerFiles() }
                        busy = false
                    }
                },
                onRestore = {
                    scope.launch {
                        busy = true
                        val outcome = withContext(Dispatchers.IO) {
                            MixerPatcher.restoreStock(restartAudio = true)
                        }
                        statusBanner = outcome
                        PrefsStore.setActive(context, false)
                        mixerFiles = withContext(Dispatchers.IO) { MixerPatcher.discoverMixerFiles() }
                        busy = false
                    }
                },
                onRefresh = { refreshAll() }
            )
        } else {
            SettingsTabScreen(
                modifier = Modifier.padding(innerPadding),
                rootGranted = rootGranted,
                rootManagerName = rootManagerName,
                mixerFiles = mixerFiles,
                applyOnBoot = applyOnBoot,
                busy = busy,
                onApplyOnBootChange = {
                    applyOnBoot = it
                    PrefsStore.setApplyOnBoot(context, it)
                },
                onRestartAudio = {
                    scope.launch {
                        busy = true
                        withContext(Dispatchers.IO) { MixerPatcher.restartAudioHal() }
                        statusBanner = ApplyOutcome(true, "Аудиосервис перезапущен.")
                        busy = false
                    }
                },
                onRefresh = { refreshAll() }
            )
        }
    }
}

@Composable
private fun MicMainScreen(
    modifier: Modifier = Modifier,
    rootGranted: Boolean?,
    rootManagerName: String,
    isMountedActive: Boolean,
    mixerFiles: List<MixerFileInfo>,
    boostDb: Int,
    targetScope: TargetScope,
    busy: Boolean,
    statusBanner: ApplyOutcome?,
    onBoostChange: (Int) -> Unit,
    onScopeChange: (TargetScope) -> Unit,
    onApply: () -> Unit,
    onRestore: () -> Unit,
    onRefresh: () -> Unit,
) {
    val activeColor by animateColorAsState(
        targetValue = when {
            rootGranted == false -> MaterialTheme.colorScheme.errorContainer
            isMountedActive -> MaterialTheme.colorScheme.primaryContainer
            else -> MaterialTheme.colorScheme.surfaceVariant
        },
        label = "statusCard"
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = activeColor)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = when {
                            rootGranted == false -> Icons.Filled.ErrorOutline
                            isMountedActive -> Icons.Filled.CheckCircle
                            else -> Icons.Filled.GraphicEq
                        },
                        contentDescription = null,
                        tint = if (rootGranted == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(26.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            rootGranted == null -> "Проверка Root..."
                            rootGranted == false -> "Нет прав Root"
                            isMountedActive -> "Усиление активно (+${boostDb} дБ)"
                            else -> "Готово к работе (Сток)"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (rootGranted == true) {
                            "$rootManagerName · Без модулей · Файлов микшера: ${mixerFiles.size}"
                        } else {
                            "Выдайте root в KernelSU / Magisk и нажмите Обновить"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Усиление микрофона",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "+$boostDb дБ",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Slider(
                    value = boostDb.toFloat(),
                    onValueChange = { onBoostChange(it.roundToInt()) },
                    valueRange = 2f..24f,
                    steps = 21,
                    enabled = !busy
                )

                Text(
                    text = "Рекомендуется +10…+16 дБ для тихой речи при диктовке ИИ.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Text(
                    text = "Профиль микрофона:",
                    style = MaterialTheme.typography.labelLarge
                )

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    TargetScope.entries.forEach { item ->
                        FilterChip(
                            selected = targetScope == item,
                            onClick = { onScopeChange(item) },
                            label = { Text(item.title) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                Text(
                    text = targetScope.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (rootGranted == true) {
            Button(
                onClick = onApply,
                enabled = !busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(10.dp))
                    Text("Применяю...")
                } else {
                    Text(
                        text = if (isMountedActive) "Обновить усиление (+${boostDb} дБ)" else "Применить усиление (+${boostDb} дБ)",
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (isMountedActive) {
                OutlinedButton(
                    onClick = onRestore,
                    enabled = !busy,
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Filled.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Сбросить (Вернуть сток)")
                }
            }
        } else {
            Button(
                onClick = onRefresh,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Проверить Root снова")
            }
        }

        statusBanner?.let { banner ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (banner.success) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.errorContainer
                    }
                )
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = banner.message,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (banner.details.isNotBlank()) {
                        Text(
                            text = banner.details,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        LiveMicMeterCard()
    }
}

@Composable
private fun LiveMicMeterCard() {
    val context = LocalContext.current
    var monitoring by remember { mutableStateOf(false) }
    var dbLevel by remember { mutableFloatStateOf(-60f) }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) monitoring = true
    }

    LaunchedEffect(monitoring) {
        if (!monitoring) {
            dbLevel = -60f
            return@LaunchedEffect
        }
        withContext(Dispatchers.IO) {
            val sampleRate = 16000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(2048)

            val recorder = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf
                )
            } catch (_: SecurityException) {
                null
            }

            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                monitoring = false
                return@withContext
            }

            val buf = ShortArray(minBuf / 2)
            try {
                recorder.startRecording()
                while (isActive && monitoring) {
                    val read = recorder.read(buf, 0, buf.size)
                    if (read > 0) {
                        var sum = 0.0
                        for (i in 0 until read) {
                            val s = buf[i].toDouble() / 32768.0
                            sum += s * s
                        }
                        val rms = sqrt(sum / read).coerceAtLeast(1e-6)
                        val db = (20.0 * log10(rms)).toFloat().coerceIn(-60f, 0f)
                        dbLevel = db
                    }
                }
            } finally {
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { monitoring = false }
    }

    val progress = ((dbLevel + 60f) / 60f).coerceIn(0f, 1f)

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Проверка микрофона (Диктовка)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (monitoring) "Уровень: ${dbLevel.roundToInt()} dBFS" else "Нажмите для проверки чувствительности",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(
                    onClick = {
                        if (monitoring) {
                            monitoring = false
                        } else {
                            val granted = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.RECORD_AUDIO
                            ) == PackageManager.PERMISSION_GRANTED
                            if (granted) {
                                monitoring = true
                            } else {
                                permLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }
                    }
                ) {
                    Icon(
                        imageVector = if (monitoring) Icons.Filled.Stop else Icons.Filled.Mic,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (monitoring) "Стоп" else "Тест")
                }
            }
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
            )
        }
    }
}

@Composable
private fun SettingsTabScreen(
    modifier: Modifier = Modifier,
    rootGranted: Boolean?,
    rootManagerName: String,
    mixerFiles: List<MixerFileInfo>,
    applyOnBoot: Boolean,
    busy: Boolean,
    onApplyOnBootChange: (Boolean) -> Unit,
    onRestartAudio: () -> Unit,
    onRefresh: () -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Автозапуск и сервис",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Применять после перезагрузки", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Автоматически восстанавливает усиление при включении телефона без модулей KernelSU.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = applyOnBoot, onCheckedChange = onApplyOnBootChange)
                }

                OutlinedButton(
                    onClick = onRestartAudio,
                    enabled = !busy && rootGranted == true,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Перезапустить аудиосервис")
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Диагностика микшера",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    OutlinedButton(onClick = onRefresh, enabled = !busy) {
                        Text("Обновить")
                    }
                }
                Text(
                    text = "Root: ${if (rootGranted == true) "Активен ($rootManagerName)" else "Нет"}",
                    style = MaterialTheme.typography.bodyMedium
                )
                if (mixerFiles.isEmpty()) {
                    Text(
                        text = "Конфиги микшера не обнаружены.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    mixerFiles.forEach { file ->
                        Text(
                            text = "• ${file.path} [${if (file.isMounted) "Патч активен" else "Сток"}]",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium
                        )
                        if (file.matchingPaths.isNotEmpty()) {
                            Text(
                                text = "  Пути: ${file.matchingPaths.take(6).joinToString(", ")}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}
