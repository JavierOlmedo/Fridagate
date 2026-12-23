package com.hackpuntes.fridagate.ui.frida

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hackpuntes.fridagate.data.AppPreferences
import com.hackpuntes.fridagate.ui.components.BusyTracker
import com.hackpuntes.fridagate.ui.components.OperationLog
import com.hackpuntes.fridagate.utils.FridaServerConfig
import com.hackpuntes.fridagate.utils.FridaUtils
import com.hackpuntes.fridagate.utils.InputValidator
import com.hackpuntes.fridagate.utils.FridaUtils.FridaRelease
import com.hackpuntes.fridagate.utils.RootUtils
import com.hackpuntes.fridagate.utils.ShellUtils
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * FridaViewModel - Manages the state and business logic for the Frida screen.
 *
 * In MVVM (Model-View-ViewModel) architecture:
 *  - Model      = FridaUtils (data and operations)
 *  - View       = FridaScreen composable (UI, what the user sees)
 *  - ViewModel  = this class (state holder and bridge between Model and View)
 *
 * Why do we need a ViewModel?
 *  - It survives screen rotations (the composable is destroyed and recreated, but the ViewModel is not)
 *  - It separates UI logic from business logic (the composable only reads state and sends events)
 *  - It provides a clean way to run coroutines tied to the screen's lifecycle
 *
 * StateFlow vs LiveData:
 *  We use StateFlow here (instead of LiveData used in the original Frida Launcher)
 *  because StateFlow integrates better with Jetpack Compose.
 *  StateFlow always has a current value (unlike LiveData which can be null initially).
 *  Compose collects StateFlow with "collectAsState()" in the composable.
 */
class FridaViewModel(application: Application) : AndroidViewModel(application) {

    // Saved settings: frida-server name, port and flags, and the version chosen by the user
    private val prefs = AppPreferences(application)

    // -------------------------------------------------------------------------
    // UI State — each property below is a piece of state that the UI observes.
    // When any of these change, Compose automatically recomposes the affected UI.
    // MutableStateFlow is only changed here; the UI gets a read-only StateFlow.
    // -------------------------------------------------------------------------

    /** Whether an operation is in progress. The UI shows a spinner and disables its buttons. */
    private val busy = BusyTracker()
    val isLoading: StateFlow<Boolean> = busy.isBusy

    /** Text under the spinner, such as the download progress */
    private val _status = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = _status.asStateFlow()

    private val log = OperationLog()
    val logs: StateFlow<List<String>> = log.lines

    /** Whether root access is available on the device */
    private val _isRootAvailable = MutableStateFlow(false)
    val isRootAvailable: StateFlow<Boolean> = _isRootAvailable.asStateFlow()

    /** Binary name and port frida-server is installed and started with */
    private val _serverConfig = MutableStateFlow(FridaServerConfig())
    val serverConfig: StateFlow<FridaServerConfig> = _serverConfig.asStateFlow()

    /** Whether frida-server is installed on the device */
    private val _isServerInstalled = MutableStateFlow(false)
    val isServerInstalled: StateFlow<Boolean> = _isServerInstalled.asStateFlow()

    /** Whether frida-server process is currently running */
    private val _isServerRunning = MutableStateFlow(false)
    val isServerRunning: StateFlow<Boolean> = _isServerRunning.asStateFlow()

    /** The version of the installed frida-server (e.g., "16.7.0"), or null */
    private val _installedVersion = MutableStateFlow<String?>(null)
    val installedVersion: StateFlow<String?> = _installedVersion.asStateFlow()

    /** Arguments of the running server, read from the process itself */
    private val _activeFlags = MutableStateFlow("")
    val activeFlags: StateFlow<String> = _activeFlags.asStateFlow()

    /** Flags typed last time, to fill in the dialog. Kept between sessions. */
    private val _lastCustomFlags = MutableStateFlow("")
    val lastCustomFlags: StateFlow<String> = _lastCustomFlags.asStateFlow()

    /** List of available Frida releases fetched from GitHub */
    private val _availableReleases = MutableStateFlow<List<FridaRelease>>(emptyList())
    val availableReleases: StateFlow<List<FridaRelease>> = _availableReleases.asStateFlow()

    /** The version to install: the one the user chose, or the latest */
    private val _selectedVersion = MutableStateFlow("")
    val selectedVersion: StateFlow<String> = _selectedVersion.asStateFlow()

    // -------------------------------------------------------------------------
    // Initialization — runs once when the ViewModel is first created
    // -------------------------------------------------------------------------

