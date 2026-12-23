package com.hackpuntes.fridagate.ui.dashboard

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.hackpuntes.fridagate.data.AppPreferences
import com.hackpuntes.fridagate.ui.components.BusyTracker
import com.hackpuntes.fridagate.ui.components.LoadingOverlay
import com.hackpuntes.fridagate.ui.components.LogPanel
import com.hackpuntes.fridagate.ui.components.OperationLog
import com.hackpuntes.fridagate.ui.components.PanelCard
import com.hackpuntes.fridagate.ui.theme.FridagateTheme
import com.hackpuntes.fridagate.ui.theme.accentButtonColors
import com.hackpuntes.fridagate.ui.theme.dangerButtonColors
import com.hackpuntes.fridagate.utils.FridaUtils
import com.hackpuntes.fridagate.utils.InstalledApps
import com.hackpuntes.fridagate.utils.ProxyTool
import com.hackpuntes.fridagate.utils.ProxyUtils
import com.hackpuntes.fridagate.utils.RootUtils
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

// ─────────────────────────────────────────────────────────────────────────────
// ViewModel
// ─────────────────────────────────────────────────────────────────────────────

/**
 * DashboardViewModel - Manages the global status overview and one-tap actions.
 *
 * This ViewModel reads from both FridaUtils and ProxyUtils to give the user
 * a single view of the entire interception setup state.
 *
 * It also provides "ACTIVATE ALL" and "DEACTIVATE ALL" — convenience actions
 * that run the full setup or teardown sequence in a single coroutine.
 *
 * We define it here (in the same file as the screen) because it is only
 * used by DashboardScreen. When a ViewModel grows large, move it to its own file.
 */
class DashboardViewModel(context: Context) : ViewModel() {

    private val appContext = context.applicationContext
    private val prefs = AppPreferences(appContext)

    // ── Status flags ──────────────────────────────────────────────────────────

    /** Whether the device has root access */
    private val _isRootAvailable = MutableStateFlow(false)
    val isRootAvailable: StateFlow<Boolean> = _isRootAvailable.asStateFlow()

    /** Whether frida-server is installed on the device */
    private val _isFridaInstalled = MutableStateFlow(false)
    val isFridaInstalled: StateFlow<Boolean> = _isFridaInstalled.asStateFlow()

    /** Whether frida-server process is running */
    private val _isFridaRunning = MutableStateFlow(false)
    val isFridaRunning: StateFlow<Boolean> = _isFridaRunning.asStateFlow()

    /** Whether iptables proxy rules are active */
    private val _isProxyActive = MutableStateFlow(false)
    val isProxyActive: StateFlow<Boolean> = _isProxyActive.asStateFlow()

    /** Whether Android's global HTTP proxy is set */
    private val _isSystemProxySet = MutableStateFlow(false)
    val isSystemProxySet: StateFlow<Boolean> = _isSystemProxySet.asStateFlow()

    /** Whether Burp Suite is reachable at the saved IP/port */
    private val _isBurpReachable = MutableStateFlow(false)
    val isBurpReachable: StateFlow<Boolean> = _isBurpReachable.asStateFlow()

    /** Whether a background operation is in progress */
    private val busy = BusyTracker()
    val isLoading: StateFlow<Boolean> = busy.isBusy

    /** Combined log from all operations performed via the dashboard */
    private val log = OperationLog()
    val logs: StateFlow<List<String>> = log.lines

    init {
        // Refresh all status values when the dashboard opens
        refreshStatus()
    }

    // ── Status refresh ────────────────────────────────────────────────────────

    /** Checks the current state of all components and logs a summary */
    fun refreshStatus() = operation {
        log.add("Refreshing system status...")
        if (!readStatus()) {
            log.add("ERROR: Root access not available — Fridagate needs a rooted device")
            return@operation
        }
        log.add(
            "Root: true | Frida: ${_isFridaRunning.value} | iptables: ${_isProxyActive.value} | " +
                "System proxy: ${_isSystemProxySet.value} | Interception proxy: ${_isBurpReachable.value}"
        )
    }

