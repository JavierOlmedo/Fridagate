package com.hackpuntes.fridagate.utils

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * FridaInjectUtils - Manages the frida-inject binary and on-device script injection.
 *
 * frida-inject is a standalone binary from the Frida project that runs directly on Android:
 * no Python and no connected PC. It carries its own copy of Frida, so it doesn't need
 * frida-server.
 */
object FridaInjectUtils {

    const val INJECT_BINARY_PATH = "/data/local/tmp/frida-inject"
    private const val INJECT_VERSION_FILE = "/data/local/tmp/frida-inject-version.txt"

    // The selected scripts joined into one file: frida-inject takes a single script
    private const val INJECT_SCRIPT = "/data/local/tmp/fridagate_combined.js"

    // frida-inject writes its output here so we can read it back for logging
    private const val INJECT_LOG = "/data/local/tmp/fridagate_inject.log"

    // Last line of INJECT_LOG, followed by the exit code of frida-inject
    private const val EXIT_MARK = "fridagate-exit:"

    /** logcat tag of the scripts' output, set in assets/frida/prelude.js */
    private const val SCRIPT_TAG = "FridagateJS"

    /** Spawning is slow on old phones: Frida itself waits up to 20 seconds for the app */
    private const val INJECT_TIMEOUT_MS = 30_000L

    /** Script lines shown in the UI after a launch */
    private const val MAX_SCRIPT_LINES = 40

    // -------------------------------------------------------------------------
    // Status checks
    // -------------------------------------------------------------------------

    suspend fun isFridaInjectInstalled(): Boolean = withContext(Dispatchers.IO) {
        RootUtils.exec("[ -f $INJECT_BINARY_PATH ]").isSuccess
    }

    suspend fun getInstalledVersion(): String? = withContext(Dispatchers.IO) {
        val result = RootUtils.exec("cat $INJECT_VERSION_FILE")
        if (result.isSuccess) result.stdout.trim().ifEmpty { null } else null
    }

    // -------------------------------------------------------------------------
    // Download and installation
    // -------------------------------------------------------------------------

    /**
     * Downloads frida-inject for this device and installs it.
     *
     * @param onProgress Called with the percentage downloaded
     * @return null on success, or the reason it failed
     */
    suspend fun downloadAndInstall(context: Context, version: String, onProgress: (Int) -> Unit = {}): String? =
        withContext(Dispatchers.IO) {
            try {
                val asset = FridaUtils.findAsset(FridaUtils.INJECT, version, FridaUtils.getDeviceArchitecture())
                val file = FridaUtils.download(context, asset, onProgress)
                try {
                    FridaUtils.installBinary(file, INJECT_BINARY_PATH, version, INJECT_VERSION_FILE)
                } finally {
                    file.delete()
                }
            } catch (e: IOException) {
                e.message ?: e.toString()
            }
        }

    // -------------------------------------------------------------------------
    // Launch & inject
    // -------------------------------------------------------------------------

