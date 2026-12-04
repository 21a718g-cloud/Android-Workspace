package com.androidworkspace.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Comprehensive unit test suite for AlpineManager (AUD-027).
 * Tests package name validation (command injection prevention) and SHA-256 rootfs verification.
 */
class AlpineManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // -------------------------------------------------------------------------
    // 1. Package Name Validation Tests (AUD-008, AUD-027)
    // -------------------------------------------------------------------------

    @Test
    fun testValidPackageNamesAreAccepted() {
        val validPackages = listOf(
            "python3",
            "py3-pip",
            "nodejs",
            "npm",
            "git",
            "gcc",
            "g++",
            "musl-dev",
            "libffi-dev",
            "openssl-dev",
            "zlib-static",
            "ca-certificates",
            "pkg_config",
            "my.pkg.v1",
            "pkg+extra-1.0_rc2"
        )

        for (pkg in validPackages) {
            assertTrue("Expected '$pkg' to be accepted", AlpineManager.isValidPackageName(pkg))
        }
    }

    @Test
    fun testShellInjectionPackageNamesAreRejected() {
        val dangerousPackages = listOf(
            "python3; rm -rf /",
            "nodejs && reboot",
            "git | cat /etc/passwd",
            "$(whoami)",
            "`id`",
            "pkg\nrm -rf /",
            "pkg\r\nreboot",
            "pkg;reboot",
            "pkg&reboot",
            "pkg>out.txt",
            "pkg<in.txt",
            "pkg#comment",
            "pkg'inject",
            "\"pkg\"",
            "pkg\$VAR",
            "pkg\\escape"
        )

        for (pkg in dangerousPackages) {
            assertFalse("Expected dangerous injection '$pkg' to be rejected", AlpineManager.isValidPackageName(pkg))
        }
    }

    @Test
    fun testMalformedPackageNamesAreRejected() {
        val invalidPackages = listOf(
            "",                     // Empty
            " ",                    // Whitespace
            "-leading-hyphen",      // Starts with hyphen
            "_leading_underscore",  // Starts with underscore
            ".leading.dot",         // Starts with dot
            "+leading+plus",        // Starts with plus
            "pkg with space",       // Internal space
            "pkg/nested/path",      // Path separator
            "../traversal",         // Traversal
            "@scope/package"        // NPM-style scope prefix (@ disallowed in apk)
        )

        for (pkg in invalidPackages) {
            assertFalse("Expected malformed package '$pkg' to be rejected", AlpineManager.isValidPackageName(pkg))
        }
    }

    // -------------------------------------------------------------------------
    // 2. SHA-256 Hash Verification Tests (AUD-003, AUD-027)
    // -------------------------------------------------------------------------

    @Test
    fun testVerifySha256MatchesExactHash() {
        val testFile = tempFolder.newFile("test_payload.tar.gz")
        val content = "Alpine Linux ARM64 rootfs simulated archive bytes 1234567890".toByteArray(Charsets.UTF_8)
        testFile.writeBytes(content)

        val expectedHash = "0ec64fb71494c6ceb01a4251d9aa35fe39c360f4f80b3cf0738947cb04c88299"
        assertTrue(AlpineManager.verifySha256(testFile, expectedHash))
    }

    @Test
    fun testVerifySha256IsCaseInsensitive() {
        val testFile = tempFolder.newFile("case_test.bin")
        testFile.writeBytes("Test Data".toByteArray(Charsets.UTF_8))

        val lowerHash = "bcfe67172a6f4079d69fe2f27a9960f9d62edae2fcd4bb5a606c2ebb74b3ba65"
        val upperHash = lowerHash.uppercase()

        assertTrue(AlpineManager.verifySha256(testFile, lowerHash))
        assertTrue(AlpineManager.verifySha256(testFile, upperHash))
    }

    @Test
    fun testVerifySha256RejectsTamperedContent() {
        val testFile = tempFolder.newFile("tampered.tar.gz")
        testFile.writeBytes("Original Rootfs Content".toByteArray(Charsets.UTF_8))
        val originalHash = "36283a91d3b16ea3b1060bb4664ef2cbbf36f7f44b4feed3707315903266571c"

        // Modify a single byte
        testFile.writeBytes("Tampered Rootfs Content".toByteArray(Charsets.UTF_8))

        assertFalse("Tampered content must fail hash verification", AlpineManager.verifySha256(testFile, originalHash))
    }

    @Test
    fun testVerifySha256RejectsNonexistentFile() {
        val nonExistent = File(tempFolder.root, "does_not_exist.tar.gz")
        assertFalse(AlpineManager.verifySha256(nonExistent, "ead8a4b37867bd19e7417dd078748e2312c0aea364403d96758d63ea8ff261ea"))
    }

    @Test
    fun testVerifySha256RejectsDirectory() {
        val dir = tempFolder.newFolder("a_directory")
        assertFalse(AlpineManager.verifySha256(dir, "ead8a4b37867bd19e7417dd078748e2312c0aea364403d96758d63ea8ff261ea"))
    }

    @Test
    fun testVerifySha256EmptyFile() {
        val emptyFile = tempFolder.newFile("empty.txt")
        // Standard SHA-256 for 0-byte input: e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855
        val emptySha256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        assertTrue(AlpineManager.verifySha256(emptyFile, emptySha256))
        assertFalse(AlpineManager.verifySha256(emptyFile, "0000000000000000000000000000000000000000000000000000000000000000"))
    }

    @Test
    fun testPinnedAlpineMinirootfsHashFormat() {
        val pinnedHash = AlpineManager.ALPINE_MINIROOTFS_SHA256
        assertEquals("SHA-256 hex string must be exactly 64 characters", 64, pinnedHash.length)
        assertTrue("SHA-256 hex string must contain only lowercase hex characters", pinnedHash.matches(Regex("^[0-9a-f]{64}$")))
    }

    // -------------------------------------------------------------------------
    // 3. ELF Magic Header Validation Tests (R1)
    // -------------------------------------------------------------------------

    @Test
    fun testIsElfBinaryWithValidElfHeader() {
        val elfFile = tempFolder.newFile("valid_busybox")
        elfFile.writeBytes(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1, 1, 0))
        assertTrue("Valid ELF header must return true", AlpineManager.isElfBinary(elfFile))
    }

    @Test
    fun testIsElfBinaryRejectsInvalidHeader() {
        val scriptFile = tempFolder.newFile("script.sh")
        scriptFile.writeBytes("#!/bin/sh\necho hi\n".toByteArray(Charsets.UTF_8))
        assertFalse("Shell script must not be detected as ELF binary", AlpineManager.isElfBinary(scriptFile))
    }

    @Test
    fun testIsElfBinaryRejectsShortFile() {
        val shortFile = tempFolder.newFile("short.bin")
        shortFile.writeBytes(byteArrayOf(0x7F, 'E'.code.toByte()))
        assertFalse("File shorter than 4 bytes must return false", AlpineManager.isElfBinary(shortFile))
    }

    @Test
    fun testIsElfBinaryRejectsNonExistentFile() {
        val nonExistent = File(tempFolder.root, "no_such_file")
        assertFalse("Non-existent file must return false", AlpineManager.isElfBinary(nonExistent))
    }

    // -------------------------------------------------------------------------
    // 4. Fake /proc Generation Tests
    // -------------------------------------------------------------------------

    @Test
    fun testSetupFakeProcFilesCreatesAllRequiredOverlays() {
        val targetDir = tempFolder.newFolder("fake_alpine_root")
        AlpineManager.setupFakeProcFiles(targetDir)

        val fakeProcDir = File(targetDir, "proc/.fake")
        assertTrue("proc/.fake directory must exist", fakeProcDir.exists() && fakeProcDir.isDirectory)

        val statFile = File(fakeProcDir, ".stat")
        val loadavgFile = File(fakeProcDir, ".loadavg")
        val uptimeFile = File(fakeProcDir, ".uptime")
        val versionFile = File(fakeProcDir, ".version")

        assertTrue(".stat file must exist", statFile.exists() && statFile.isFile)
        assertTrue(".loadavg file must exist", loadavgFile.exists() && loadavgFile.isFile)
        assertTrue(".uptime file must exist", uptimeFile.exists() && uptimeFile.isFile)
        assertTrue(".version file must exist", versionFile.exists() && versionFile.isFile)

        assertTrue(".stat content must not be blank", statFile.readText().isNotBlank())
        assertTrue(".loadavg content must not be blank", loadavgFile.readText().isNotBlank())
        assertTrue(".uptime content must not be blank", uptimeFile.readText().isNotBlank())
        assertTrue(".version content must not be blank", versionFile.readText().isNotBlank())
    }

    // -------------------------------------------------------------------------
    // 5. Bash Symlink Creation Tests (AUD-030)
    // -------------------------------------------------------------------------

    @Test
    fun testEnsureBashSymlinkCreatesSymlinkWhenShExists() {
        val targetDir = tempFolder.newFolder("alpine_bash_test")
        val binDir = File(targetDir, "bin").apply { mkdirs() }
        val shFile = File(binDir, "sh").apply { writeText("#!/bin/sh\n") }

        AlpineManager.ensureBashSymlink(targetDir)

        val bashFile = File(binDir, "bash")
        assertTrue("bin/bash must exist", bashFile.exists())
        assertTrue("bin/bash wrapper script must invoke /bin/sh", bashFile.readText().contains("/bin/sh"))
        assertTrue("bin/bash wrapper must be executable", bashFile.canExecute())
    }

    @Test
    fun testEnsureBashSymlinkRemovesBrokenBusyboxSymlink() {
        val targetDir = tempFolder.newFolder("alpine_broken_symlink")
        val binDir = File(targetDir, "bin").apply { mkdirs() }
        File(binDir, "sh").apply { writeText("#!/bin/sh\n") }
        val bashFile = File(binDir, "bash")
        java.nio.file.Files.createSymbolicLink(bashFile.toPath(), java.nio.file.Paths.get("/bin/sh"))

        AlpineManager.ensureBashSymlink(targetDir)

        assertFalse("Broken symbolic link must be removed", java.nio.file.Files.isSymbolicLink(bashFile.toPath()))
        assertTrue("bin/bash wrapper must exist", bashFile.exists())
        assertTrue("bin/bash wrapper script must invoke /bin/sh", bashFile.readText().contains("/bin/sh"))
    }

    @Test
    fun testEnsureBashSymlinkDoesNotOverwriteExistingBash() {
        val targetDir = tempFolder.newFolder("alpine_bash_existing")
        val binDir = File(targetDir, "bin").apply { mkdirs() }
        File(binDir, "sh").apply { writeText("#!/bin/sh\n") }
        val customBash = File(binDir, "bash").apply { writeText("CUSTOM_BASH_BINARY") }

        AlpineManager.ensureBashSymlink(targetDir)

        assertEquals("Existing custom bash binary must not be overwritten", "CUSTOM_BASH_BINARY", customBash.readText())
    }

    @Test
    fun testEnsureBashSymlinkDoesNothingWhenShDoesNotExist() {
        val targetDir = tempFolder.newFolder("alpine_no_sh")
        val binDir = File(targetDir, "bin").apply { mkdirs() }

        AlpineManager.ensureBashSymlink(targetDir)

        val bashFile = File(binDir, "bash")
        assertFalse("bin/bash must not be created if bin/sh does not exist", bashFile.exists())
    }

    @Test
    fun testDeployMuslBridgingLayerCreatesDispatchersAndSyncsBinaries() {
        val appFilesDir = tempFolder.newFolder("app_files")
        val targetDir = tempFolder.newFolder("alpine_musl_test")
        val libDir = File(targetDir, "lib").apply { mkdirs() }
        val sbinDir = File(targetDir, "sbin").apply { mkdirs() }
        val usrBinDir = File(targetDir, "usr/bin").apply { mkdirs() }

        val ldMusl = File(libDir, "ld-musl-aarch64.so.1").apply { writeText("ELF_MUSL_LOADER") }
        val apkBin = File(sbinDir, "apk").apply { writeText("ELF_APK_BIN") }
        val pyBin = File(usrBinDir, "python3").apply { writeText("ELF_PYTHON_BIN") }
        val pipBin = File(usrBinDir, "pip").apply { writeText("#!/usr/bin/python3\nimport sys\n") }
        val whichBin = File(usrBinDir, "which").apply { writeText("#!/bin/sh\necho which\n") }

        AlpineManager.deployMuslBridgingLayer(appFilesDir, targetDir)

        val appBinDir = File(appFilesDir, "bin")
        val alpineExec = File(appBinDir, "alpine-exec")
        val alpineRun = File(appBinDir, "alpine-run")
        val apkWrapper = File(appBinDir, "apk")
        val syncScript = File(appBinDir, "sync-alpine-bin")
        val pyWrapper = File(appBinDir, "python3")
        val pipWrapper = File(appBinDir, "pip")
        val whichWrapper = File(appBinDir, "which")

        assertTrue("alpine-exec must be deployed", alpineExec.exists() && alpineExec.canExecute())
        assertTrue("alpine-run must be deployed", alpineRun.exists() && alpineRun.canExecute())
        assertTrue("apk wrapper must be deployed", apkWrapper.exists() && apkWrapper.canExecute())
        assertTrue("sync-alpine-bin must be deployed", syncScript.exists() && syncScript.canExecute())
        assertTrue("python3 wrapper must be synchronized", pyWrapper.exists() && pyWrapper.canExecute())
        assertTrue("pip wrapper must be synchronized", pipWrapper.exists() && pipWrapper.canExecute())
        assertTrue("which wrapper must be synchronized", whichWrapper.exists() && whichWrapper.canExecute())

        assertTrue("alpine-exec must invoke ld-musl", alpineExec.readText().contains("ld-musl-aarch64.so.1"))
        assertTrue("apk wrapper must invoke ld-musl and apk", apkWrapper.readText().contains("ld-musl-aarch64.so.1"))
        assertTrue("python3 wrapper must invoke ld-musl", pyWrapper.readText().contains("ld-musl-aarch64.so.1"))
        assertTrue("pip wrapper must invoke python3", pipWrapper.readText().contains("python3"))
        assertTrue("which wrapper must invoke bin/sh", whichWrapper.readText().contains("bin/sh"))

        val pyAlias = File(appBinDir, "python")
        assertTrue("python alias must be created", pyAlias.exists() && pyAlias.canExecute())

        val pkgWrapper = File(appBinDir, "pkg")
        val aptWrapper = File(appBinDir, "apt")
        val aptGetWrapper = File(appBinDir, "apt-get")
        assertTrue("pkg wrapper must be deployed", pkgWrapper.exists() && pkgWrapper.canExecute())
        assertTrue("apt wrapper must be deployed", aptWrapper.exists() && aptWrapper.canExecute())
        assertTrue("apt-get wrapper must be deployed", aptGetWrapper.exists() && aptGetWrapper.canExecute())
    }

    @Test
    fun testEnsureRepositoriesConfiguresHttpWhenCaCertificatesMissing() {
        val targetDir = tempFolder.newFolder("alpine_repo_test_http")
        AlpineManager.ensureRepositories(targetDir)

        val reposFile = File(targetDir, "etc/apk/repositories")
        assertTrue("repositories file must exist", reposFile.exists())
        val content = reposFile.readText()
        assertTrue("Must use HTTP mirror before ca-certificates is installed", content.contains("http://dl-cdn.alpinelinux.org"))
        assertFalse("Must not use HTTPS mirror before ca-certificates is installed", content.contains("https://dl-cdn.alpinelinux.org"))
    }

    @Test
    fun testEnsureRepositoriesUpgradesToHttpsWhenCaCertificatesPresent() {
        val targetDir = tempFolder.newFolder("alpine_repo_test_https")
        File(targetDir, "usr/share/ca-certificates").mkdirs()

        AlpineManager.ensureRepositories(targetDir)

        val reposFile = File(targetDir, "etc/apk/repositories")
        assertTrue("repositories file must exist", reposFile.exists())
        val content = reposFile.readText()
        assertTrue("Must upgrade to HTTPS mirror when ca-certificates is present", content.contains("https://dl-cdn.alpinelinux.org"))
    }

    @Test
    fun testEnsurePythonSymlinksCreatesGuestAndHostAliases() {
        val appFilesDir = tempFolder.newFolder("app_files_py")
        val targetDir = tempFolder.newFolder("alpine_py_test")
        val guestUsrBin = File(targetDir, "usr/bin").apply { mkdirs() }
        val appBinDir = File(appFilesDir, "bin").apply { mkdirs() }

        val py3Guest = File(guestUsrBin, "python3").apply { writeText("ELF_PYTHON3") }
        val pip3Guest = File(guestUsrBin, "pip3").apply { writeText("ELF_PIP3") }
        val py3Wrapper = File(appBinDir, "python3").apply { writeText("#!/system/bin/sh\nexec python3") }
        val pip3Wrapper = File(appBinDir, "pip3").apply { writeText("#!/system/bin/sh\nexec pip3") }

        AlpineManager.ensurePythonSymlinks(appFilesDir, targetDir)

        val pyGuest = File(guestUsrBin, "python")
        val pipGuest = File(guestUsrBin, "pip")
        val pyWrapper = File(appBinDir, "python")
        val pipWrapper = File(appBinDir, "pip")

        assertTrue("python alias must exist in guest rootfs", pyGuest.exists())
        assertTrue("pip alias must exist in guest rootfs", pipGuest.exists())
        assertTrue("python wrapper must exist in host binDir", pyWrapper.exists())
        assertTrue("pip wrapper must exist in host binDir", pipWrapper.exists())
    }
}
