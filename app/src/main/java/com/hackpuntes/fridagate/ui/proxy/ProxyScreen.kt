package com.hackpuntes.fridagate.ui.proxy

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import com.hackpuntes.fridagate.ui.components.AppPicker
import com.hackpuntes.fridagate.ui.components.LoadingOverlay
import com.hackpuntes.fridagate.ui.components.LogPanel
import com.hackpuntes.fridagate.ui.components.PanelCard
import com.hackpuntes.fridagate.ui.theme.FridagateTheme
import com.hackpuntes.fridagate.ui.theme.accentButtonColors
import com.hackpuntes.fridagate.ui.theme.accentSwitchColors
import com.hackpuntes.fridagate.utils.InputValidator
import com.hackpuntes.fridagate.utils.InstalledApps
import com.hackpuntes.fridagate.utils.ProxyTool

/**
 * ProxyScreen - The Proxy tab UI.
 *
 * This screen lets the user configure and control traffic interception via Burp Suite.
 *
 * Key Compose concept used here: ViewModelProvider.Factory
 *
 * ProxyViewModel needs a Context to initialize AppPreferences (DataStore).
 * But Compose's viewModel() function by default calls the ViewModel's no-arg constructor.
 * Since ProxyViewModel requires a Context parameter, we must provide a Factory —
 * a custom object that tells the framework HOW to create the ViewModel.
 */
@Composable
fun ProxyScreen() {
    val context = LocalContext.current

    // Custom factory that passes the context when creating ProxyViewModel
    // This is the standard pattern for ViewModels that need constructor parameters
    val viewModel: ProxyViewModel = viewModel(
        factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                return ProxyViewModel(context) as T
            }
        }
    )

    // Collect state from the ViewModel
    val burpIp by viewModel.burpIp.collectAsState()
    val httpPort by viewModel.httpPort.collectAsState()
    val httpsPort by viewModel.httpsPort.collectAsState()
    val isIptablesEnabled by viewModel.isIptablesEnabled.collectAsState()
    val isSystemProxyEnabled by viewModel.isSystemProxyEnabled.collectAsState()
    val isBurpReachable by viewModel.isBurpReachable.collectAsState()
    val isCertInstalled by viewModel.isCertInstalled.collectAsState()
    val proxyTool by viewModel.proxyTool.collectAsState()
    val hasStagedCa by viewModel.hasStagedCa.collectAsState()
    val caReinstallOnBoot by viewModel.caReinstallOnBoot.collectAsState()
    val targetPackage by viewModel.targetPackage.collectAsState()
    val activeRedirect by viewModel.activeRedirect.collectAsState()
    val installedApps by viewModel.installedApps.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val logs by viewModel.logs.collectAsState()

    // The proxy may have been turned on or off from the Dashboard since the last visit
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

            // ── Section: Burp Connection Settings ─────────────────────────────
            ConnectionSettingsCard(
                tool = proxyTool,
                onToolChange = { viewModel.setProxyTool(it) },
                ip = burpIp,
                httpPort = httpPort,
                httpsPort = httpsPort,
                isBurpReachable = isBurpReachable,
                isLoading = isLoading,
                onIpChange = { viewModel.updateBurpIp(it) },
                onHttpPortChange = { viewModel.updateHttpPort(it) },
                onHttpsPortChange = { viewModel.updateHttpsPort(it) },
                onTestConnection = { viewModel.testBurpConnection() }
            )

            // ── Section: Proxy Methods ────────────────────────────────────────
            ProxyMethodsCard(
                apps = installedApps,
                targetPackage = targetPackage,
                activeRedirect = activeRedirect,
                expectedRedirect = "$burpIp:$httpPort" to "$burpIp:$httpsPort",
                onTargetChange = { viewModel.setTargetPackage(it) },
                transparentHint = proxyTool.transparentHint,
                isIptablesEnabled = isIptablesEnabled,
                isSystemProxyEnabled = isSystemProxyEnabled,
                isLoading = isLoading,
                onToggleIptables = { viewModel.toggleIptablesProxy(it) },
                onToggleSystemProxy = { viewModel.toggleSystemProxy(it) }
            )

            // ── Section: Certificate ──────────────────────────────────────────
            CertificateCard(
                tool = proxyTool,
                isCertInstalled = isCertInstalled,
                hasStagedCa = hasStagedCa,
                reinstallOnBoot = caReinstallOnBoot,
                onReinstallOnBootChange = { viewModel.setCaReinstallOnBoot(it) },
                isLoading = isLoading,
                onInstallCert = { viewModel.installCaCertificate() }
            )

            // ── Section: Log ──────────────────────────────────────────────────
            LogPanel(
                logs = logs,
                onClear = { viewModel.clearLogs() },
                refreshEnabled = !isLoading,
                onRefresh = { viewModel.checkProxyStatus() }
            )
        }

        LoadingOverlay(isLoading = isLoading)
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Sub-composables
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Card for entering Burp Suite's IP and ports, and testing connectivity.
 *
 * KeyboardType.Number tells the soft keyboard to show a numeric keypad
 * for the port fields instead of the full QWERTY keyboard.
 */