    init {
        checkRootAndStatus()
        viewModelScope.launch {
            _lastCustomFlags.value = prefs.fridaServerFlags.first()
            _selectedVersion.value = prefs.fridaSelectedVersion.first()
            fetchReleases()
        }
    }

    // -------------------------------------------------------------------------
    // Public functions — called by the UI in response to user actions
    // -------------------------------------------------------------------------

    /**
     * Checks root availability and current frida-server status, and logs the result.
     *
     * viewModelScope.launch starts a coroutine that is automatically
     * cancelled when the ViewModel is cleared.
     */
    fun checkRootAndStatus() = operation {
        log.add("Checking root access and server status...")
        _isRootAvailable.value = RootUtils.isRootAvailable()
        if (!_isRootAvailable.value) {
            log.add("Root access NOT available — frida-server can't be installed or started")
            return@operation
        }
        readServerState()
        log.add(
            when {
                !_isServerInstalled.value -> "Frida server is not installed"
                _isServerRunning.value    -> "Frida server ${versionText()} is installed and running"
                else                      -> "Frida server ${versionText()} is installed and stopped"
            }
        )
    }

    /** Fetches the releases again */
    fun loadAvailableReleases() {
        viewModelScope.launch { fetchReleases() }
    }

    /**
     * Called every time the tab is shown: the ViewModel outlives the tab, and the server may
     * have been started or stopped from the Dashboard meanwhile. Says nothing in the log.
     */
    fun refreshQuietly() {
        if (busy.isBusy.value || !_isRootAvailable.value) return
        viewModelScope.launch { readServerState() }
    }

    /** Sets the version to install and remembers it */
    fun setSelectedVersion(version: String) {
        _selectedVersion.value = version
        viewModelScope.launch { prefs.saveFridaSelectedVersion(version) }
    }

    /** Sets a version typed by the user (e.g., "16.7.19") after checking its format */
    fun setCustomVersion(version: String) {
        val trimmed = version.trim()
        if (!FridaUtils.isValidVersionFormat(trimmed)) {
            log.add("Invalid version format. Use format like: 16.7.19")
            return
        }
        setSelectedVersion(trimmed)
        log.add("Custom version set: $trimmed")
    }

    /**
     * Downloads, checks and installs frida-server for the selected version.
     * If the server was running it is started again, now with the new version.
     */
    fun downloadAndInstall() {
        val version = _selectedVersion.value
        if (version.isEmpty()) {
            log.add("No version selected")
            return
        }
        operation {
            val architecture = FridaUtils.getDeviceArchitecture()
            val config = config()
            try {
                log.add("Downloading frida-server $version ($architecture)...")
                val asset = FridaUtils.findAsset(FridaUtils.SERVER, version, architecture, _availableReleases.value)
                val file = FridaUtils.download(getApplication(), asset) { percent ->
                    _status.value = "Downloading $percent%"
                }
                _status.value = null
                log.add(if (asset.sha256 != null) "Downloaded, SHA-256 verified" else "Downloaded (GitHub gave no SHA-256 to check it with)")

                val flags = FridaUtils.runningServerFlags(config) // null when it isn't running
                val error = try {
                    FridaUtils.installFridaServer(file, version, config)
                } finally {
                    file.delete()
                }
                if (error != null) {
                    log.add("ERROR: Installation failed: $error")
                } else {
                    log.add("Frida server $version installed in ${config.binaryPath}")
                    if (flags != null) {
                        log.add("It was running: starting the new version...")
                        start(config, flags)
                    }
                }
            } catch (e: IOException) {
                log.add("ERROR: Download failed: ${e.message ?: e}")
            }
            readServerState()
        }
    }

    /** Starts frida-server with default settings (no extra flags) */
    fun startServer() = operation {
        log.add("Starting frida-server...")
        start(config(), "")
        readServerState()
    }

    /**
     * Starts frida-server with custom command-line flags.
     *
     * Nothing is stripped from the input: FridaUtils splits it into arguments and
     * quotes each one, so characters like ; | $ reach frida-server as plain text
     * and can't run extra commands.
     *
     * @param flags Raw flags string entered by the user
     */
    fun startServerWithCustomFlags(flags: String) {
        val trimmed = flags.trim()
        try {
            ShellUtils.splitArgs(trimmed)
        } catch (e: IllegalArgumentException) {
            log.add("ERROR: Invalid flags — ${e.message}")
            return
        }
        _lastCustomFlags.value = trimmed
        operation {
            prefs.saveFridaServerFlags(trimmed)
            log.add("Starting frida-server with flags: $trimmed")
            start(config(), trimmed)
            readServerState()
        }
    }