    /**
     * Called every time the tab is shown: the ViewModel outlives the tab, and the other tabs
     * may have changed everything meanwhile. Says nothing in the log.
     */
    fun refreshQuietly() {
        if (busy.isBusy.value) return
        viewModelScope.launch { readStatus() }
    }

    /**
     * Reads what is really on the device and publishes it to the UI.
     * Returns false without root: every other check would fail one by one.
     */
    private suspend fun readStatus(): Boolean {
        val root = RootUtils.isRootAvailable()
        _isRootAvailable.value = root
        if (root) {
            val fridaConfig = prefs.fridaServerConfig()
            _isFridaInstalled.value = FridaUtils.isFridaServerInstalled(fridaConfig)
            _isFridaRunning.value = FridaUtils.isFridaServerRunning(fridaConfig)
            _isProxyActive.value = ProxyUtils.isIptablesProxyEnabled()
            _isSystemProxySet.value = ProxyUtils.getSystemProxy() != null
        }
        // Burp reachability doesn't need root
        _isBurpReachable.value = ProxyUtils.isBurpReachable(prefs.burpIp.first(), prefs.burpHttpPort.first())
        return root
    }

    // ── One-tap actions ───────────────────────────────────────────────────────

    /**
     * Runs the full interception setup in sequence:
     *  1. Start frida-server
     *  2. Enable iptables proxy (redirects all traffic to the proxy), or the system
     *     proxy with mitmproxy, which can't take the iptables redirect
     *  3. Check that the proxy answers
     *
     * Uses a single coroutine so steps run in order, not in parallel.
     * Each step is logged so the user can follow the progress.
     */
    fun activateAll() = operation {
        log.add("── ACTIVATE ALL ──────────────────")
        // Every step looks at the device and not at the last status shown, which may be old
        if (!RootUtils.isRootAvailable()) {
            log.add("ERROR: Root access not available")
        } else if (!FridaUtils.isFridaServerInstalled(prefs.fridaServerConfig())) {
            log.add("ERROR: Frida server is not installed — install it from the Frida tab first")
        } else {
            startFrida()
            if (redirectTraffic()) checkInterception()
        }
        readStatus()
        log.add("── DONE ──────────────────────────")
    }

    private suspend fun startFrida() {
        log.add("Starting frida-server...")
        val result = FridaUtils.startFridaServer(prefs.fridaServerConfig())
        log.add(
            when {
                result.error != null  -> "ERROR: frida-server did not start: ${result.error}"
                result.alreadyRunning -> "Frida server was already running"
                else                  -> "Frida server started"
            }
        )
    }

    /** Sends the traffic to the proxy. Returns whether it worked. */
    private suspend fun redirectTraffic(): Boolean {
        val ip = prefs.burpIp.first()
        val httpPort = prefs.burpHttpPort.first()
        val httpsPort = prefs.burpHttpsPort.first()

        // Same target app as the Proxy tab ("" = every app)
        val target = prefs.proxyTargetPackage.first()

        if (ProxyTool.fromName(prefs.proxyTool.first()) == ProxyTool.MITMPROXY) {
            // mitmproxy only takes proxy requests, so the iptables redirect would break the traffic
            log.add("mitmproxy can't take the iptables redirect — setting the system proxy to $ip:$httpPort...")
            if (target.isNotEmpty()) log.add("WARNING: the system proxy applies to every app, not only $target")
            if (ProxyUtils.isIptablesProxyEnabled()) {
                val disabled = ProxyUtils.disableIptablesProxy()
                log.add(if (disabled.success) "The iptables redirect was on: disabled" else "ERROR: ${disabled.message}")
            }
            val set = ProxyUtils.setSystemProxy(ip, httpPort)
            log.add(if (set) "System proxy set" else "ERROR: Failed to set the system proxy")
            return set
        }

        val targetUid = if (target.isEmpty()) null else InstalledApps.uidOf(appContext, target)
        if (target.isNotEmpty() && targetUid == null) {
            log.add("ERROR: Proxy target $target is not installed — choose another in the Proxy tab")
            return false
        }
        log.add("Enabling iptables proxy for ${if (targetUid == null) "every app" else target} → $ip:$httpPort...")
        val result = ProxyUtils.enableIptablesProxy(ip, httpPort, httpsPort, targetUid = targetUid)
        if (result.success) {
            log.add("iptables proxy enabled")
            if (result.message.isNotEmpty()) log.add("WARNING: ${result.message}")
        } else {
            log.add("ERROR: Failed to enable proxy — ${result.message}")
        }
        return result.success
    }

