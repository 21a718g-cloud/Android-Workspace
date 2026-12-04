package com.androidworkspace.runtime

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.util.Log
import com.androidworkspace.service.EngineUpdateManager
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Manages the glibc shared library resolution farm.
 *
 * Android requires native libraries to be named lib*.so in jniLibs.
 * However, the GNU glibc dynamic linker (ld-linux-aarch64.so.1) resolves
 * dependencies strictly by their ELF SONAME (e.g. libc.so.6).
 *
 * This manager creates a symlink directory in cacheDir/glibc that restores
 * original SONAMEs pointing to the extracted libraries in nativeLibraryDir.
 */
class GlibcSymlinkManager(val context: Context) {

    companion object {
        private const val TAG = "GlibcSymlinkManager"
        private const val GLIBC_DIR_NAME = "glibc"
        private val setupLock = Any()
    }

    private val nativeLibDir: String
        get() = context.applicationInfo.nativeLibraryDir

    val symlinkDir: File
        get() = File(context.cacheDir, GLIBC_DIR_NAME)

    // Maps original glibc SONAME -> packaged APK jniLibs name
    private val sonameMap = mapOf(
        "libc.so.6"             to "libglibc_c.so",
        "libm.so.6"             to "libglibc_m.so",
        "libpthread.so.0"       to "libglibc_pthread.so",
        "libdl.so.2"            to "libglibc_dl.so",
        "librt.so.1"            to "libglibc_rt.so",
        "libresolv.so.2"        to "libglibc_resolv.so",
        "libnss_files.so.2"     to "libglibc_nss_files.so",
        "libnss_dns.so.2"       to "libglibc_nss_dns.so"
    )

    val glibcRtLibDir: File
        get() = File(context.filesDir, "glibc-rt/lib")

    /**
     * Ensures all SONAME symlinks exist.
     * Staged in both cacheDir/glibc and filesDir/glibc-rt/lib (matching glibc sysroot).
     * Falls back to copying files if the filesystem does not support symlinks.
     */
    fun ensureSymlinks(): Result<String> = synchronized(setupLock) {
        // agyO uses Google's official native Android Bionic binary (libagy_engine.so),
        // so no GNU glibc SONAME symlinks are required.
        Result.success(symlinkDir.absolutePath)
    }

    /**
     * Native Bionic engine uses /system/bin/linker64 directly via PT_INTERP.
     * Returning blank tells ProotRunner to invoke enginePath directly.
     */
    fun getLoaderPath(): String = ""

    fun getLibraryPath(): String = ""

    /**
     * Returns true if an updated engine binary is installed or the baked-in engine binary exists in nativeLibraryDir.
     */
    fun isEngineInstalled(): Boolean {
        if (EngineUpdateManager.getInstance(context).getInstalledUpdatedEngine() != null) {
            return true
        }
        val bundledEngine = File(nativeLibDir, "libagy_engine.so")
        return bundledEngine.exists() && bundledEngine.length() >= 1024 * 1024L && bundledEngine.canRead()
    }

    /**
     * Resolves the installed updated engine binary if available, otherwise falls back to the baked-in engine binary in nativeLibraryDir.
     */
    fun getEnginePath(): String {
        return EngineUpdateManager.getInstance(context).getInstalledUpdatedEngine()?.absolutePath
            ?: File(nativeLibDir, "libagy_engine.so").absolutePath
    }
}