@Composable
private fun ConnectionSettingsCard(
    tool: ProxyTool,
    onToolChange: (ProxyTool) -> Unit,
    ip: String,
    httpPort: String,
    httpsPort: String,
    isBurpReachable: Boolean?,
    isLoading: Boolean,
    onIpChange: (String) -> Unit,
    onHttpPortChange: (String) -> Unit,
    onHttpsPortChange: (String) -> Unit,
    onTestConnection: () -> Unit
) {
    PanelCard {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Proxy Connection",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )

            // Which interception proxy runs on the PC: decides where its CA is downloaded from
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                ProxyTool.entries.forEachIndexed { index, option ->
                    SegmentedButton(
                        selected = option == tool,
                        onClick = { onToolChange(option) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = ProxyTool.entries.size),
                        enabled = !isLoading,
                        label = { Text(option.label, maxLines = 1) }
                    )
                }
            }

            // IP address field
            OutlinedTextField(
                value = ip,
                onValueChange = onIpChange,
                label = { Text("${tool.label} IP Address") },
                placeholder = { Text("192.168.1.100") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                isError = !InputValidator.isValidIpv4(ip),
                // Use number keyboard with decimal point for IP addresses
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
            )

            // Ports side by side
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PortField("HTTP Port", httpPort, onHttpPortChange, Modifier.weight(1f))
                PortField("HTTPS Port", httpsPort, onHttpsPortChange, Modifier.weight(1f))
            }

            // Connection status indicator + test button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Show the result of the last connection test
                // null = not tested yet, true = reachable, false = unreachable
                val (statusText, statusColor) = when (isBurpReachable) {
                    null  -> "Not tested" to MaterialTheme.colorScheme.onSurfaceVariant
                    true  -> "● ${tool.label} reachable" to FridagateTheme.colors.accentText
                    false -> "● ${tool.label} unreachable" to FridagateTheme.colors.danger
                }
                Text(text = statusText, color = statusColor, fontWeight = FontWeight.Medium)

                Button(
                    onClick = onTestConnection,
                    enabled = !isLoading,
                    colors = accentButtonColors()
                ) { Text("Test") }
            }
        }
    }
}

/** Port field, marked in red while it isn't a valid port */
@Composable
private fun PortField(label: String, value: String, onValueChange: (String) -> Unit, modifier: Modifier) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        modifier = modifier,
        singleLine = true,
        isError = value.toIntOrNull()?.let { InputValidator.isValidPort(it) } != true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
    )
}

/**
 * Card with toggle switches for enabling/disabling each proxy method.
 *
 * Switch is Compose's toggle component (like a Toggle/Switch in other frameworks).
 * We use "checked" for current state and "onCheckedChange" for user interaction.
 *
 * @param activeRedirect   what the live iptables rules do, or null when they are off
 * @param expectedRedirect where HTTP and HTTPS should go according to the settings on screen
 */
