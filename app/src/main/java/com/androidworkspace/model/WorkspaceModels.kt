package com.androidworkspace.model

/**
 * Metadata representation of a historical conversation session stored on disk.
 */
data class ConversationItem(
    val id: String,
    val title: String,
    val lastModified: Long,
    val relativeTime: String,
    val turnCount: Int,
    val firstUserPrompt: String,
    val transcriptPath: String
)

/**
 * Represents an active or saved project workspace directory.
 */
data class WorkspaceFolder(
    val id: String,
    val name: String,
    val path: String,
    val isDefault: Boolean = false,
    val isExternal: Boolean = false,
    val uriString: String? = null,
    val fileCount: Int = 0,
    val exists: Boolean = true,
    val lastAccessed: Long = System.currentTimeMillis()
)

/**
 * Represents a file or folder inside a workspace for in-app browsing & preview.
 */
data class WorkspaceFileItem(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long = 0,
    val lastModified: Long = 0,
    val extension: String = "",
    val childCount: Int? = null
)

/**
 * Structured result from reading a workspace file for preview/editing.
 */
data class FileContentResult(
    val content: String,
    val isTruncated: Boolean = false,
    val totalBytes: Long = 0L,
    val isBinary: Boolean = false,
    val error: String? = null
)

/**
 * Flattened node in the IDE-style expandable workspace file tree.
 */
data class WorkspaceTreeNode(
    val item: WorkspaceFileItem,
    val relativePath: String,
    val depth: Int,
    val isExpanded: Boolean = false,
    val isLoading: Boolean = false
)

/**
 * Result entry from recursive workspace file search.
 */
data class WorkspaceSearchResult(
    val item: WorkspaceFileItem,
    val relativePath: String,
    val parentRelativePath: String
)

/**
 * Model selection option available in settings.
 */
data class ModelOption(
    val id: String,
    val displayName: String,
    val description: String,
    val defaultEffort: String = "high"
)
