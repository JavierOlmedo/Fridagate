package com.hackpuntes.fridagate.ui.proxy

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hackpuntes.fridagate.data.AppPreferences
import com.hackpuntes.fridagate.ui.components.BusyTracker
import com.hackpuntes.fridagate.ui.components.OperationLog
import com.hackpuntes.fridagate.utils.InputValidator
import com.hackpuntes.fridagate.utils.InstalledApps
import com.hackpuntes.fridagate.utils.ProxyTool
import com.hackpuntes.fridagate.utils.ProxyUtils
import com.hackpuntes.fridagate.utils.RootUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * ProxyViewModel - Manages the state and business logic for the Proxy screen.
 *
 * Responsibilities:
 *  - Load and save the proxy settings (tool, IP, ports) via AppPreferences
 *  - Enable/disable the iptables transparent proxy
 *  - Enable/disable the system-level HTTP proxy
 *  - Test connectivity to the proxy (Burp Suite, Caido or mitmproxy)
 *  - Install the proxy's CA certificate and show whether the system trusts it
 *  - Maintain a log of operations shown in the UI
 *
 * @param context Needed to instantiate AppPreferences (which needs Context for DataStore)
 *
 * Note: Passing Context to a ViewModel is generally discouraged because ViewModels
 * outlive Activities — but here we use applicationContext (not Activity context)
 * which is safe because it lives as long as the app process itself.
 */
class ProxyViewModel(context: Context) : ViewModel() {

    // We use applicationContext to avoid leaking the Activity
    private val appContext = context.applicationContext

    // AppPreferences instance for reading/writing persistent settings
    private val prefs = AppPreferences(appContext)

    // -------------------------------------------------------------------------
    // Connection settings state
    // -------------------------------------------------------------------------

    /** Interception proxy in use: decides where its CA is downloaded from */
    private val _proxyTool = MutableStateFlow(ProxyTool.BURP)
    val proxyTool: StateFlow<ProxyTool> = _proxyTool.asStateFlow()

    /** The Burp Suite IP address entered by the user */
    private val _burpIp = MutableStateFlow(AppPreferences.DEFAULT_BURP_IP)
    val burpIp: StateFlow<String> = _burpIp.asStateFlow()

    // The ports are kept as typed: with an Int, an empty field could not be shown, and it was
    // impossible to delete the last digit

    /** Burp listener port that receives redirected HTTP (port 80) traffic */
    private val _httpPort = MutableStateFlow(AppPreferences.DEFAULT_HTTP_PORT.toString())
    val httpPort: StateFlow<String> = _httpPort.asStateFlow()

    /** Burp listener port that receives redirected HTTPS (port 443) traffic */
    private val _httpsPort = MutableStateFlow(AppPreferences.DEFAULT_HTTPS_PORT.toString())
    val httpsPort: StateFlow<String> = _httpsPort.asStateFlow()

    // -------------------------------------------------------------------------
    // Proxy status state
    // -------------------------------------------------------------------------

    /** Whether the iptables transparent proxy rules are currently active */
    private val _isIptablesEnabled = MutableStateFlow(false)
    val isIptablesEnabled: StateFlow<Boolean> = _isIptablesEnabled.asStateFlow()

    /** App selected as iptables target: package name, or "" for every app */
    private val _targetPackage = MutableStateFlow("")
    val targetPackage: StateFlow<String> = _targetPackage.asStateFlow()

    /**
     * The live redirect, which may not match the settings on screen.
     *
     * @param app   "" for every app, otherwise the package name of the only redirected app
     * @param http  where TCP 80 goes, "ip:port"
     * @param https where TCP 443 goes, "ip:port"
     */
    data class ActiveRedirect(val app: String, val http: String?, val https: String?)

    /** What the live iptables rules do, or null when the redirect is off */
    private val _activeRedirect = MutableStateFlow<ActiveRedirect?>(null)
    val activeRedirect: StateFlow<ActiveRedirect?> = _activeRedirect.asStateFlow()

    /** Installed non-system apps, for the target picker */
    private val _installedApps = MutableStateFlow<List<InstalledApps.AppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledApps.AppInfo>> = _installedApps.asStateFlow()

    /** Whether the Android system proxy is currently set */
    private val _isSystemProxyEnabled = MutableStateFlow(false)
    val isSystemProxyEnabled: StateFlow<Boolean> = _isSystemProxyEnabled.asStateFlow()