@Composable
private fun ProxyMethodsCard(
    apps: List<InstalledApps.AppInfo>,
    targetPackage: String,
    activeRedirect: ProxyViewModel.ActiveRedirect?,
    expectedRedirect: Pair<String, String>,
    onTargetChange: (String) -> Unit,
    transparentHint: String,
    isIptablesEnabled: Boolean,
    isSystemProxyEnabled: Boolean,
    isLoading: Boolean,
    onToggleIptables: (Boolean) -> Unit,
    onToggleSystemProxy: (Boolean) -> Unit
) {
    PanelCard {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = "Proxy Methods",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(4.dp))

            // iptables switch — recommended method, captures all apps
            ProxyToggleRow(
                title = "iptables Transparent Proxy",
                subtitle = "Redirects TCP 80/443 of the target app, or of every app (recommended, " +
                        "requires root). $transparentHint " +
                        "QUIC and IPv6 web traffic are blocked so apps fall back to TCP over IPv4.",
                checked = isIptablesEnabled,
                enabled = !isLoading,
                onCheckedChange = onToggleIptables
            )
            Spacer(modifier = Modifier.height(4.dp))
            // Only one app's traffic keeps Burp free of the rest of the device's noise
            AppPicker(
                apps = apps,
                selected = targetPackage,
                enabled = !isLoading,
                onSelect = onTargetChange,
                label = "Target app",
                allAppsOption = "All apps"
            )
            if (activeRedirect != null) {
                val app = activeRedirect.app
                val name = apps.firstOrNull { it.packageName == app }?.name ?: app
                val destination = listOfNotNull(activeRedirect.http, activeRedirect.https).distinct().joinToString(" and ")
                Text(
                    text = "● Redirecting ${if (app.isEmpty()) "every app" else "only $name"} to $destination",
                    color = FridagateTheme.colors.accentText,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium
                )
                if (activeRedirect.http to activeRedirect.https != expectedRedirect) {
                    Text(
                        text = "The address above has changed: turn the proxy off and on to use it.",
                        color = FridagateTheme.colors.warning,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            // System proxy switch — simpler but apps can bypass it
            ProxyToggleRow(
                title = "System Proxy",
                subtitle = "Only apps that respect proxy settings",
                checked = isSystemProxyEnabled,
                enabled = !isLoading,
                onCheckedChange = onToggleSystemProxy
            )
        }
    }
}

/**
 * A single toggle row with title, subtitle, and a Switch.
 */
@Composable
private fun ProxyToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        // Text description (takes all space except the switch)
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = accentSwitchColors()
        )
    }
}

/**
 * Card for installing Burp's CA certificate.
 * Explains why it's needed so the user understands what they're doing,
 * and shows whether the CA Burp is serving now is trusted by the system.
 *
 * @param isCertInstalled true / false, or null when Burp can't be reached to check
 */
@Composable
private fun CertificateCard(
    tool: ProxyTool,
    isCertInstalled: Boolean?,
    hasStagedCa: Boolean,
    reinstallOnBoot: Boolean,
    onReinstallOnBootChange: (Boolean) -> Unit,
    isLoading: Boolean,
    onInstallCert: () -> Unit
) {
    PanelCard {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "CA Certificate",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = "Adds the ${tool.label} CA to the system trust store to intercept HTTPS " +
                        "(Android 7 to 14+, requires root). It lives in memory and is lost on reboot, " +
                        "unless it is installed again at boot. Restart target apps after installing.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val (certText, certColor) = when (isCertInstalled) {
                null  -> "Unknown (${tool.label} unreachable)" to MaterialTheme.colorScheme.onSurfaceVariant
                true  -> "● Trusted by the system" to FridagateTheme.colors.accentText
                false -> "● Not installed" to FridagateTheme.colors.danger
            }
            Text(text = certText, color = certColor, fontWeight = FontWeight.Medium)
            Button(
                onClick = onInstallCert,
                modifier = Modifier.fillMaxWidth(),
                enabled = !isLoading,
                colors = accentButtonColors()
            ) {
                Text("Install ${tool.label} CA Certificate")
            }
            // Re-applies the last installed CA from /data/local/tmp after every reboot
            ProxyToggleRow(
                title = "Install again at boot",
                subtitle = if (hasStagedCa) "Re-applies the last installed CA after every reboot"
                           else "Install a CA first",
                checked = reinstallOnBoot,
                enabled = !isLoading && hasStagedCa,
                onCheckedChange = onReinstallOnBootChange
            )
        }
    }
}
