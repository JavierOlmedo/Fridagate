package com.hackpuntes.fridagate.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.hackpuntes.fridagate.utils.FridaServerConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * AppPreferences - Persistent storage for user settings using DataStore.
 *
 * DataStore is the modern replacement for SharedPreferences. It stores
 * key-value pairs on disk and survives app restarts, but unlike SharedPreferences:
 *  - It is fully async (uses Kotlin Flows instead of blocking reads)
 *  - It is safe to call from coroutines
 *  - It never blocks the main thread
 *
 * How DataStore works:
 *  - Data is stored as a file on the device's internal storage
 *  - You read data as a Flow (a stream that emits a new value whenever data changes)
 *  - You write data using the edit() suspend function inside a coroutine
 *
 * Extension property pattern:
 *  The "val Context.dataStore" below is a Kotlin extension property.
 *  It adds a "dataStore" property to any Context object.
 *  "by preferencesDataStore(name)" creates and manages the actual storage file.
 *  The "name" parameter becomes the filename on disk.
 */

// This creates a DataStore file named "fridagate_settings" in the app's data directory
// It is defined at the top level (outside the class) because DataStore should be a singleton
// — only one instance should exist for the entire app to avoid conflicts
private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "fridagate_settings"
)

/**
 * Repository class that provides read/write access to persisted settings.
 *
 * @param context Android context, used to access the DataStore file
 */
class AppPreferences(private val context: Context) {

    /**
     * Keys - defines the key names for each stored preference.
     *
     * Keys are typed: stringPreferencesKey stores a String,
     * intPreferencesKey stores an Int. This prevents type mismatches at runtime.
     *
     * Think of these like column names in a database table.
     */
    private object Keys {
        val BURP_IP = stringPreferencesKey("burp_ip")
        val BURP_HTTP_PORT = intPreferencesKey("burp_http_port")
        val BURP_HTTPS_PORT = intPreferencesKey("burp_https_port")
        val FRIDA_SELECTED_VERSION = stringPreferencesKey("frida_selected_version")
        val PROXY_TARGET_PACKAGE = stringPreferencesKey("proxy_target_package")
        val PROXY_TOOL = stringPreferencesKey("proxy_tool")
        val CA_HASH = stringPreferencesKey("ca_hash")
        val CA_REINSTALL_ON_BOOT = booleanPreferencesKey("ca_reinstall_on_boot")
        val FRIDA_SERVER_NAME = stringPreferencesKey("frida_server_name")
        val FRIDA_SERVER_PORT = intPreferencesKey("frida_server_port")
        val FRIDA_SERVER_FLAGS = stringPreferencesKey("frida_server_flags")
        val DARK_THEME = booleanPreferencesKey("dark_theme")
    }

    // -------------------------------------------------------------------------
    // Burp Suite IP address
    // -------------------------------------------------------------------------

    /**
     * A Flow that emits the saved Burp IP address whenever it changes.
     *
     * Flow is like a stream of values over time:
     *  - When you first observe it, it emits the current saved value
     *  - If the value changes (via saveBurpIp), it emits the new value automatically
     *
     * The .map {} transforms each emitted Preferences object into just the IP string.
     * The "?: DEFAULT_IP" is the Elvis operator — it returns the default if the value is null
     * (null means the key hasn't been saved yet).
     */
    val burpIp: Flow<String> = context.dataStore.data.map { preferences ->
        preferences[Keys.BURP_IP] ?: DEFAULT_BURP_IP
    }

    /**
     * Saves the Burp IP address to persistent storage.
     *
     * edit() is a suspend function that opens the DataStore for writing.
     * The lambda receives a MutablePreferences object where we set the value.
     * The write is atomic — either it fully succeeds or fully fails.
     *
     * @param ip The IP address to save (e.g., "192.168.1.100")
     */
    suspend fun saveBurpIp(ip: String) {
        context.dataStore.edit { preferences ->
            preferences[Keys.BURP_IP] = ip
        }
    }

    // -------------------------------------------------------------------------
    // Burp Suite ports
    // -------------------------------------------------------------------------

    /** Flow that emits the saved HTTP proxy port (default: 8080) */
    val burpHttpPort: Flow<Int> = context.dataStore.data.map { preferences ->
        preferences[Keys.BURP_HTTP_PORT] ?: DEFAULT_HTTP_PORT
    }

    /** Saves the HTTP proxy port */
    suspend fun saveBurpHttpPort(port: Int) {
        context.dataStore.edit { preferences ->
            preferences[Keys.BURP_HTTP_PORT] = port
        }
    }

    /** Flow that emits the saved HTTPS proxy port (default: 8443) */
    val burpHttpsPort: Flow<Int> = context.dataStore.data.map { preferences ->
        preferences[Keys.BURP_HTTPS_PORT] ?: DEFAULT_HTTPS_PORT
    }