    /**
     * Whether Burp Suite is reachable at the configured IP:port.
     * null = not yet tested, true = reachable, false = not reachable
     */
    private val _isBurpReachable = MutableStateFlow<Boolean?>(null)
    val isBurpReachable: StateFlow<Boolean?> = _isBurpReachable.asStateFlow()

    /**
     * Whether the CA the proxy is serving right now is trusted by the system.
     * null = unknown (proxy not reachable, so its current CA can't be fetched)
     */
    private val _isCertInstalled = MutableStateFlow<Boolean?>(null)
    val isCertInstalled: StateFlow<Boolean?> = _isCertInstalled.asStateFlow()

    /** Whether a CA has been staged, so it can be installed again at boot */
    private val _hasStagedCa = MutableStateFlow(false)
    val hasStagedCa: StateFlow<Boolean> = _hasStagedCa.asStateFlow()

    /** Whether the staged CA is installed again after every reboot */
    private val _caReinstallOnBoot = MutableStateFlow(false)
    val caReinstallOnBoot: StateFlow<Boolean> = _caReinstallOnBoot.asStateFlow()

    /** Whether a background operation is running (shows loading indicator) */
    private val busy = BusyTracker()
    val isLoading: StateFlow<Boolean> = busy.isBusy

    /** Log messages for the terminal-style log panel */
    private val log = OperationLog()
    val logs: StateFlow<List<String>> = log.lines

    // -------------------------------------------------------------------------
    // Initialization
    // -------------------------------------------------------------------------

    init {
        // In order: the status checks need the saved Burp address, not the default one
        operation {
            loadSavedSettings()
            refreshStatus()
        }
        loadInstalledApps()
    }

    private fun loadInstalledApps() {
        viewModelScope.launch {
            _installedApps.value = withContext(Dispatchers.IO) { InstalledApps.load(appContext) }
        }
    }

    // -------------------------------------------------------------------------
    // Settings management
    // -------------------------------------------------------------------------

    /**
     * Loads the previously saved Burp settings from DataStore.
     *
     * .first() collects only the first emission from a Flow and then cancels.
     * This is the idiomatic way to do a one-shot read from DataStore.
     */
    private suspend fun loadSavedSettings() {
        _burpIp.value = prefs.burpIp.first()
        _httpPort.value = prefs.burpHttpPort.first().toString()
        _httpsPort.value = prefs.burpHttpsPort.first().toString()
        _targetPackage.value = prefs.proxyTargetPackage.first()
        _proxyTool.value = ProxyTool.fromName(prefs.proxyTool.first())
        _hasStagedCa.value = prefs.caHash.first().isNotEmpty()
        _caReinstallOnBoot.value = prefs.caReinstallOnBoot.first()
        log.add("Settings loaded — ${_proxyTool.value.label}: ${_burpIp.value}:${_httpPort.value}")
    }

    /**
     * Updates the Burp IP in memory and saves it to DataStore.
     *
     * @param text The IP address as typed. Number keyboards have a comma instead of a dot in
     *             some languages.
     */
    fun updateBurpIp(text: String) {
        val ip = text.replace(',', '.').filterNot { it.isWhitespace() }
        _burpIp.value = ip
        _isBurpReachable.value = null // the last test was for another address
        viewModelScope.launch { prefs.saveBurpIp(ip) }
    }

    /** Updates the HTTP port as typed, and saves it once it is a valid port */
    fun updateHttpPort(text: String) {
        _httpPort.value = text.filter { it.isDigit() }.take(5)
        _isBurpReachable.value = null
        parsePort(_httpPort.value)?.let { port -> viewModelScope.launch { prefs.saveBurpHttpPort(port) } }
    }

    /** Updates the HTTPS port as typed, and saves it once it is a valid port */
    fun updateHttpsPort(text: String) {
        _httpsPort.value = text.filter { it.isDigit() }.take(5)
        parsePort(_httpsPort.value)?.let { port -> viewModelScope.launch { prefs.saveBurpHttpsPort(port) } }
    }

    // -------------------------------------------------------------------------
    // Proxy control
    // -------------------------------------------------------------------------

    /**
     * Checks the current state of both proxy methods and of the CA certificate.
     * Called when the user taps Refresh.
     */
    fun checkProxyStatus() = operation { refreshStatus() }

