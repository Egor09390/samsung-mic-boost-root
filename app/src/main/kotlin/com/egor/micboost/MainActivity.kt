package com.egor.micboost

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val dark = isSystemInDarkTheme()
            val colors = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (dark) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)
            } else {
                if (dark) darkColorScheme() else lightColorScheme()
            }
            MaterialTheme(colorScheme = colors) {
                MicBoostScreen()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MicBoostScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var boostDb by remember { mutableIntStateOf(MicBoostManager.loadBoostDb(context)) }
    var autoBoot by remember { mutableStateOf(MicBoostManager.loadAutoBoot(context)) }
    var includeGeneral by remember { mutableStateOf(MicBoostManager.loadIncludeGeneral(context)) }

    var scanState by remember { mutableStateOf<DeviceScanState?>(null) }
    var busy by remember { mutableStateOf(false) }
    var logText by remember { mutableStateOf("Проверка root-доступа и конфигов микшера...") }

    fun refresh() {
        scope.launch {
            busy = true
            val state = withContext(Dispatchers.IO) { MicBoostManager.scanDevice() }
            scanState = state
            logText = state.detailLog
            busy = false
        }
    }

    LaunchedEffect(Unit) { refresh() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("MicBoost Root", fontWeight = FontWeight.SemiBold) },
                actions = {
                    IconButton(onClick = { if (!busy) refresh() }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Обновить")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            val hasRoot = scanState?.hasRoot == true
            val isActive = scanState?.mountedFiles?.isNotEmpty() == true

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = when {
                        !hasRoot && scanState != null -> MaterialTheme.colorScheme.errorContainer
                        isActive -> MaterialTheme.colorScheme.primaryContainer
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    }
                )
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Icon(
                        imageVector = when {
                            !hasRoot && scanState != null -> Icons.Filled.ErrorOutline
                            isActive -> Icons.Filled.CheckCircle
                            else -> Icons.Filled.GraphicEq
                        },
                        contentDescription = null,
                        modifier = Modifier.size(32.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when {
                                scanState == null -> "Проверка..."
                                !hasRoot -> "Нет Root-доступа"
                                isActive -> "Усиление активно"
                                else -> "Root OK — усиление выключено"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = when {
                                scanState == null -> "Ищем mixer_gains / mixer_paths..."
                                !hasRoot -> "Открой KernelSU Manager -> Суперюзер -> включи MicBoost Root"
                                isActive -> "Подменено файлов: ${scanState!!.mountedFiles.size} (без модулей)"
                                else -> "Найдено XML: ${scanState!!.mixerFiles.size} • звонки не затрагиваются"
                            },
                            style = MaterialTheme.typography.bodySmall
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
                        Text("Усиление микрофона", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "+$boostDb dB",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = boostDb.toFloat(),
                        onValueChange = { boostDb = it.roundToInt() },
                        valueRange = 0f..24f,
                        steps = 23,
                        enabled = !busy
                    )
                    Text(
                        text = "Рекомендуется +8…+14 dB. Выше +18 dB возможен фоновый шум или перегруз.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Все профили записи (кроме звонков)", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Включи, если ИИ-приложение использует общий профиль микрофона",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(checked = includeGeneral, onCheckedChange = { includeGeneral = it }, enabled = !busy)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Автоприменение после перезагрузки", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Восстанавливает усиление при старте Android без модулей",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(checked = autoBoot, onCheckedChange = { autoBoot = it }, enabled = !busy)
                    }
                }
            }

            Button(
                onClick = {
                    scope.launch {
                        busy = true
                        logText = "Применяю усиление +$boostDb dB и перезапускаю аудиосервис..."
                        val res = withContext(Dispatchers.IO) {
                            MicBoostManager.applyBoost(context, boostDb, autoBoot, includeGeneral)
                        }
                        val state = withContext(Dispatchers.IO) { MicBoostManager.scanDevice() }
                        scanState = state
                        logText = res.log
                        busy = false
                    }
                },
                enabled = !busy && hasRoot && boostDb > 0,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
            ) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Применяю...")
                } else {
                    Text("Применить (+$boostDb dB)", fontWeight = FontWeight.Bold)
                }
            }

            OutlinedButton(
                onClick = {
                    scope.launch {
                        busy = true
                        logText = "Сбрасываю на заводские значения..."
                        val res = withContext(Dispatchers.IO) { MicBoostManager.resetToStock(context) }
                        val state = withContext(Dispatchers.IO) { MicBoostManager.scanDevice() }
                        scanState = state
                        logText = res.log
                        busy = false
                    }
                },
                enabled = !busy && hasRoot,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Filled.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Сбросить на заводские")
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Журнал", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = logText,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}
