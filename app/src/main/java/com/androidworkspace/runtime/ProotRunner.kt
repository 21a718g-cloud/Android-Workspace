package com.androidworkspace.runtime

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import com.androidworkspace.service.AppSettings
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Encapsulates PRoot binary resolution, argument formulation,
 * environment configuration, and execution on Android ARM64.
 */
object ProotRunner {

    private const val TAG = "ProotRunner"

    fun getProotBinary(context: Context): File {
        val nativeLib = File(context.applicationInfo.nativeLibraryDir, "libproot.so")
        if (nativeLib.exists() && nativeLib.canExecute()) {
            return nativeLib
        }
        val codeCacheLib = File(context.codeCacheDir, "proot/libproot.so")
        if (codeCacheLib.exists() && codeCacheLib.canExecute()) {
            return codeCacheLib
        }
        return nativeLib
    }

    fun getProotLoader(context: Context): File {
        return File(context.applicationInfo.nativeLibraryDir, "libproot-loader.so")
    }

    fun getProotLoader32(context: Context): File {
        return File(context.applicationInfo.nativeLibraryDir, "libproot-loader32.so")
    }

    private fun ensureSecureDir0700(dir: File) {
        val path = dir.toPath()
        if (java.nio.file.Files.isSymbolicLink(path) || (dir.exists() && !dir.isDirectory)) {
            java.nio.file.Files.deleteIfExists(path)
        }
        if (!dir.exists()) {
            dir.mkdirs()
        }
        runCatching { android.system.Os.chmod(dir.absolutePath, 0x1C0) }.onFailure {
            dir.setReadable(true, true)
            dir.setWritable(true, true)
            dir.setExecutable(true, true)
        }
    }

    private fun ensureGuestMountPoint(alpineDir: File, hostDir: File) {
        val alpineCanonical = runCatching { alpineDir.canonicalPath }.getOrNull() ?: return
        val hostCanonical = runCatching { hostDir.canonicalPath }.getOrNull() ?: return
        val relative = hostCanonical.trimStart(File.separatorChar)
        if (relative.isEmpty()) return
        val guestMountPoint = File(alpineDir, relative)
        val guestCanonical = runCatching { guestMountPoint.canonicalPath }.getOrNull() ?: return
        if (guestCanonical.startsWith(alpineCanonical + File.separator)) {
            if (!guestMountPoint.exists()) {
                guestMountPoint.mkdirs()
            }
        }
    }

    private fun isSubpathOrEqual(childPath: String, parentPath: String): Boolean {
        val normalizedParent = parentPath.trimEnd(File.separatorChar)
        return childPath == normalizedParent || childPath.startsWith(normalizedParent + File.separatorChar)
    }

    private fun redactArgsForLog(args: List<String>): String {
        val redacted = ArrayList<String>(args.size)
        var redactNext = false
        for (arg in args) {
            if (redactNext) {
                redacted.add("[REDACTED]")
                redactNext = false
            } else if (arg == "-p" || arg == "--prompt") {
                redacted.add(arg)
                redactNext = true
            } else if (arg.startsWith("-p=")) {
                redacted.add("-p=[REDACTED]")
            } else if (arg.startsWith("--prompt=")) {
                redacted.add("--prompt=[REDACTED]")
            } else {
                redacted.add(arg)
            }
        }
        return redacted.joinToString(" ")
    }

    fun getProotTmpDir(context: Context): File {
        val tmp = File(context.cacheDir, "proot_tmp")
        ensureSecureDir0700(tmp)
        return tmp
    }

