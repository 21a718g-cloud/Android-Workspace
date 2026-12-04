package com.androidworkspace.service

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Utility functions for resolving Storage Access Framework (SAF) tree URIs
 * into concrete POSIX filesystem paths for native Linux binaries and checking
 * Android All Files Access permissions.
 */
object SafUriUtils {

    private const val TAG = "SafUriUtils"
    private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
    private const val DOWNLOADS_AUTHORITY = "com.android.providers.downloads.documents"

    sealed interface TreeUriResolution {
        data class Resolved(val path: String) : TreeUriResolution
        data class Unsupported(val message: String) : TreeUriResolution
    }

    /**
     * Checks whether the app has full external storage read/write permission (MANAGE_EXTERNAL_STORAGE).
     */
    fun hasAllFilesAccess(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
    }

    /**
     * Opens system Settings page allowing the user to grant All Files Access to AgyConsole.
     */
    fun openAllFilesAccessSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to launch package-specific storage settings, falling back: ${e.message}")
                try {
                    val fallbackIntent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(fallbackIntent)
                } catch (e2: Exception) {
                    Log.e(TAG, "Cannot launch storage settings: ${e2.message}")
                }
            }
        }
    }

    /**
     * Converts a SAF tree URI (e.g. content://com.android.externalstorage.documents/tree/primary%3AProjects%2FMyApp)
     * into a standard POSIX filesystem path (e.g. /storage/emulated/0/Projects/MyApp).
     */
    fun getPathFromTreeUri(context: Context, treeUri: Uri): String? {
        return (resolveTreeUri(context, treeUri) as? TreeUriResolution.Resolved)?.path
    }

    /**
     * Resolves a SAF tree URI and returns either a canonical POSIX path or a user-facing
     * diagnostic message when the provider uses virtual IDs (e.g. `msf:`/`msd:`).
     */
    fun resolveTreeUri(context: Context, treeUri: Uri): TreeUriResolution {
        try {
            val authority = treeUri.authority
            if (authority != EXTERNAL_STORAGE_AUTHORITY && authority != DOWNLOADS_AUTHORITY) {
                Log.w(TAG, "Unsupported non-local SAF authority: $authority for URI: $treeUri")
                return TreeUriResolution.Unsupported("Could not resolve storage folder path from unsupported provider.")
            }

            val docId = extractTreeDocId(treeUri)
            if (docId.isNullOrBlank()) {
                Log.w(TAG, "Could not extract document ID from tree URI: $treeUri")
                return TreeUriResolution.Unsupported("Could not resolve storage folder path.")
            }

            if (authority == DOWNLOADS_AUTHORITY) {
                return resolveDownloadsDocId(context, docId)
            }

            val colonIndex = docId.indexOf(':')
            if (colonIndex == -1) {
                Log.w(TAG, "No colon separator found in docId: $docId")
                return TreeUriResolution.Unsupported("Could not resolve storage folder path.")
            }

            val type = docId.substring(0, colonIndex)
            val rawSubPath = docId.substring(colonIndex + 1)

            if (type.equals("msf", ignoreCase = true) || type.equals("msd", ignoreCase = true)) {
                Log.w(TAG, "Virtual MediaStore SAF ID is not a POSIX path: $docId")
                return TreeUriResolution.Unsupported(
                    "Android's Media/Downloads provider uses a virtual ID (${type.lowercase()}:) with no filesystem path. Open the folder picker menu and select Internal Storage directly."
                )
            }

            if (type.isBlank() ||
                type.equals("raw", ignoreCase = true) ||
                type.contains('/') ||
                hasUnsafeSegments(type) ||
                hasUnsafeSegments(rawSubPath)
            ) {
                Log.w(TAG, "Rejected unsupported or unsafe SAF document ID: $docId")
                return TreeUriResolution.Unsupported("Could not resolve storage folder path.")
            }

            val subPath = rawSubPath.split('/')
                .filter { it.isNotEmpty() }
                .joinToString("/")

            val resolvedPath = when {
                type.equals("primary", ignoreCase = true) -> {
                    resolveSubPathSafely(Environment.getExternalStorageDirectory(), subPath)
                }
                type.equals("home", ignoreCase = true) -> {
                    resolveSubPathSafely(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
                        subPath
                    )
                }
                else -> {
                    // Secondary SD Card or USB volume: /storage/XXXX-XXXX/subPath
                    val directVolumeRoot = File("/storage/$type")
                    if (directVolumeRoot.exists()) {
                        resolveSubPathSafely(directVolumeRoot, subPath)
                    } else {
                        var matchedPath: String? = null
                        val externalDirs = context.getExternalFilesDirs(null) ?: emptyArray()
                        for (dir in externalDirs) {
                            if (dir != null) {
                                val abs = dir.absolutePath
                                val marker = "/$type/"
                                val idx = abs.indexOf(marker)
                                if (idx != -1) {
                                    val root = abs.substring(0, idx + 1 + type.length)
                                    matchedPath = resolveSubPathSafely(File(root), subPath)
                                    if (matchedPath != null) break
                                }
                            }
                        }
                        matchedPath ?: resolveSubPathSafely(directVolumeRoot, subPath)
                    }
                }
            }
            return if (resolvedPath != null) {
                TreeUriResolution.Resolved(resolvedPath)
            } else {
                TreeUriResolution.Unsupported("Could not resolve storage folder path.")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed resolving path from tree URI $treeUri: ${e.message}", e)
            return TreeUriResolution.Unsupported("Could not resolve storage folder path.")
        }
    }

    private fun resolveSubPathSafely(baseDir: File?, subPath: String): String? {
        if (baseDir == null) return null
        val canonicalBase = runCatching { baseDir.canonicalFile }.getOrNull() ?: return null
        val target = if (subPath.isEmpty()) canonicalBase else File(canonicalBase, subPath)
        val canonicalTarget = runCatching { target.canonicalFile }.getOrNull() ?: return null
        if (!canonicalTarget.toPath().startsWith(canonicalBase.toPath())) {
            Log.w(TAG, "Rejected tree URI path escaping base $canonicalBase: $canonicalTarget")
            return null
        }
        return canonicalTarget.absolutePath
    }

    private fun extractTreeDocId(treeUri: Uri): String? {
        // DocumentsContract methods already return decoded document IDs; do NOT run URLDecoder on them
        // so literal '+' characters in folder names (e.g. "C++_Project") are preserved.
        val contractDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: runCatching { DocumentsContract.getDocumentId(treeUri) }.getOrNull()
                ?.takeIf { it.isNotBlank() }
        if (contractDocId != null) {
            return contractDocId
        }

        // Fallback: prefer encodedPath with RFC-3986 percent-decoding (preserving literal '+').
        val encodedPath = treeUri.encodedPath
        if (!encodedPath.isNullOrBlank()) {
            val treeIdx = encodedPath.indexOf("/tree/")
            if (treeIdx != -1) {
                val afterTree = encodedPath.substring(treeIdx + 6)
                val endIdx = afterTree.indexOf('/')
                val rawSegment = if (endIdx != -1) afterTree.substring(0, endIdx) else afterTree
                if (rawSegment.isNotBlank()) {
                    return decodeUriComponent(rawSegment)
                }
            }
        }

        // Final fallback when only Uri.path (already decoded) is available.
        val path = treeUri.path ?: return null
        val treeIdx = path.indexOf("/tree/")
        if (treeIdx != -1) {
            val afterTree = path.substring(treeIdx + 6)
            val docMarkerIdx = afterTree.indexOf("/document/")
            val docId = if (docMarkerIdx != -1) afterTree.substring(0, docMarkerIdx) else afterTree
            return docId.takeIf { it.isNotBlank() }
        }
        return null
    }

    private fun resolveDownloadsDocId(context: Context, docId: String): TreeUriResolution {
        if (docId.startsWith("msf:", ignoreCase = true) || docId.startsWith("msd:", ignoreCase = true)) {
            val prefix = docId.substringBefore(':').lowercase()
            Log.w(TAG, "Cannot resolve MediaStore Downloads ID to POSIX path: $docId")
            return TreeUriResolution.Unsupported(
                "Android's Downloads provider returned a virtual ID ($prefix:) with no filesystem path. Open the folder picker menu and select Internal Storage -> Download directly."
            )
        }
        if (docId.equals("downloads", ignoreCase = true)) {
            val downloadsDir = runCatching {
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)?.canonicalFile?.absolutePath
            }.getOrNull()
            return if (downloadsDir != null) {
                TreeUriResolution.Resolved(downloadsDir)
            } else {
                TreeUriResolution.Unsupported("Could not resolve public Downloads folder.")
            }
        }
        if (docId.startsWith("raw:", ignoreCase = true)) {
            val rawPath = docId.substring(4)
            if (!rawPath.startsWith("/") || hasUnsafeSegments(rawPath)) {
                Log.w(TAG, "Rejected unsafe raw Downloads path: $rawPath")
                return TreeUriResolution.Unsupported("Could not resolve storage folder path.")
            }
            val canonicalRawFile = runCatching { File(rawPath).canonicalFile }.getOrNull()
                ?: return TreeUriResolution.Unsupported("Could not resolve storage folder path.")
            val canonicalRawPath = canonicalRawFile.toPath()

            val appDataRootPath = runCatching { context.filesDir?.parentFile?.canonicalFile?.toPath() }.getOrNull()
            val appExternalRootPath = runCatching {
                context.getExternalFilesDir(null)?.parentFile?.canonicalFile?.toPath()
            }.getOrNull()
            if ((appDataRootPath != null && canonicalRawPath.startsWith(appDataRootPath)) ||
                (appExternalRootPath != null && canonicalRawPath.startsWith(appExternalRootPath))
            ) {
                Log.w(TAG, "Rejected app-private raw Downloads path: $canonicalRawFile")
                return TreeUriResolution.Unsupported("Cannot use app-private storage as an external workspace.")
            }

            val downloadsRootPath = runCatching {
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    ?.canonicalFile?.toPath()
            }.getOrNull()
            val externalStorageRootPath = runCatching {
                Environment.getExternalStorageDirectory()?.canonicalFile?.toPath()
            }.getOrNull()
            val isWithinPublicRoot = (downloadsRootPath != null && canonicalRawPath.startsWith(downloadsRootPath)) ||
                (externalStorageRootPath != null && canonicalRawPath.startsWith(externalStorageRootPath))
            if (!isWithinPublicRoot) {
                Log.w(TAG, "Rejected raw Downloads path outside public external storage: $canonicalRawFile")
                return TreeUriResolution.Unsupported("Could not resolve storage folder path outside public storage.")
            }
            return TreeUriResolution.Resolved(canonicalRawFile.absolutePath)
        }
        Log.w(TAG, "Unsupported Downloads document ID: $docId")
        return TreeUriResolution.Unsupported("Could not resolve storage folder path.")
    }

    private fun hasUnsafeSegments(path: String): Boolean {
        if (path.contains('\u0000') || path.contains('\\')) return true
        return path.split('/').any { segment -> segment == ".." || segment == "." }
    }

    /**
     * Percent-decodes UTF-8 %XX sequences without treating '+' as a space.
     */
    private fun decodeUriComponent(encoded: String): String {
        if (!encoded.contains('%')) return encoded
        val out = ByteArrayOutputStream(encoded.length)
        var i = 0
        while (i < encoded.length) {
            val ch = encoded[i]
            if (ch == '%' && i + 2 < encoded.length) {
                val hi = Character.digit(encoded[i + 1], 16)
                val lo = Character.digit(encoded[i + 2], 16)
                if (hi != -1 && lo != -1) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            val utf8 = ch.toString().toByteArray(Charsets.UTF_8)
            out.write(utf8, 0, utf8.size)
            i++
        }
        return out.toString(Charsets.UTF_8.name())
    }
}
