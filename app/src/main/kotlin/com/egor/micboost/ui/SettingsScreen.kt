package com.egor.micboost.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SettingsVoice
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.egor.micboost.core.VoiceInputEnvironment
import com.egor.micboost.model.BoostRuntimeStatus
import com.egor.micboost.model.HardwareProbeResult
import com.egor.micboost.model.MicBoostSettings

@Composable
fun SettingsScreen(
    settings: MicBoostSettings,
    runtime: BoostRuntimeStatus,
    probe: HardwareProbeResult?,
    voiceEnv: VoiceInputEnvironment,
    busy: Boolean,
    onUpdateSettings: ((MicBoostSettings) -> MicBoostSettings) -> Unit,
    onRescanHardware: () -> Unit,
    onOpenVoiceInputSettings: () -> Unit,
    onCopyDiagnostics: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "Настройки",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )

        SectionCard(title = "1. KernelSU и аудиосистема") {
            InfoRow("Root-доступ", if (runtime.hasRoot) "Выдан (uid=0)" else "Не выдан")
            InfoRow("ALSA звуковых карт", "${probe?.cards?.size ?: runtime.alsaCardsCount}")
            InfoRow("ALSA-контролов захвата", "${probe?.selectedAlsaTargets?.size ?: runtime.alsaTargetsCount}")
            InfoRow("XML микшера найдено", "${probe?.mixerFiles?.size ?: runtime.mixerFilesCount}")
            InfoRow("Активных XML bind-mount", "${probe?.mountedFiles?.size ?: runtime.xmlMountedCount}")
            OutlinedButton(
                onClick = onRescanHardware,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Пересканировать железо и XML")
            }
        }

        SectionCard(title = "2. Безопасность звонков и фильтрация") {
            SettingToggleRow(
                title = "Пауза при телефонном звонке",
                subtitle = "Мгновенно возвращает заводской звук при MODE_IN_CALL, VoIP и открытии звонилки",
                checked = settings.callSafetyEnabled,
                onCheckedChange = { v -> onUpdateSettings { it.copy(callSafetyEnabled = v) } },
            )
            SettingToggleRow(
                title = "Только выбранные ИИ-приложения",
                subtitle = "В ALSA-режиме усиливает микрофон только в программах из белого списка",
                checked = settings.perAppOnly,
                onCheckedChange = { v -> onUpdateSettings { it.copy(perAppOnly = v) } },
            )
            SettingToggleRow(
                title = "Изоляция общих XML-путей от звонков",
                subtitle = "Не меняет общие sub-path (main-mic), если они используются в voice-call",
                checked = settings.protectSharedXmlPaths,
                onCheckedChange = { v -> onUpdateSettings { it.copy(protectSharedXmlPaths = v) } },
            )
            SettingToggleRow(
                title = "Разрешить общие профили микрофона (XML)",
                subtitle = "Только если на твоей прошивке нет отдельной секции voice-rec",
                checked = settings.includeGeneralMicXml,
                onCheckedChange = { v -> onUpdateSettings { it.copy(includeGeneralMicXml = v) } },
            )
        }

        SectionCard(title = "3. Распознавание «Русский + English»") {
            InfoRow("Текущая клавиатура", voiceEnv.defaultIme.substringAfterLast('/'))
            InfoRow("Голосовой движок", voiceEnv.voiceRecognizer.substringAfterLast('/'))
            InfoRow(
                "Мультиязычный Whisper",
                if (voiceEnv.whisperOrMultilingualDetected) "Обнаружен (FUTO / Wispr)" else "Не обнаружен",
            )
            Text(
                text = "Усиление микрофона убирает потерю тихих слов, но переключение между русским и английским зависит от самого движка речи. Для RU+EN используй кнопку микрофона внутри нативных ИИ-приложений (ChatGPT, Gemini) или FUTO Voice Input (модель Whisper Multilingual).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = onOpenVoiceInputSettings,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.SettingsVoice, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Открыть настройки голосового ввода")
            }
        }

        SectionCard(title = "4. Автозапуск и интервал опроса") {
            SettingToggleRow(
                title = "Автозапуск после перезагрузки",
                subtitle = "Восстанавливает выбранный режим работы при старте системы (BOOT_COMPLETED)",
                checked = settings.autoStartOnBoot,
                onCheckedChange = { v -> onUpdateSettings { it.copy(autoStartOnBoot = v) } },
            )
            Text(
                text = "Частота отслеживания активного приложения (ALSA)",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(250L to "Быстро 250мс", 400L to "400мс", 800L to "Эконом 800мс").forEach { (ms, label) ->
                    FilterChip(
                        selected = settings.pollIntervalMs == ms,
                        onClick = { onUpdateSettings { it.copy(pollIntervalMs = ms) } },
                        label = { Text(label) },
                    )
                }
            }
            Text(
                text = "Совет: в шторку быстрых настроек One UI можно добавить плитку «MicBoost Root» для включения в один свайп.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionCard(title = "5. Диагностика и журнал") {
            OutlinedButton(
                onClick = onCopyDiagnostics,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Скопировать полный отчёт диагностики")
            }
            Text(
                text = runtime.lastActionLog.ifBlank { probe?.summaryLog.orEmpty() }.ifBlank { "Лог пока пуст." },
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            content()
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
