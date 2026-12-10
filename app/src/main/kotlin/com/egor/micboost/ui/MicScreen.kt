package com.egor.micboost.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PauseCircleOutline
import androidx.compose.material.icons.filled.PhonePaused
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.egor.micboost.core.MicLevelMetrics
import com.egor.micboost.model.BoostRuntimeStatus
import com.egor.micboost.model.EngineMode
import com.egor.micboost.model.LiveState
import com.egor.micboost.model.MicBoostSettings
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MicScreen(
    settings: MicBoostSettings,
    runtime: BoostRuntimeStatus,
    micMetrics: MicLevelMetrics,
    busy: Boolean,
    onToggleMaster: (Boolean) -> Unit,
    onBoostChange: (Int) -> Unit,
    onModeChange: (EngineMode) -> Unit,
    onApplyXmlNow: () -> Unit,
    onOpenWhitelist: () -> Unit,
    onResetToStock: () -> Unit,
    onToggleMicTest: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        StatusHeroCard(runtime = runtime)

        MasterToggleCard(
            enabled = settings.enabled,
            mode = settings.engineMode,
            hasRoot = runtime.hasRoot,
            busy = busy,
            onToggle = onToggleMaster,
        )

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Усиление микрофона",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "+${settings.boostDb} dB",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

                Slider(
                    value = settings.boostDb.toFloat(),
                    onValueChange = { onBoostChange(it.roundToInt()) },
                    valueRange = 0f..24f,
                    steps = 23,
                    enabled = !busy,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(8, 12, 16, 20).forEach { presetDb ->
                        FilterChip(
                            selected = settings.boostDb == presetDb,
                            onClick = { onBoostChange(presetDb) },
                            label = { Text("+$presetDb") },
                            enabled = !busy,
                        )
                    }
                }

                Text(
                    text = "Рекомендуется +8…+14 dB. Выше +18 dB возможен фоновый шум и перегруз.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Text(
                    text = "Режим работы",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(top = 4.dp),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    EngineMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.engineMode == mode,
                            onClick = { onModeChange(mode) },
                            label = { Text(mode.label) },
                            enabled = !busy,
                        )
                    }
                }
                Text(
                    text = settings.engineMode.shortDesc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (settings.engineMode == EngineMode.XML_BIND_MOUNT) {
                    Button(
                        onClick = onApplyXmlNow,
                        enabled = !busy && runtime.hasRoot && settings.boostDb > 0,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Применить профиль XML (+${settings.boostDb} dB)")
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FilledTonalButton(
                onClick = onOpenWhitelist,
                modifier = Modifier.weight(1f).height(48.dp),
            ) {
                Icon(Icons.Filled.Apps, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Приложения (${settings.whitelistedPackages.size})")
            }

            OutlinedButton(
                onClick = onResetToStock,
                enabled = !busy && runtime.hasRoot,
                modifier = Modifier.weight(1f).height(48.dp),
            ) {
                Icon(Icons.Filled.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Сброс")
            }
        }

        MicLevelTestCard(
            metrics = micMetrics,
            onToggleTest = onToggleMicTest,
        )
    }
}

@Composable
private fun StatusHeroCard(runtime: BoostRuntimeStatus) {
    val (accent, pill, title, icon) = when (runtime.liveState) {
        LiveState.ACTIVE_BOOSTING -> Quad(AccentGreen, "АКТИВНО", "Усиление работает", Icons.Filled.CheckCircle)
        LiveState.XML_APPLIED -> Quad(AccentGreen, "XML", "Профиль диктовки применён", Icons.Filled.CheckCircle)
        LiveState.STANDBY_WAITING_APP -> Quad(AccentBlue, "ОЖИДАНИЕ", "Мониторинг ИИ-приложений", Icons.Filled.PauseCircleOutline)
        LiveState.PAUSED_IN_CALL -> Quad(AccentAmber, "ЗВОНОК", "Буст снят на время звонка", Icons.Filled.PhonePaused)
        LiveState.NO_ROOT -> Quad(AccentRed, "НЕТ ROOT", "Нужен доступ в KernelSU", Icons.Filled.ErrorOutline)
        LiveState.ERROR -> Quad(AccentRed, "ОШИБКА", "Нужна проверка движка", Icons.Filled.ErrorOutline)
        LiveState.DISABLED -> Quad(MaterialTheme.colorScheme.onSurfaceVariant, "ВЫКЛ", "Микрофон на заводских", Icons.Filled.GraphicEq)
    }
    val animated by animateColorAsState(targetValue = accent, animationSpec = tween(300), label = "heroAccent")

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = animated.copy(alpha = 0.13f)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .background(animated.copy(alpha = 0.22f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(imageVector = icon, contentDescription = null, tint = animated, modifier = Modifier.size(26.dp))
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Surface(
                        color = animated.copy(alpha = 0.22f),
                        contentColor = animated,
                        shape = MaterialTheme.shapes.small,
                    ) {
                        Text(
                            text = pill,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                }
                Text(
                    text = runtime.statusDetail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun MasterToggleCard(
    enabled: Boolean,
    mode: EngineMode,
    hasRoot: Boolean,
    busy: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val container by animateColorAsState(
        targetValue = if (enabled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        animationSpec = tween(250),
        label = "masterBg",
    )
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = container),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Filled.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(28.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (enabled) "MicBoost включён" else "MicBoost выключен",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = if (enabled) "Режим: ${mode.label}" else "Включи для автоматического усиления",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = onToggle,
                enabled = !busy && hasRoot,
            )
        }
    }
}

@Composable
private fun MicLevelTestCard(
    metrics: MicLevelMetrics,
    onToggleTest: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Проверка микрофона (VOICE_RECOGNITION)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (metrics.running) {
                            "Средний: ${metrics.rmsDbfs.roundToInt()} dBFS • Пик: ${metrics.peakDbfs.roundToInt()} dBFS"
                        } else {
                            metrics.error ?: "Скажи тихую фразу до и после буста — увидишь рост уровня"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (metrics.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(8.dp))
                FilledTonalButton(onClick = onToggleTest) {
                    Icon(
                        imageVector = if (metrics.running) Icons.Filled.Stop else Icons.Filled.Mic,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (metrics.running) "Стоп" else "Тест")
                }
            }

            if (metrics.running) {
                val rmsNorm = ((metrics.rmsDbfs + 60f) / 60f).coerceIn(0f, 1f)
                val peakNorm = ((metrics.peakDbfs + 60f) / 60f).coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { rmsNorm },
                    modifier = Modifier.fillMaxWidth().height(8.dp),
                )
                LinearProgressIndicator(
                    progress = { peakNorm },
                    color = if (metrics.peakDbfs > -2f) AccentRed else AccentGreen,
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                )
            }
        }
    }
}

private data class Quad(
    val accent: Color,
    val pill: String,
    val title: String,
    val icon: ImageVector,
)
