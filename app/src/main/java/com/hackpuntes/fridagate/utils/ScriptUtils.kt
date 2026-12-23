package com.hackpuntes.fridagate.utils

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.google.gson.Gson
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

/**
 * ScriptUtils - Manages the Frida bypass scripts used by the Extras tab.
 *
 * Built-in scripts ship as raw JS files in assets/scripts/. Users can also import
 * their own .js files, which are kept in the app's private storage (files/scripts/).
 * frida-inject takes a single file, so the selected scripts are joined into one bundle
 * (see [buildBundle]) before an injection.
 */
object ScriptUtils {

    /**
     * Represents one bypass script available in the Extras tab.
     *
     * @param id          Unique identifier used for logging and filenames
     * @param name        Human-readable display name
     * @param description What the script does (shown in the UI)
     * @param category    Logical grouping: "root" or "ssl"
     * @param assetPath   Path inside assets/ for built-in scripts
     * @param localPath   Absolute path of an imported script in the app's storage
     * @param fileName    Name shown in the log and in the script's stack traces
     */
    data class BypassScript(
        val id: String,
        val name: String,
        val description: String,
        val category: String,
        val assetPath: String? = null,
        val localPath: String? = null,
        val fileName: String
    ) {
        /** Imported by the user, so it can be deleted */
        val isCustom: Boolean get() = localPath != null
    }

    /**
     * All available bypass scripts, ordered by category.
     * Adding new scripts: create the .js in assets/scripts/ and add an entry here.
     */
    val SCRIPTS = listOf(
        BypassScript(
            id          = "root_bypass",
            name        = "Root Detection Bypass",
            description = "Hooks File.exists(), Runtime.exec(), SystemProperties, " +
                          "and PackageManager to hide all signs of root access: " +
                          "su binaries, Magisk, SuperSU, and build flags.",
            category    = "root",
            assetPath   = "scripts/fridantiroot.js",
            fileName    = "fridantiroot.js"
        ),
        BypassScript(
            id          = "ssl_bypass",
            name        = "Universal SSL Pinning Bypass",
            description = "Accepts the proxy's certificate in Conscrypt's TrustManager, custom " +
                          "TrustManagers, OkHttp, Android Network Security Config and TrustKit. " +
                          "Native TLS (Flutter, Cronet) is not covered.",
            category    = "ssl",
            assetPath   = "scripts/ssl-pinning-bypass.js",
            fileName    = "ssl-pinning-bypass.js"
        )
    )

    // -------------------------------------------------------------------------
    // Script content
    // -------------------------------------------------------------------------

    /**
     * Reads the JavaScript source of a script, built-in or imported.
     *
     * @param context Android context (needed to open assets)
     * @param script  The script descriptor
     * @return The full JS source code as a String
     */
    fun readScriptContent(context: Context, script: BypassScript): String = when {
        script.localPath != null -> File(script.localPath).readText()
        script.assetPath != null -> readAsset(context, script.assetPath)
        else -> ""
    }

    private fun readAsset(context: Context, path: String): String =
        context.assets.open(path).bufferedReader().use { it.readText() }

    // -------------------------------------------------------------------------
    // Imported scripts
    // -------------------------------------------------------------------------

    /** Largest script accepted on import */
    private const val MAX_SCRIPT_BYTES = 5 * 1024 * 1024

    private fun customDir(context: Context) = File(context.filesDir, "scripts")

    /** Imported scripts sorted by name. Blocking: call it from Dispatchers.IO. */
    fun listCustomScripts(context: Context): List<BypassScript> =
        customDir(context)
            .listFiles { file -> file.isFile && file.name.endsWith(".js") }
            ?.sortedBy { it.name.lowercase() }
            ?.map { customScript(it) }
            ?: emptyList()

    /**
     * Copies a .js file picked by the user into the app's private storage.
     * Blocking: call it from Dispatchers.IO.
     *
     * @throws IllegalArgumentException if the file can't be read, is too big or isn't text
     */
    fun importScript(context: Context, uri: Uri): BypassScript {
        val resolver = context.contentResolver
        val displayName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
        val bytes = resolver.openInputStream(uri)?.use { readLimited(it, MAX_SCRIPT_BYTES) }
            ?: throw IllegalArgumentException("could not open the file")
        require(bytes.none { it == 0.toByte() }) { "it is not a text file" }

        val dir = customDir(context).apply { mkdirs() }
        val target = uniqueFile(dir, sanitizeScriptName(displayName))
        target.writeBytes(bytes)
        return customScript(target)
    }