    /** Saves the HTTPS proxy port */
    suspend fun saveBurpHttpsPort(port: Int) {
        context.dataStore.edit { preferences ->
            preferences[Keys.BURP_HTTPS_PORT] = port
        }
    }

    // -------------------------------------------------------------------------
    // Frida version selection
    // -------------------------------------------------------------------------

    /** Flow that emits the last selected Frida version */
    val fridaSelectedVersion: Flow<String> = context.dataStore.data.map { preferences ->
        preferences[Keys.FRIDA_SELECTED_VERSION] ?: ""
    }

    /** Saves the selected Frida version */
    suspend fun saveFridaSelectedVersion(version: String) {
        context.dataStore.edit { preferences ->
            preferences[Keys.FRIDA_SELECTED_VERSION] = version
        }
    }

    // -------------------------------------------------------------------------
    // iptables proxy target
    // -------------------------------------------------------------------------

    /** Package whose traffic the iptables proxy redirects; "" means every app */
    val proxyTargetPackage: Flow<String> = context.dataStore.data.map { preferences ->
        preferences[Keys.PROXY_TARGET_PACKAGE] ?: ""
    }

    /** Saves the iptables proxy target ("" for every app) */
    suspend fun saveProxyTargetPackage(packageName: String) {
        context.dataStore.edit { preferences ->
            preferences[Keys.PROXY_TARGET_PACKAGE] = packageName
        }
    }

    // -------------------------------------------------------------------------
    // Proxy tool and CA certificate
    // -------------------------------------------------------------------------

    /** Name of the selected ProxyTool (BURP, CAIDO, MITMPROXY) */
    val proxyTool: Flow<String> = context.dataStore.data.map { preferences ->
        preferences[Keys.PROXY_TOOL] ?: "BURP"
    }

    suspend fun saveProxyTool(name: String) {
        context.dataStore.edit { preferences -> preferences[Keys.PROXY_TOOL] = name }
    }

    /** subject_hash_old of the last installed CA (file <hash>.0 staged in /data/local/tmp), "" if none */
    val caHash: Flow<String> = context.dataStore.data.map { preferences ->
        preferences[Keys.CA_HASH] ?: ""
    }

    suspend fun saveCaHash(hash: String) {
        context.dataStore.edit { preferences -> preferences[Keys.CA_HASH] = hash }
    }

    /** Whether the boot receiver installs the staged CA again after every reboot */
    val caReinstallOnBoot: Flow<Boolean> = context.dataStore.data.map { preferences ->
        preferences[Keys.CA_REINSTALL_ON_BOOT] ?: false
    }

    suspend fun saveCaReinstallOnBoot(enabled: Boolean) {
        context.dataStore.edit { preferences -> preferences[Keys.CA_REINSTALL_ON_BOOT] = enabled }
    }

    // -------------------------------------------------------------------------
    // frida-server binary name and port
    // -------------------------------------------------------------------------

    /** Binary name and port of frida-server (defaults: frida-server, 27042) */
    suspend fun fridaServerConfig(): FridaServerConfig {
        val preferences = context.dataStore.data.first()
        return FridaServerConfig(
            name = preferences[Keys.FRIDA_SERVER_NAME] ?: FridaServerConfig.DEFAULT_NAME,
            port = preferences[Keys.FRIDA_SERVER_PORT] ?: FridaServerConfig.DEFAULT_PORT
        )
    }

    suspend fun saveFridaServerConfig(config: FridaServerConfig) {
        context.dataStore.edit { preferences ->
            preferences[Keys.FRIDA_SERVER_NAME] = config.name
            preferences[Keys.FRIDA_SERVER_PORT] = config.port
        }
    }

    /** Extra command-line flags for frida-server, as the user typed them */
    val fridaServerFlags: Flow<String> = context.dataStore.data.map { preferences ->
        preferences[Keys.FRIDA_SERVER_FLAGS] ?: ""
    }

    suspend fun saveFridaServerFlags(flags: String) {
        context.dataStore.edit { preferences -> preferences[Keys.FRIDA_SERVER_FLAGS] = flags }
    }

    // -------------------------------------------------------------------------
    // Appearance
    // -------------------------------------------------------------------------

    /** Dark theme (default) or light theme */
    val darkTheme: Flow<Boolean> = context.dataStore.data.map { preferences ->
        preferences[Keys.DARK_THEME] ?: true
    }

    suspend fun saveDarkTheme(enabled: Boolean) {
        context.dataStore.edit { preferences -> preferences[Keys.DARK_THEME] = enabled }
    }

    // -------------------------------------------------------------------------
    // Default values
    // -------------------------------------------------------------------------

    companion object {
        const val DEFAULT_BURP_IP = "192.168.100.224"
        const val DEFAULT_HTTP_PORT = 8080
        const val DEFAULT_HTTPS_PORT = 8080
    }
}
