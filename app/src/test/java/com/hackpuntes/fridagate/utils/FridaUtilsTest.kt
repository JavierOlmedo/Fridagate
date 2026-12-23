package com.hackpuntes.fridagate.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest

class FridaUtilsTest {

    @Test
    fun mapsAndroidAbisToFridaArchitectures() {
        assertEquals("arm64", FridaUtils.fridaArchForAbi("arm64-v8a"))
        assertEquals("arm", FridaUtils.fridaArchForAbi("armeabi-v7a"))
        assertEquals("arm", FridaUtils.fridaArchForAbi("armeabi"))
        assertEquals("x86_64", FridaUtils.fridaArchForAbi("x86_64"))
        assertEquals("x86", FridaUtils.fridaArchForAbi("x86"))
        assertNull(FridaUtils.fridaArchForAbi("riscv64"))
    }

    @Test
    fun versionFormat() {
        assertTrue(FridaUtils.isValidVersionFormat("16.7.19"))
        assertTrue(FridaUtils.isValidVersionFormat("17.0.0-rc1"))
        assertFalse(FridaUtils.isValidVersionFormat("16.7"))
        assertFalse(FridaUtils.isValidVersionFormat("16.7.19'; id; '"))
    }

    @Test
    fun recognisesTheAndroidBinariesOfARelease() {
        assertEquals("frida-server" to "arm64", FridaUtils.parseAssetName("frida-server-17.2.1-android-arm64.xz"))
        assertEquals("frida-server" to "arm", FridaUtils.parseAssetName("frida-server-17.2.1-android-arm.xz"))
        assertEquals("frida-server" to "x86_64", FridaUtils.parseAssetName("frida-server-17.2.1-android-x86_64.xz"))
        assertEquals("frida-inject" to "x86", FridaUtils.parseAssetName("frida-inject-17.2.1-android-x86.xz"))

        assertNull(FridaUtils.parseAssetName("frida-server-17.2.1-linux-arm64.xz"))
        assertNull(FridaUtils.parseAssetName("frida-gadget-17.2.1-android-arm64.so.xz"))
        assertNull(FridaUtils.parseAssetName(""))
    }

    @Test
    fun parsesTheReleasesListOfGithub() {
        val json = """
            [
              {"tag_name": "17.2.1", "published_at": "2025-06-25T10:00:00Z", "body": null, "assets": [
                {"name": "frida-server-17.2.1-android-arm64.xz", "browser_download_url": "https://example.test/a", "digest": "sha256:ab12"},
                {"name": "frida-inject-17.2.1-android-arm.xz", "browser_download_url": "https://example.test/b", "digest": null},
                {"name": "frida-17.2.1-py3-none-any.whl", "browser_download_url": "https://example.test/c"},
                {"name": null, "browser_download_url": null}
              ]},
              {"tag_name": "17.2.0", "published_at": null, "assets": []},
              {"tag_name": null, "assets": null}
            ]
        """.trimIndent()
        val releases = FridaUtils.parseReleases(json.reader())

        assertEquals(listOf("17.2.1"), releases.map { it.version }) // the others have nothing to install
        assertEquals("2025-06-25", releases.single().releaseDate)
        assertEquals(
            listOf(
                FridaUtils.FridaAsset("frida-server", "arm64", "https://example.test/a", sha256 = "ab12"),
                FridaUtils.FridaAsset("frida-inject", "arm", "https://example.test/b", sha256 = null)
            ),
            releases.single().assets
        )
    }

    @Test
    fun anUnexpectedAnswerIsReportedAsANetworkError() {
        for (answer in listOf("<html>Sign in to the WiFi</html>", "{\"message\": \"API rate limit exceeded\"}", "[{", "")) {
            try {
                FridaUtils.parseReleases(answer.reader())
                fail("accepted: $answer")
            } catch (e: IOException) {
                // expected
            }
        }
    }

    @Test
    fun unpacksTheDownloadAndChecksItsSha256() {
        val content = ByteArray(300_000) { (it * 31).toByte() }
        val packed = ByteArrayOutputStream().also { out ->
            XZOutputStream(out, LZMA2Options()).use { it.write(content) }
        }.toByteArray()
        val sha256 = MessageDigest.getInstance("SHA-256").digest(packed).joinToString("") { "%02x".format(it) }
        val target = Files.createTempFile("frida", "").toFile()
        try {
            FridaUtils.unpack(packed.inputStream(), target, sha256.uppercase())
            assertTrue(content.contentEquals(target.readBytes()))

            FridaUtils.unpack(packed.inputStream(), target, sha256 = null)
            assertTrue(content.contentEquals(target.readBytes()))

            try {
                FridaUtils.unpack(packed.inputStream(), target, "0".repeat(64))
                fail("a wrong checksum was accepted")
            } catch (e: IOException) {
                assertTrue(e.message.orEmpty().contains("SHA-256"))
            }
        } finally {
            target.delete()
        }
    }
}
