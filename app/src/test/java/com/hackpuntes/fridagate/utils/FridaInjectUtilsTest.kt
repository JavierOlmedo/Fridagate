package com.hackpuntes.fridagate.utils

import com.hackpuntes.fridagate.utils.FridaInjectUtils.ScriptLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FridaInjectUtilsTest {

    @Test
    fun readsTheScriptOutputFromLogcat() {
        val logcat = """
            --------- beginning of main
            I/FridagateJS: [ssl] ready
            W/FridagateJS: careful
            E/FridagateJS: hook.js failed: Error: boom
            E/FridagateJS:     at <eval> (/hook.js:1:1)
            I/FridagateJS:
            I/OtherTag: not ours
        """.trimIndent()
        assertEquals(
            listOf(
                ScriptLine("[ssl] ready", isError = false),
                ScriptLine("careful", isError = false),
                ScriptLine("hook.js failed: Error: boom", isError = true),
                ScriptLine("    at <eval> (/hook.js:1:1)", isError = true),
                ScriptLine("", isError = false)
            ),
            FridaInjectUtils.parseScriptOutput(logcat)
        )
        assertEquals(emptyList<ScriptLine>(), FridaInjectUtils.parseScriptOutput(""))
    }

    @Test
    fun onlyFrida16AndOlderNeedTheServerStopped() {
        assertTrue(FridaInjectUtils.conflictsWithServer("16.7.19"))
        assertTrue(FridaInjectUtils.conflictsWithServer("15.2.2"))
        assertFalse(FridaInjectUtils.conflictsWithServer("17.0.0"))
        assertFalse(FridaInjectUtils.conflictsWithServer("17.32.2"))
        assertFalse(FridaInjectUtils.conflictsWithServer(null))
    }
}
