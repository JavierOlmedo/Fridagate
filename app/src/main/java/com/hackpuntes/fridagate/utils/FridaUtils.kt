package com.hackpuntes.fridagate.utils

import android.content.Context
import android.os.Build
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.google.gson.stream.JsonReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.tukaani.xz.XZInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.Reader
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * FridaUtils - All logic related to the Frida server binary.
 *
 * Frida is a dynamic instrumentation toolkit used in security research.
 * It requires a "frida-server" binary running on the Android device as root.
 * This binary is downloaded from GitHub Releases and installed to /data/local/tmp/.
 *
 * Responsibilities:
 *  - Fetch available Frida releases from the GitHub API
 *  - Download, check and decompress the binaries for the device architecture
 *    (frida-server, and frida-inject for the Extras tab)
 *  - Install them to /data/local/tmp/
 *  - Start / stop the frida-server process via root commands
 *  - Check if frida-server is installed or running
 *
 * All network and file operations run on Dispatchers.IO (background thread)
 * using suspend functions so they never block the UI thread.
 */
object FridaUtils {

    // The binary goes to /data/local/tmp/<name> (see FridaServerConfig): writable by
    // root on every Android version. Name and port are configurable.

    // Path where we store the installed version number as a plain text file
    // This lets us display which version is installed without running frida-server
    private const val FRIDA_VERSION_FILE = "/data/local/tmp/frida-version.txt"

    // frida-server's output, read back to explain why it didn't start
    private const val SERVER_LOG_DIR = "/data/local/tmp/fridagate"
    private const val SERVER_LOG = "$SERVER_LOG_DIR/server.log"

    // GitHub API endpoint that returns the Frida releases as JSON
    private const val FRIDA_GITHUB_API = "https://api.github.com/repos/frida/frida/releases"
    private const val FRIDA_DOWNLOADS = "https://github.com/frida/frida/releases/download"

    /** Name of the server binary in Frida's releases */
    const val SERVER = "frida-server"

    /** Name of the standalone injector in Frida's releases */
    const val INJECT = "frida-inject"

    // -------------------------------------------------------------------------
    // Data classes
    // -------------------------------------------------------------------------

    /** One Frida release with its Android binaries */
    data class FridaRelease(
        val version: String,       // e.g. "16.7.0"
        val releaseDate: String,   // e.g. "2024-01-15"
        val assets: List<FridaAsset>
    )

    /**
     * One downloadable Android binary.
     *
     * @param tool   [SERVER] or [INJECT]
     * @param sha256 Checksum published by GitHub, or null when it has none (releases
     *               older than mid 2025)
     */
    data class FridaAsset(
        val tool: String,
        val architecture: String,  // e.g. "arm64"
        val downloadUrl: String,
        val sha256: String? = null
    )

    /**
     * Raw GitHub API response for one release. Gson fills these classes by reflection and
     * ignores Kotlin's null safety, so what the API may leave out is nullable.
     */
    data class GithubRelease(
        @SerializedName("tag_name") val tagName: String?,         // e.g. "16.7.0"
        @SerializedName("published_at") val publishedAt: String?, // e.g. "2024-01-15T10:00:00Z"
        @SerializedName("assets") val assets: List<GithubAsset>?
    )

    /** Raw GitHub API response for one asset (downloadable file) */
    data class GithubAsset(
        @SerializedName("name") val name: String?,
        @SerializedName("browser_download_url") val browserDownloadUrl: String?,
        @SerializedName("digest") val digest: String?             // e.g. "sha256:9f86d0..."
    )

    // -------------------------------------------------------------------------
    // GitHub releases
    // -------------------------------------------------------------------------

    /**
     * Client for GitHub. It connects directly and only uses the system proxy if that fails:
     * the system proxy is usually the interception proxy, and it may be off. The iptables
     * mode also leaves Fridagate's own traffic out.
     */
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .proxySelector(DirectFirst)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    private object DirectFirst : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> {
            val system = uri?.let { getDefault()?.select(it) }.orEmpty()
            return listOf(Proxy.NO_PROXY) + system.filter { it.type() != Proxy.Type.DIRECT }
        }