    /**
     * Called every time the tab is shown: the ViewModel outlives the tab, and the proxy may
     * have been turned on or off from the Dashboard meanwhile. Says nothing in the log.
     */
    fun refreshQuietly() {
        if (busy.isBusy.value) return
        loadInstalledApps()
        viewModelScope.launch {
            if (!RootUtils.isRootAvailable()) return@launch
            updateRedirectState()
            _isSystemProxyEnabled.value = ProxyUtils.getSystemProxy() != null
        }
    }

    private suspend fun refreshStatus() {
        if (!hasRoot()) return

        // Check iptables rules
        val iptablesActive = updateRedirectState()

        // Check system proxy
        val systemProxy = ProxyUtils.getSystemProxy()
        _isSystemProxyEnabled.value = systemProxy != null

        // Check whether the system trusts the CA the proxy is serving now
        updateCertState()
        val certText = when (_isCertInstalled.value) {
            true -> "trusted"
            false -> "not installed"
            null -> "unknown (${_proxyTool.value.label} unreachable)"
        }
        log.add("Proxy status — iptables: $iptablesActive, system: ${systemProxy ?: "none"}, CA: $certText")
    }

    /** Changes the interception proxy and re-checks whether its CA is trusted */
    fun setProxyTool(tool: ProxyTool) {
        if (tool == _proxyTool.value) return
        _proxyTool.value = tool
        _isBurpReachable.value = null
        operation {
            prefs.saveProxyTool(tool.name)
            log.add("Proxy tool: ${tool.label}")
            refreshStatus()
        }
    }

    /** Turns on or off installing the staged CA again at every boot */
    fun setCaReinstallOnBoot(enabled: Boolean) {
        _caReinstallOnBoot.value = enabled
        viewModelScope.launch {
            prefs.saveCaReinstallOnBoot(enabled)
            log.add(if (enabled) "The CA will be installed again at every boot" else "CA re-install at boot disabled")
        }
    }

    /**
     * Changes the app whose traffic is redirected ("" for every app).
     * If the redirect is on, the rules are applied again for the new target.
     */
    fun setTargetPackage(packageName: String) {
        _targetPackage.value = packageName
        operation {
            prefs.saveProxyTargetPackage(packageName)
            if (_isIptablesEnabled.value) {
                log.add("Target changed — applying the iptables rules again")
                burpAddress()?.let { enableIptables(it) }
                updateRedirectState()
            }
        }
    }

    /**
     * Toggles the iptables transparent proxy on or off.
     *
     * If enabling: redirects TCP 80/443 to Burp and blocks QUIC / IPv6 web traffic.
     * If disabling: removes Fridagate's own chains, leaving other rules untouched.
     *
     * @param enable true to enable, false to disable
     */
    fun toggleIptablesProxy(enable: Boolean) {
        val address = if (enable) burpAddress() ?: return else null
        operation {
            if (!hasRoot()) return@operation
            if (address != null) {
                enableIptables(address)
            } else {
                log.add("Disabling iptables proxy...")
                val result = ProxyUtils.disableIptablesProxy()
                log.add(if (result.success) "iptables proxy disabled — traffic flows normally" else "ERROR: ${result.message}")
            }
            // Show what is really active, whatever the outcome
            updateRedirectState()
        }
    }

    private suspend fun enableIptables(address: BurpAddress) {
        val target = _targetPackage.value
        val targetUid = if (target.isEmpty()) null else InstalledApps.uidOf(appContext, target)
        if (target.isNotEmpty() && targetUid == null) {
            log.add("ERROR: $target is not installed — choose another target app")
            return
        }
        val who = if (targetUid == null) "every app" else target
        log.add("Enabling iptables proxy for $who → ${address.ip}:${address.httpPort}/${address.httpsPort}...")
        val result = ProxyUtils.enableIptablesProxy(
            burpIp = address.ip,
            httpPort = address.httpPort,
            httpsPort = address.httpsPort,
            targetUid = targetUid
        )
        if (result.success) {
            log.add("iptables proxy enabled — TCP 80/443 of $who goes to ${_proxyTool.value.label}")
            log.add(_proxyTool.value.transparentHint)
            if (result.message.isNotEmpty()) log.add("WARNING: ${result.message}")
        } else {
            log.add("ERROR: ${result.message}")
        }
    }