    /**
     * Builds the complete argument list for executing a guest command inside PRoot.
     */
    fun buildProotArgs(
        context: Context,
        alpineDir: File,
        command: List<String>,
        workingDir: String = "/root",
        extraBinds: List<String> = emptyList()
    ): List<String> {
        val bootstrapper = EnvironmentBootstrapper(context)
        val resolvFile = File(bootstrapper.glibcEtcDir, "resolv.conf")
        val homeDir = bootstrapper.homeDir

        val args = mutableListOf(
            getProotBinary(context).absolutePath,
            "-0",
            "-L",
            "-r", alpineDir.absolutePath,
            "-w", workingDir,
            "--link2symlink",
            "--sysvipc",
            "--kill-on-exit",
            "-b", "/dev",
            "-b", "/proc"
        )

        // Bind fallback fake /proc files if present for Android kernels with hidepid=2
        // Must be bound after base /proc mount so they overlay /proc/stat, loadavg, uptime, version
        val fakeProcDir = File(alpineDir, "proc/.fake")
        if (fakeProcDir.exists()) {
            listOf(
                ".stat" to "/proc/stat",
                ".loadavg" to "/proc/loadavg",
                ".uptime" to "/proc/uptime",
                ".version" to "/proc/version"
            ).forEach { (fakeName, guestPath) ->
                val fakeFile = File(fakeProcDir, fakeName)
                val targetFile = if (fakeFile.exists()) fakeFile else File(fakeProcDir, fakeName.removePrefix("."))
                if (targetFile.exists()) {
                    args.add("-b")
                    args.add("${targetFile.absolutePath}:$guestPath")
                }
            }
        }

        val standardBinds = listOf("/sys", "/system", "/apex")
        for (path in standardBinds) {
            val f = File(path)
            if (f.exists()) {
                args.add("-b")
                args.add(path)
            }
        }
        // BUG-010: Bind only native binaries and glibc runtime instead of exposing entire /data partition
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        if (nativeDir.exists()) {
            args.add("-b")
            args.add(nativeDir.absolutePath)
            ensureGuestMountPoint(alpineDir, nativeDir)
        }
        val glibcRt = File(context.filesDir, "glibc-rt")
        if (glibcRt.exists()) {
            args.add("-b")
            args.add(glibcRt.absolutePath)
            ensureGuestMountPoint(alpineDir, glibcRt)
        }
        val glibcSymlinkDir = File(context.cacheDir, "glibc")
        if (glibcSymlinkDir.exists()) {
            args.add("-b")
            args.add(glibcSymlinkDir.absolutePath)
            ensureGuestMountPoint(alpineDir, glibcSymlinkDir)
        }
        val binDir = File(context.filesDir, "bin")
        if (binDir.exists()) {
            args.add("-b")
            args.add(binDir.absolutePath)
            ensureGuestMountPoint(alpineDir, binDir)
        }
        val updatesDir = File(context.filesDir, "updates")
        if (updatesDir.exists()) {
            args.add("-b")
            args.add(updatesDir.absolutePath)
            ensureGuestMountPoint(alpineDir, updatesDir)
        }
        if (homeDir.exists()) {
            args.add("-b")
            args.add(homeDir.absolutePath)
            ensureGuestMountPoint(alpineDir, homeDir)
        }

        val storageCandidates = listOf(
            "/storage/emulated/0",
            "/sdcard",
            "/mnt/sdcard",
            "/storage/self/primary"
        )
        val boundStoragePaths = mutableSetOf<String>()
        for (path in storageCandidates) {
            val f = File(path)
            if (f.exists()) {
                val realPath = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
                args.add("-b")
                args.add(f.absolutePath)
                boundStoragePaths.add(f.absolutePath)
                boundStoragePaths.add(realPath)
            }
        }

        if (workingDir.isNotBlank() && workingDir != "/root") {
            val workFile = File(workingDir)
            val canonicalWork = runCatching { workFile.canonicalFile }.getOrNull()
            if (canonicalWork != null && canonicalWork.exists()) {
                val workPath = workFile.absolutePath
                val realWorkPath = canonicalWork.path
                val explicitSubdirs = listOfNotNull(
                    homeDir.takeIf { it.exists() },
                    updatesDir.takeIf { it.exists() },
                    binDir.takeIf { it.exists() },
                    glibcRt.takeIf { it.exists() },
                    glibcSymlinkDir.takeIf { it.exists() }
                ).flatMap { dir ->
                    listOfNotNull(dir.absolutePath, runCatching { dir.canonicalPath }.getOrNull())
                }
                val alreadyCovered = boundStoragePaths.any { isSubpathOrEqual(workPath, it) || isSubpathOrEqual(realWorkPath, it) } ||
                    explicitSubdirs.any { isSubpathOrEqual(workPath, it) || isSubpathOrEqual(realWorkPath, it) }
                if (!alreadyCovered) {
                    args.add("-b")
                    args.add(realWorkPath)
                }
                ensureGuestMountPoint(alpineDir, canonicalWork)
            }
        }

        if (resolvFile.exists()) {
            args.add("-b")
            args.add("${resolvFile.absolutePath}:/etc/resolv.conf")
        }

        if (homeDir.exists()) {
            args.add("-b")
            args.add("${homeDir.absolutePath}:/root/workspace")
        }

        val guestTmp = File(alpineDir, "tmp")
        if (!guestTmp.exists()) {
            guestTmp.mkdirs()
        }
        if (bootstrapper.tmpDir.exists()) {
            args.add("-b")
            args.add("${bootstrapper.tmpDir.absolutePath}:/tmp")
        }

        for (bind in extraBinds) {
            args.add("-b")
            args.add(bind)
        }

        args.addAll(command)
        return args
    }