        override fun connectFailed(uri: URI?, address: SocketAddress?, error: IOException?) = Unit
    }

    private fun apiRequest(url: String): Request =
        Request.Builder().url(url).header("Accept", "application/vnd.github+json").build()

    /**
     * Fetches the latest Frida releases (GitHub returns 30 per page).
     *
     * @throws IOException if GitHub can't be reached or refuses the request
     */
    suspend fun getAvailableFridaReleases(): List<FridaRelease> = withContext(Dispatchers.IO) {
        http.newCall(apiRequest(FRIDA_GITHUB_API)).execute().use { response ->
            if (!response.isSuccessful) throw IOException(httpError(response.code))
            parseReleases(response.body.charStream())
        }
    }

    /**
     * Parses the releases list one element at a time: the whole answer is several MB, mostly
     * assets for other systems. Releases without Android binaries are left out.
     */
    internal fun parseReleases(json: Reader): List<FridaRelease> {
        val gson = Gson()
        val releases = mutableListOf<FridaRelease>()
        try {
            JsonReader(json).use { reader ->
                reader.beginArray()
                while (reader.hasNext()) {
                    val release: GithubRelease = gson.fromJson(reader, GithubRelease::class.java)
                    toFridaRelease(release)?.let { releases += it }
                }
                reader.endArray()
            }
        } catch (e: RuntimeException) { // JsonParseException, IllegalStateException...
            throw IOException("unexpected answer from GitHub", e)
        }
        return releases
    }

    private fun toFridaRelease(release: GithubRelease): FridaRelease? {
        val version = release.tagName ?: return null
        val assets = release.assets.orEmpty().mapNotNull { asset ->
            val (tool, architecture) = parseAssetName(asset.name.orEmpty()) ?: return@mapNotNull null
            val url = asset.browserDownloadUrl ?: return@mapNotNull null
            FridaAsset(tool, architecture, url, sha256 = asset.digest?.substringAfter("sha256:", "")?.ifEmpty { null })
        }
        if (assets.isEmpty()) return null
        return FridaRelease(version, release.publishedAt.orEmpty().substringBefore('T'), assets)
    }

    private val ASSET_NAME = Regex("^($SERVER|$INJECT)-.+-android-(arm64|arm|x86_64|x86)\\.xz$")

    /** Tool and architecture of an Android binary, or null for any other release file */
    internal fun parseAssetName(name: String): Pair<String, String>? =
        ASSET_NAME.find(name)?.let { it.groupValues[1] to it.groupValues[2] }

    /**
     * Finds the binary of [tool] for a version and architecture.
     *
     * Looks in [known] first, then asks GitHub for that release. If the API doesn't answer
     * (it allows 60 requests per hour and IP), the download URL is built by hand.
     *
     * @throws IOException if the release has no such binary
     */
    suspend fun findAsset(
        tool: String,
        version: String,
        architecture: String,
        known: List<FridaRelease> = emptyList()
    ): FridaAsset = withContext(Dispatchers.IO) {
        // The version ends up in a URL and in a shell command
        if (!isValidVersionFormat(version)) throw IOException("'$version' is not a valid version")
        val release = known.find { it.version == version } ?: fetchRelease(version)
            ?: return@withContext FridaAsset(
                tool, architecture, "$FRIDA_DOWNLOADS/$version/$tool-$version-android-$architecture.xz"
            )
        release.assets.find { it.tool == tool && it.architecture == architecture }
            ?: throw IOException("Frida $version has no $tool for $architecture")
    }

    /**
     * One release by version, or null when the API can't answer.
     * @throws IOException if that version doesn't exist
     */
    private fun fetchRelease(version: String): FridaRelease? {
        val release = try {
            http.newCall(apiRequest("$FRIDA_GITHUB_API/tags/$version")).execute().use { response ->
                when {
                    response.isSuccessful -> Gson().fromJson(response.body.charStream(), GithubRelease::class.java)
                    response.code == 404 -> null
                    else -> return null
                }
            }
        } catch (e: IOException) {
            return null
        } catch (e: RuntimeException) {
            return null
        }
        return release?.let { toFridaRelease(it) } ?: throw IOException("Frida $version doesn't exist or has no Android build")
    }

    private fun httpError(code: Int): String = when (code) {
        403, 429 -> "GitHub's hourly request limit was reached (HTTP $code), try again later"
        else -> "GitHub answered HTTP $code"
    }

    /**
     * Validates that a version string has the correct format (e.g., "16.7.0").
     *
     * Regex explanation:
     *   ^\d+    — starts with one or more digits
     *   \.\d+   — followed by a dot and digits (repeated twice)
     *   (-[a-zA-Z0-9]+)?$ — optionally followed by a dash and alphanumeric chars (e.g., "-rc1")
     *
     * @param version The version string to validate
     * @return true if the format is valid
     */
    fun isValidVersionFormat(version: String): Boolean {
        val pattern = Regex("^\\d+\\.\\d+\\.\\d+(-[a-zA-Z0-9]+)?$")
        return pattern.matches(version)
    }

    // -------------------------------------------------------------------------
    // Download and installation functions
    // -------------------------------------------------------------------------

    /**
     * Downloads and decompresses a binary into the app's private cache.
     *
     * The .xz is decompressed as it arrives, and its SHA-256 is compared with the one GitHub
     * publishes. The caller deletes the file once it is installed.
     *
     * @param onProgress Called with the percentage downloaded, every time it changes
     * @throws IOException if the download fails or the checksum doesn't match
     */
    suspend fun download(context: Context, asset: FridaAsset, onProgress: (Int) -> Unit = {}): File =
        withContext(Dispatchers.IO) {
            val target = File(context.cacheDir, asset.tool)
            try {
                http.newCall(Request.Builder().url(asset.downloadUrl).build()).execute().use { response ->
                    if (!response.isSuccessful) throw IOException(httpError(response.code))
                    val counted = ProgressStream(response.body.byteStream(), response.body.contentLength(), onProgress)
                    unpack(counted, target, asset.sha256)
                }
                target
            } catch (e: Exception) {
                target.delete()
                throw e
            }
        }

    /**
     * Decompresses the .xz in [input] into [target] and checks the SHA-256 of the .xz.
     * @param sha256 Expected checksum in hexadecimal, or null to skip the check
     */
    internal fun unpack(input: InputStream, target: File, sha256: String?) {
        val digest = MessageDigest.getInstance("SHA-256")
        // XZInputStream reads up to the end of the file, so the digest covers all of it
        XZInputStream(DigestInputStream(input, digest)).use { xz ->
            target.outputStream().use { output -> xz.copyTo(output, 64 * 1024) }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (sha256 != null && !actual.equals(sha256, ignoreCase = true)) {
            throw IOException("the SHA-256 of the download doesn't match the one published by GitHub")
        }
    }

    /** Reports how much of a stream of [total] bytes has been read. Silent if the size is unknown. */
    private class ProgressStream(
        input: InputStream,
        private val total: Long,
        private val onProgress: (Int) -> Unit
    ) : FilterInputStream(input) {
        private var done = 0L
        private var lastPercent = -1

        override fun read(): Int = super.read().also { if (it >= 0) advance(1) }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            super.read(buffer, offset, length).also { if (it > 0) advance(it) }

        private fun advance(bytes: Int) {
            if (total <= 0) return
            done += bytes
            val percent = (done * 100 / total).toInt().coerceAtMost(100)
            if (percent != lastPercent) {
                lastPercent = percent
                onProgress(percent)
            }
        }
    }

    /**
     * Installs the Frida server binary to /data/local/tmp/<name> using root commands.
     * If the server is running it is stopped first: the old version would go on otherwise.
     *
     * @param fridaFile The downloaded binary file (in the app's private directory)
     * @param version The version string to save (e.g., "16.7.0")
     * @param config Binary name to install it under
     * @return null on success, or the reason it failed
     */
    suspend fun installFridaServer(fridaFile: File, version: String, config: FridaServerConfig): String? =
        withContext(Dispatchers.IO) {
            if (isFridaServerRunning(config) && !stopFridaServer(config)) {
                return@withContext "the running frida-server could not be stopped"
            }
            installBinary(fridaFile, config.binaryPath, version, FRIDA_VERSION_FILE)
        }

    /**
     * Copies [file] to [target] as root, makes it executable and saves its version number.
     * The copy goes to a temporary name first: writing over a binary that is running fails,
     * and a copy cut in half would leave a broken binary in place.
     *
     * @return null on success, or the reason it failed
     */
    internal fun installBinary(file: File, target: String, version: String, versionFile: String): String? {
        val staged = ShellUtils.quote("$target.new")
        val result = RootUtils.exec(
            "cp ${ShellUtils.quote(file.absolutePath)} $staged && chmod 755 $staged" +
                " && mv -f $staged ${ShellUtils.quote(target)}" +
                " && printf '%s\\n' ${ShellUtils.quote(version)} > $versionFile" +
                " || { rc=\$?; rm -f $staged; exit \$rc; }",
            timeoutMs = 120_000
        )
        return if (result.isSuccess) null else result.errorMessage
    }

    /**
     * Reads the installed Frida version from the version text file.
     *
     * @return Version string (e.g., "16.7.0"), or null if not installed or file missing
     */
    suspend fun getInstalledFridaVersion(): String? {
        return withContext(Dispatchers.IO) {
            val result = RootUtils.exec("cat $FRIDA_VERSION_FILE")
            if (result.isSuccess) result.stdout.trim().ifEmpty { null } else null
        }
    }

    // -------------------------------------------------------------------------
    // Server control functions
    // -------------------------------------------------------------------------

    /**
     * Outcome of a start attempt.
     *
     * @param error          null if the server is running, otherwise why it didn't start
     * @param alreadyRunning it was running before, so the flags and settings were not applied
     */
    data class StartResult(val error: String?, val alreadyRunning: Boolean = false) {
        val success: Boolean get() = error == null
    }

    /**
     * Starts frida-server, optionally with extra command-line flags.
     *
     * The flags are split into arguments (ShellUtils.splitArgs) and every argument is
     * quoted, so whatever the user types is passed to frida-server as data and can't
     * run extra commands. A non-default port adds "-l 127.0.0.1:<port>", unless the
     * flags already choose a listen address.
     *
     *  - nohup: keeps the process running after the shell that started it exits
     *  - </dev/null >log 2>&1: detaches it from the root shell's input and output, and keeps
     *    what it prints, which is the only explanation when it doesn't start
     *  - &: runs it in the background (non-blocking)
     *
     * @param config Binary name and port
     * @param flags Extra flags for frida-server (e.g., "-l 0.0.0.0:27042 --token=secret")
     */
    suspend fun startFridaServer(config: FridaServerConfig, flags: String = ""): StartResult {
        val args = try {
            val userArgs = ShellUtils.splitArgs(flags)
            (config.listenArgs(userArgs) + userArgs).joinToString("") { " " + ShellUtils.quote(it) }
        } catch (e: IllegalArgumentException) {
            return StartResult(error = e.message ?: "invalid flags")
        }
        return withContext(Dispatchers.IO) {
            // Don't start a second instance if it's already running
            if (isFridaServerRunning(config)) return@withContext StartResult(error = null, alreadyRunning = true)

            val launch = RootUtils.exec(
                "mkdir -p $SERVER_LOG_DIR; " +
                    "nohup ${ShellUtils.quote(config.binaryPath)}$args </dev/null >$SERVER_LOG 2>&1 &"
            )
            if (!launch.isSuccess) return@withContext StartResult(error = launch.errorMessage)

            // Wait 1.5 seconds for the server to fully initialize, then verify it is up
            delay(1500)
            if (isFridaServerRunning(config)) return@withContext StartResult(error = null)
            val output = RootUtils.exec("tail -n 3 $SERVER_LOG").stdout.trim()
            StartResult(error = output.ifEmpty { "it exited without any message" })
        }
    }

    /**
     * Stops every frida-server process (found by its configured name).
     *
     * SIGTERM first, so it can undo its changes in the system processes it instruments and
     * delete its temporary files. SIGKILL if it is still there after two seconds.
     *
     * @return true if no frida-server process is left
     */
    suspend fun stopFridaServer(config: FridaServerConfig): Boolean {
        return withContext(Dispatchers.IO) {
            val name = ShellUtils.quote(config.name)
            for (signal in listOf("TERM", "KILL")) {
                RootUtils.exec("pids=\$(pidof $name) && kill -$signal \$pids")
                repeat(10) {
                    if (!isFridaServerRunning(config)) return@withContext true
                    delay(200)
                }
            }
            !isFridaServerRunning(config)
        }
    }

    // -------------------------------------------------------------------------
    // Status check functions
    // -------------------------------------------------------------------------

    /**
     * Checks whether the frida-server binary is installed on the device.
     *
     * @return true if the binary exists at the configured path
     */
    suspend fun isFridaServerInstalled(config: FridaServerConfig): Boolean {
        return withContext(Dispatchers.IO) {
            RootUtils.exec("[ -f ${ShellUtils.quote(config.binaryPath)} ]").isSuccess
        }
    }

    /**
     * Checks whether the frida-server process is currently running.
     * pidof exits with 0 only when at least one process matches.
     *
     * @return true if a process with the configured name is found
     */
    suspend fun isFridaServerRunning(config: FridaServerConfig): Boolean {
        return withContext(Dispatchers.IO) {
            RootUtils.exec("pidof ${ShellUtils.quote(config.name)}").isSuccess
        }
    }

    /**
     * Arguments the running server was started with, separated by spaces ("" when it has none),
     * or null if it isn't running. Read from the process itself, so it is right even if another
     * tab, or another tool, started it.
     */
    suspend fun runningServerFlags(config: FridaServerConfig): String? {
        return withContext(Dispatchers.IO) {
            val result = RootUtils.exec(
                "pid=\$(pidof ${ShellUtils.quote(config.name)}) && tr '\\0' '\\n' < /proc/\${pid%% *}/cmdline"
            )
            if (!result.isSuccess) return@withContext null
            result.stdout.trim().lines().drop(1).joinToString(" ") { arg ->
                // Quoted only when needed: the text can be used again as custom flags
                if (arg.isNotEmpty() && arg.none { it.isWhitespace() || it in "'\"\\" }) arg else ShellUtils.quote(arg)
            }
        }
    }

    /**
     * Uninstalls frida-server by removing the binary and version files.
     *
     * Stops the server first if it's running, then deletes both files.
     *
     * @return true if the binary no longer exists after uninstallation
     */
    suspend fun uninstallFridaServer(config: FridaServerConfig): Boolean {
        return withContext(Dispatchers.IO) {
            if (isFridaServerRunning(config)) stopFridaServer(config)
            RootUtils.exec("rm -f ${ShellUtils.quote(config.binaryPath)} $FRIDA_VERSION_FILE")
            !isFridaServerInstalled(config)
        }
    }

    /**
     * Moves an installed binary from [from]'s name to [to]'s name, stopping it first.
     *
     * @return null on success, or the reason it failed
     */
    suspend fun renameFridaServer(from: FridaServerConfig, to: FridaServerConfig): String? {
        return withContext(Dispatchers.IO) {
            if (from.name == to.name) return@withContext null
            val target = ShellUtils.quote(to.binaryPath)
            if (RootUtils.exec("[ -e $target ]").isSuccess) {
                return@withContext "${to.binaryPath} already exists"
            }
            if (isFridaServerRunning(from)) stopFridaServer(from)
            val move = RootUtils.exec("mv ${ShellUtils.quote(from.binaryPath)} $target")
            if (move.isSuccess) null else move.errorMessage
        }
    }

    // -------------------------------------------------------------------------
    // Device utility functions
    // -------------------------------------------------------------------------

    /**
     * Returns the CPU architecture name used in Frida's release files.
     *
     * Build.SUPPORTED_ABIS lists the ABIs the device can run, preferred first.
     * We take the first one Frida ships a build for:
     *  - arm64-v8a → arm64 (most phones since 2015)
     *  - armeabi-v7a / armeabi → arm (older 32-bit ARM)
     *  - x86_64 / x86 → emulators and some Intel devices
     *
     * @return "arm64", "arm", "x86_64" or "x86" (arm64 if nothing matches)
     */
    fun getDeviceArchitecture(): String =
        Build.SUPPORTED_ABIS.firstNotNullOfOrNull { fridaArchForAbi(it) } ?: "arm64"

    /** Maps an Android ABI name to Frida's architecture name, or null if Frida has no build for it */
    internal fun fridaArchForAbi(abi: String): String? = when (abi) {
        "arm64-v8a" -> "arm64"
        "armeabi-v7a", "armeabi" -> "arm"
        "x86_64" -> "x86_64"
        "x86" -> "x86"
        else -> null
    }
}
