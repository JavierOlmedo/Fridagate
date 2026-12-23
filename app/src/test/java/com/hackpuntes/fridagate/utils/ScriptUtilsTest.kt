package com.hackpuntes.fridagate.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class ScriptUtilsTest {

    @Test
    fun sanitizesImportedFileNames() {
        assertEquals("bypass.js", ScriptUtils.sanitizeScriptName("bypass.js"))
        assertEquals("Bypass.js", ScriptUtils.sanitizeScriptName("Bypass.JS"))
        assertEquals("my_hook.js", ScriptUtils.sanitizeScriptName("my hook"))
        assertEquals("evil.js", ScriptUtils.sanitizeScriptName("../../evil.js"))
        assertEquals("a_b_c.js", ScriptUtils.sanitizeScriptName("a;b`c.js"))
        assertEquals("script.js", ScriptUtils.sanitizeScriptName(null))
        assertEquals("script.js", ScriptUtils.sanitizeScriptName("..."))
        assertTrue(ScriptUtils.sanitizeScriptName("x".repeat(200)).length <= 63)
    }

    @Test
    fun picksAFreeNameWhenTheFileExists() {
        val dir = Files.createTempDirectory("scripts").toFile()
        try {
            assertEquals("hook.js", ScriptUtils.uniqueFile(dir, "hook.js").name)
            dir.resolve("hook.js").writeText("//")
            dir.resolve("hook-2.js").writeText("//")
            assertEquals("hook-3.js", ScriptUtils.uniqueFile(dir, "hook.js").name)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun builtInScriptsAreNotCustom() {
        assertTrue(ScriptUtils.SCRIPTS.isNotEmpty())
        assertFalse(ScriptUtils.SCRIPTS.any { it.isCustom })
    }

    @Test
    fun bundleRunsEachScriptOnItsOwn() {
        val bundle = ScriptUtils.buildBundle(
            prelude = "// PRELUDE",
            javaBridge = "// BRIDGE",
            sources = listOf("a.js" to "let x = \"it's\";", "b.js" to "let x = 1;\n// no newline at the end")
        )
        val prelude = bundle.indexOf("// PRELUDE")
        val bridge = bundle.indexOf("// BRIDGE")
        val a = bundle.indexOf("Script.evaluate('/' + \"a.js\"")
        val b = bundle.indexOf("Script.evaluate('/' + \"b.js\"")
        assertTrue(bundle, prelude in 0..<bridge && bridge < a && a < b)
        // The bridge is only for runtimes without Java (Frida 17)
        assertTrue(bundle, bundle.substring(prelude, bridge).contains("if (!('Java' in globalThis))"))
        // The sources travel as string literals: a quote or a last comment can't break the bundle
        assertFalse(bundle, bundle.contains("let x = \"it's\";"))
        assertTrue(bundle, bundle.contains("// no newline at the end\\n})()"))
        assertEquals(2, Regex("catch \\(e\\)").findAll(bundle).count())
    }

    @Test
    fun recognisesFridaCompileBundles() {
        assertTrue(ScriptUtils.isCompiledBundle("\uD83D\uDCE6\n1234 /index.js\n\u2704\n"))
        assertFalse(ScriptUtils.isCompiledBundle("Java.perform(() => {});"))
    }
}
