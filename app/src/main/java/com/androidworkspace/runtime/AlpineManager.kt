package com.androidworkspace.runtime

import android.content.Context
import android.net.ConnectivityManager
import android.system.Os
import android.util.Log
import com.androidworkspace.service.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files

sealed class AlpineInstallState {
    object NotInstalled : AlpineInstallState()
    data class Downloading(val progress: Float, val bytesDownloaded: Long, val totalBytes: Long) : AlpineInstallState()
    data class Extracting(val progress: Float, val currentFile: String) : AlpineInstallState()
    object Configuring : AlpineInstallState()
    object Ready : AlpineInstallState()
    data class Error(val message: String) : AlpineInstallState()
}

class AlpineManager(private val context: Context) {

    companion object {
        private const val TAG = "AlpineManager"
        private val configLock = Any()
        const val ALPINE_MINIROOTFS_URL = "https://dl-cdn.alpinelinux.org/alpine/v3.21/releases/aarch64/alpine-minirootfs-3.21.3-aarch64.tar.gz"
        const val ALPINE_MINIROOTFS_SHA256 = "ead8a4b37867bd19e7417dd078748e2312c0aea364403d96758d63ea8ff261ea"
        private const val CERT_ASSET_NAME = "cacert.pem"
        private const val MAX_DOWNLOAD_BYTES = 64L * 1024L * 1024L
        private const val PROFILE_START_DIR_CMD = "cd \"\${AGYA_START_DIR:-/root}\" 2>/dev/null || cd /root"
        private val STANDALONE_CD_ROOT_REGEX = Regex("""(?m)^([ \t]*)cd[ \t]+/root[ \t]*(\r?)$""")

        /**
         * Idempotently migrates existing /root/.profile and /etc/profile files so standalone
         * `cd /root` lines respect AGYA_START_DIR.
         */
        fun migrateProfileStartDir(targetDir: File) {
            listOf(
                File(targetDir, "root/.profile"),
                File(targetDir, "etc/profile")
            ).forEach { profileFile ->
                if (!profileFile.exists() || !profileFile.isFile) return@forEach
                runCatching {
                    val content = profileFile.readText()
                    val updated = STANDALONE_CD_ROOT_REGEX.replace(content) { matchResult ->
                        "${matchResult.groupValues[1]}$PROFILE_START_DIR_CMD${matchResult.groupValues[2]}"
                    }
                    if (updated != content) {
                        profileFile.writeText(updated)
                        Log.i(TAG, "Migrated ${profileFile.absolutePath} to respect AGYA_START_DIR")
                    }
                }.onFailure { e ->
                    Log.w(TAG, "Failed migrating ${profileFile.absolutePath}: ${e.message}")
                }
            }
        }

        val PACKAGE_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9._+-]*$")
        fun isValidPackageName(pkg: String): Boolean = PACKAGE_REGEX.matches(pkg)
        fun verifySha256(file: File, expectedHash: String): Boolean {
            if (!file.exists() || !file.isFile) return false
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(8192)
                var bytesRead: Int
                while (input.read(buffer).also { bytesRead = it } != -1) {
                    digest.update(buffer, 0, bytesRead)
                }
            }
            val computedHash = digest.digest().joinToString("") { "%02x".format(it) }
            return computedHash.equals(expectedHash, ignoreCase = true)
        }

        fun isElfBinary(file: File): Boolean {
            if (!file.exists() || file.length() < 4L) return false
            return try {
                file.inputStream().use { input ->
                    val magic = ByteArray(4)
                    val bytesRead = input.read(magic)
                    bytesRead == 4 &&
                        magic[0] == 0x7F.toByte() &&
                        magic[1] == 'E'.code.toByte() &&
                        magic[2] == 'L'.code.toByte() &&
                        magic[3] == 'F'.code.toByte()
                }
            } catch (_: Exception) {
                false
            }
        }

        /**
         * Fallback fake /proc files for Android kernels with hidepid=2 or SELinux proc restrictions.
         */
        fun setupFakeProcFiles(targetDir: File) {
            val fakeProcDir = File(targetDir, "proc/.fake")
            if (!fakeProcDir.exists()) {
                fakeProcDir.mkdirs()
            }
            // Ensure guest mount points exist for PRoot host binding
            File(targetDir, "storage/emulated/0").mkdirs()
            File(targetDir, "storage/self/primary").mkdirs()
            File(targetDir, "sdcard").mkdirs()
            File(targetDir, "mnt/sdcard").mkdirs()

            fun readHostOrFallback(hostPath: String, fallback: String): String {
                return runCatching {
                    File(hostPath).takeIf { it.canRead() }?.readText()?.takeIf { it.isNotBlank() }
                }.getOrNull() ?: fallback
            }

            val defaultStat = """
                cpu  100000 1000 10000 1000000 1000 0 100 0 0 0
                cpu0 25000 250 2500 250000 250 0 25 0 0 0
                cpu1 25000 250 2500 250000 250 0 25 0 0 0
                cpu2 25000 250 2500 250000 250 0 25 0 0 0
                cpu3 25000 250 2500 250000 250 0 25 0 0 0
                intr 100000
                ctxt 100000
                btime 1700000000
                processes 10000
                procs_running 1
                procs_blocked 0
            """.trimIndent() + "\n"

            val defaultLoadavg = "0.50 0.50 0.50 1/120 12345\n"
            val defaultUptime = "36000.00 36000.00\n"
            val defaultVersion = "Linux version 5.15.0-proot-android (android-build@google.com) (gcc version 11.2.0) #1 SMP PREEMPT 2024\n"

            File(fakeProcDir, ".stat").writeText(readHostOrFallback("/proc/stat", defaultStat))
            File(fakeProcDir, ".loadavg").writeText(readHostOrFallback("/proc/loadavg", defaultLoadavg))
            File(fakeProcDir, ".uptime").writeText(readHostOrFallback("/proc/uptime", defaultUptime))
            File(fakeProcDir, ".version").writeText(readHostOrFallback("/proc/version", defaultVersion))

            listOf(".stat", ".loadavg", ".uptime", ".version").forEach { name ->
                val file = File(fakeProcDir, name)
                file.setReadable(true, false)
                try {
                    Os.chmod(file.absolutePath, 0x1A4) // 0644
                } catch (_: Exception) {}
            }
        }

        /**
         * Ensures /bin/bash exists in the Alpine rootfs.
         * If real GNU bash (ELF) is absent, creates an executable wrapper script invoking /bin/sh.
         * NOTE: Never symlink /bin/bash -> /bin/sh on Alpine because Alpine's BusyBox does not
         * compile in a 'bash' applet, which causes BusyBox to fail with:
         * "bash: applet not found (exit code 127)".
         */
        fun ensureBashSymlink(targetDir: File) {
            val binDir = File(targetDir, "bin")
            if (!binDir.exists()) binDir.mkdirs()
            val bashFile = File(binDir, "bash")
            val shFile = File(binDir, "sh")
            val bashPath = bashFile.toPath()

            val isBrokenSymlink = try {
                if (Files.isSymbolicLink(bashPath)) {
                    val target = Files.readSymbolicLink(bashPath).toString()
                    target.contains("sh") || target.contains("busybox")
                } else false
            } catch (_: Exception) {
                false
            }

            if (isBrokenSymlink) {
                try {
                    Files.deleteIfExists(bashPath)
                    Log.i(TAG, "Removed broken /bin/bash -> /bin/sh symlink (lacks BusyBox bash applet)")
                } catch (e: Exception) {
                    Log.w(TAG, "Failed deleting broken bash symlink: ${e.message}")
                }
            }

            // Only create wrapper if bin/sh exists and genuine bash binary does not exist
            val shExists = shFile.exists() || Files.isSymbolicLink(shFile.toPath())
            if (shExists && !bashFile.exists()) {
                try {
                    bashFile.writeText("#!/bin/sh\nexec /bin/sh \"$@\"\n")
                    bashFile.setExecutable(true, false)
                    bashFile.setReadable(true, false)
                    Log.i(TAG, "Created /bin/bash wrapper script invoking /bin/sh")
                } catch (e: Exception) {
                    Log.w(TAG, "Failed creating /bin/bash wrapper script: ${e.message}")
                }
            }
        }

        /**
         * Ensures /etc/apk/repositories points to HTTP mirrors when ca-certificates is missing
         * (cryptographically secured by Alpine RSA keys), and upgrades to HTTPS once ca-certificates is present.
         */
        fun ensureRepositories(targetAlpineDir: File) {
            val apkDir = File(targetAlpineDir, "etc/apk")
            if (!apkDir.exists()) apkDir.mkdirs()
            val reposFile = File(apkDir, "repositories")

            val sslCertsDir = File(targetAlpineDir, "etc/ssl/certs")
            val hasCaCertificates = File(targetAlpineDir, "usr/share/ca-certificates").exists() ||
                    (sslCertsDir.exists() && sslCertsDir.listFiles()?.any { it.name.endsWith(".0") || it.name.endsWith(".crt") } == true)

            val desiredContent = if (hasCaCertificates) {
                "https://dl-cdn.alpinelinux.org/alpine/v3.21/main\n" +
                "https://dl-cdn.alpinelinux.org/alpine/v3.21/community\n"
            } else {
                "http://dl-cdn.alpinelinux.org/alpine/v3.21/main\n" +
                "http://dl-cdn.alpinelinux.org/alpine/v3.21/community\n"
            }

            if (!reposFile.exists() || reposFile.readText().trim() != desiredContent.trim()) {
                try {
                    reposFile.writeText(desiredContent)
                    Log.i(TAG, "Configured apk repositories (HTTPS=$hasCaCertificates)")
                } catch (e: Exception) {
                    Log.w(TAG, "Failed writing repositories file: ${e.message}")
                }
            }
        }

        /**
         * Ensures 'python' and 'pip' aliases exist in both guest rootfs and host binDir whenever python3/pip3 exist.
         */
        fun ensurePythonSymlinks(filesDir: File, targetAlpineDir: File) {
            val binDir = File(filesDir, "bin")
            val guestUsrBin = File(targetAlpineDir, "usr/bin")
            val guestBin = File(targetAlpineDir, "bin")

            // 1. Python -> Python3 alias
            val py3Guest = listOf(File(guestUsrBin, "python3"), File(guestBin, "python3")).firstOrNull { it.exists() }
            if (py3Guest != null) {
                val pyGuest = File(py3Guest.parentFile, "python")
                if (!pyGuest.exists()) {
                    try {
                        Files.createSymbolicLink(pyGuest.toPath(), File("python3").toPath())
                        Log.i(TAG, "Created guest symlink: ${pyGuest.absolutePath} -> python3")
                    } catch (_: Exception) {
                        try {
                            pyGuest.writeText("#!/bin/sh\nexec \"${py3Guest.absolutePath}\" \"$@\"\n")
                            pyGuest.setExecutable(true, false)
                        } catch (_: Exception) {}
                    }
                }
                val ldMusl = File(targetAlpineDir, "lib/ld-musl-aarch64.so.1")
                val libDirs = "${targetAlpineDir.absolutePath}/lib:${targetAlpineDir.absolutePath}/usr/lib:${targetAlpineDir.absolutePath}/usr/local/lib"
                val py3Wrapper = File(binDir, "python3")
                val pyWrapper = File(binDir, "python")
                val py3Script = """
                    #!/system/bin/sh
                    export SSL_CERT_FILE="${targetAlpineDir.absolutePath}/etc/ssl/cert.pem"
                    export SSL_CERT_DIR="${targetAlpineDir.absolutePath}/etc/ssl/certs"
                    exec "${ldMusl.absolutePath}" --library-path "$libDirs" "${py3Guest.absolutePath}" "${'$'}@"
                """.trimIndent() + "\n"

                try {
                    if (!py3Wrapper.exists() || py3Wrapper.readText() != py3Script) {
                        py3Wrapper.writeText(py3Script)
                        py3Wrapper.setExecutable(true, false)
                    }
                    if (!pyWrapper.exists() || pyWrapper.readText() != py3Script) {
                        pyWrapper.writeText(py3Script)
                        pyWrapper.setExecutable(true, false)
                        Log.i(TAG, "Created host wrapper: ${pyWrapper.absolutePath} -> python3")
                    }
                } catch (_: Exception) {}
            }

            // 2. Pip -> Pip3 alias
            val pip3Guest = listOf(File(guestUsrBin, "pip3"), File(guestBin, "pip3"), File(guestUsrBin, "pip"), File(guestBin, "pip")).firstOrNull { it.exists() }
            if (pip3Guest != null) {
                val targetName = if (pip3Guest.name == "pip3") "pip" else "pip3"
                val pipGuest = File(pip3Guest.parentFile, targetName)
                if (!pipGuest.exists()) {
                    try {
                        Files.createSymbolicLink(pipGuest.toPath(), File(pip3Guest.name).toPath())
                        Log.i(TAG, "Created guest symlink: ${pipGuest.absolutePath} -> ${pip3Guest.name}")
                    } catch (_: Exception) {
                        try {
                            pipGuest.writeText("#!/bin/sh\nexec \"${pip3Guest.absolutePath}\" \"$@\"\n")
                            pipGuest.setExecutable(true, false)
                        } catch (_: Exception) {}
                    }
                }
                val pip3Wrapper = File(binDir, "pip3")
                val pipWrapper = File(binDir, "pip")
                val pip3Script = """
                    #!/system/bin/sh
                    export SSL_CERT_FILE="${targetAlpineDir.absolutePath}/etc/ssl/cert.pem"
                    export SSL_CERT_DIR="${targetAlpineDir.absolutePath}/etc/ssl/certs"
                    exec "${binDir.absolutePath}/python3" "${pip3Guest.absolutePath}" "${'$'}@"
                """.trimIndent() + "\n"

                try {
                    if (!pip3Wrapper.exists() || pip3Wrapper.readText() != pip3Script) {
                        pip3Wrapper.writeText(pip3Script)
                        pip3Wrapper.setExecutable(true, false)
                    }
                    if (!pipWrapper.exists() || pipWrapper.readText() != pip3Script) {
                        pipWrapper.writeText(pip3Script)
                        pipWrapper.setExecutable(true, false)
                        Log.i(TAG, "Created host wrapper: ${pipWrapper.absolutePath} -> pip3")
                    }
                } catch (_: Exception) {}
            }
        }

        /**
         * Deploys the zero-PRoot Musl bridging layer in $filesDir/bin.
         * On Android 12+ (API 31+), PRoot ptrace can trigger Signal 11 crashes due to kernel seccomp.
         * This bridging layer executes Alpine Musl binaries directly via ld-musl-aarch64.so.1
         * with zero ptrace overhead, full native kernel speed, and universal compatibility.
         */
        fun deployMuslBridgingLayer(filesDir: File, targetAlpineDir: File): Unit = synchronized(configLock) {
            val binDir = File(filesDir, "bin")
            if (!binDir.exists()) binDir.mkdirs()

            val ldMusl = File(targetAlpineDir, "lib/ld-musl-aarch64.so.1")
            if (!ldMusl.exists()) {
                Log.w(TAG, "Musl dynamic linker not found at ${ldMusl.absolutePath}")
                return@synchronized
            }

            // Ensure repositories & python symlinks are up to date
            ensureRepositories(targetAlpineDir)
            ensurePythonSymlinks(filesDir, targetAlpineDir)

            val sslCertsDir = File(targetAlpineDir, "etc/ssl/certs")
            val certFile = listOf(
                File(sslCertsDir, "ca-certificates.crt"),
                File(targetAlpineDir, "etc/ssl/cert.pem"),
                File(filesDir, "etc/tls/cert.pem")
            ).firstOrNull { it.exists() && it.length() > 0 } ?: File(filesDir, "etc/tls/cert.pem")

            val libDirs = "${targetAlpineDir.absolutePath}/lib:${targetAlpineDir.absolutePath}/usr/lib:${targetAlpineDir.absolutePath}/usr/local/lib"

            // 1. Universal Alpine Dispatcher: alpine-exec
            val alpineExec = File(binDir, "alpine-exec")
            alpineExec.writeText(
                """
                #!/system/bin/sh
                export SSL_CERT_FILE="${certFile.absolutePath}"
                export SSL_CERT_DIR="${sslCertsDir.absolutePath}"
                export PATH="/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:${binDir.absolutePath}:/system/bin"
                exec "${ldMusl.absolutePath}" --library-path "$libDirs" "${'$'}@"
                """.trimIndent() + "\n"
            )
            alpineExec.setExecutable(true, false)

            // 2. Universal Alpine Runner: alpine-run
            val alpineRun = File(binDir, "alpine-run")
            alpineRun.writeText(
                """
                #!/system/bin/sh
                export SSL_CERT_FILE="${certFile.absolutePath}"
                export SSL_CERT_DIR="${sslCertsDir.absolutePath}"
                export PATH="/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:${binDir.absolutePath}:/system/bin"
                exec "${ldMusl.absolutePath}" --library-path "$libDirs" "${targetAlpineDir.absolutePath}/bin/sh" "${'$'}@"
                """.trimIndent() + "\n"
            )
            alpineRun.setExecutable(true, false)

            // 3. Native apk Package Manager Wrapper: apk
            val apkBin = File(targetAlpineDir, "sbin/apk")
            val apkWrapper = File(binDir, "apk")
            val apkScript = """
                #!/system/bin/sh
                export SSL_CERT_FILE="${certFile.absolutePath}"
                export SSL_CERT_DIR="${sslCertsDir.absolutePath}"
                "${ldMusl.absolutePath}" --library-path "$libDirs" "${apkBin.absolutePath}" -p "${targetAlpineDir.absolutePath}" "${'$'}@"
                EXIT_CODE=${'$'}?
                if [ -x "${binDir.absolutePath}/sync-alpine-bin" ]; then
                    "${binDir.absolutePath}/sync-alpine-bin" >/dev/null 2>&1
                fi
                exit ${'$'}EXIT_CODE
            """.trimIndent() + "\n"
            apkWrapper.writeText(apkScript)
            apkWrapper.setExecutable(true, false)

            // 4. Native pkg Package Manager Wrapper (Termux/Alpine Parity)
            val pkgWrapper = File(binDir, "pkg")
            val pkgScript = """
                #!/system/bin/sh
                BIN_DIR="${binDir.absolutePath}"
                APK="${binDir.absolutePath}/apk"

                if [ ! -x "${'$'}APK" ]; then
                    echo "apk not found in ${binDir.absolutePath}" >&2
                    exit 1
                fi

                CMD=""
                PKGS=""
                for arg in "${'$'}@"; do
                    case "${'$'}arg" in
                        -y|--yes|-q|--quiet) continue ;;
                    esac
                    if [ -z "${'$'}CMD" ]; then
                        CMD="${'$'}arg"
                    else
                        case "${'$'}arg" in
                            python) PKGS="${'$'}PKGS python3 py3-pip" ;;
                            pip) PKGS="${'$'}PKGS py3-pip" ;;
                            *) PKGS="${'$'}PKGS ${'$'}arg" ;;
                        esac
                    fi
                done

                case "${'$'}CMD" in
                    install|add)
                        exec "${'$'}APK" add ${'$'}PKGS
                        ;;
                    uninstall|remove|del)
                        exec "${'$'}APK" del ${'$'}PKGS
                        ;;
                    update|refresh)
                        exec "${'$'}APK" update ${'$'}PKGS
                        ;;
                    upgrade)
                        exec "${'$'}APK" upgrade ${'$'}PKGS
                        ;;
                    search)
                        exec "${'$'}APK" search ${'$'}PKGS
                        ;;
                    info|show)
                        exec "${'$'}APK" info ${'$'}PKGS
                        ;;
                    list-installed)
                        exec "${'$'}APK" list --installed ${'$'}PKGS
                        ;;
                    --version|-v)
                        echo "Agya pkg wrapper 1.2.20 (apk parity)"
                        exec "${'$'}APK" --version
                        ;;
                    help|--help|-h|"")
                        echo "Agya Package Manager (Alpine apk frontend)"
                        echo "Usage: pkg [install|uninstall|update|upgrade|search|list-installed] [packages...]"
                        exit 0
                        ;;
                    *)
                        exec "${'$'}APK" "${'$'}CMD" ${'$'}PKGS
                        ;;
                esac
            """.trimIndent() + "\n"
            pkgWrapper.writeText(pkgScript)
            pkgWrapper.setExecutable(true, false)

            // 5. Native apt & apt-get Package Manager Wrappers (Debian/Ubuntu Parity)
            val aptScript = """
                #!/system/bin/sh
                exec "${binDir.absolutePath}/pkg" "${'$'}@"
            """.trimIndent() + "\n"
            val aptWrapper = File(binDir, "apt")
            aptWrapper.writeText(aptScript)
            aptWrapper.setExecutable(true, false)

            val aptGetWrapper = File(binDir, "apt-get")
            aptGetWrapper.writeText(aptScript)
            aptGetWrapper.setExecutable(true, false)

            // 6. Automatic Binary Synchronizer: sync-alpine-bin
            val syncScript = File(binDir, "sync-alpine-bin")
            val syncScriptTemplate = """
                #!/system/bin/sh
                ALPINE="${targetAlpineDir.absolutePath}"
                BIN_DIR="${binDir.absolutePath}"
                LD_MUSL="${ldMusl.absolutePath}"
                LIB_DIRS="$libDirs"
                CERT="${certFile.absolutePath}"
                SSL_DIR="${sslCertsDir.absolutePath}"

                for src_dir in "__DOL__ALPINE/bin" "__DOL__ALPINE/usr/bin" "__DOL__ALPINE/sbin" "__DOL__ALPINE/usr/sbin"; do
                    if [ -d "__DOL__src_dir" ]; then
                        for f in "__DOL__src_dir"/*; do
                            [ -e "__DOL__f" ] || continue
                            name="${'$'}{f##*/}"
                            case "__DOL__name" in
                                alpine-exec|alpine-run|sync-alpine-bin|apk|bash|sh|pkg|apt|apt-get) continue ;;
                            esac
                            target="__DOL__BIN_DIR/__DOL__name"
                            [ -e "__DOL__target" ] && [ ! "__DOL__f" -nt "__DOL__target" ] && continue
                            symlink_target=$(readlink "__DOL__f" 2>/dev/null || true)
                            case "__DOL__symlink_target" in
                                *busybox*)
                                    cat <<EOF > "__DOL__target"
#!/system/bin/sh
export SSL_CERT_FILE="__DOL__CERT"
export SSL_CERT_DIR="__DOL__SSL_DIR"
exec "__DOL__LD_MUSL" --library-path "__DOL__LIB_DIRS" "__DOL__ALPINE/bin/busybox" "__DOL__name" "\__DOL__@"
EOF
                                    chmod 755 "__DOL__target"
                                    ;;
                                *)
                                    if [ -f "__DOL__f" ]; then
                                        first_line=""
                                        read -r first_line < "__DOL__f" 2>/dev/null || true
                                        case "__DOL__first_line" in
                                            "#!"*python*)
                                                cat <<EOF > "__DOL__target"
#!/system/bin/sh
export SSL_CERT_FILE="__DOL__CERT"
export SSL_CERT_DIR="__DOL__SSL_DIR"
exec "__DOL__BIN_DIR/python3" "__DOL__f" "\__DOL__@"
EOF
                                                ;;
                                            "#!"*)
                                                cat <<EOF > "__DOL__target"
#!/system/bin/sh
export SSL_CERT_FILE="__DOL__CERT"
export SSL_CERT_DIR="__DOL__SSL_DIR"
exec "__DOL__LD_MUSL" --library-path "__DOL__LIB_DIRS" "__DOL__ALPINE/bin/sh" "__DOL__f" "\__DOL__@"
EOF
                                                ;;
                                            *)
                                                cat <<EOF > "__DOL__target"
#!/system/bin/sh
export SSL_CERT_FILE="__DOL__CERT"
export SSL_CERT_DIR="__DOL__SSL_DIR"
exec "__DOL__LD_MUSL" --library-path "__DOL__LIB_DIRS" "__DOL__f" "\__DOL__@"
EOF
                                                ;;
                                        esac
                                    else
                                        cat <<EOF > "__DOL__target"
#!/system/bin/sh
export SSL_CERT_FILE="__DOL__CERT"
export SSL_CERT_DIR="__DOL__SSL_DIR"
exec "__DOL__LD_MUSL" --library-path "__DOL__LIB_DIRS" "__DOL__f" "\__DOL__@"
EOF
                                    fi
                                    chmod 755 "__DOL__target"
                                    ;;
                            esac
                        done
                    fi
                done

                # Auto-sync python and pip aliases if python3/pip3 are installed
                if [ -e "__DOL__BIN_DIR/python3" ]; then
                    cp -p "__DOL__BIN_DIR/python3" "__DOL__BIN_DIR/python" 2>/dev/null || true
                fi
                if [ -e "__DOL__BIN_DIR/pip3" ]; then
                    cp -p "__DOL__BIN_DIR/pip3" "__DOL__BIN_DIR/pip" 2>/dev/null || true
                fi
                if [ -e "__DOL__ALPINE/usr/bin/python3" ] && [ ! -e "__DOL__ALPINE/usr/bin/python" ]; then
                    ln -sf python3 "__DOL__ALPINE/usr/bin/python" 2>/dev/null || true
                fi
                if [ -e "__DOL__ALPINE/usr/bin/pip3" ] && [ ! -e "__DOL__ALPINE/usr/bin/pip" ]; then
                    ln -sf pip3 "__DOL__ALPINE/usr/bin/pip" 2>/dev/null || true
                fi

                # Upgrade repositories to HTTPS if ca-certificates was installed
                if [ -d "__DOL__ALPINE/usr/share/ca-certificates" ] || [ -f "__DOL__ALPINE/etc/ssl/certs/ca-certificates.crt" ]; then
                    REPOS="__DOL__ALPINE/etc/apk/repositories"
                    if [ -f "__DOL__REPOS" ] && grep -q "^http:" "__DOL__REPOS" 2>/dev/null; then
                        sed -i 's|^http://|https://|g' "__DOL__REPOS" 2>/dev/null || true
                    fi
                fi
            """.trimIndent().replace("__DOL__", "$") + "\n"
            syncScript.writeText(syncScriptTemplate)
            syncScript.setExecutable(true, false)

            // 7. Initial guest binary synchronization
            syncAlpineBinaries(filesDir, targetAlpineDir)
            ensurePythonSymlinks(filesDir, targetAlpineDir)
            Log.i(TAG, "Deployed Musl bridging layer and synchronized Alpine binaries to ${binDir.absolutePath}")
        }

        /**
         * Scans Alpine guest directories and creates fast Musl dynamic loader wrappers in $filesDir/bin.
         */
        fun syncAlpineBinaries(filesDir: File, targetAlpineDir: File) {
            val binDir = File(filesDir, "bin")
            if (!binDir.exists()) binDir.mkdirs()

            val ldMusl = File(targetAlpineDir, "lib/ld-musl-aarch64.so.1")
            if (!ldMusl.exists()) return

            val sslCertsDir = File(targetAlpineDir, "etc/ssl/certs")
            val certFile = listOf(
                File(sslCertsDir, "ca-certificates.crt"),
                File(targetAlpineDir, "etc/ssl/cert.pem"),
                File(filesDir, "etc/tls/cert.pem")
            ).firstOrNull { it.exists() && it.length() > 0 } ?: File(filesDir, "etc/tls/cert.pem")

            val libDirs = "${targetAlpineDir.absolutePath}/lib:${targetAlpineDir.absolutePath}/usr/lib:${targetAlpineDir.absolutePath}/usr/local/lib"

            listOf("bin", "usr/bin", "sbin", "usr/sbin").forEach { subDir ->
                val guestDir = File(targetAlpineDir, subDir)
                if (guestDir.exists() && guestDir.isDirectory) {
                    guestDir.listFiles()?.forEach { file ->
                        val name = file.name
                        val excluded = setOf(
                            "alpine-exec", "alpine-run", "sync-alpine-bin", "apk", "bash", "sh",
                            "pkg", "apt", "apt-get"
                        )
                        if (name !in excluded) {
                            val wrapper = File(binDir, name)
                            try {
                                val isSymlink = Files.isSymbolicLink(file.toPath())
                                val symlinkTarget = if (isSymlink) {
                                    try { Files.readSymbolicLink(file.toPath()).toString() } catch (_: Exception) { "" }
                                } else ""
                                val isBusybox = symlinkTarget.contains("busybox") || name == "busybox"

                                val firstLine = try {
                                    if (!isSymlink && file.isFile && file.canRead() && file.length() > 2) {
                                        file.bufferedReader().use { it.readLine() ?: "" }
                                    } else ""
                                } catch (_: Exception) { "" }

                                val execCommand = when {
                                    isBusybox ->
                                        "exec \"${ldMusl.absolutePath}\" --library-path \"$libDirs\" \"${targetAlpineDir.absolutePath}/bin/busybox\" \"$name\" \"${'$'}@\""
                                    firstLine.startsWith("#!") && firstLine.contains("python") ->
                                        "exec \"${binDir.absolutePath}/python3\" \"${file.absolutePath}\" \"${'$'}@\""
                                    firstLine.startsWith("#!") && (firstLine.contains("sh") || firstLine.contains("bash")) ->
                                        "exec \"${ldMusl.absolutePath}\" --library-path \"$libDirs\" \"${targetAlpineDir.absolutePath}/bin/sh\" \"${file.absolutePath}\" \"${'$'}@\""
                                    else ->
                                        "exec \"${ldMusl.absolutePath}\" --library-path \"$libDirs\" \"${file.absolutePath}\" \"${'$'}@\""
                                }

                                val wrapperContent = """
                                    #!/system/bin/sh
                                    export SSL_CERT_FILE="${certFile.absolutePath}"
                                    export SSL_CERT_DIR="${sslCertsDir.absolutePath}"
                                    $execCommand
                                """.trimIndent() + "\n"

                                if (!wrapper.exists() || wrapper.readText() != wrapperContent) {
                                    wrapper.writeText(wrapperContent)
                                    wrapper.setExecutable(true, false)
                                }
                            } catch (e: Exception) {
                                Log.w(TAG, "Failed creating wrapper for $name: ${e.message}")
                            }
                        }
                    }
                }
            }

            // Ensure python and pip aliases
            ensurePythonSymlinks(filesDir, targetAlpineDir)
        }

        @Volatile
        private var instance: AlpineManager? = null

        fun getInstance(context: Context): AlpineManager {
            return instance ?: synchronized(this) {
                instance ?: AlpineManager(context.applicationContext).also { instance = it }
            }
        }
    }

    val alpineDir: File = File(context.filesDir, "alpine")
    private val downloadTempFile: File = File(context.cacheDir, "alpine-minirootfs.tar.gz")
    private val installMutex = Mutex()

    private val _installState = MutableStateFlow<AlpineInstallState>(
        if (isInstalled()) AlpineInstallState.Ready else AlpineInstallState.NotInstalled
    )
    val installState: StateFlow<AlpineInstallState> = _installState.asStateFlow()

    fun isInstalled(): Boolean {
        val busybox = File(alpineDir, "bin/busybox")
        val sh = File(alpineDir, "bin/sh")
        val isBusyboxValid = busybox.exists() && busybox.length() > 0L && isElfBinary(busybox)
        val isShValid = sh.exists() || Files.isSymbolicLink(sh.toPath())
        return isBusyboxValid && isShValid
    }

    /**
     * Synchronously repairs/configures the Alpine rootfs (fake /proc, bash wrapper,
     * APK repositories, Musl bridging layer, Python/pip aliases, and binary wrappers).
     * Must be invoked from a background IO dispatcher; safe for concurrent callers.
     */
    fun ensureRootfsConfigured(targetDir: File = alpineDir) = synchronized(configLock) {
        if (targetDir == alpineDir && !isInstalled()) return@synchronized
        if (!File(targetDir, "proc/.fake/.stat").exists()) {
            ensureFakeProc(targetDir)
        }
        ensureBashSymlink(targetDir)
        ensureRepositories(targetDir)
        migrateProfileStartDir(targetDir)
        deployMuslBridgingLayer(targetDir)
        ensurePythonSymlinks(context.filesDir, targetDir)
        syncAlpineBinaries(targetDir)
    }

    private fun isBinaryInstalled(subpath: String): Boolean {
        val file = File(alpineDir, subpath)
        return file.exists() || Files.isSymbolicLink(file.toPath())
    }

    fun isPythonInstalled(): Boolean =
        isBinaryInstalled("usr/bin/python3") || isBinaryInstalled("usr/bin/python")

    fun isNodeInstalled(): Boolean = isBinaryInstalled("usr/bin/node")

    fun isGitInstalled(): Boolean = isBinaryInstalled("usr/bin/git")

    /**
     * Fallback fake /proc files for Android kernels with hidepid=2 or SELinux proc restrictions.
     */
    fun ensureFakeProc(targetDir: File = alpineDir) {
        setupFakeProcFiles(targetDir)
    }

    /**
     * Safely deletes a directory hierarchy ensuring 0700 permissions on all directories
     * before deleting children, preventing failures on read-only (0555) directories.
     * Symbolic links are unlinked directly without traversing them.
     */
    fun safeDeleteRecursively(root: File): Boolean {
        if (!root.exists() && !Files.isSymbolicLink(root.toPath())) return true

        if (Files.isSymbolicLink(root.toPath())) {
            return try {
                Files.deleteIfExists(root.toPath())
            } catch (_: Exception) {
                root.delete()
            }
        }

        fun makeWritable(file: File) {
            try {
                Os.chmod(file.absolutePath, 0x1C0) // 0700
            } catch (_: Exception) {
                file.setReadable(true, false)
                file.setWritable(true, false)
                file.setExecutable(true, false)
            }
        }

        fun clean(file: File) {
            if (Files.isSymbolicLink(file.toPath())) {
                try {
                    Files.deleteIfExists(file.toPath())
                } catch (_: Exception) {
                    file.delete()
                }
                return
            }
            makeWritable(file)
            if (file.isDirectory) {
                file.listFiles()?.forEach { child ->
                    clean(child)
                }
            }
            try {
                Files.deleteIfExists(file.toPath())
            } catch (_: Exception) {
                file.delete()
            }
        }

        clean(root)
        return !root.exists() && !Files.isSymbolicLink(root.toPath())
    }

    /**
     * Downloads, extracts, and configures the Alpine Linux ARM64 micro-environment.
     */
    suspend fun install(onProgress: ((AlpineInstallState) -> Unit)? = null): Result<Unit> = withContext(Dispatchers.IO) {
        installMutex.withLock {
            runCatching {
            val appSettings = AppSettings.getInstance(context)

            // 0. Pre-flight storage check (minimum 60 MB usable space)
            val usableSpace = context.filesDir.usableSpace
            if (usableSpace < 60 * 1024 * 1024L) {
                val errMsg = "Insufficient storage space (${usableSpace / (1024 * 1024)} MB available). At least 60 MB required."
                Log.e(TAG, errMsg)
                updateState(AlpineInstallState.Error(errMsg), onProgress)
                throw IllegalStateException(errMsg)
            }

            // 1. Download
            Log.i(TAG, "Starting Alpine minirootfs download from $ALPINE_MINIROOTFS_URL")
            updateState(AlpineInstallState.Downloading(0f, 0L, 0L), onProgress)

            downloadFile(ALPINE_MINIROOTFS_URL, downloadTempFile) { downloaded, total ->
                val progress = if (total > 0) downloaded.toFloat() / total.toFloat() else 0f
                updateState(AlpineInstallState.Downloading(progress, downloaded, total), onProgress)
            }

            // 1.5 Verify SHA-256 Checksum
            Log.i(TAG, "Verifying Alpine minirootfs SHA-256 checksum against pinned hash: $ALPINE_MINIROOTFS_SHA256")
            val isValid = verifySha256(downloadTempFile, ALPINE_MINIROOTFS_SHA256)
            if (!isValid) {
                downloadTempFile.delete()
                val errMsg = "Alpine rootfs SHA-256 verification failed (corrupted or tampered download)"
                Log.e(TAG, errMsg)
                updateState(AlpineInstallState.Error(errMsg), onProgress)
                throw SecurityException(errMsg)
            }
            Log.i(TAG, "Alpine minirootfs checksum verified successfully")

            // 2. Extraction into Staging Directory
            val stagingDir = File(context.filesDir, "alpine_staging")
            Log.i(TAG, "Extracting Alpine rootfs to staging directory ${stagingDir.absolutePath}")
            updateState(AlpineInstallState.Extracting(0f, "Preparing staging directory..."), onProgress)

            if (stagingDir.exists() || Files.isSymbolicLink(stagingDir.toPath())) {
                safeDeleteRecursively(stagingDir)
            }
            stagingDir.mkdirs()

            var fileIndex = 0
            val extractResult = TarExtractor.extract(
                archive = downloadTempFile,
                destinationDir = stagingDir,
                stripComponents = 0
            ) { count, _, name ->
                fileIndex = count
                val estProgress = minOf(1f, fileIndex.toFloat() / 500f)
                updateState(AlpineInstallState.Extracting(estProgress, name), onProgress)
            }

            if (!extractResult.isSuccess) {
                safeDeleteRecursively(stagingDir)
                val errMsg = "Extraction failed: ${extractResult.errors.joinToString("; ")}"
                Log.e(TAG, errMsg)
                updateState(AlpineInstallState.Error(errMsg), onProgress)
                throw IllegalStateException(errMsg)
            }

            // Clean up downloaded archive
            downloadTempFile.delete()

            // 3. Configuration in Staging
            Log.i(TAG, "Configuring Alpine environment (DNS, SSL, APK mirrors, profile, fake proc)")
            updateState(AlpineInstallState.Configuring, onProgress)
            configureAlpineFilesystem(stagingDir)

            // 4. Smoke Test in PRoot
            Log.i(TAG, "Executing PRoot smoke test in staging directory")
            val smokeResult = ProotRunner.execute(
                context = context,
                alpineDir = stagingDir,
                command = listOf("/bin/busybox", "true")
            )
            if (smokeResult.exitCode != 0) {
                safeDeleteRecursively(stagingDir)
                val errMsg = "PRoot smoke test failed (exit ${smokeResult.exitCode}): ${smokeResult.stderr}"
                Log.e(TAG, errMsg)
                updateState(AlpineInstallState.Error(errMsg), onProgress)
                throw IllegalStateException(errMsg)
            }
            Log.i(TAG, "PRoot smoke test passed successfully")

            // 5. Atomic Promotion
            Log.i(TAG, "Promoting staging directory to ${alpineDir.absolutePath}")
            if (alpineDir.exists() || Files.isSymbolicLink(alpineDir.toPath())) {
                val backupDir = File(context.filesDir, "alpine_old_${System.currentTimeMillis()}")
                if (!alpineDir.renameTo(backupDir)) {
                    safeDeleteRecursively(stagingDir)
                    val errMsg = "Failed to move current alpine directory to backup"
                    Log.e(TAG, errMsg)
                    updateState(AlpineInstallState.Error(errMsg), onProgress)
                    throw IllegalStateException(errMsg)
                }
                if (stagingDir.renameTo(alpineDir)) {
                    safeDeleteRecursively(backupDir)
                } else {
                    backupDir.renameTo(alpineDir)
                    safeDeleteRecursively(stagingDir)
                    val errMsg = "Failed to atomically promote staging directory"
                    Log.e(TAG, errMsg)
                    updateState(AlpineInstallState.Error(errMsg), onProgress)
                    throw IllegalStateException(errMsg)
                }
            } else {
                if (!stagingDir.renameTo(alpineDir)) {
                    safeDeleteRecursively(stagingDir)
                    val errMsg = "Failed to atomically promote staging directory"
                    Log.e(TAG, errMsg)
                    updateState(AlpineInstallState.Error(errMsg), onProgress)
                    throw IllegalStateException(errMsg)
                }
            }

            appSettings.setAlpineInstalled(true)
            ensureBashSymlink(alpineDir)
            ensureRepositories(alpineDir)
            deployMuslBridgingLayer(alpineDir)
            syncAlpineBinaries(alpineDir)
            try {
                val pkgResult = installPackages("ca-certificates", "bash")
                if (pkgResult.exitCode == 0) {
                    Log.i(TAG, "Installed ca-certificates and genuine GNU bash package in Alpine rootfs")
                    ensureRepositories(alpineDir)
                    deployMuslBridgingLayer(alpineDir)
                    syncAlpineBinaries(alpineDir)
                } else {
                    Log.w(
                        TAG,
                        "Deferred package bootstrap exited with ${pkgResult.exitCode}: ${pkgResult.stderr.ifBlank { pkgResult.stdout }}"
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "Deferred package bootstrap: ${e.message}")
            }
            updateState(AlpineInstallState.Ready, onProgress)
            Log.i(TAG, "Alpine Linux micro-environment installed successfully")
            Unit
            }.onFailure { e ->
                Log.e(TAG, "Failed to install Alpine Linux", e)
                if (downloadTempFile.exists()) {
                    downloadTempFile.delete()
                }
                updateState(AlpineInstallState.Error(e.message ?: "Unknown error"), onProgress)
            }
        }
    }

    /**
     * Uninstalls and deletes the Alpine Linux micro-environment safely.
     */
    suspend fun uninstall(): Result<Unit> = withContext(Dispatchers.IO) {
        installMutex.withLock {
            runCatching {
                Log.i(TAG, "Uninstalling Alpine Linux from ${alpineDir.absolutePath}")
                val appSettings = AppSettings.getInstance(context)

                if (alpineDir.exists() || Files.isSymbolicLink(alpineDir.toPath())) {
                    safeDeleteRecursively(alpineDir)
                }
                if (downloadTempFile.exists()) {
                    downloadTempFile.delete()
                }

                appSettings.setAlpineInstalled(false)
                _installState.value = AlpineInstallState.NotInstalled
                Log.i(TAG, "Alpine Linux uninstalled successfully")
                Unit
            }
        }
    }

    /**
     * Configures DNS, SSL certificates, apk package mirrors, user profile, and fake proc inside the rootfs.
     */
    private fun configureAlpineFilesystem(targetDir: File = alpineDir) {
        // A. Setup DNS (/etc/resolv.conf)
        val etcDir = File(targetDir, "etc")
        etcDir.mkdirs()
        val resolvFile = File(etcDir, "resolv.conf")
        val dnsLines = mutableListOf<String>()

        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val activeNet = cm?.activeNetwork
            val linkProps = cm?.getLinkProperties(activeNet)
            linkProps?.dnsServers?.forEach { dns ->
                dns.hostAddress?.let { ip ->
                    if (!ip.startsWith("127.") && !ip.startsWith("::1") && !ip.startsWith("fe80")) {
                        dnsLines.add("nameserver $ip")
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not resolve network DNS: ${e.message}")
        }

        dnsLines.add("nameserver 8.8.8.8")
        dnsLines.add("nameserver 1.1.1.1")
        dnsLines.add("nameserver 8.8.4.4")
        resolvFile.writeText(dnsLines.distinct().joinToString("\n") + "\n")

        // B. Setup SSL Certificates (/etc/ssl/cert.pem and /etc/ssl/certs/ca-certificates.crt)
        val sslDir = File(etcDir, "ssl")
        val sslCertsDir = File(sslDir, "certs")
        sslCertsDir.mkdirs()

        val certPem = File(sslDir, "cert.pem")
        val caBundle = File(sslCertsDir, "ca-certificates.crt")

        try {
            context.assets.open(CERT_ASSET_NAME).use { input ->
                val bytes = input.readBytes()
                certPem.writeBytes(bytes)
                caBundle.writeBytes(bytes)
            }
            Log.i(TAG, "SSL CA certificates configured in Alpine rootfs")
        } catch (e: Exception) {
            Log.w(TAG, "Failed extracting CA cert to Alpine: ${e.message}")
        }

        // C. Setup APK mirrors (/etc/apk/repositories)
        ensureRepositories(targetDir)

        // D. Setup Profile (/root/.profile and /etc/profile)
        val profileContent = """
            export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
            export SSL_CERT_FILE=/etc/ssl/cert.pem
            export TERM=xterm-256color
            export COLORTERM=truecolor
            export LANG=C.UTF-8
            export LC_ALL=C.UTF-8
            $PROFILE_START_DIR_CMD
        """.trimIndent() + "\n"

        val rootDir = File(targetDir, "root")
        rootDir.mkdirs()
        File(rootDir, ".profile").writeText(profileContent)
        File(etcDir, "profile").writeText(profileContent)

        // E. Ensure guest mount points exist
        listOf("tmp", "dev", "proc", "sys", "storage", "sdcard", "apex", "system", "home", "data").forEach { dirName ->
            File(targetDir, dirName).mkdirs()
        }
        File(targetDir, "storage/emulated/0").mkdirs()
        File(targetDir, "storage/self/primary").mkdirs()
        File(targetDir, "mnt/sdcard").mkdirs()

        // Setup /data/data -> /data/user/0 compatibility symlink inside guest
        try {
            val guestDataDir = File(targetDir, "data")
            val user0Dir = File(guestDataDir, "user/0")
            user0Dir.mkdirs()
            val dataDataLink = File(guestDataDir, "data")
            if (!dataDataLink.exists() && !Files.isSymbolicLink(dataDataLink.toPath())) {
                Files.createSymbolicLink(dataDataLink.toPath(), File("/data/user/0").toPath())
            }
        } catch (_: Exception) {}

        // F. Generate fallback fake /proc files for Android kernels with hidepid=2
        ensureFakeProc(targetDir)

        // G. Ensure /bin/bash exists as symlink to /bin/sh for tools requiring bash
        ensureBashSymlink(targetDir)

        // H. Deploy transparent Musl bridging layer (only if configuring live alpineDir, never staging!)
        if (targetDir == alpineDir) {
            deployMuslBridgingLayer(targetDir)
        }
    }

    /**
     * Ensures /bin/bash exists in the Alpine rootfs.
     */
    fun ensureBashSymlink(targetDir: File = alpineDir) {
        Companion.ensureBashSymlink(targetDir)
    }

    /**
     * Deploys the zero-PRoot Musl bridging layer in $filesDir/bin.
     * On Android 12+ (API 31+), PRoot ptrace can trigger Signal 11 crashes due to kernel seccomp.
     * This bridging layer executes Alpine Musl binaries directly via ld-musl-aarch64.so.1
     * with zero ptrace overhead, full native kernel speed, and universal compatibility.
     */
    fun deployMuslBridgingLayer(targetAlpineDir: File = alpineDir) {
        Companion.deployMuslBridgingLayer(context.filesDir, targetAlpineDir)
    }

    /**
     * Scans Alpine guest directories and creates fast Musl dynamic loader wrappers in $filesDir/bin.
     */
    fun syncAlpineBinaries(targetAlpineDir: File = alpineDir) {
        Companion.syncAlpineBinaries(context.filesDir, targetAlpineDir)
    }

    /**
     * Downloads an asset over HTTP/HTTPS with redirect following, HTTP status verification,
     * coroutine cancellation checks, and error cleanup (BUG-018).
     */
    private suspend fun downloadFile(urlStr: String, destination: File, onProgress: (Long, Long) -> Unit) {
        var currentUrl = urlStr
        var finalConnection: HttpURLConnection? = null
        val maxRedirects = 5

        try {
            // Follow up to 5 redirects safely supporting relative redirects and HTTPS-only enforcement
            for (i in 0..maxRedirects) {
                val url = URL(currentUrl)
                if (!url.protocol.equals("https", ignoreCase = true)) {
                    throw SecurityException("Refusing non-HTTPS URL: $currentUrl")
                }
                val conn = url.openConnection() as? HttpURLConnection
                    ?: throw java.io.IOException("Unsupported connection type for $currentUrl")
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Android; Agya Console)")

                val status = conn.responseCode
                if (status in 300..399) {
                    val location = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (location.isNullOrBlank()) {
                        throw java.io.IOException("HTTP redirect ($status) missing Location header from $currentUrl")
                    }
                    if (i == maxRedirects) {
                        throw java.io.IOException("Too many redirects (>$maxRedirects) downloading $urlStr")
                    }
                    val resolvedUrl = URL(url, location)
                    if (!resolvedUrl.protocol.equals("https", ignoreCase = true)) {
                        throw SecurityException("Refusing redirect to non-HTTPS URL: $resolvedUrl")
                    }
                    currentUrl = resolvedUrl.toString()
                } else {
                    finalConnection = conn
                    break
                }
            }

            val conn = finalConnection ?: throw IllegalStateException("Could not establish connection to $urlStr")
            val status = conn.responseCode
            if (status !in 200..299) {
                throw java.io.IOException("HTTP download failed: status $status (${conn.responseMessage}) from $currentUrl")
            }

            val totalBytes = conn.contentLengthLong
            if (totalBytes > MAX_DOWNLOAD_BYTES) {
                throw java.io.IOException("Download size ($totalBytes bytes) exceeds maximum allowed ($MAX_DOWNLOAD_BYTES bytes)")
            }
            var downloadedBytes = 0L

            conn.inputStream.use { input ->
                FileOutputStream(destination).use { output ->
                    val buffer = ByteArray(65536)
                    while (currentCoroutineContext().isActive) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        downloadedBytes += read
                        if (downloadedBytes > MAX_DOWNLOAD_BYTES) {
                            throw java.io.IOException("Downloaded size exceeded maximum allowed ($MAX_DOWNLOAD_BYTES bytes)")
                        }
                        output.write(buffer, 0, read)
                        onProgress(downloadedBytes, totalBytes)
                    }
                }
            }

            if (!currentCoroutineContext().isActive) {
                destination.delete()
                throw kotlinx.coroutines.CancellationException("Download cancelled")
            }
        } catch (e: Exception) {
            destination.delete()
            throw e
        } finally {
            finalConnection?.disconnect()
        }
    }

    private fun updateState(state: AlpineInstallState, callback: ((AlpineInstallState) -> Unit)?) {
        _installState.value = state
        callback?.invoke(state)
    }

    /**
     * Executes a command inside Alpine PRoot non-interactively.
     */
    suspend fun execute(vararg command: String): CommandResult {
        if (!isInstalled()) {
            throw IllegalStateException("Alpine Linux is not installed")
        }
        return ProotRunner.execute(context, alpineDir, command.toList())
    }

    /**
     * Verifies that the given file matches the expected SHA-256 hex string.
     */
    fun verifySha256(file: File, expectedHash: String): Boolean = Companion.verifySha256(file, expectedHash)

    /**
     * Runs apk add to install packages inside the Alpine micro-environment.
     * Package names are strictly validated to prevent command injection,
     * and apk is executed directly without shell string interpolation.
     */
    suspend fun installPackages(vararg packages: String): CommandResult {
        if (packages.isEmpty()) {
            return CommandResult(
                command = emptyList(),
                stdout = "",
                stderr = "",
                exitCode = 0,
                durationMs = 0L
            )
        }

        for (pkg in packages) {
            if (!isValidPackageName(pkg)) {
                throw IllegalArgumentException("Invalid package name: $pkg")
            }
        }

        val apkPath = if (File(alpineDir, "sbin/apk").exists()) "/sbin/apk" else "apk"
        val updateResult = execute(apkPath, "update")
        if (updateResult.exitCode != 0) {
            return updateResult
        }

        val addCommand = mutableListOf(apkPath, "add", "--no-cache").apply {
            addAll(packages)
        }
        return execute(*addCommand.toTypedArray())
    }
}
