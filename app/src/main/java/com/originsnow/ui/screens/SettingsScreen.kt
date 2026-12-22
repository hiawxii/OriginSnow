package com.originsnow.ui.screens

import android.content.Intent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.originsnow.config.ConfigKeys
import com.originsnow.ui.ServiceConnectionState
import com.originsnow.ui.XposedServiceRepository
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val serviceState by XposedServiceRepository.serviceState.collectAsState()
    val config by XposedServiceRepository.config.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    fun sendLauncherCommand(action: String, feedback: String) {
        val result = runCatching {
            val intent = Intent(action).setPackage(ConfigKeys.TARGET_LAUNCHER_PACKAGE)
            context.sendBroadcast(intent)
        }
        scope.launch {
            if (result.isSuccess) {
                snackbarHostState.showSnackbar(feedback)
            } else {
                snackbarHostState.showSnackbar(
                    "Broadcast failed: ${result.exceptionOrNull()?.message ?: "unknown error"}"
                )
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.AcUnit,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "OriginSnow",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "OriginOS 7 Home Screen Snow",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            ConnectionStatusCard(state = serviceState)

            SettingsSectionCard(title = "Snow Physics & Visuals") {
                ToggleSettingRow(
                    title = "Enable Snow",
                    subtitle = "Render interactive snowfall over ${ConfigKeys.TARGET_LAUNCHER_PACKAGE}",
                    checked = config.enabled,
                    onCheckedChange = { enabled ->
                        XposedServiceRepository.updateConfig { it.copy(enabled = enabled) }
                    }
                )

                ToggleSettingRow(
                    title = "Snow on Icons & Widgets",
                    subtitle = "Show or hide snow caps sitting on app icons, folders, and widgets",
                    checked = config.snowCapsEnabled,
                    onCheckedChange = { checked ->
                        XposedServiceRepository.updateConfig { it.copy(snowCapsEnabled = checked) }
                    }
                )

                ToggleSettingRow(
                    title = "Always-On Icon Snow",
                    subtitle = "Keep steady snow caps always visible on icons (turn off for gradual pile-up)",
                    checked = config.alwaysOnCaps,
                    onCheckedChange = { checked ->
                        XposedServiceRepository.updateConfig { it.copy(alwaysOnCaps = checked) }
                    }
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                SliderSettingRow(
                    title = "Icon Edge Curve",
                    valueText = "${(config.capEdgeCurve * 100f).roundToInt()}%",
                    value = config.capEdgeCurve,
                    valueRange = 0f..1.0f,
                    onValueChange = { raw ->
                        val stepped = ((raw * 20f).roundToInt() / 20f).coerceIn(0f, 1.0f)
                        XposedServiceRepository.updateConfig { it.copy(capEdgeCurve = stepped) }
                    }
                )

                SliderSettingRow(
                    title = "Cap Max Height",
                    valueText = String.format(Locale.US, "%.1f dp", config.capMaxHeightDp),
                    value = config.capMaxHeightDp,
                    valueRange = 3f..28f,
                    onValueChange = { raw ->
                        val stepped = ((raw * 2f).roundToInt() / 2f).coerceIn(3f, 28f)
                        XposedServiceRepository.updateConfig { it.copy(capMaxHeightDp = stepped) }
                    }
                )

                SliderSettingRow(
                    title = "Flake Density",
                    valueText = "${config.flakeDensity} flakes",
                    value = config.flakeDensity.toFloat(),
                    valueRange = 20f..360f,
                    onValueChange = { raw ->
                        val clamped = raw.roundToInt().coerceIn(20, 360)
                        XposedServiceRepository.updateConfig { it.copy(flakeDensity = clamped) }
                    }
                )

                SliderSettingRow(
                    title = "Wind Strength",
                    valueText = String.format(Locale.US, "%.2fx", config.windStrength),
                    value = config.windStrength,
                    valueRange = 0f..3.0f,
                    onValueChange = { raw ->
                        val stepped = ((raw * 20f).roundToInt() / 20f).coerceIn(0f, 3.0f)
                        XposedServiceRepository.updateConfig { it.copy(windStrength = stepped) }
                    }
                )

                SliderSettingRow(
                    title = "Melt Speed",
                    valueText = String.format(Locale.US, "%.2fx", config.meltSpeed),
                    value = config.meltSpeed,
                    valueRange = 0f..4.0f,
                    onValueChange = { raw ->
                        val stepped = ((raw * 20f).roundToInt() / 20f).coerceIn(0f, 4.0f)
                        XposedServiceRepository.updateConfig { it.copy(meltSpeed = stepped) }
                    }
                )
            }

            SettingsSectionCard(title = "Performance & Interactivity") {
                Text(
                    text = "FPS Cap (LTPO Refresh Pacing)",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ConfigKeys.VALID_FPS_CAPS.forEach { fps ->
                        FilterChip(
                            selected = config.fpsCap == fps,
                            onClick = {
                                XposedServiceRepository.updateConfig { it.copy(fpsCap = fps) }
                            },
                            label = { Text("$fps Hz") }
                        )
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                ToggleSettingRow(
                    title = "Shake to Clear",
                    subtitle = "Burst all snow caps using linear acceleration sensor",
                    checked = config.shakeToClear,
                    onCheckedChange = { checked ->
                        XposedServiceRepository.updateConfig { it.copy(shakeToClear = checked) }
                    }
                )

                ToggleSettingRow(
                    title = "Swipe Wind",
                    subtitle = "Desktop page swipes push flakes and shed snow caps",
                    checked = config.swipeWind,
                    onCheckedChange = { checked ->
                        XposedServiceRepository.updateConfig { it.copy(swipeWind = checked) }
                    }
                )

                ToggleSettingRow(
                    title = "Hide on Scale Animations",
                    subtitle = "Fade caps during OriginOS Fluid Motion / app launch springs",
                    checked = config.hideOnScaleAnimations,
                    onCheckedChange = { checked ->
                        XposedServiceRepository.updateConfig {
                            it.copy(hideOnScaleAnimations = checked)
                        }
                    }
                )
            }

            SettingsSectionCard(title = "Shelf Calibration & Filters") {
                SliderSettingRow(
                    title = "Icon Top Offset",
                    valueText = String.format(Locale.US, "%+.1f dp", config.iconTopOffsetDp),
                    value = config.iconTopOffsetDp,
                    valueRange = -16f..16f,
                    onValueChange = { raw ->
                        val stepped = ((raw * 2f).roundToInt() / 2f).coerceIn(-16f, 16f)
                        XposedServiceRepository.updateConfig { it.copy(iconTopOffsetDp = stepped) }
                    }
                )

                SliderSettingRow(
                    title = "Widget Top Offset",
                    valueText = String.format(Locale.US, "%+.1f dp", config.widgetTopOffsetDp),
                    value = config.widgetTopOffsetDp,
                    valueRange = -16f..16f,
                    onValueChange = { raw ->
                        val stepped = ((raw * 2f).roundToInt() / 2f).coerceIn(-16f, 16f)
                        XposedServiceRepository.updateConfig { it.copy(widgetTopOffsetDp = stepped) }
                    }
                )

                Spacer(modifier = Modifier.height(6.dp))

                OutlinedTextField(
                    value = config.includedViewFiltersRaw,
                    onValueChange = { text ->
                        XposedServiceRepository.updateConfig {
                            it.copy(includedViewFiltersRaw = text)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Included View Filters (ClassName:offsetDp)") },
                    supportingText = {
                        Text("Comma-separated class/ID substrings, optional :offsetDp (e.g. AtomicCard:2, FolderIcon:-1)")
                    },
                    minLines = 2,
                    maxLines = 4
                )

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = config.excludedViewFiltersRaw,
                    onValueChange = { text ->
                        XposedServiceRepository.updateConfig {
                            it.copy(excludedViewFiltersRaw = text)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Excluded View Class / ID Filters") },
                    supportingText = {
                        Text("Comma-separated substrings to ignore as shelves")
                    },
                    minLines = 2,
                    maxLines = 4
                )

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = config.excludedActivitiesRaw,
                    onValueChange = { text ->
                        XposedServiceRepository.updateConfig {
                            it.copy(excludedActivitiesRaw = text)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Excluded Activity Class Substrings") },
                    supportingText = {
                        Text("Automatically hide overlay on matching launcher sub-activities")
                    },
                    minLines = 2,
                    maxLines = 4
                )
            }

            SettingsSectionCard(title = "Debug Toolkit & Launcher Actions") {
                ToggleSettingRow(
                    title = "Debug Mode Overlay",
                    subtitle = "Draw shelf bounding boxes, landing lines, and class/type/offset labels",
                    checked = config.debugMode,
                    onCheckedChange = { checked ->
                        XposedServiceRepository.updateConfig { it.copy(debugMode = checked) }
                    }
                )

                Spacer(modifier = Modifier.height(10.dp))

                Button(
                    onClick = {
                        sendLauncherCommand(
                            action = ConfigKeys.ACTION_DUMP_VIEW_TREE,
                            feedback = "Dump requested — inspect via: adb logcat -s ${ConfigKeys.DUMP_LOG_TAG}"
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Rounded.BugReport,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Dump Launcher View Tree")
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = {
                            sendLauncherCommand(
                                action = ConfigKeys.ACTION_REFRESH_SHELVES,
                                feedback = "Requested immediate shelf rescan"
                            )
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Refresh Shelves")
                    }

                    FilledTonalButton(
                        onClick = {
                            sendLauncherCommand(
                                action = ConfigKeys.ACTION_CLEAR_SNOW,
                                feedback = "Cleared all accumulated snow"
                            )
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Clear All Snow")
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedButton(
                    onClick = {
                        XposedServiceRepository.resetToDefaults()
                        scope.launch {
                            snackbarHostState.showSnackbar("All settings reset to defaults")
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Rounded.RestartAlt,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Reset to Defaults")
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ConnectionStatusCard(state: ServiceConnectionState) {
    val isHealthy = state.connected && state.scopeContainsLauncher
    val containerColor = when {
        isHealthy -> MaterialTheme.colorScheme.primaryContainer
        state.connected -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.errorContainer
    }
    val contentColor = when {
        isHealthy -> MaterialTheme.colorScheme.onPrimaryContainer
        state.connected -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onErrorContainer
    }

    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(
            containerColor = containerColor,
            contentColor = contentColor
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (isHealthy) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                contentDescription = null,
                modifier = Modifier.size(28.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                val headline = if (state.connected) {
                    "${state.frameworkName} ${state.frameworkVersion} (API ${state.apiVersion})".trim()
                } else {
                    state.frameworkName
                }
                Text(
                    text = headline,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = state.statusNote,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun ToggleSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
private fun SliderSettingRow(
    title: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange
        )
    }
}
