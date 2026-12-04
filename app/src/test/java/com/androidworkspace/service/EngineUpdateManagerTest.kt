package com.androidworkspace.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.GZIPOutputStream

/**
 * Rigorous unit tests for EngineUpdateManager:
 * - Semver comparison
 * - Asset filtering (tar.gz / antigravity)
 * - 64-bit ELF binary validation
 * - In-app streaming ustar extraction & Tar-Slip security defense
 */
class EngineUpdateManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // -------------------------------------------------------------------------
    // 1. Version Comparison Tests
    // -------------------------------------------------------------------------

    @Test
    fun testVersionComparisonMajorUpgrade() {
        assertTrue(EngineUpdateManager.isVersionNewer("2.0.0", "1.5.3"))
        assertFalse(EngineUpdateManager.isVersionNewer("1.5.3", "2.0.0"))
    }

    @Test
    fun testVersionComparisonMinorUpgrade() {
        assertTrue(EngineUpdateManager.isVersionNewer("1.6.0", "1.5.3"))
        assertFalse(EngineUpdateManager.isVersionNewer("1.4.9", "1.5.3"))
    }

    @Test
    fun testVersionComparisonPatchUpgrade() {
        assertTrue(EngineUpdateManager.isVersionNewer("1.5.11", "1.5.3"))
        assertTrue(EngineUpdateManager.isVersionNewer("1.5.4", "1.5.3"))
        assertFalse(EngineUpdateManager.isVersionNewer("1.5.2", "1.5.3"))
    }

    @Test
    fun testVersionComparisonPrefixV() {
        assertTrue(EngineUpdateManager.isVersionNewer("v1.5.11", "1.5.3"))
        assertFalse(EngineUpdateManager.isVersionNewer("v1.2.0", "1.5.3"))
        assertFalse(EngineUpdateManager.isVersionNewer("v1.5.3", "v1.5.3"))
        assertTrue(EngineUpdateManager.isVersionNewer("1.5.11", "v1.5.3"))
    }

    @Test
    fun testVersionComparisonPrerelease() {
        assertTrue(EngineUpdateManager.isVersionNewer("1.5.11-beta.1", "1.5.3"))
        assertTrue(EngineUpdateManager.isVersionNewer("1.6.0-rc1", "1.5.3"))
        assertFalse(EngineUpdateManager.isVersionNewer("1.5.3-rc1", "1.5.3"))
    }

    @Test
    fun testVersionComparisonIdentical() {
        assertFalse(EngineUpdateManager.isVersionNewer("1.5.3", "1.5.3"))
        assertFalse(EngineUpdateManager.isVersionNewer("1.0", "1.0"))
    }

    @Test
    fun testVersionComparisonBlankOrInvalid() {
        assertFalse(EngineUpdateManager.isVersionNewer("", "1.5.3"))
        assertFalse(EngineUpdateManager.isVersionNewer("   ", "1.5.3"))
        assertFalse(EngineUpdateManager.isVersionNewer("invalid", "1.5.3"))
        assertFalse(EngineUpdateManager.isVersionNewer("abc.def.ghi", "1.5.3"))
    }

    // -------------------------------------------------------------------------
    // 2. Asset Matching Tests
    // -------------------------------------------------------------------------

    @Test
    fun testEngineAssetFiltering() {
        assertTrue(EngineUpdateManager.isEngineAsset("antigravity-termux-standalone.tar.gz"))
        assertTrue(EngineUpdateManager.isEngineAsset("antigravity-v1.5.11.tar.gz"))
        assertTrue(EngineUpdateManager.isEngineAsset("antigravity-linux-arm64.tgz"))
        assertTrue(EngineUpdateManager.isEngineAsset("engine.tar.gz"))

        assertFalse(EngineUpdateManager.isEngineAsset("Agya-v1.2.7.apk"))
        assertFalse(EngineUpdateManager.isEngineAsset("readme.txt"))
        assertFalse(EngineUpdateManager.isEngineAsset("checksums.sha256"))
    }

    // -------------------------------------------------------------------------
    // 3. ELF Binary Header Validation Tests
    // -------------------------------------------------------------------------

    @Test
    fun testValidateElfBinaryValidAarch64() {
        val validElfFile = tempFolder.newFile("valid_elf")
        val validHeader = byteArrayOf(
            0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(),
            0x02, // 64-bit
            0x01, // Little-endian
            0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x02, 0x00,
            0xB7.toByte(), 0x00 // e_machine = 183 / 0x00B7 (AArch64)
        )
        validElfFile.writeBytes(validHeader)
        assertTrue(EngineUpdateManager.validateElfBinary(validElfFile))
    }

    @Test
    fun testValidateElfBinaryRejectsNonAarch64() {
        // x86_64 ELF binary (e_machine = 0x3E / 62)
        val x86ElfFile = tempFolder.newFile("x86_elf")
        val x86Header = byteArrayOf(
            0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(),
            0x02, // 64-bit
            0x01, // Little-endian
            0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x02, 0x00,
            0x3E.toByte(), 0x00 // e_machine = 62 / 0x003E (x86_64)
        )
        x86ElfFile.writeBytes(x86Header)
        assertFalse("x86_64 binary must be rejected on ARM64 platform", EngineUpdateManager.validateElfBinary(x86ElfFile))
    }

    @Test
    fun testValidateElfBinaryInvalidHeaders() {
        // Non-ELF text file
        val textFile = tempFolder.newFile("text_file")
        textFile.writeText("<html>404 Not Found</html>")
        assertFalse(EngineUpdateManager.validateElfBinary(textFile))

        // 32-bit ELF (byte 4 = 0x01)
        val elf32File = tempFolder.newFile("elf32")
        val elf32Header = byteArrayOf(
            0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(),
            0x01, // 32-bit (should be rejected for AArch64)
            0x01, 0x01, 0x00
        )
        elf32File.writeBytes(elf32Header)
        assertFalse(EngineUpdateManager.validateElfBinary(elf32File))

        // Big-endian ELF (byte 5 = 0x02, should be rejected)
        val elfBeFile = tempFolder.newFile("elf_be")
        val elfBeHeader = byteArrayOf(
            0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(),
            0x02, // 64-bit
            0x02, // Big-endian
            0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
        )
        elfBeFile.writeBytes(elfBeHeader)
        assertFalse(EngineUpdateManager.validateElfBinary(elfBeFile))

        // Truncated header (< 16 bytes)
        val truncElfFile = tempFolder.newFile("trunc_elf")
        truncElfFile.writeBytes(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))
        assertFalse(EngineUpdateManager.validateElfBinary(truncElfFile))

        // Empty file
        val emptyFile = tempFolder.newFile("empty_file")
        assertFalse(EngineUpdateManager.validateElfBinary(emptyFile))

        // Non-existent file
        val nonExistent = File(tempFolder.root, "does_not_exist_file")
        assertFalse(EngineUpdateManager.validateElfBinary(nonExistent))
    }

    // -------------------------------------------------------------------------
    // 4. In-App Extraction & Tar-Slip Defense Tests
    // -------------------------------------------------------------------------

    @Test
    fun testTarExtractionAndTarSlipRejection() {
        val destDir = tempFolder.newFolder("updates")
        val destination = File(destDir, "libagy_engine.so")

        // Construct synthetic tar.gz containing agy.va39 with size >= 1MB
        val archiveFile = tempFolder.newFile("test_engine.tar.gz")
        val payloadSize = 1024 * 1024 + 100 // > 1 MB
        val payload = ByteArray(payloadSize) { 0x42 }

        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { gzos ->
            // Ustar header for "agy.va39"
            val header = ByteArray(512)
            val nameBytes = "agy.va39".toByteArray(Charsets.US_ASCII)
            System.arraycopy(nameBytes, 0, header, 0, nameBytes.size)

            // Octal size string at bytes 124..135
            val octalSize = String.format("%011o ", payloadSize).toByteArray(Charsets.US_ASCII)
            System.arraycopy(octalSize, 0, header, 124, octalSize.size)

            gzos.write(header)
            gzos.write(payload)
            // 512-byte block padding
            val pad = if (payloadSize % 512 != 0) 512 - (payloadSize % 512) else 0
            if (pad > 0) gzos.write(ByteArray(pad))

            // EOF blocks (1024 zeros)
            gzos.write(ByteArray(1024))
        }
        archiveFile.writeBytes(baos.toByteArray())

        val extracted = EngineUpdateManager.extractBinaryFromTarGz(archiveFile, destination)
        assertTrue("Valid agy.va39 should be successfully extracted", extracted)
        assertTrue(destination.exists())
        assertEquals(payloadSize.toLong(), destination.length())

        // Tar-Slip attempt test: destination pointing outside target directory
        val outsideDir = tempFolder.newFolder("outside")
        val maliciousDest = File(outsideDir, "../outside_secret/escape.so")
        val rejected = EngineUpdateManager.extractBinaryFromTarGz(archiveFile, maliciousDest)
        assertFalse("Path escaping directory should be rejected by Tar-Slip defense", rejected)
    }

    @Test
    fun testTwinBinaryTarExtractionWithPaddingSkip() {
        val destDir = tempFolder.newFolder("updates_twin")
        val destination = File(destDir, "libagy_engine.so")

        // Construct synthetic tar.gz containing:
        // Entry 1: "agy" (20,480 bytes - small bootstrapper, must be skipped)
        // Entry 2: "agy.va39" (> 1MB - real engine, must be extracted)
        val smallSize = 20480
        val smallPayload = ByteArray(smallSize) { 0x11 }

        val realSize = 1024 * 1024 + 500
        val realPayload = ByteArray(realSize) { 0x22 }

        val archiveFile = tempFolder.newFile("twin_engine.tar.gz")
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { gzos ->
            // Entry 1 header: "agy"
            val h1 = ByteArray(512)
            "agy".toByteArray(Charsets.US_ASCII).copyInto(h1, 0)
            String.format("%011o ", smallSize).toByteArray(Charsets.US_ASCII).copyInto(h1, 124)
            gzos.write(h1)
            gzos.write(smallPayload)
            val pad1 = if (smallSize % 512 != 0) 512 - (smallSize % 512) else 0
            if (pad1 > 0) gzos.write(ByteArray(pad1))

            // Entry 2 header: "agy.va39"
            val h2 = ByteArray(512)
            "agy.va39".toByteArray(Charsets.US_ASCII).copyInto(h2, 0)
            String.format("%011o ", realSize).toByteArray(Charsets.US_ASCII).copyInto(h2, 124)
            gzos.write(h2)
            gzos.write(realPayload)
            val pad2 = if (realSize % 512 != 0) 512 - (realSize % 512) else 0
            if (pad2 > 0) gzos.write(ByteArray(pad2))

            // EOF
            gzos.write(ByteArray(1024))
        }
        archiveFile.writeBytes(baos.toByteArray())

        val extracted = EngineUpdateManager.extractBinaryFromTarGz(archiveFile, destination)
        assertTrue("Real engine agy.va39 should be extracted after skipping small agy bootstrapper", extracted)
        assertTrue(destination.exists())
        assertEquals(realSize.toLong(), destination.length())
    }

    @Test
    fun testTruncatedTarEntryReturnsFalse() {
        val destDir = tempFolder.newFolder("updates_trunc")
        val destination = File(destDir, "libagy_engine.so")

        val archiveFile = tempFolder.newFile("truncated.tar.gz")
        val declaredSize = 1024 * 1024 + 500 // > 1MB declared
        val actualBytes = ByteArray(1024 * 50) // only 50KB actual (abrupt EOF)

        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { gzos ->
            val h = ByteArray(512)
            "agy.va39".toByteArray(Charsets.US_ASCII).copyInto(h, 0)
            String.format("%011o ", declaredSize).toByteArray(Charsets.US_ASCII).copyInto(h, 124)
            gzos.write(h)
            gzos.write(actualBytes) // Truncated!
        }
        archiveFile.writeBytes(baos.toByteArray())

        val extracted = EngineUpdateManager.extractBinaryFromTarGz(archiveFile, destination)
        assertFalse("Truncated tar entry must return false", extracted)
        assertFalse("Destination must be deleted upon truncated entry", destination.exists())
    }

    @Test
    fun testTarSlipDoubleDotSkippedWithoutStreamDesync() {
        val destDir = tempFolder.newFolder("updates_tar_slip")
        val destination = File(destDir, "libagy_engine.so")

        // Construct synthetic tar.gz containing:
        // Entry 1: "../../evil.sh" (1,000 bytes - malicious path traversal entry, must be skipped without breaking 512-byte block alignment)
        // Entry 2: "agy.va39" (> 1MB - real engine binary, must be extracted)
        val maliciousSize = 1000
        val maliciousPayload = ByteArray(maliciousSize) { 0x33 }

        val realSize = 1024 * 1024 + 500
        val realPayload = ByteArray(realSize) { 0x44 }

        val archiveFile = tempFolder.newFile("tar_slip_attack.tar.gz")
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { gzos ->
            // Entry 1 header: "../../evil.sh"
            val h1 = ByteArray(512)
            "../../evil.sh".toByteArray(Charsets.US_ASCII).copyInto(h1, 0)
            String.format("%011o ", maliciousSize).toByteArray(Charsets.US_ASCII).copyInto(h1, 124)
            gzos.write(h1)
            gzos.write(maliciousPayload)
            val pad1 = if (maliciousSize % 512 != 0) 512 - (maliciousSize % 512) else 0
            if (pad1 > 0) gzos.write(ByteArray(pad1))

            // Entry 2 header: "agy.va39"
            val h2 = ByteArray(512)
            "agy.va39".toByteArray(Charsets.US_ASCII).copyInto(h2, 0)
            String.format("%011o ", realSize).toByteArray(Charsets.US_ASCII).copyInto(h2, 124)
            gzos.write(h2)
            gzos.write(realPayload)
            val pad2 = if (realSize % 512 != 0) 512 - (realSize % 512) else 0
            if (pad2 > 0) gzos.write(ByteArray(pad2))

            // EOF
            gzos.write(ByteArray(1024))
        }
        archiveFile.writeBytes(baos.toByteArray())

        val extracted = EngineUpdateManager.extractBinaryFromTarGz(archiveFile, destination)
        assertTrue("Real engine agy.va39 should be successfully extracted after safely skipping path traversal entry", extracted)
        assertTrue(destination.exists())
        assertEquals(realSize.toLong(), destination.length())
    }

    @Test
    fun testSmallBinaryOnlyReturnsFalse() {
        val destDir = tempFolder.newFolder("updates_small_only")
        val destination = File(destDir, "libagy_engine.so")

        // Archive containing only small binary (20KB agy), no binary >= 1MB
        val smallSize = 20480
        val smallPayload = ByteArray(smallSize) { 0x11 }

        val archiveFile = tempFolder.newFile("small_only.tar.gz")
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { gzos ->
            val h = ByteArray(512)
            "agy".toByteArray(Charsets.US_ASCII).copyInto(h, 0)
            String.format("%011o ", smallSize).toByteArray(Charsets.US_ASCII).copyInto(h, 124)
            gzos.write(h)
            gzos.write(smallPayload)
            val pad = if (smallSize % 512 != 0) 512 - (smallSize % 512) else 0
            if (pad > 0) gzos.write(ByteArray(pad))
            gzos.write(ByteArray(1024))
        }
        archiveFile.writeBytes(baos.toByteArray())

        val extracted = EngineUpdateManager.extractBinaryFromTarGz(archiveFile, destination)
        assertFalse("Archive without binary >= 1MB must return false", extracted)
        assertFalse(destination.exists())
    }

    @Test
    fun testCorruptedArchiveReturnsFalse() {
        val destDir = tempFolder.newFolder("updates_corrupt")
        val destination = File(destDir, "libagy_engine.so")
        val corruptFile = tempFolder.newFile("corrupt.tar.gz")
        corruptFile.writeText("Not a valid gzip or tar stream")

        val extracted = EngineUpdateManager.extractBinaryFromTarGz(corruptFile, destination)
        assertFalse("Corrupted archive stream must return false", extracted)
        assertFalse(destination.exists())
    }

    @Test
    fun testZeroByteArchiveReturnsFalse() {
        val destDir = tempFolder.newFolder("updates_empty")
        val destination = File(destDir, "libagy_engine.so")
        val emptyArchive = tempFolder.newFile("empty.tar.gz")

        val extracted = EngineUpdateManager.extractBinaryFromTarGz(emptyArchive, destination)
        assertFalse("Zero byte archive must return false", extracted)
        assertFalse(destination.exists())
    }

    @Test
    fun testUpdateInfoDataClass() {
        val updateInfo = UpdateInfo(
            hasUpdate = true,
            currentVersion = "1.5.3",
            latestVersion = "1.5.11",
            downloadUrl = "https://github.com/wallentx/antigravity-cli-termux/releases/download/v1.5.11/antigravity-termux-standalone.tar.gz",
            releaseNotes = "New AGY CLI release",
            assetSizeBytes = 25000000L
        )

        assertTrue(updateInfo.hasUpdate)
        assertEquals("1.5.11", updateInfo.latestVersion)
        assertNotNull(updateInfo.downloadUrl)
        assertTrue(EngineUpdateManager.isEngineAsset(updateInfo.downloadUrl!!))
    }

    @Test
    fun testUpdateInfoStateTransitions() {
        // State 1: No update available (running latest version)
        val upToDate = UpdateInfo(
            hasUpdate = false,
            currentVersion = "1.5.3",
            latestVersion = "1.5.3",
            downloadUrl = null,
            releaseNotes = "Current version is up to date",
            assetSizeBytes = 0L
        )
        assertFalse(upToDate.hasUpdate)
        assertEquals(upToDate.currentVersion, upToDate.latestVersion)
        assertNull(upToDate.downloadUrl)

        // State 2: Update available with direct downloadable engine asset
        val updateReady = UpdateInfo(
            hasUpdate = true,
            currentVersion = "1.5.3",
            latestVersion = "1.5.11",
            downloadUrl = "https://github.com/wallentx/antigravity-cli-termux/releases/download/v1.5.11/antigravity-termux-standalone.tar.gz",
            releaseNotes = "Engine security enhancements & perf fixes",
            assetSizeBytes = 91827364L
        )
        assertTrue(updateReady.hasUpdate)
        assertEquals("1.5.11", updateReady.latestVersion)
        assertNotNull(updateReady.downloadUrl)
        assertTrue(EngineUpdateManager.isEngineAsset(updateReady.downloadUrl!!))
        assertTrue(updateReady.assetSizeBytes > 1024 * 1024L)

        // State 3: Update available but GitHub release has no compatible binary asset
        val noAssetUpdate = UpdateInfo(
            hasUpdate = true,
            currentVersion = "1.5.3",
            latestVersion = "1.6.0",
            downloadUrl = null,
            releaseNotes = "Source code release only",
            assetSizeBytes = 0L
        )
        assertTrue(noAssetUpdate.hasUpdate)
        assertEquals("1.6.0", noAssetUpdate.latestVersion)
        assertNull(noAssetUpdate.downloadUrl)
    }

    @Test
    fun testDeleteUpdatedEngineCleanup() {
        val updatesDir = tempFolder.newFolder("updates_revert_test")
        val targetEngine = File(updatesDir, "libagy_engine.so")
        targetEngine.writeBytes(ByteArray(1024) { 0x55 })
        val tmpFile1 = File(updatesDir, "temp_archive.tmp")
        tmpFile1.writeText("archive")
        val tmpFile2 = File(updatesDir, "temp_engine.tmp")
        tmpFile2.writeText("binary")

        assertTrue(targetEngine.exists())
        assertTrue(tmpFile1.exists())
        assertTrue(tmpFile2.exists())

        val deleted = EngineUpdateManager.deleteUpdatedEngine(updatesDir)
        assertTrue("deleteUpdatedEngine should return true when engine file is deleted", deleted)
        assertFalse("Engine binary must be deleted", targetEngine.exists())
        assertFalse("Temp archive must be deleted", tmpFile1.exists())
        assertFalse("Temp engine must be deleted", tmpFile2.exists())
    }

    // -------------------------------------------------------------------------
    // 5. Update URL Allowlist, Digest Parsing, and Official Binary Extraction
    // -------------------------------------------------------------------------

    @Test
    fun testIsAllowedUpdateUrlOfficialHostsAndRejections() {
        assertTrue(EngineUpdateManager.isAllowedUpdateUrl(EngineUpdateManager.OFFICIAL_MANIFEST_URL))
        assertTrue(EngineUpdateManager.isAllowedUpdateUrl("https://antigravity-cli-auto-updater-974169037036.us-central1.run.app/manifests/android_arm64.json"))
        assertTrue(EngineUpdateManager.isAllowedUpdateUrl("https://storage.googleapis.com/antigravity-releases/android_arm64/1.5.22/antigravity.tar.gz"))
        assertTrue(EngineUpdateManager.isAllowedUpdateUrl("https://github.com/wallentx/antigravity-cli-termux/releases/latest"))
        assertTrue(EngineUpdateManager.isAllowedUpdateUrl("https://api.github.com/repos/wallentx/antigravity-cli-termux/releases/latest"))
        assertTrue(EngineUpdateManager.isAllowedUpdateUrl("https://objects.githubusercontent.com/github-production-release-asset/123"))

        // Non-HTTPS, userInfo, non-443 ports, wildcards, and untrusted hosts must be rejected
        assertFalse(EngineUpdateManager.isAllowedUpdateUrl("http://storage.googleapis.com/antigravity.tar.gz"))
        assertFalse(EngineUpdateManager.isAllowedUpdateUrl("https://evil.us-central1.run.app/manifests/android_arm64.json"))
        assertFalse(EngineUpdateManager.isAllowedUpdateUrl("https://attacker.run.app/manifests/android_arm64.json"))
        assertFalse(EngineUpdateManager.isAllowedUpdateUrl("https://user:pass@storage.googleapis.com/antigravity.tar.gz"))
        assertFalse(EngineUpdateManager.isAllowedUpdateUrl("https://storage.googleapis.com:8443/antigravity.tar.gz"))
        assertFalse(EngineUpdateManager.isAllowedUpdateUrl("https://githubusercontent.com/file.tar.gz"))
        assertFalse(EngineUpdateManager.isAllowedUpdateUrl("https://evil.com/antigravity.tar.gz"))
        assertFalse(EngineUpdateManager.isAllowedUpdateUrl("not-a-url"))
        assertFalse(EngineUpdateManager.isAllowedUpdateUrl(""))
    }

    @Test
    fun testSha512AndSha256DigestParsing() {
        val validSha512 = "a".repeat(128)
        val upperSha512 = "A".repeat(64) + "f".repeat(64)
        val validSha256 = "b".repeat(64)

        assertEquals(validSha512, EngineUpdateManager.parseSha512Digest(validSha512))
        assertEquals(upperSha512.lowercase(), EngineUpdateManager.parseSha512Digest("  sha512:$upperSha512  "))
        assertNull(EngineUpdateManager.parseSha512Digest(validSha256))
        assertNull(EngineUpdateManager.parseSha512Digest("sha256:$validSha512"))
        assertNull(EngineUpdateManager.parseSha512Digest("z".repeat(128)))
        assertNull(EngineUpdateManager.parseSha512Digest("   "))
        assertNull(EngineUpdateManager.parseSha512Digest(null))

        assertEquals("SHA-512" to validSha512, EngineUpdateManager.resolveDigestAlgorithmAndHex("sha512:$validSha512"))
        assertEquals("SHA-512" to validSha512, EngineUpdateManager.resolveDigestAlgorithmAndHex(validSha512))
        assertEquals("SHA-256" to validSha256, EngineUpdateManager.resolveDigestAlgorithmAndHex("sha256:$validSha256"))
        assertEquals("SHA-256" to validSha256, EngineUpdateManager.resolveDigestAlgorithmAndHex(validSha256))
        assertNull(EngineUpdateManager.resolveDigestAlgorithmAndHex("sha512:$validSha256"))
        assertNull(EngineUpdateManager.resolveDigestAlgorithmAndHex(null))
    }

    private fun createSingleEntryTarGz(archiveName: String, entryName: String, payloadSize: Int, fillByte: Byte): File {
        val archiveFile = tempFolder.newFile(archiveName)
        val payload = ByteArray(payloadSize) { fillByte }
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { gzos ->
            val header = ByteArray(512)
            entryName.toByteArray(Charsets.US_ASCII).copyInto(header, 0)
            String.format("%011o ", payloadSize).toByteArray(Charsets.US_ASCII).copyInto(header, 124)
            gzos.write(header)
            gzos.write(payload)
            val pad = if (payloadSize % 512 != 0) 512 - (payloadSize % 512) else 0
            if (pad > 0) gzos.write(ByteArray(pad))
            gzos.write(ByteArray(1024))
        }
        archiveFile.writeBytes(baos.toByteArray())
        return archiveFile
    }

    @Test
    fun testTarExtractionAntigravityBinary() {
        val destDir = tempFolder.newFolder("updates_antigravity")
        val destination = File(destDir, "libagy_engine.so")
        val payloadSize = 1024 * 1024 + 256
        val archiveFile = createSingleEntryTarGz("official_antigravity.tar.gz", "antigravity", payloadSize, 0x5A)

        val extracted = EngineUpdateManager.extractBinaryFromTarGz(archiveFile, destination)
        assertTrue("Official 'antigravity' entry should be extracted", extracted)
        assertTrue(destination.exists())
        assertEquals(payloadSize.toLong(), destination.length())
    }

    @Test
    fun testTarExtractionDotSlashAntigravityBinary() {
        val destDir = tempFolder.newFolder("updates_dotslash_antigravity")
        val destination = File(destDir, "libagy_engine.so")
        val payloadSize = 1024 * 1024 + 512
        val archiveFile = createSingleEntryTarGz("official_dotslash_antigravity.tar.gz", "./antigravity", payloadSize, 0x6B)

        val extracted = EngineUpdateManager.extractBinaryFromTarGz(archiveFile, destination)
        assertTrue("Official './antigravity' entry should be extracted", extracted)
        assertTrue(destination.exists())
        assertEquals(payloadSize.toLong(), destination.length())
    }
}
