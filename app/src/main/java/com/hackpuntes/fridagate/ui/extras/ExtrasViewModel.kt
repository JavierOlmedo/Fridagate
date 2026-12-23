package com.hackpuntes.fridagate.ui.extras

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hackpuntes.fridagate.data.AppPreferences
import com.hackpuntes.fridagate.ui.components.BusyTracker
import com.hackpuntes.fridagate.ui.components.OperationLog
import com.hackpuntes.fridagate.utils.FridaInjectUtils
import com.hackpuntes.fridagate.utils.FridaUtils
import com.hackpuntes.fridagate.utils.InputValidator
import com.hackpuntes.fridagate.utils.InstalledApps
import com.hackpuntes.fridagate.utils.RootUtils
import com.hackpuntes.fridagate.utils.ScriptUtils
import com.hackpuntes.fridagate.utils.ScriptUtils.BypassScript
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * ExtrasViewModel - State and actions of the Extras tab: launching an app with bypass scripts.
 *
 * It only needs frida-inject, which carries its own Frida. frida-server is not required.
 */
class ExtrasViewModel(application: Application) : AndroidViewModel(application) {

    // The application context: an Activity kept here would leak on every rotation
    private val context: Context get() = getApplication()
    private val prefs = AppPreferences(application)

    /** Built-in scripts followed by the imported ones */
    private val _scripts = MutableStateFlow(ScriptUtils.SCRIPTS)
    val scripts: StateFlow<List<BypassScript>> = _scripts.asStateFlow()

    // -------------------------------------------------------------------------
    // UI State
    // -------------------------------------------------------------------------

    private val _targetPackage = MutableStateFlow("")
    val targetPackage: StateFlow<String> = _targetPackage.asStateFlow()

    private val _installedApps = MutableStateFlow<List<InstalledApps.AppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledApps.AppInfo>> = _installedApps.asStateFlow()

    /** IDs of scripts currently toggled ON */
    private val _enabledScripts = MutableStateFlow(setOf(ScriptUtils.SCRIPTS.first().id))
    val enabledScripts: StateFlow<Set<String>> = _enabledScripts.asStateFlow()

    private val busy = BusyTracker()
    val isLoading: StateFlow<Boolean> = busy.isBusy

    /** Text under the spinner, such as the download progress */
    private val _status = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = _status.asStateFlow()

    private val log = OperationLog()
    val logs: StateFlow<List<String>> = log.lines

    /** Version of the installed frida-server, to offer the same one for frida-inject */
    private val _serverVersion = MutableStateFlow<String?>(null)
    val serverVersion: StateFlow<String?> = _serverVersion.asStateFlow()

    private val _isFridaInjectInstalled = MutableStateFlow(false)
    val isFridaInjectInstalled: StateFlow<Boolean> = _isFridaInjectInstalled.asStateFlow()

    private val _fridaInjectVersion = MutableStateFlow<String?>(null)
    val fridaInjectVersion: StateFlow<String?> = _fridaInjectVersion.asStateFlow()

    // -------------------------------------------------------------------------
    // Initialization
    // -------------------------------------------------------------------------

    init {
        refreshStatus()
        loadInstalledApps()
        viewModelScope.launch { reloadScripts() }
    }

    // -------------------------------------------------------------------------
    // Public functions
    // -------------------------------------------------------------------------

    fun setTargetPackage(pkg: String) { _targetPackage.value = pkg }

    /** Toggles a script on/off. At least one must remain enabled. */
    fun toggleScript(id: String) {
        val current = _enabledScripts.value
        _enabledScripts.value = if (current.contains(id)) {
            if (current.size > 1) current - id else current   // keep at least one
        } else {
            current + id
        }
    }