    /**
     * Toggles the Android system proxy on or off.
     *
     * @param enable true to set the system proxy, false to clear it
     */
    fun toggleSystemProxy(enable: Boolean) {
        val address = if (enable) burpAddress() ?: return else null
        operation {
            if (!hasRoot()) return@operation
            if (address != null) {
                log.add("Setting system proxy → ${address.ip}:${address.httpPort}...")
                val success = ProxyUtils.setSystemProxy(address.ip, address.httpPort)
                log.add(
                    if (success) "System proxy set — apps that respect it will use ${_proxyTool.value.label}"
                    else "ERROR: Failed to set system proxy"
                )
            } else {
                log.add("Clearing system proxy...")
                log.add(if (ProxyUtils.clearSystemProxy()) "System proxy cleared" else "ERROR: Failed to clear system proxy")
            }
            _isSystemProxyEnabled.value = ProxyUtils.getSystemProxy() != null
        }
    }

    /**
     * Tests whether Burp Suite is reachable by opening a TCP socket.
     * Updates _isBurpReachable with the result.
     */
    fun testBurpConnection() {
        val address = burpAddress() ?: return
        operation {
            _isBurpReachable.value = null
            log.add("Testing connection to ${address.ip}:${address.httpPort}...")
            val reachable = ProxyUtils.isBurpReachable(address.ip, address.httpPort)
            _isBurpReachable.value = reachable

            val label = _proxyTool.value.label
            log.add(
                if (reachable) "$label is reachable at ${address.ip}:${address.httpPort}"
                else "Cannot reach $label — check the IP, the port and that it is running"
            )
        }
    }

    /**
     * Downloads the proxy's CA certificate and adds it to the Android system trust store.
     * The certificate lives in memory: it is lost on reboot unless re-install at boot is on.
     */
    fun installCaCertificate() {
        val address = burpAddress() ?: return
        operation {
            if (!hasRoot()) return@operation
            val tool = _proxyTool.value
            log.add("Installing the ${tool.label} CA from ${tool.caUrl(address.ip, address.httpPort)}...")

            val result = ProxyUtils.installCaCertificate(tool, address.ip, address.httpPort)

            if (result.hash != null) {
                prefs.saveCaHash(result.hash)
                _hasStagedCa.value = true
            }
            if (result.success) {
                log.add(result.message)
                log.add("Restart target apps so they load the new CA")
                if (!_caReinstallOnBoot.value) log.add("Not persistent: install it again after a reboot, or enable re-install at boot")
            } else {
                log.add("ERROR: ${result.message}")
            }
            updateCertState()
        }
    }

    /** Clears all log entries */
    fun clearLogs() = log.clear()

    // -------------------------------------------------------------------------
    // Private helpers
    // -------------------------------------------------------------------------

    /** Runs [block] in the background with the screen marked as busy */
    private fun operation(block: suspend () -> Unit) {
        viewModelScope.launch { busy.track(block) }
    }

    /** Without root every command below would fail one by one: say it once and stop */
    private suspend fun hasRoot(): Boolean {
        val available = RootUtils.isRootAvailable()
        if (!available) log.add("ERROR: Root access not available")
        return available
    }

    private suspend fun updateCertState() {
        _isCertInstalled.value = parsePort(_httpPort.value)?.let { port ->
            ProxyUtils.isCaCertInstalled(_proxyTool.value, _burpIp.value, port)
        }
    }

    /** Reads the live iptables rules into the UI state. Returns whether the redirect is on. */
    private suspend fun updateRedirectState(): Boolean {
        val state = ProxyUtils.redirectState()
        _isIptablesEnabled.value = state.active
        _activeRedirect.value = if (!state.active) null else ActiveRedirect(
            app = when (state.targetUid) {
                null -> ""
                else -> withContext(Dispatchers.IO) { InstalledApps.packageOf(appContext, state.targetUid) }
                    ?: "uid ${state.targetUid}"
            },
            http = state.http,
            https = state.https
        )
        return state.active
    }

    private data class BurpAddress(val ip: String, val httpPort: Int, val httpsPort: Int)

    /** The address on screen, or null (with an error in the log) if it isn't usable */
    private fun burpAddress(): BurpAddress? {
        val ip = _burpIp.value
        if (!InputValidator.isValidIpv4(ip)) {
            log.add("ERROR: '$ip' is not a valid IPv4 address")
            return null
        }
        val httpPort = parsePort(_httpPort.value)
        val httpsPort = parsePort(_httpsPort.value)
        if (httpPort == null || httpsPort == null) {
            log.add("ERROR: Ports must be between 1 and 65535")
            return null
        }
        return BurpAddress(ip, httpPort, httpsPort)
    }

    private fun parsePort(text: String): Int? = text.toIntOrNull()?.takeIf { InputValidator.isValidPort(it) }
}