    /** Deletes an imported script. Built-in scripts can't be deleted. */
    fun deleteCustomScript(script: BypassScript): Boolean =
        script.localPath?.let { File(it).delete() } ?: false

    private fun customScript(file: File) = BypassScript(
        id          = "custom:${file.name}",
        name        = file.name.removeSuffix(".js"),
        description = "Imported script",
        category    = "custom",
        localPath   = file.absolutePath,
        fileName    = file.name
    )

    /** Safe file name for an imported script: letters, digits, '.', '-' and '_', ending in .js */
    internal fun sanitizeScriptName(displayName: String?): String {
        var base = (displayName ?: "").substringAfterLast('/')
        if (base.lowercase().endsWith(".js")) base = base.dropLast(3)
        base = base.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.', '_').take(60)
        return base.ifEmpty { "script" } + ".js"
    }

    /** [name] inside [dir], or name-2.js, name-3.js... when it is already taken */
    internal fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        var counter = 2
        while (candidate.exists()) {
            candidate = File(dir, "${name.removeSuffix(".js")}-$counter.js")
            counter++
        }
        return candidate
    }

    private fun readLimited(input: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            out.write(buffer, 0, read)
            require(out.size() <= max) { "it is bigger than ${max / 1024 / 1024} MB" }
        }
        return out.toByteArray()
    }

    // -------------------------------------------------------------------------
    // Bundle for frida-inject
    // -------------------------------------------------------------------------

    /** First line of the bundles made by frida-compile, which Frida loads as ES modules */
    private const val COMPILED_BUNDLE_MARK = "\uD83D\uDCE6" // package emoji

    /** True for the output of frida-compile: it can only be loaded alone and as it is */
    internal fun isCompiledBundle(source: String): Boolean = source.startsWith(COMPILED_BUNDLE_MARK)

    /**
     * The single file frida-inject loads for [scripts]. Blocking: call it from Dispatchers.IO.
     *
     * @throws IllegalArgumentException if a frida-compile bundle is mixed with other scripts
     */
    fun bundleFor(context: Context, scripts: List<BypassScript>): String {
        val sources = scripts.map { it.fileName to readScriptContent(context, it) }
        val compiled = sources.firstOrNull { isCompiledBundle(it.second) }
        if (compiled != null) {
            require(sources.size == 1) { "${compiled.first} was made with frida-compile: launch it on its own" }
            return compiled.second
        }
        return buildBundle(readAsset(context, "frida/prelude.js"), readAsset(context, "frida/java-bridge.js"), sources)
    }

    /**
     * Joins [sources] (file name to source) into one script:
     *
     *  1. The prelude, which copies the scripts' output (console and send) and their errors
     *     to logcat.
     *  2. The Java bridge, only used when the runtime has no Java object. Frida 17 stopped
     *     shipping it, so scripts that call Java.perform failed there.
     *  3. Every script on its own function and try/catch: two scripts can declare the same
     *     names, and one that fails (even with a syntax error) doesn't stop the others.
     */
    internal fun buildBundle(prelude: String, javaBridge: String, sources: List<Pair<String, String>>): String {
        val gson = Gson() // a JSON string is also a valid JavaScript string literal
        return buildString {
            appendLine(prelude)
            appendLine("if (!('Java' in globalThis)) {")
            appendLine("Object.defineProperty(globalThis, 'Java', { value: (function () {")
            appendLine(javaBridge)
            appendLine("return bridge;")
            appendLine("})() });")
            appendLine("}")
            appendLine("fridagateReportErrors(Java);")
            sources.forEach { (fileName, source) ->
                val name = gson.toJson(fileName)
                // The source starts on the wrapper's first line, so line numbers in errors are right
                val wrapped = gson.toJson("(function (send) { return (function () {$source\n})(); })(fridagateSend);")
                appendLine("try { Script.evaluate('/' + $name, $wrapped); }")
                appendLine("catch (e) { console.error($name + ' failed: ' + (e.stack || e.message)); }")
            }
        }
    }
}