    /**
     * Returns the required environment variables for the PRoot host process.
     */
    fun getProotEnvironment(context: Context, alpineDir: File? = null): Map<String, String> {
        val targetAlpineDir = alpineDir ?: File(context.filesDir, "alpine")
        val l2sDir = File(targetAlpineDir, ".l2s")
        if (!l2sDir.exists()) {
            l2sDir.mkdirs()
        }
        val guestTmpDir = File(targetAlpineDir, "tmp")
        if (!guestTmpDir.exists()) {
            guestTmpDir.mkdirs()
        }
        if (!File(targetAlpineDir, "proc/.fake/.stat").exists()) {
            AlpineManager.getInstance(context).ensureFakeProc(targetAlpineDir)
        }

        val env = mutableMapOf(
            "PROOT_LOADER" to getProotLoader(context).absolutePath,
            "PROOT_TMP_DIR" to getProotTmpDir(context).absolutePath,
            "PROOT_NO_SECCOMP" to "1",
            "PROOT_L2S_DIR" to l2sDir.absolutePath,
            "AGYA_IN_PROOT" to "1",
            "HOME" to "/root",
            "TMPDIR" to "/tmp",
            "PATH" to "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/system/bin",
            "TERM" to "xterm-256color",
            "COLORTERM" to "truecolor",
            "LANG" to "C.UTF-8",
            "SSL_CERT_FILE" to "/etc/ssl/cert.pem",
            "NODE_EXTRA_CA_CERTS" to "/etc/ssl/cert.pem"
        )

        val loader32 = getProotLoader32(context)
        if (loader32.exists()) {
            env["PROOT_LOADER_32"] = loader32.absolutePath
        }

        return env
    }