    /** Copies a .js picked by the user into the app and enables it */
    fun importScript(uri: Uri) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { ScriptUtils.importScript(context, uri) } }
            result.onSuccess { script ->
                reloadScripts()
                _enabledScripts.value = _enabledScripts.value + script.id
                log.add("Imported ${script.name} — enabled")
            }.onFailure {
                log.add("ERROR: Could not import the script: ${it.message}")
            }
        }
    }

    /** Deletes an imported script. Keeps at least one script enabled. */
    fun deleteScript(script: BypassScript) {
        if (!script.isCustom) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { ScriptUtils.deleteCustomScript(script) }
            reloadScripts()
            val remaining = _enabledScripts.value - script.id
            _enabledScripts.value = remaining.ifEmpty { setOf(ScriptUtils.SCRIPTS.first().id) }
            log.add("Deleted ${script.name}")
        }
    }

    /**
     * Downloads frida-inject, or updates it. Uses the version of the installed frida-server,
     * so both tabs work with the same Frida. Without a server, the version chosen in the Frida
     * tab, or the latest one.
     */
    fun downloadFridaInject() = operation {
        if (!hasRoot()) return@operation
        try {
            val version = FridaUtils.getInstalledFridaVersion()
                ?: prefs.fridaSelectedVersion.first().ifEmpty { null }
                ?: FridaUtils.getAvailableFridaReleases().firstOrNull()?.version
                ?: throw IOException("the list of releases is empty")
            if (version == _fridaInjectVersion.value) {
                log.add("frida-inject $version is already installed. Choose another version in the Frida tab to change it")
                return@operation
            }
            log.add("Downloading frida-inject $version (${FridaUtils.getDeviceArchitecture()})...")
            val error = FridaInjectUtils.downloadAndInstall(context, version) { percent ->
                _status.value = "Downloading $percent%"
            }
            log.add(if (error == null) "frida-inject $version installed ✓" else "ERROR: Could not install frida-inject: $error")
        } catch (e: IOException) {
            log.add("ERROR: Could not get the version to download: ${e.message ?: e}")
        }
        readStatus()
    }

    /**
     * Kills the target app, injects all enabled scripts via frida-inject, and relaunches.
     * The log shows real frida-inject output so errors are visible.
     */
    fun launch() {
        val pkg = _targetPackage.value.trim()
        if (pkg.isEmpty()) {
            log.add("ERROR: Enter a target package name (e.g. com.target.app)")
            return
        }
        if (!InputValidator.isValidPackageName(pkg)) {
            log.add("ERROR: '$pkg' is not a valid package name")
            return
        }
        if (!_isFridaInjectInstalled.value) {
            log.add("ERROR: frida-inject not installed — tap Download first")
            return
        }
        val active = _scripts.value.filter { _enabledScripts.value.contains(it.id) }

        operation {
            if (!hasRoot()) return@operation
            log.add("Injecting [${active.joinToString(" + ") { it.name }}] into $pkg...")
            FridaInjectUtils.launchWithScripts(context, active, pkg, prefs.fridaServerConfig()) { log.add(it) }
        }
    }

    /** Checks frida-inject and logs the result */
    fun refreshStatus() = operation {
        if (!hasRoot()) return@operation
        readStatus()
        log.add(
            if (_isFridaInjectInstalled.value) "frida-inject ${_fridaInjectVersion.value.orEmpty()} installed ✓"
            else "frida-inject not installed — tap Download"
        )
    }

    /**
     * Called every time the tab is shown: the ViewModel outlives the tab, and frida-server may
     * have been updated or an app installed meanwhile. Says nothing in the log.
     */
    fun refreshQuietly() {
        if (busy.isBusy.value) return
        loadInstalledApps()
        viewModelScope.launch { if (RootUtils.isRootAvailable()) readStatus() }
    }

    fun clearLogs() = log.clear()

    // -------------------------------------------------------------------------
    // Private helpers
    // -------------------------------------------------------------------------

    private fun loadInstalledApps() {
        viewModelScope.launch(Dispatchers.IO) {
            _installedApps.value = InstalledApps.load(context)
        }
    }

    private suspend fun readStatus() {
        val installed = FridaInjectUtils.isFridaInjectInstalled()
        _isFridaInjectInstalled.value = installed
        _fridaInjectVersion.value = if (installed) FridaInjectUtils.getInstalledVersion() else null
        _serverVersion.value = FridaUtils.getInstalledFridaVersion()
    }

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

    private suspend fun hasRoot(): Boolean {
        val available = RootUtils.isRootAvailable()
        if (!available) log.add("ERROR: Root access not available")
        return available
    }

    private suspend fun reloadScripts() {
        _scripts.value = ScriptUtils.SCRIPTS + withContext(Dispatchers.IO) { ScriptUtils.listCustomScripts(context) }
    }
}