    /** Stops the running frida-server process */
    fun stopServer() = operation {
        log.add("Stopping frida-server...")
        val stopped = FridaUtils.stopFridaServer(config())
        log.add(if (stopped) "Frida server stopped successfully" else "ERROR: Failed to stop frida-server")
        readServerState()
    }

    /** Stops the server (if running) and removes the binary from the device */
    fun uninstallServer() = operation {
        log.add("Uninstalling frida-server...")
        val uninstalled = FridaUtils.uninstallFridaServer(config())
        log.add(if (uninstalled) "Frida server uninstalled successfully" else "ERROR: Uninstallation failed")
        readServerState()
    }

    /**
     * Saves a new binary name and port for frida-server.
     * If it is installed under the old name, the binary is renamed (stopping it first).
     *
     * @param name     New binary / process name
     * @param portText New listen port, as typed by the user
     */
    fun applyServerSettings(name: String, portText: String) {
        val newName = name.trim()
        val port = portText.trim().toIntOrNull()
        if (!FridaServerConfig.isValidName(newName)) {
            log.add("ERROR: Invalid name — up to 15 letters, digits, '.', '-' or '_'")
            return
        }
        if (port == null || !InputValidator.isValidPort(port)) {
            log.add("ERROR: Invalid port — use a number between 1 and 65535")
            return
        }
        operation {
            val old = config()
            val new = FridaServerConfig(newName, port)
            val wasRunning = FridaUtils.isFridaServerRunning(old)

            if (old.name != new.name && FridaUtils.isFridaServerInstalled(old)) {
                val error = FridaUtils.renameFridaServer(old, new)
                if (error != null) {
                    log.add("ERROR: Could not rename the binary: $error")
                    return@operation
                }
                log.add("Binary renamed: ${old.binaryPath} → ${new.binaryPath}")
            }

            prefs.saveFridaServerConfig(new)
            log.add("frida-server settings: name ${new.name}, port ${new.port}")
            if (!new.isDefaultPort) {
                log.add("frida -U only reaches port 27042: run adb forward tcp:27042 tcp:${new.port}, then frida -H 127.0.0.1:27042")
            }
            readServerState()
            if (wasRunning) {
                log.add(
                    if (_isServerRunning.value) "The server is still running with the old settings: stop it and start it again"
                    else "Start frida-server again to use the new settings"
                )
            }
        }
    }

    /** Clears all log entries from the log panel */
    fun clearLogs() = log.clear()

    // -------------------------------------------------------------------------
    // Private helpers
    // -------------------------------------------------------------------------

    /** Runs [block] in the background with the screen marked as busy */
    private fun operation(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                busy.track(block)
            } finally {
                _status.value = null
            }
        }
    }

    private suspend fun start(config: FridaServerConfig, flags: String) {
        val result = FridaUtils.startFridaServer(config, flags)
        log.add(
            when {
                result.error != null  -> "ERROR: frida-server did not start: ${result.error}"
                result.alreadyRunning -> "Frida server was already running: stop it first to change its flags"
                else                  -> "Frida server started successfully"
            }
        )
    }

    /** Reads what is really on the device and publishes it to the UI */
    private suspend fun readServerState() {
        val config = config()
        val installed = FridaUtils.isFridaServerInstalled(config)
        val flags = FridaUtils.runningServerFlags(config)
        _installedVersion.value = if (installed) FridaUtils.getInstalledFridaVersion() else null
        _isServerInstalled.value = installed
        _isServerRunning.value = flags != null
        _activeFlags.value = flags.orEmpty()
    }

    /** Fills in the version dropdown. It doesn't block the screen: GitHub may take a while. */
    private suspend fun fetchReleases() {
        log.add("Fetching available Frida releases from GitHub...")
        try {
            val releases = FridaUtils.getAvailableFridaReleases()
            _availableReleases.value = releases
            val latest = releases.firstOrNull()?.version ?: throw IOException("the list is empty")
            if (_selectedVersion.value.isEmpty()) _selectedVersion.value = latest
            log.add("Found ${releases.size} releases. Latest: $latest")
        } catch (e: IOException) {
            log.add("Could not fetch the releases: ${e.message ?: e}. You can still type a version by hand")
        }
    }

    private fun versionText(): String = _installedVersion.value ?: "(unknown version)"

    /** Reads the saved binary name and port, and publishes them to the UI */
    private suspend fun config(): FridaServerConfig =
        prefs.fridaServerConfig().also { _serverConfig.value = it }

    /**
     * Called automatically when the ViewModel is about to be destroyed.
     * Used to release the persistent root shell process.
     */
    override fun onCleared() {
        super.onCleared()
        RootUtils.closeSuProcess()
    }
}