    /**
     * Builds the complete command list to execute the Antigravity engine (or glibc runtime binary).
     * If Alpine Linux is installed and enabled, it executes within the Alpine PRoot rootfs (-r)
     * with /data bound, giving tools direct access to /bin/sh, git, python3, and nodejs without
     * nested PRoot invocations.
     * If Alpine is not installed, it falls back to rootless PRoot (-0) binding /system/bin/sh:/bin/sh
     * and network resolver files.
     */
    fun buildProotEngineCommand(
        context: Context,
        loaderPath: String,
        libraryPath: String,
        enginePath: String,
        engineArgs: List<String> = emptyList(),
        workingDir: String? = null
    ): List<String> {
        val prootBin = getProotBinary(context)
        val alpineManager = AlpineManager.getInstance(context)
        val appSettings = AppSettings.getInstance(context)
        val useAlpine = alpineManager.isInstalled() && appSettings.useAlpineEnvironment.value
        val alpineDir = alpineManager.alpineDir

        val bootstrapper = EnvironmentBootstrapper(context)
        val useProot = prootBin.exists() && prootBin.canExecute()
        if (!useProot && enginePath.startsWith(context.filesDir.absolutePath.trimEnd('/') + "/")) {
            Log.e(
                TAG,
                "PRoot unavailable (useProot=false) while enginePath ($enginePath) is in filesDir; " +
                    "Android 15 (targetSdk 35) SELinux untrusted_app denies direct execve on app_data_file without PRoot"
            )
        }

        return buildProotEngineCommandFromPaths(
            prootBin = prootBin,
            useProot = useProot,
            useAlpine = useAlpine,
            alpineDir = alpineDir,
            loaderPath = loaderPath,
            libraryPath = libraryPath,
            enginePath = enginePath,
            engineArgs = engineArgs,
            workingDir = workingDir,
            nativeDir = File(context.applicationInfo.nativeLibraryDir),
            filesDir = context.filesDir,
            cacheDir = context.cacheDir,
            homeDir = bootstrapper.homeDir,
            tmpDir = bootstrapper.tmpDir,
            resolvFile = File(bootstrapper.glibcEtcDir, "resolv.conf"),
            hostsFile = File(bootstrapper.glibcEtcDir, "hosts"),
            nsswitchFile = File(bootstrapper.glibcEtcDir, "nsswitch.conf"),
            certFile = bootstrapper.certFile
        )
    }