    private suspend fun checkInterception() {
        val ip = prefs.burpIp.first()
        val port = prefs.burpHttpPort.first()
        log.add("Checking the interception proxy at $ip:$port...")
        log.add(
            if (ProxyUtils.isBurpReachable(ip, port)) "Proxy reachable — interception is ACTIVE"
            else "WARNING: Proxy not reachable — make sure Burp, Caido or mitmproxy is running on your PC"
        )
    }

    /**
     * Tears down the interception setup in sequence:
     *  1. Stop frida-server
     *  2. Disable iptables proxy
     *  3. Clear the system proxy: it survives reboots, and WiFi would show "no internet"
     */
    fun deactivateAll() = operation {
        log.add("── DEACTIVATE ALL ────────────────")
        if (!RootUtils.isRootAvailable()) {
            log.add("ERROR: Root access not available")
        } else {
            val fridaConfig = prefs.fridaServerConfig()
            if (FridaUtils.isFridaServerRunning(fridaConfig)) {
                log.add("Stopping frida-server...")
                val stopped = FridaUtils.stopFridaServer(fridaConfig)
                log.add(if (stopped) "Frida server stopped" else "ERROR: Failed to stop frida-server")
            } else {
                log.add("Frida server not running — skipping")
            }

            log.add("Disabling iptables proxy...")
            val disabled = ProxyUtils.disableIptablesProxy()
            log.add(if (disabled.success) "iptables proxy disabled" else "ERROR: Failed to disable proxy — ${disabled.message}")

            log.add("Clearing system proxy...")
            log.add(if (ProxyUtils.clearSystemProxy()) "System proxy cleared" else "ERROR: Failed to clear the system proxy")
        }
        readStatus()
        log.add("── DONE ──────────────────────────")
    }

    fun clearLogs() = log.clear()

    /** Runs [block] in the background with the screen marked as busy */
    private fun operation(block: suspend () -> Unit) {
        viewModelScope.launch { busy.track(block) }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Screen
// ─────────────────────────────────────────────────────────────────────────────

/**
 * DashboardScreen - Global status overview and one-tap interception control.
 */
@Composable
fun DashboardScreen() {
    val context = LocalContext.current

    val viewModel: DashboardViewModel = viewModel(
        factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return DashboardViewModel(context) as T
            }
        }
    )

    val isRootAvailable by viewModel.isRootAvailable.collectAsState()
    val isFridaInstalled by viewModel.isFridaInstalled.collectAsState()
    val isFridaRunning by viewModel.isFridaRunning.collectAsState()
    val isProxyActive by viewModel.isProxyActive.collectAsState()
    val isSystemProxySet by viewModel.isSystemProxySet.collectAsState()
    val isBurpReachable by viewModel.isBurpReachable.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val logs by viewModel.logs.collectAsState()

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

            // ── Status overview card ──────────────────────────────────────────
            StatusOverviewCard(
                isRootAvailable = isRootAvailable,
                isFridaInstalled = isFridaInstalled,
                isFridaRunning = isFridaRunning,
                isProxyActive = isProxyActive,
                isSystemProxySet = isSystemProxySet,
                isBurpReachable = isBurpReachable
            )