    /**
     * Restarts the target app with the scripts loaded before its own code runs.
     *
     *  1. Join the scripts into one file (ScriptUtils.bundleFor)
     *  2. Stop the app and run: frida-inject -f <package> -s <script> -e
     *  3. If it can't spawn the app, open it normally and attach to its PID
     *  4. Report what the scripts print during the first seconds
     *
     * @param server Name and port of frida-server, which may have to be stopped meanwhile
     * @param log    Receives every line for the UI as it happens
     */
    suspend fun launchWithScripts(
        context: Context,
        scripts: List<ScriptUtils.BypassScript>,
        packageName: String,
        server: FridaServerConfig,
        log: (String) -> Unit
    ): Unit = withContext(Dispatchers.IO) {
        if (!InputValidator.isValidPackageName(packageName)) {
            log("ERROR: '$packageName' is not a valid package name")
            return@withContext
        }
        val pkg = ShellUtils.quote(packageName)
        try {
            saveScript(context, scripts)?.let { reason ->
                log("ERROR: Could not save the scripts: $reason")
                return@withContext
            }
            // logcat keeps the output of earlier launches: only read from here on
            val startedAt = RootUtils.exec("date '+%m-%d %H:%M:%S.000'").stdout.trim()

            RootUtils.exec("am force-stop $pkg")
            delay(600)
            log("Stopped $packageName, starting it with frida-inject...")

            var attempt = withoutServer(server, log) { inject("-f $pkg") }
            if (attempt.failed) {
                log("frida-inject could not start the app: ${attempt.message}")
                log("Opening it normally and attaching to it...")
                val pid = openApp(packageName)
                if (pid == null) {
                    log("ERROR: $packageName did not start. Is it installed, and does it have a launcher icon?")
                    return@withContext
                }
                attempt = inject("-p $pid")
                if (attempt.failed) {
                    log("ERROR: frida-inject could not attach either: ${attempt.message}")
                    return@withContext
                }
                log("Attached to PID $pid. Checks done while the app was starting may have run before the scripts.")
            }
            if (attempt.exitCode == null) {
                log("WARNING: frida-inject has not finished after ${INJECT_TIMEOUT_MS / 1000} s")
            }

            // Give the app time to run into the first hooks
            delay(2500)
            report(packageName, startedAt, attempt, log)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("ERROR: ${e.message ?: e}")
        }
    }

    /**
     * Runs [spawn] with frida-server stopped if both can't be there at the same time, and
     * starts the server again afterwards with the same flags.
     */
    private suspend fun withoutServer(
        server: FridaServerConfig,
        log: (String) -> Unit,
        spawn: suspend () -> Attempt
    ): Attempt {
        val flags = if (conflictsWithServer(getInstalledVersion())) FridaUtils.runningServerFlags(server) else null
        if (flags == null) return spawn()

        log("Stopping frida-server for a moment: Frida 16 can't start an app from two places")
        FridaUtils.stopFridaServer(server)
        try {
            return spawn()
        } finally {
            // Also when the launch is cancelled: the server was running before it
            withContext(NonCancellable) {
                val error = FridaUtils.startFridaServer(server, flags).error
                log(if (error == null) "frida-server is running again" else "WARNING: Could not start frida-server again: $error")
            }
        }
    }

    /**
     * Up to Frida 16, frida-inject and frida-server get in each other's way when starting an
     * app: with the server running, frida-inject ends in "Unexpectedly timed out while waiting
     * for app to launch" (seen with 16.7.19). With 17.32.2 both work at the same time.
     */
    internal fun conflictsWithServer(injectVersion: String?): Boolean =
        injectVersion?.substringBefore('.')?.toIntOrNull()?.let { it < 17 } ?: false

    /** Writes the bundle where frida-inject can read it. Returns null, or the reason it failed. */
    private fun saveScript(context: Context, scripts: List<ScriptUtils.BypassScript>): String? {
        val staged = File(context.cacheDir, "fridagate_combined.js")
        try {
            staged.writeText(ScriptUtils.bundleFor(context, scripts))
            val copy = RootUtils.exec(
                "cp ${ShellUtils.quote(staged.absolutePath)} $INJECT_SCRIPT && chmod 644 $INJECT_SCRIPT"
            )
            return if (copy.isSuccess) null else copy.errorMessage
        } finally {
            staged.delete()
        }
    }

    /**
     * One run of frida-inject.
     *
     * @param exitCode null if it was still running when the time ran out
     * @param output   what it printed
     */
    private data class Attempt(val exitCode: Int?, val output: List<String>) {
        val failed: Boolean get() = exitCode != null && exitCode != 0
        val message: String get() = output.joinToString(" ").ifEmpty { "exit code $exitCode" }
    }