    internal fun buildProotEngineCommandFromPaths(
        prootBin: File,
        useProot: Boolean,
        useAlpine: Boolean,
        alpineDir: File,
        loaderPath: String,
        libraryPath: String,
        enginePath: String,
        engineArgs: List<String> = emptyList(),
        workingDir: String? = null,
        nativeDir: File,
        filesDir: File,
        cacheDir: File,
        homeDir: File,
        tmpDir: File,
        resolvFile: File,
        hostsFile: File,
        nsswitchFile: File,
        certFile: File
    ): List<String> {
        val command = mutableListOf<String>()

        if (useProot) {
            command.add(prootBin.absolutePath)
            command.add("-0")
            command.add("-L")
            if (useAlpine) {
                command.add("-r")
                command.add(alpineDir.absolutePath)
                command.add("--link2symlink")
                command.add("--sysvipc")
            }
            if (workingDir != null) {
                command.add("-w")
                command.add(workingDir)
            }
            command.add("--kill-on-exit")
            command.add("-b")
            command.add("/dev")
            command.add("-b")
            command.add("/proc")

            if (useAlpine) {
                val fakeProcDir = File(alpineDir, "proc/.fake")
                if (fakeProcDir.exists()) {
                    listOf(
                        ".stat" to "/proc/stat",
                        ".loadavg" to "/proc/loadavg",
                        ".uptime" to "/proc/uptime",
                        ".version" to "/proc/version"
                    ).forEach { (fakeName, guestPath) ->
                        val fakeFile = File(fakeProcDir, fakeName)
                        val targetFile = if (fakeFile.exists()) fakeFile else File(fakeProcDir, fakeName.removePrefix("."))
                        if (targetFile.exists()) {
                            command.add("-b")
                            command.add("${targetFile.absolutePath}:$guestPath")
                        }
                    }
                }
            }

            // BUG-010: Bind only native binaries and glibc runtime instead of exposing entire /data partition
            if (nativeDir.exists()) {
                command.add("-b")
                command.add(nativeDir.absolutePath)
                if (useAlpine) ensureGuestMountPoint(alpineDir, nativeDir)
            }
            val glibcRt = File(filesDir, "glibc-rt")
            if (glibcRt.exists()) {
                command.add("-b")
                command.add(glibcRt.absolutePath)
                if (useAlpine) ensureGuestMountPoint(alpineDir, glibcRt)
            }
            // Bind glibc cache symlinks so dynamic linker resolves ELF SONAMEs inside PRoot container
            val glibcSymlinkDir = File(cacheDir, "glibc")
            if (glibcSymlinkDir.exists()) {
                command.add("-b")
                command.add(glibcSymlinkDir.absolutePath)
                if (useAlpine) ensureGuestMountPoint(alpineDir, glibcSymlinkDir)
            }
            // Bind unified userland binary dispatchers
            val binDir = File(filesDir, "bin")
            if (binDir.exists()) {
                command.add("-b")
                command.add(binDir.absolutePath)
                if (useAlpine) ensureGuestMountPoint(alpineDir, binDir)
            }
            // Bind in-app engine updates directory so updated engine binaries can be executed in PRoot (RT-021)
            val updatesDir = File(filesDir, "updates")
            if (updatesDir.exists()) {
                command.add("-b")
                command.add(updatesDir.absolutePath)
                if (useAlpine) ensureGuestMountPoint(alpineDir, updatesDir)
            }
            // Bind engine parent directory if custom or outside standard paths
            val engineFile = File(enginePath)
            val engineParent = runCatching { engineFile.parentFile?.canonicalFile }.getOrNull()
            val standardParents = listOfNotNull(nativeDir, updatesDir, glibcRt, binDir)
                .mapNotNull { runCatching { it.canonicalFile }.getOrNull() }
                .toSet()
            if (engineParent != null && engineParent.exists() && engineParent !in standardParents) {
                command.add("-b")
                command.add(engineParent.path)
                if (useAlpine) ensureGuestMountPoint(alpineDir, engineParent)
            }
            if (homeDir.exists()) {
                command.add("-b")
                command.add(homeDir.absolutePath)
                if (useAlpine) ensureGuestMountPoint(alpineDir, homeDir)
            }
            if (useAlpine) {
                val guestTmp = File(alpineDir, "tmp")
                if (!guestTmp.exists()) {
                    guestTmp.mkdirs()
                }
                guestTmp.setReadable(true, true)
                guestTmp.setWritable(true, true)
                guestTmp.setExecutable(true, true)
                if (tmpDir.exists()) {
                    command.add("-b")
                    command.add("${tmpDir.absolutePath}:/tmp")
                }
            }

            if (resolvFile.exists()) {
                command.add("-b")
                command.add("${resolvFile.absolutePath}:/etc/resolv.conf")
            }
            if (hostsFile.exists()) {
                command.add("-b")
                command.add("${hostsFile.absolutePath}:/etc/hosts")
            }
            if (nsswitchFile.exists()) {
                command.add("-b")
                command.add("${nsswitchFile.absolutePath}:/etc/nsswitch.conf")
            }
            if (certFile.exists()) {
                command.add("-b")
                command.add("${certFile.absolutePath}:/etc/ssl/cert.pem")
                command.add("-b")
                command.add("${certFile.absolutePath}:/etc/ssl/certs/ca-certificates.crt")
                command.add("-b")
                command.add("${certFile.absolutePath}:/etc/pki/tls/certs/ca-bundle.crt")
            }

            val standardBinds = listOf("/sys", "/system", "/apex")
            for (path in standardBinds) {
                val f = File(path)
                if (f.exists()) {
                    command.add("-b")
                    command.add(path)
                }
            }
            val storageCandidates = listOf(
                "/storage/emulated/0",
                "/sdcard",
                "/mnt/sdcard",
                "/storage/self/primary"
            )
            val boundStoragePaths = mutableSetOf<String>()
            for (path in storageCandidates) {
                val f = File(path)
                if (f.exists()) {
                    val realPath = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
                    command.add("-b")
                    command.add(f.absolutePath)
                    boundStoragePaths.add(f.absolutePath)
                    boundStoragePaths.add(realPath)
                }
            }

            // Bind custom working directory if specified and outside default bindings
            if (workingDir != null) {
                val workFile = File(workingDir)
                val canonicalWork = runCatching { workFile.canonicalFile }.getOrNull()
                if (canonicalWork != null && canonicalWork.exists()) {
                    val workPath = workFile.absolutePath
                    val realWorkPath = canonicalWork.path
                    val explicitSubdirs = listOfNotNull(
                        homeDir.takeIf { it.exists() },
                        updatesDir.takeIf { it.exists() },
                        binDir.takeIf { it.exists() },
                        glibcRt.takeIf { it.exists() },
                        glibcSymlinkDir.takeIf { it.exists() }
                    ).flatMap { dir ->
                        listOfNotNull(dir.absolutePath, runCatching { dir.canonicalPath }.getOrNull())
                    }
                    val alreadyCovered = boundStoragePaths.any { isSubpathOrEqual(workPath, it) || isSubpathOrEqual(realWorkPath, it) } ||
                        explicitSubdirs.any { isSubpathOrEqual(workPath, it) || isSubpathOrEqual(realWorkPath, it) }
                    if (!alreadyCovered) {
                        command.add("-b")
                        command.add(realWorkPath)
                    }
                    if (useAlpine) {
                        ensureGuestMountPoint(alpineDir, canonicalWork)
                    }
                }
            }

            if (!useAlpine) {
                command.add("-b")
                command.add("/system/bin/sh:/bin/sh")
            }

            if (loaderPath.isNotBlank()) {
                command.add(loaderPath)
                if (libraryPath.isNotBlank()) {
                    command.add("--library-path")
                    command.add(libraryPath)
                }
            }
            command.add(enginePath)
            command.addAll(engineArgs)
        } else {
            if (loaderPath.isNotBlank()) {
                command.add(loaderPath)
                if (libraryPath.isNotBlank()) {
                    command.add("--library-path")
                    command.add(libraryPath)
                }
            }
            command.add(enginePath)
            command.addAll(engineArgs)
        }

        return command
    }