            // ── One-tap action buttons ────────────────────────────────────────
            OneTabActionsCard(
                isLoading = isLoading,
                onActivateAll = { viewModel.activateAll() },
                onDeactivateAll = { viewModel.deactivateAll() },
                onRefresh = { viewModel.refreshStatus() }
            )

            // ── Log panel ─────────────────────────────────────────────────────
            LogPanel(
                logs = logs,
                height = 220.dp,
                onClear = { viewModel.clearLogs() }
            )
        }

        LoadingOverlay(isLoading = isLoading)
    }
}

/**
 * Card showing all component statuses as a grid of indicator rows.
 * Each row shows a colored dot + label + value.
 */
@Composable
private fun StatusOverviewCard(
    isRootAvailable: Boolean,
    isFridaInstalled: Boolean,
    isFridaRunning: Boolean,
    isProxyActive: Boolean,
    isSystemProxySet: Boolean,
    isBurpReachable: Boolean
) {
    PanelCard {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "System Status",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )

            HorizontalDivider()

            // Each StatusIndicatorRow shows one component's status
            StatusIndicatorRow(label = "Root Access",     active = isRootAvailable,  activeText = "Available",  inactiveText = "Not available")
            StatusIndicatorRow(label = "Frida Installed", active = isFridaInstalled, activeText = "Yes",        inactiveText = "No")
            StatusIndicatorRow(label = "Frida Running",   active = isFridaRunning,   activeText = "Running",    inactiveText = "Stopped")
            StatusIndicatorRow(label = "Proxy (iptables)",active = isProxyActive,    activeText = "Active",     inactiveText = "Inactive")
            StatusIndicatorRow(label = "System Proxy",    active = isSystemProxySet, activeText = "Set",        inactiveText = "Not set")
            StatusIndicatorRow(label = "Proxy Reachable", active = isBurpReachable,  activeText = "Yes",        inactiveText = "No")
        }
    }
}

/**
 * A single status row with a colored indicator dot.
 *
 * @param label       Name of the component (e.g., "Frida Running")
 * @param active      Whether the component is in the active/good state
 * @param activeText  Text to show when active (e.g., "Running")
 * @param inactiveText Text to show when inactive (e.g., "Stopped")
 */
@Composable
private fun StatusIndicatorRow(
    label: String,
    active: Boolean,
    activeText: String,
    inactiveText: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium)

        Row(verticalAlignment = Alignment.CenterVertically) {
            // Colored dot indicator
            Text(
                text = "●",
                color = FridagateTheme.colors.status(active),
                fontSize = 12.sp
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (active) activeText else inactiveText,
                fontWeight = FontWeight.Bold,
                color = FridagateTheme.colors.status(active),
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

/**
 * Card with ACTIVATE ALL, DEACTIVATE ALL, and Refresh buttons.
 */
@Composable
private fun OneTabActionsCard(
    isLoading: Boolean,
    onActivateAll: () -> Unit,
    onDeactivateAll: () -> Unit,
    onRefresh: () -> Unit
) {
    PanelCard {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Quick Actions",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = "ACTIVATE ALL starts frida-server and enables the iptables proxy in one tap.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(4.dp))

            // ACTIVATE ALL — the accent, prominent
            Button(
                onClick = onActivateAll,
                modifier = Modifier.fillMaxWidth(),
                enabled = !isLoading,
                colors = accentButtonColors()
            ) {
                Text(
                    text = "▶  ACTIVATE ALL",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
            }

            // DEACTIVATE ALL — red
            Button(
                onClick = onDeactivateAll,
                modifier = Modifier.fillMaxWidth(),
                enabled = !isLoading,
                colors = dangerButtonColors()
            ) {
                Text(
                    text = "■  DEACTIVATE ALL",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
            }

            // Refresh status
            OutlinedButton(
                onClick = onRefresh,
                modifier = Modifier.fillMaxWidth(),
                enabled = !isLoading
            ) {
                Text("Refresh Status")
            }
        }
    }
}
