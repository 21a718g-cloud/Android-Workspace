package com.androidworkspace.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Comprehensive unit tests for FileOpener (AUD-007, AUD-027).
 * Tests canonical boundary validation, sensitive directory (.config) blocking,
 * MIME type resolution, and human-readable file size formatting.
 */
class FileOpenerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // -------------------------------------------------------------------------
    // 1. File Size Formatting Tests
    // -------------------------------------------------------------------------

    @Test
    fun testFormatFileSizeZeroAndNegative() {
        assertEquals("0 B", FileOpener.formatFileSize(0L))
        assertEquals("0 B", FileOpener.formatFileSize(-1L))
        assertEquals("0 B", FileOpener.formatFileSize(-1024L))
    }

    @Test
    fun testFormatFileSizeByteBoundaries() {
        assertEquals("1 B", FileOpener.formatFileSize(1L))
        assertEquals("512 B", FileOpener.formatFileSize(512L))
        assertEquals("1023 B", FileOpener.formatFileSize(1023L))
    }

    @Test
    fun testFormatFileSizeKilobytes() {
        assertEquals("1 KB", FileOpener.formatFileSize(1024L))
        assertEquals("1.5 KB", FileOpener.formatFileSize(1536L))
        assertEquals("500 KB", FileOpener.formatFileSize(500L * 1024L))
    }

    @Test
    fun testFormatFileSizeMegabytes() {
        assertEquals("1 MB", FileOpener.formatFileSize(1024L * 1024L))
        assertEquals("2.5 MB", FileOpener.formatFileSize((2.5 * 1024 * 1024).toLong()))
        assertEquals("250 MB", FileOpener.formatFileSize(250L * 1024L * 1024L))
    }

    @Test
    fun testFormatFileSizeGigabytes() {
        assertEquals("1 GB", FileOpener.formatFileSize(1024L * 1024L * 1024L))
        assertEquals("4 GB", FileOpener.formatFileSize(4L * 1024L * 1024L * 1024L))
    }

    // -------------------------------------------------------------------------
    // 2. MIME Type Detection Tests
    // -------------------------------------------------------------------------

    @Test
    fun testMimeTypeDocuments() {
        assertEquals("application/pdf", FileOpener.getMimeType(File("document.pdf")))
        assertEquals("text/plain", FileOpener.getMimeType(File("readme.txt")))
        assertEquals("text/plain", FileOpener.getMimeType(File("debug.log")))
        assertEquals("text/plain", FileOpener.getMimeType(File("data.json")))
        assertEquals("text/plain", FileOpener.getMimeType(File("index.html")))
        assertEquals("text/plain", FileOpener.getMimeType(File("notes.md")))
    }

    @Test
    fun testMimeTypeImages() {
        assertEquals("image/*", FileOpener.getMimeType(File("photo.png")))
        assertEquals("image/*", FileOpener.getMimeType(File("photo.jpg")))
        assertEquals("image/*", FileOpener.getMimeType(File("photo.jpeg")))
        assertEquals("image/*", FileOpener.getMimeType(File("graphic.webp")))
        assertEquals("image/*", FileOpener.getMimeType(File("animation.gif")))
    }

    @Test
    fun testMimeTypeMediaAndArchives() {
        assertEquals("video/*", FileOpener.getMimeType(File("video.mp4")))
        assertEquals("video/*", FileOpener.getMimeType(File("video.mkv")))
        assertEquals("audio/*", FileOpener.getMimeType(File("audio.mp3")))
        assertEquals("audio/*", FileOpener.getMimeType(File("audio.wav")))
        assertEquals("audio/*", FileOpener.getMimeType(File("audio.m4a")))
        assertEquals("application/octet-stream", FileOpener.getMimeType(File("archive.zip")))
        assertEquals("application/octet-stream", FileOpener.getMimeType(File("archive.tar")))
        assertEquals("application/octet-stream", FileOpener.getMimeType(File("archive.gz")))
    }

    @Test
    fun testMimeTypeCodeScripts() {
        assertEquals("text/plain", FileOpener.getMimeType(File("script.py")))
        assertEquals("text/plain", FileOpener.getMimeType(File("build.sh")))
        assertEquals("text/plain", FileOpener.getMimeType(File("App.kt")))
        assertEquals("text/plain", FileOpener.getMimeType(File("Native.c")))
    }

    @Test
    fun testMimeTypeUnknownExtension() {
        assertEquals("*/*", FileOpener.getMimeType(File("binary.unknown_ext_xyz")))
        assertEquals("*/*", FileOpener.getMimeType(File("no_extension_file")))
    }

    // -------------------------------------------------------------------------
    // 3. Canonical Boundary & Sensitive Config Path Blocking (AUD-007)
    // -------------------------------------------------------------------------

    @Test
    fun testAllowedFileUnderApprovedBaseDirectory() {
        val baseDir = tempFolder.newFolder("filesDir")
        val validFile = File(baseDir, "workspace/project/main.py")
        validFile.parentFile?.mkdirs()
        validFile.writeText("print('hello')")

        assertTrue(FileOpener.isPathAllowed(validFile, listOf(baseDir)))
    }

    @Test
    fun testPathTraversalEscapingBoundaryIsRejected() {
        val baseDir = tempFolder.newFolder("filesDir")
        val outsideDir = tempFolder.newFolder("privateSystem")
        val privateFile = File(outsideDir, "secret.key")
        privateFile.writeText("super_secret")

        // Construct malicious path attempting to traverse out: filesDir/../privateSystem/secret.key
        val traversalFile = File(baseDir, "../privateSystem/secret.key")

        assertFalse("Path traversal out of base directory must be rejected", FileOpener.isPathAllowed(traversalFile, listOf(baseDir)))
    }

    @Test
    fun testSensitiveDotConfigDirectoriesAreStrictlyBlocked() {
        val baseDir = tempFolder.newFolder("filesDir")

        // 1. ~/.config directory
        val homeConfig = File(baseDir, "home/.config/antigravity/token.json")
        homeConfig.parentFile?.mkdirs()
        homeConfig.writeText("{\"token\": \"secret\"}")
        assertFalse("Access to home/.config must be blocked", FileOpener.isPathAllowed(homeConfig, listOf(baseDir)))

        // 2. Embedded /.config/ directory
        val embeddedConfig = File(baseDir, "user/.config/creds.txt")
        embeddedConfig.parentFile?.mkdirs()
        embeddedConfig.writeText("credentials")
        assertFalse("Access to /.config/ directory must be blocked", FileOpener.isPathAllowed(embeddedConfig, listOf(baseDir)))

        // 3. Exact /.config directory
        val exactConfig = File(baseDir, ".config")
        exactConfig.mkdirs()
        assertFalse("Access to .config must be blocked", FileOpener.isPathAllowed(exactConfig, listOf(baseDir)))

        // 4. BUG-006: .gemini directory & token files
        val geminiToken = File(baseDir, "home/.gemini/antigravity-cli/antigravity-oauth-token")
        geminiToken.parentFile?.mkdirs()
        geminiToken.writeText("secret_oauth_token")
        assertFalse("Access to .gemini tokens must be strictly blocked", FileOpener.isPathAllowed(geminiToken, listOf(baseDir)))

        // 5. BUG-006: shared_prefs & databases
        val sharedPrefs = File(baseDir, "shared_prefs/agya_console_prefs.xml")
        sharedPrefs.parentFile?.mkdirs()
        sharedPrefs.writeText("<map></map>")
        assertFalse("Access to shared_prefs must be strictly blocked", FileOpener.isPathAllowed(sharedPrefs, listOf(baseDir)))
    }

    @Test
    fun testNormalHiddenFilesAreNotUnnecessarilyBlocked() {
        val baseDir = tempFolder.newFolder("filesDir")
        val gitIgnore = File(baseDir, "workspace/.gitignore")
        gitIgnore.parentFile?.mkdirs()
        gitIgnore.writeText("node_modules/")

        assertTrue("Normal hidden files like .gitignore should not be blocked", FileOpener.isPathAllowed(gitIgnore, listOf(baseDir)))
    }
}