    /**
     * Returns the sanitized environment map required for running the engine under PRoot.
     */
    fun getProotEngineEnvironment(context: Context): Map<String, String> {
        val bootstrapper = EnvironmentBootstrapper(context)
        val baseEnv = bootstrapper.getEnvironment()
        val prootBin = getProotBinary(context)
        val useProot = prootBin.exists() && prootBin.canExecute()
        val alpineManager = AlpineManager.getInstance(context)
        val appSettings = AppSettings.getInstance(context)
        val useAlpine = alpineManager.isInstalled() && appSettings.useAlpineEnvironment.value
        val l2sDirPath = if (useProot && useAlpine) {
            val l2sDir = File(alpineManager.alpineDir, ".l2s")
            if (!l2sDir.exists()) l2sDir.mkdirs()
            val guestTmpDir = File(alpineManager.alpineDir, "tmp")
            if (!guestTmpDir.exists()) guestTmpDir.mkdirs()
            l2sDir.absolutePath
        } else {
            null
        }
        val loader32 = getProotLoader32(context)
        val loader32Path = if (useProot && loader32.exists()) loader32.absolutePath else null

        return applyProotEngineEnvironmentOverrides(
            baseEnv = baseEnv,
            useProot = useProot,
            useAlpine = useAlpine,
            prootLoaderPath = getProotLoader(context).absolutePath,
            prootTmpDirPath = if (useProot) getProotTmpDir(context).absolutePath else "",
            prootLoader32Path = loader32Path,
            l2sDirPath = l2sDirPath
        )
    }

