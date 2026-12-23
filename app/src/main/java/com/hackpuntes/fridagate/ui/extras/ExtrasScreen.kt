package com.hackpuntes.fridagate.ui.extras

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import com.hackpuntes.fridagate.ui.components.AppPicker
import com.hackpuntes.fridagate.ui.components.LoadingOverlay
import com.hackpuntes.fridagate.ui.components.LogPanel
import com.hackpuntes.fridagate.ui.components.PanelCard
import com.hackpuntes.fridagate.ui.theme.FridagateTheme
import com.hackpuntes.fridagate.ui.theme.TerminalColors
import com.hackpuntes.fridagate.ui.theme.accentButtonColors
import com.hackpuntes.fridagate.ui.theme.accentSwitchColors
import com.hackpuntes.fridagate.utils.InstalledApps
import com.hackpuntes.fridagate.utils.ScriptUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun ExtrasScreen() {
    val context = LocalContext.current
    val viewModel: ExtrasViewModel = viewModel()

    val targetPackage          by viewModel.targetPackage.collectAsState()
    val scripts                by viewModel.scripts.collectAsState()
    val enabledScripts         by viewModel.enabledScripts.collectAsState()

    // System file picker; any type, since .js files rarely carry a JavaScript MIME type
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importScript(uri)
    }
    val isLoading              by viewModel.isLoading.collectAsState()
    val logs                   by viewModel.logs.collectAsState()
    val status                 by viewModel.status.collectAsState()
    val serverVersion          by viewModel.serverVersion.collectAsState()
    val isFridaInjectInstalled by viewModel.isFridaInjectInstalled.collectAsState()
    val fridaInjectVersion     by viewModel.fridaInjectVersion.collectAsState()
    val installedApps          by viewModel.installedApps.collectAsState()

    LifecycleResumeEffect(viewModel) {
        viewModel.refreshQuietly()
        onPauseOrDispose { }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {

            // ── Beta warning banner ────────────────────────────────────────────
            PanelCard(
                containerColor = FridagateTheme.colors.warningSoft,
                borderColor = FridagateTheme.colors.warning.copy(alpha = 0.4f)
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = FridagateTheme.colors.warning,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "Experimental — some apps may not work. Report issues at github.com/JavierOlmedo/Fridagate/issues",
                        style = MaterialTheme.typography.bodySmall,
                        color = FridagateTheme.colors.warning
                    )
                }
            }

            // ── Banner ─────────────────────────────────────────────────────────
            PanelCard(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                borderColor = FridagateTheme.colors.accent.copy(alpha = 0.4f)
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Science,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(32.dp)
                    )
                    Column {
                        Text(
                            text = "Bypass Injection",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            text = "Select a target app, enable scripts and launch.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // ── Environment ────────────────────────────────────────────────────
            EnvironmentCard(
                isFridaInjectInstalled = isFridaInjectInstalled,
                fridaInjectVersion     = fridaInjectVersion,
                serverVersion          = serverVersion,
                isLoading              = isLoading,
                onRefresh              = { viewModel.refreshStatus() },
                onDownload             = { viewModel.downloadFridaInject() }
            )

            // ── Target package ─────────────────────────────────────────────────
            TargetPackageCard(
                apps     = installedApps,
                selected = targetPackage,
                enabled  = !isLoading,
                onSelect = { viewModel.setTargetPackage(it) }
            )

            // ── Script toggles ─────────────────────────────────────────────────
            ScriptsCard(
                scripts        = scripts,
                enabledScripts = enabledScripts,
                isLoading      = isLoading,
                context        = context,
                onToggle       = { viewModel.toggleScript(it) },
                onImport       = { importLauncher.launch(arrayOf("*/*")) },
                onDelete       = { viewModel.deleteScript(it) }
            )

            // ── Single Launch button ───────────────────────────────────────────
            Button(
                onClick  = { viewModel.launch() },
                modifier = Modifier.fillMaxWidth(),
                enabled  = !isLoading && isFridaInjectInstalled,
                colors   = accentButtonColors()
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Launch with Bypass", fontSize = 16.sp, modifier = Modifier.padding(vertical = 4.dp))
            }

            if (!isFridaInjectInstalled) {
                Text(
                    text  = "Download frida-inject above to enable on-device launch",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }

            // ── Log ────────────────────────────────────────────────────────────
            LogPanel(
                logs           = logs,
                height         = 260.dp,
                onClear        = { viewModel.clearLogs() },
                refreshEnabled = !isLoading,
                onRefresh      = { viewModel.refreshStatus() }
            )
        }

        LoadingOverlay(isLoading = isLoading, status = status)
    }
}

// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun EnvironmentCard(
    isFridaInjectInstalled: Boolean,
    fridaInjectVersion: String?,
    serverVersion: String?,
    isLoading: Boolean,
    onRefresh: () -> Unit,
    onDownload: () -> Unit
) {
    PanelCard {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Environment", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                IconButton(onClick = onRefresh, enabled = !isLoading) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                }
            }

            EnvRow(
                label    = "frida-inject",
                value    = if (isFridaInjectInstalled) "● v${fridaInjectVersion ?: "?"}" else "● Not installed",
                isActive = isFridaInjectInstalled
            )

            Text(
                text  = "Starts the target app with the scripts loaded. It works on its own: frida-server doesn't have to be running.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            // Nothing to update when it already matches the installed frida-server
            if (!isFridaInjectInstalled || fridaInjectVersion == null || fridaInjectVersion != serverVersion) {
                OutlinedButton(
                    onClick  = onDownload,
                    modifier = Modifier.fillMaxWidth(),
                    enabled  = !isLoading
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        when {
                            !isFridaInjectInstalled -> "Download frida-inject"
                            serverVersion != null   -> "Change frida-inject to v$serverVersion"
                            else                    -> "Update frida-inject"
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun EnvRow(label: String, value: String, isActive: Boolean) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(value, fontWeight = FontWeight.Bold, color = FridagateTheme.colors.status(isActive))
    }
}

@Composable
private fun TargetPackageCard(
    apps: List<InstalledApps.AppInfo>,
    selected: String,
    enabled: Boolean,
    onSelect: (String) -> Unit
) {
    PanelCard {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Target App", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            AppPicker(apps = apps, selected = selected, enabled = enabled, onSelect = onSelect)
        }
    }
}

/**
 * One card with a toggle row per script (built-in and imported) and an expandable JS viewer.
 */
@Composable
private fun ScriptsCard(
    scripts: List<ScriptUtils.BypassScript>,
    enabledScripts: Set<String>,
    isLoading: Boolean,
    context: android.content.Context,
    onToggle: (String) -> Unit,
    onImport: () -> Unit,
    onDelete: (ScriptUtils.BypassScript) -> Unit
) {
    PanelCard {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Scripts", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                TextButton(onClick = onImport, enabled = !isLoading) {
                    Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Import .js")
                }
            }
            Spacer(modifier = Modifier.height(4.dp))

            scripts.forEachIndexed { index, script ->
                if (index > 0) HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                ScriptRow(
                    script    = script,
                    enabled   = enabledScripts.contains(script.id),
                    isLoading = isLoading,
                    context   = context,
                    onToggle  = { onToggle(script.id) },
                    onDelete  = { onDelete(script) }
                )
            }
        }
    }
}

@Composable
private fun ScriptRow(
    script: ScriptUtils.BypassScript,
    enabled: Boolean,
    isLoading: Boolean,
    context: android.content.Context,
    onToggle: () -> Unit,
    onDelete: () -> Unit
) {
    var showSource by remember { mutableStateOf(false) }
    // Read in the background: an imported script can be several MB
    val lines by produceState(emptyList<String>(), showSource, script) {
        if (showSource) {
            value = withContext(Dispatchers.IO) {
                runCatching { ScriptUtils.readScriptContent(context, script).lines() }
                    .getOrElse { listOf("Could not read the script: ${it.message}") }
            }
        }
    }

    Column {
        // Toggle row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(script.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(script.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(modifier = Modifier.width(8.dp))
            if (script.isCustom) {
                IconButton(onClick = onDelete, enabled = !isLoading) {
                    Icon(Icons.Default.Delete, contentDescription = "Delete ${script.name}")
                }
            }
            Switch(checked = enabled, onCheckedChange = { onToggle() }, enabled = !isLoading, colors = accentSwitchColors())
        }

        // View script link
        TextButton(onClick = { showSource = !showSource }, contentPadding = PaddingValues(0.dp)) {
            Icon(
                imageVector = if (showSource) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = null, modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(if (showSource) "Hide script" else "View script", style = MaterialTheme.typography.labelSmall)
        }

        AnimatedVisibility(visible = showSource) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 100.dp, max = 280.dp)
                    .background(TerminalColors.background, MaterialTheme.shapes.small)
                    .padding(10.dp)
            ) {
                LazyColumn {
                    items(lines) { line ->
                        Text(line, color = TerminalColors.code, fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 15.sp)
                    }
                }
            }
        }
    }
}
