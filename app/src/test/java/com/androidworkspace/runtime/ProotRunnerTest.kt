package com.androidworkspace.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Pure JVM unit tests for ProotRunner internal helpers:
 * - applyProotEngineEnvironmentOverrides (Alpine SSL/TMPDIR remapping, LD_PRELOAD/TERMUX_VERSION stripping)
 * - buildProotEngineCommandFromPaths (direct vs PRoot vs PRoot+Alpine command/arg assembly)
 */
class ProotRunnerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // -------------------------------------------------------------------------
    // 1. applyProotEngineEnvironmentOverrides Tests
    // -------------------------------------------------------------------------

    @Test
    fun testApplyProotEngineEnvironmentOverrides_alpineModeRemapsSslAndTmpdir() {
        val baseEnv = mapOf(
            "PATH" to "/usr/bin:/bin",
            "LD_PRELOAD" to "/data/local/libtermux-exec.so",
            "TERMUX_VERSION" to "0.118.0",
            "SSL_CERT_FILE" to "/data/user/0/com.androidworkspace/files/cacert.pem",
            "TMPDIR" to "/data/user/0/com.androidworkspace/cache"
        )

        val env = ProotRunner.applyProotEngineEnvironmentOverrides(
            baseEnv = baseEnv,
            useProot = true,
            useAlpine = true,
            prootLoaderPath = "/data/app/lib/arm64/libproot_loader.so",
            prootTmpDirPath = "/data/user/0/com.androidworkspace/code_cache/proot_tmp",
            prootLoader32Path = "/data/app/lib/arm64/libproot_loader32.so",
            l2sDirPath = "/data/user/0/com.androidworkspace/files/alpine/.l2s"
        )

        assertNull("LD_PRELOAD must be stripped", env["LD_PRELOAD"])
        assertNull("TERMUX_VERSION must be stripped", env["TERMUX_VERSION"])
        assertEquals("/data/app/lib/arm64/libproot_loader.so", env["PROOT_LOADER"])
        assertEquals("/data/app/lib/arm64/libproot_loader32.so", env["PROOT_LOADER_32"])
        assertEquals("/data/user/0/com.androidworkspace/code_cache/proot_tmp", env["PROOT_TMP_DIR"])
        assertEquals("1", env["PROOT_NO_SECCOMP"])
        assertEquals("1", env["AGYA_IN_PROOT"])
        assertEquals("/data/user/0/com.androidworkspace/files/alpine/.l2s", env["PROOT_L2S_DIR"])
        assertEquals("/etc/ssl/cert.pem", env["SSL_CERT_FILE"])
        assertEquals("/etc/ssl/cert.pem", env["NODE_EXTRA_CA_CERTS"])
        assertEquals("/tmp", env["TMPDIR"])
        assertEquals("/usr/bin:/bin", env["PATH"])
    }

    @Test
    fun testApplyProotEngineEnvironmentOverrides_nonAlpineProotPreservesHostCertAndTmpdir() {
        val baseEnv = mapOf(
            "LD_PRELOAD" to "/bad/preload.so",
            "SSL_CERT_FILE" to "/host/etc/cacert.pem",
            "TMPDIR" to "/host/tmp"
        )

        val env = ProotRunner.applyProotEngineEnvironmentOverrides(
            baseEnv = baseEnv,
            useProot = true,
            useAlpine = false,
            prootLoaderPath = "/native/libproot_loader.so",
            prootTmpDirPath = "/cache/proot_tmp",
            prootLoader32Path = null,
            l2sDirPath = "/ignored/l2s"
        )

        assertNull(env["LD_PRELOAD"])
        assertNull(env["PROOT_L2S_DIR"])
        assertNull(env["PROOT_LOADER_32"])
        assertEquals("1", env["AGYA_IN_PROOT"])
        assertEquals("/host/etc/cacert.pem", env["SSL_CERT_FILE"])
        assertEquals("/host/etc/cacert.pem", env["NODE_EXTRA_CA_CERTS"])
        assertEquals("/host/tmp", env["TMPDIR"])
    }

    @Test
    fun testApplyProotEngineEnvironmentOverrides_directModeOmitsProotVars() {
        val baseEnv = mapOf(
            "LD_PRELOAD" to "preload",
            "TERMUX_VERSION" to "0.118",
            "SSL_CERT_FILE" to "/host/cert.pem"
        )

        val env = ProotRunner.applyProotEngineEnvironmentOverrides(
            baseEnv = baseEnv,
            useProot = false,
            useAlpine = false,
            prootLoaderPath = "/unused",
            prootTmpDirPath = "/unused"
        )

        assertNull(env["LD_PRELOAD"])
        assertNull(env["TERMUX_VERSION"])
        assertNull(env["PROOT_LOADER"])
        assertNull(env["AGYA_IN_PROOT"])
        assertEquals("/host/cert.pem", env["NODE_EXTRA_CA_CERTS"])
    }

    // -------------------------------------------------------------------------
    // 2. buildProotEngineCommandFromPaths Tests
    // -------------------------------------------------------------------------

    @Test
    fun testBuildProotEngineCommandFromPaths_directExecutionOmitsProotFlags() {
        val root = tempFolder.newFolder("direct")
        val cmd = ProotRunner.buildProotEngineCommandFromPaths(
            prootBin = File(root, "libproot.so"),
            useProot = false,
            useAlpine = false,
            alpineDir = File(root, "alpine"),
            loaderPath = "/linker/ld-linux-aarch64.so.1",
            libraryPath = "/libs",
            enginePath = "/bin/libagy_engine.so",
            engineArgs = listOf("--stream-json", "--model", "gemini-3.8-flash"),
            workingDir = null,
            nativeDir = File(root, "native"),
            filesDir = File(root, "files"),
            cacheDir = File(root, "cache"),
            homeDir = File(root, "home"),
            tmpDir = File(root, "tmp"),
            resolvFile = File(root, "resolv.conf"),
            hostsFile = File(root, "hosts"),
            nsswitchFile = File(root, "nsswitch.conf"),
            certFile = File(root, "cacert.pem")
        )

        assertEquals(
            listOf(
                "/linker/ld-linux-aarch64.so.1",
                "--library-path",
                "/libs",
                "/bin/libagy_engine.so",
                "--stream-json",
                "--model",
                "gemini-3.8-flash"
            ),
            cmd
        )
    }

    @Test
    fun testBuildProotEngineCommandFromPaths_alpineModeIncludesRootfsBindsAndFakeProc() {
        val root = tempFolder.newFolder("alpine_cmd")
        val prootBin = File(root, "libproot.so").apply { writeText("elf") }
        val alpineDir = File(root, "alpine").apply { mkdirs() }
        val fakeProc = File(alpineDir, "proc/.fake").apply { mkdirs() }
        File(fakeProc, ".stat").writeText("cpu 0 0 0 0")
        File(fakeProc, ".uptime").writeText("123.45 67.89")

        val nativeDir = File(root, "native").apply { mkdirs() }
        val filesDir = File(root, "files").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val homeDir = File(root, "home").apply { mkdirs() }
        val tmpDir = File(root, "tmp").apply { mkdirs() }
        val workDir = File(root, "workspace").apply { mkdirs() }
        val resolvFile = File(root, "resolv.conf").apply { writeText("nameserver 8.8.8.8\n") }
        val hostsFile = File(root, "hosts").apply { writeText("127.0.0.1 localhost\n") }
        val nsswitchFile = File(root, "nsswitch.conf").apply { writeText("hosts: files dns\n") }
        val certFile = File(root, "cacert.pem").apply { writeText("CERT") }

        val cmd = ProotRunner.buildProotEngineCommandFromPaths(
            prootBin = prootBin,
            useProot = true,
            useAlpine = true,
            alpineDir = alpineDir,
            loaderPath = "/linker/ld-linux-aarch64.so.1",
            libraryPath = "/glibc-rt",
            enginePath = "/updates/libagy_engine.so",
            engineArgs = listOf("--stream-json"),
            workingDir = workDir.absolutePath,
            nativeDir = nativeDir,
            filesDir = filesDir,
            cacheDir = cacheDir,
            homeDir = homeDir,
            tmpDir = tmpDir,
            resolvFile = resolvFile,
            hostsFile = hostsFile,
            nsswitchFile = nsswitchFile,
            certFile = certFile
        )

        assertEquals(prootBin.absolutePath, cmd.first())
        assertTrue(cmd.contains("-0"))
        assertTrue(cmd.contains("-L"))
        assertTrue(cmd.contains("--link2symlink"))
        assertTrue(cmd.contains("--sysvipc"))
        assertTrue(cmd.contains("--kill-on-exit"))

        val rIdx = cmd.indexOf("-r")
        assertTrue(rIdx >= 0)
        assertEquals(alpineDir.absolutePath, cmd[rIdx + 1])

        val wIdx = cmd.indexOf("-w")
        assertTrue(wIdx >= 0)
        assertEquals(workDir.absolutePath, cmd[wIdx + 1])

        assertTrue(cmd.contains("${File(fakeProc, ".stat").absolutePath}:/proc/stat"))
        assertTrue(cmd.contains("${File(fakeProc, ".uptime").absolutePath}:/proc/uptime"))
        assertTrue(cmd.contains("${tmpDir.absolutePath}:/tmp"))
        assertTrue(cmd.contains("${resolvFile.absolutePath}:/etc/resolv.conf"))
        assertTrue(cmd.contains("${hostsFile.absolutePath}:/etc/hosts"))
        assertTrue(cmd.contains("${nsswitchFile.absolutePath}:/etc/nsswitch.conf"))
        assertTrue(cmd.contains("${certFile.absolutePath}:/etc/ssl/cert.pem"))
        assertFalse(cmd.contains("/system/bin/sh:/bin/sh"))

        assertEquals(
            listOf("/linker/ld-linux-aarch64.so.1", "--library-path", "/glibc-rt", "/updates/libagy_engine.so", "--stream-json"),
            cmd.takeLast(5)
        )
    }

    @Test
    fun testBuildProotEngineCommandFromPaths_nonAlpineProotBindsSystemSh() {
        val root = tempFolder.newFolder("proot_host")
        val prootBin = File(root, "libproot.so").apply { writeText("elf") }

        val cmd = ProotRunner.buildProotEngineCommandFromPaths(
            prootBin = prootBin,
            useProot = true,
            useAlpine = false,
            alpineDir = File(root, "alpine"),
            loaderPath = "/linker/ld-linux-aarch64.so.1",
            libraryPath = "/glibc-rt",
            enginePath = "/native/libagy_engine.so",
            engineArgs = emptyList(),
            workingDir = null,
            nativeDir = File(root, "native"),
            filesDir = File(root, "files"),
            cacheDir = File(root, "cache"),
            homeDir = File(root, "home"),
            tmpDir = File(root, "tmp"),
            resolvFile = File(root, "resolv.conf"),
            hostsFile = File(root, "hosts"),
            nsswitchFile = File(root, "nsswitch.conf"),
            certFile = File(root, "cacert.pem")
        )

        assertFalse(cmd.contains("-r"))
        assertFalse(cmd.contains("--link2symlink"))
        assertTrue(cmd.contains("/system/bin/sh:/bin/sh"))
        assertEquals(
            listOf("/linker/ld-linux-aarch64.so.1", "--library-path", "/glibc-rt", "/native/libagy_engine.so"),
            cmd.takeLast(4)
        )
    }

    @Test
    fun testBuildProotEngineCommandFromPaths_nativeBionicDirectLaunchOmitsGlibcLoader() {
        val root = tempFolder.newFolder("proot_bionic")
        val prootBin = File(root, "libproot.so").apply { writeText("elf") }

        val cmd = ProotRunner.buildProotEngineCommandFromPaths(
            prootBin = prootBin,
            useProot = true,
            useAlpine = true,
            alpineDir = File(root, "alpine"),
            loaderPath = "",
            libraryPath = "",
            enginePath = "/native/libagy_engine.so",
            engineArgs = listOf("--input-format", "stream-json"),
            workingDir = null,
            nativeDir = File(root, "native"),
            filesDir = File(root, "files"),
            cacheDir = File(root, "cache"),
            homeDir = File(root, "home"),
            tmpDir = File(root, "tmp"),
            resolvFile = File(root, "resolv.conf"),
            hostsFile = File(root, "hosts"),
            nsswitchFile = File(root, "nsswitch.conf"),
            certFile = File(root, "cacert.pem")
        )

        assertFalse(cmd.contains("--library-path"))
        assertEquals(
            listOf("/native/libagy_engine.so", "--input-format", "stream-json"),
            cmd.takeLast(3)
        )
    }
}