    internal fun applyProotEngineEnvironmentOverrides(
        baseEnv: Map<String, String>,
        useProot: Boolean,
        useAlpine: Boolean,
        prootLoaderPath: String,
        prootTmpDirPath: String,
        prootLoader32Path: String? = null,
        l2sDirPath: String? = null
    ): Map<String, String> {
        val env = baseEnv.toMutableMap()
        env.remove("LD_PRELOAD")
        env.remove("TERMUX_VERSION")
        env["GODEBUG"] = "netdns=go"
        if (useProot) {
            // Strip LD_LIBRARY_PATH so Bionic/Musl tools inside PRoot do not resolve glibc libs;
            // the glibc engine receives --library-path directly via ld-linux-aarch64.so.1.
            env.remove("LD_LIBRARY_PATH")
            env["PROOT_LOADER"] = prootLoaderPath
            env["PROOT_TMP_DIR"] = prootTmpDirPath
            env["PROOT_NO_SECCOMP"] = "1"
            env["AGYA_IN_PROOT"] = "1"
            if (useAlpine) {
                if (!l2sDirPath.isNullOrBlank()) {
                    env["PROOT_L2S_DIR"] = l2sDirPath
                }
                env["SSL_CERT_FILE"] = "/etc/ssl/cert.pem"
                env["NODE_EXTRA_CA_CERTS"] = "/etc/ssl/cert.pem"
                env["TMPDIR"] = "/tmp"
            } else {
                env["SSL_CERT_FILE"]?.takeIf { it.isNotBlank() }?.let { cert ->
                    env["NODE_EXTRA_CA_CERTS"] = cert
                }
            }
            if (!prootLoader32Path.isNullOrBlank()) {
                env["PROOT_LOADER_32"] = prootLoader32Path
            }
        } else {
            env["SSL_CERT_FILE"]?.takeIf { it.isNotBlank() }?.let { cert ->
                env["NODE_EXTRA_CA_CERTS"] = cert
            }
        }
        return env
    }

    const val DEFAULT_TIMEOUT_MS = 120_000L

    /**
     * Executes a non-interactive command inside the Alpine PRoot micro-environment.
     */
    suspend fun execute(
        context: Context,
        alpineDir: File,
        command: List<String>,
        workingDir: String = "/root",
        extraBinds: List<String> = emptyList(),
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): CommandResult = withContext(Dispatchers.IO) {
        val startTime = System.currentTimeMillis()
        val fullArgs = buildProotArgs(context, alpineDir, command, workingDir, extraBinds)
        val prootEnv = getProotEnvironment(context, alpineDir)

        Log.i(TAG, "Executing in PRoot: ${redactArgsForLog(fullArgs)}")

        val pb = ProcessBuilder(fullArgs)
        pb.directory(getProotTmpDir(context))

        val env = pb.environment()
        EnvironmentBootstrapper(context).clearedVars.forEach { env.remove(it) }
        env.remove("LD_LIBRARY_PATH")
        for ((k, v) in prootEnv) {
            env[k] = v
        }

        val proc = pb.start()

        // Concurrently drain stdout and stderr to prevent pipe buffer deadlock
        val stdoutDeferred = async(Dispatchers.IO) {
            runCatching { proc.inputStream.bufferedReader().use { it.readText() } }.getOrDefault("")
        }
        val stderrDeferred = async(Dispatchers.IO) {
            runCatching { proc.errorStream.bufferedReader().use { it.readText() } }.getOrDefault("")
        }

        val finished = try {
            proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (t: Throwable) {
            if (proc.isAlive) proc.destroyForcibly()
            throw t
        }
        if (!finished) {
            Log.w(TAG, "PRoot process timed out after ${timeoutMs}ms, destroying forcibly")
            proc.destroyForcibly()
            proc.waitFor(5000, TimeUnit.MILLISECONDS)
            stdoutDeferred.cancel()
            stderrDeferred.cancel()
            val stdout = try { stdoutDeferred.await() } catch (_: Exception) { "" }
            val stderr = try { stderrDeferred.await() } catch (_: Exception) { "PRoot process timed out after ${timeoutMs}ms" }
            return@withContext CommandResult(
                command = fullArgs,
                stdout = stdout,
                stderr = if (stderr.isEmpty()) "PRoot process timed out after ${timeoutMs}ms" else stderr,
                exitCode = -1,
                durationMs = System.currentTimeMillis() - startTime
            )
        }

        val stdout = runCatching { stdoutDeferred.await() }.getOrDefault("")
        val stderr = runCatching { stderrDeferred.await() }.getOrDefault("")
        val exitCode = proc.exitValue()
        val duration = System.currentTimeMillis() - startTime

        Log.i(TAG, "PRoot command finished in ${duration}ms with exit code $exitCode")

        CommandResult(
            command = fullArgs,
            stdout = stdout,
            stderr = stderr,
            exitCode = exitCode,
            durationMs = duration
        )
    }
}