    /**
     * Runs frida-inject with [target] ("-f package" or "-p pid") and waits for it.
     *
     * It gets its own su process instead of RootUtils' shared shell: as a background job there
     * it could receive a SIGHUP when that shell is reset, and waiting for it in the foreground
     * would block every other root command meanwhile.
     *
     * -e (--eternalize) keeps the scripts loaded in the app after frida-inject exits.
     */
    private suspend fun inject(target: String): Attempt {
        RootUtils.exec("rm -f $INJECT_LOG")
        val command = "( $INJECT_BINARY_PATH $target -s $INJECT_SCRIPT -e; echo \"$EXIT_MARK\$?\" ) > $INJECT_LOG 2>&1 &"
        Runtime.getRuntime().exec(arrayOf("su", "-c", command))

        val deadline = System.nanoTime() + INJECT_TIMEOUT_MS * 1_000_000
        while (true) {
            delay(300)
            val attempt = parseInjectLog(RootUtils.exec("cat $INJECT_LOG").stdout)
            if (attempt.exitCode != null || System.nanoTime() > deadline) return attempt
        }
    }

    private fun parseInjectLog(text: String): Attempt {
        val colors = Regex("\u001B\\[[0-9;]*m")
        val (marks, output) = text.lines().map { it.replace(colors, "").trim() }.filter { it.isNotEmpty() }
            .partition { it.startsWith(EXIT_MARK) }
        return Attempt(marks.lastOrNull()?.removePrefix(EXIT_MARK)?.toIntOrNull(), output)
    }

    /** Opens the app as the launcher would. Returns its PID, or null if it didn't start. */
    private suspend fun openApp(packageName: String): String? {
        val pkg = ShellUtils.quote(packageName)
        // A failed spawn can leave the app stopped at its first instruction
        RootUtils.exec("am force-stop $pkg")
        RootUtils.exec("monkey -p $pkg -c android.intent.category.LAUNCHER 1")
        repeat(10) {
            delay(500)
            findProcessId(packageName)?.let { return it }
        }
        return null
    }

    private fun report(packageName: String, startedAt: String, attempt: Attempt, log: (String) -> Unit) {
        val pid = findProcessId(packageName)
        val onlyThisApp = pid?.let { " --pid=$it" }.orEmpty()
        val logcat = RootUtils.exec(
            "logcat -d -v tag -t ${ShellUtils.quote(startedAt)}$onlyThisApp -s $SCRIPT_TAG:V"
        )
        // frida-inject also prints what the scripts write while loading, but logcat has it all
        val lines = parseScriptOutput(logcat.stdout)
            .ifEmpty { attempt.output.map { ScriptLine(it, isError = "\"type\":\"error\"" in it) } }

        if (lines.isNotEmpty()) {
            log("Script output:")
            if (lines.size > MAX_SCRIPT_LINES) log("  (${lines.size - MAX_SCRIPT_LINES} earlier lines left out)")
            lines.takeLast(MAX_SCRIPT_LINES).forEach { log("  ${it.text}") }
        }
        when {
            pid == null -> log(
                "ERROR: $packageName closed right after the injection. It may have detected Frida, or a script broke it"
            )
            lines.any { it.isError } -> log("WARNING: $packageName is running (PID $pid), but a script reported an error")
            else -> log("✓ $packageName is running with the scripts loaded (PID $pid)")
        }
    }

    internal data class ScriptLine(val text: String, val isError: Boolean)

    /** Reads "logcat -v tag" lines: I/FridagateJS: text. Skips logcat's own separators. */
    internal fun parseScriptOutput(logcat: String): List<ScriptLine> {
        val format = Regex("^([VDIWEF])/$SCRIPT_TAG\\s*: ?(.*)$")
        return logcat.lines().mapNotNull { line ->
            format.find(line.trimEnd('\r'))?.let { ScriptLine(it.groupValues[2], isError = it.groupValues[1] in "EF") }
        }
    }

    /** PID of the app's main process, or null if it isn't running */
    private fun findProcessId(packageName: String): String? =
        RootUtils.exec("pidof ${ShellUtils.quote(packageName)}").stdout.trim()
            .substringBefore(' ')
            .takeIf { pid -> pid.isNotEmpty() && pid.all { it.isDigit() } }
}
