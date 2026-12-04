package com.androidworkspace.runtime

import android.os.Build
import java.io.File

/**
 * Diagnostic data regarding kernel, hardware architecture, VA space, and LSE support.
 */
data class DiagnosticsInfo(
    val primaryAbi: String,
    val kernelRelease: String,
    val vaBits: Int,
    val hasLseAtomics: Boolean,
    val androidSdk: Int,
    val cpuFeatures: String,
    val isSupported: Boolean,
    val unsupportedReason: String? = null,
    val isProotAvailable: Boolean = false,
    val isAlpineInstalled: Boolean = false
)

object DiagnosticsCollector {

    fun collect(context: android.content.Context? = null): DiagnosticsInfo {
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"
        val kernel = System.getProperty("os.version") ?: "unknown"
        val vaBits = detectVirtualAddressBits()
        val hasLse = detectLseAtomics()
        val sdk = Build.VERSION.SDK_INT
        val cpuFeatures = readCpuFeatures()
        val prootAvailable = context?.let { ProotRunner.getProotBinary(it).exists() } ?: false
        val alpineInstalled = context?.let { AlpineManager.getInstance(it).isInstalled() } ?: false

        val (supported, reason) = when {
            abi != "arm64-v8a" -> false to "Architecture is '$abi'. Antigravity CLI requires 64-bit ARM (arm64-v8a)."
            !hasLse -> false to "CPU lacks LSE atomics in /proc/cpuinfo. Requires hardware atomics support."
            sdk < 29 -> false to "Android 10+ (API 29+) is required for native library execution."
            else -> true to null
        }

        return DiagnosticsInfo(
            primaryAbi = abi,
            kernelRelease = kernel,
            vaBits = vaBits,
            hasLseAtomics = hasLse,
            androidSdk = sdk,
            cpuFeatures = cpuFeatures,
            isSupported = supported,
            unsupportedReason = reason,
            isProotAvailable = prootAvailable,
            isAlpineInstalled = alpineInstalled
        )
    }

    /**
     * Inspects /proc/self/maps to determine the virtual address width in bits.
     */
    private fun detectVirtualAddressBits(): Int {
        return try {
            val mapsFile = File("/proc/self/maps")
            if (!mapsFile.exists()) return 39

            var maxAddress = 0L
            mapsFile.forEachLine { line ->
                val endAddrStr = line.substringBefore(" ").substringAfter("-")
                try {
                    val addr = java.lang.Long.parseUnsignedLong(endAddrStr, 16)
                    if (addr > maxAddress) {
                        maxAddress = addr
                    }
                } catch (_: Exception) {}
            }

            if (maxAddress > 0L) {
                java.lang.Long.SIZE - java.lang.Long.numberOfLeadingZeros(maxAddress)
            } else {
                39
            }
        } catch (_: Exception) {
            39
        }
    }

    /**
     * Checks /proc/cpuinfo for the 'atomics' feature (ARMv8.1 Large System Extensions).
     */
    private fun detectLseAtomics(): Boolean {
        return try {
            val cpuinfo = File("/proc/cpuinfo")
            if (cpuinfo.exists()) {
                cpuinfo.readText().contains("atomics")
            } else {
                true // Fallback assumption on modern ARMv8.2+
            }
        } catch (_: Exception) {
            true
        }
    }

    private fun readCpuFeatures(): String {
        return try {
            File("/proc/cpuinfo").readLines()
                .firstOrNull { it.startsWith("Features") }
                ?.substringAfter(":")?.trim()
                ?: "unknown"
        } catch (_: Exception) {
            "unknown"
        }
    }
}
