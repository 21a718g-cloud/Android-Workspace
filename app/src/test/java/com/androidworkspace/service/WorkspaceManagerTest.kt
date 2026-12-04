package com.androidworkspace.service

import android.content.Context
import android.content.ContextWrapper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

/**
 * Unit tests for [WorkspaceManager] covering workspace creation, directory listing,
 * sensitive directory filtering, path traversal & symlink escape defenses, `.git` protection,
 * CRUD operations, structured reading/saving, and recursive search.
 */
class WorkspaceManagerTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private data class TestFixture(
        val filesDir: File,
        val homeDir: File,
        val outsideDir: File,
        val manager: WorkspaceManager
    )

    private fun createFixture(): TestFixture {
        val filesDir = tempFolder.newFolder("app", "files")
        val outsideDir = tempFolder.newFolder("outside")
        val context = object : ContextWrapper(null) {
            override fun getFilesDir(): File = filesDir
            override fun getApplicationContext(): Context = this
        }
        val manager = WorkspaceManager(context)
        return TestFixture(
            filesDir = filesDir,
            homeDir = File(filesDir, "home"),
            outsideDir = outsideDir,
            manager = manager
        )
    }

    @Test
    fun createWorkspaceListFilesChildCountAndSensitiveFilteringAtDefaultHome() = runBlocking {
        val fixture = createFixture()
        val manager = fixture.manager

        val created = manager.createWorkspace("my-app")
        assertEquals("internal_my-app", created.id)
        assertEquals("my-app", created.name)
        assertFalse(created.isDefault)
        assertFalse(created.isExternal)
        assertTrue(File(created.path).isDirectory)

        // Populate Default Home root with normal, hidden, and sensitive entries
        File(fixture.homeDir, "notes.txt").writeText("hello")
        File(fixture.homeDir, ".bashrc").writeText("export PATH")
        File(fixture.homeDir, ".git").mkdirs()

        val projectDir = File(fixture.homeDir, "projectA").apply { mkdirs() }
        File(projectDir, "visible.kt").writeText("fun main() {}")
        File(projectDir, ".hidden").writeText("secret")
        File(projectDir, ".git").mkdirs()
        File(projectDir, ".gemini").mkdirs() // SENSITIVE_APP_SEGMENTS inside child dir
        val outsideTarget = File(fixture.outsideDir, "linked.txt").apply { writeText("outside") }
        Files.createSymbolicLink(File(projectDir, "escape_link.txt").toPath(), outsideTarget.toPath())

        // All SENSITIVE_APP_SEGMENTS and SENSITIVE_HOME_SEGMENTS under Default Home
        val sensitiveAppDirs = listOf(
            ".gemini", ".agents", ".agy_token", ".antigravity_token",
            "shared_prefs", "databases", "glibc-rt", "updates", "alpine"
        )
        val sensitiveHomeDirs = listOf(".config", ".ssh", ".netrc", ".git-credentials")
        for (name in sensitiveAppDirs + sensitiveHomeDirs) {
            File(fixture.homeDir, name).mkdirs()
        }

        // 1. Default Home with showHidden = false
        val homePublic = manager.listFiles(fixture.homeDir.absolutePath, showHidden = false)
        val publicNames = homePublic.map { it.name }
        assertTrue(publicNames.contains("notes.txt"))
        assertTrue(publicNames.contains("projectA"))
        assertTrue(publicNames.contains("workspaces"))
        assertFalse(publicNames.contains(".bashrc"))
        assertFalse(publicNames.contains(".git"))
        for (sensitive in sensitiveAppDirs + sensitiveHomeDirs) {
            assertFalse("Sensitive segment '$sensitive' must be filtered when showHidden=false", publicNames.contains(sensitive))
        }
        val projectPublicItem = homePublic.first { it.name == "projectA" }
        assertEquals(1, projectPublicItem.childCount) // only visible.kt

        // 2. Default Home with showHidden = true
        val homeWithHidden = manager.listFiles(fixture.homeDir.absolutePath, showHidden = true)
        val hiddenNames = homeWithHidden.map { it.name }
        assertTrue(hiddenNames.contains("notes.txt"))
        assertTrue(hiddenNames.contains("projectA"))
        assertTrue(hiddenNames.contains(".bashrc"))
        assertTrue(hiddenNames.contains(".git"))
        for (sensitive in sensitiveAppDirs + sensitiveHomeDirs) {
            assertFalse("Sensitive segment '$sensitive' must STILL be filtered when showHidden=true", hiddenNames.contains(sensitive))
        }
        val projectHiddenItem = homeWithHidden.first { it.name == "projectA" }
        assertEquals(3, projectHiddenItem.childCount) // visible.kt, .hidden, .git (excludes .gemini and symlink)
    }

    @Test
    fun rejectsPathTraversalAndSymlinkEscapesAcrossOperations() = runBlocking {
        val fixture = createFixture()
        val manager = fixture.manager
        val ws = manager.createWorkspace("sandbox")
        val wsDir = File(ws.path)

        val outsideSecret = File(fixture.outsideDir, "secret.txt").apply { writeText("top-secret") }
        val outsideSubdir = File(fixture.outsideDir, "sub").apply { mkdirs() }
        File(outsideSubdir, "inner.txt").writeText("inner-secret")

        val symlinkFile = File(wsDir, "link_file.txt")
        Files.createSymbolicLink(symlinkFile.toPath(), outsideSecret.toPath())

        val symlinkDir = File(wsDir, "link_dir")
        Files.createSymbolicLink(symlinkDir.toPath(), outsideSubdir.toPath())

        // listFiles: traversal & symlink rejection
        assertTrue(manager.listFiles("${ws.path}/../..", workspacePath = ws.path).isEmpty())
        assertTrue(manager.listFiles(symlinkDir.absolutePath, workspacePath = ws.path).isEmpty())
        val listed = manager.listFiles(ws.path, showHidden = true, workspacePath = ws.path)
        assertTrue("Symlinks inside workspace must be omitted from listFiles", listed.isEmpty())

        // createFile: traversal & symlink escape rejection
        assertTrue(manager.createFile(ws.path, "../escape.txt", "x", ws.path).isFailure)
        assertTrue(manager.createFile("${ws.path}/..", "escape.txt", "x", ws.path).isFailure)
        assertTrue(manager.createFile(symlinkDir.absolutePath, "pwn.txt", "x", ws.path).isFailure)
        assertTrue(manager.createFile(ws.path, "link_dir/pwn.txt", "x", ws.path).isFailure)
        assertFalse(File(outsideSubdir, "pwn.txt").exists())

        // createDirectory: traversal & symlink escape rejection
        assertTrue(manager.createDirectory(ws.path, "../escape_dir", ws.path).isFailure)
        assertTrue(manager.createDirectory("${ws.path}/..", "escape_dir", ws.path).isFailure)
        assertTrue(manager.createDirectory(symlinkDir.absolutePath, "pwn_dir", ws.path).isFailure)
        assertTrue(manager.createDirectory(ws.path, "link_dir/pwn_dir", ws.path).isFailure)
        assertFalse(File(outsideSubdir, "pwn_dir").exists())

        // renameEntry: traversal & symlink escape rejection
        File(wsDir, "normal.txt").writeText("ok")
        assertTrue(manager.renameEntry(ws, "../outside_target", "hacked.txt").isFailure)
        assertTrue(manager.renameEntry(ws, "normal.txt", "../hacked.txt").isFailure)
        assertTrue(manager.renameEntry(ws, "link_file.txt", "renamed_link.txt").isFailure)
        assertTrue(manager.renameEntry(ws, "link_dir/inner.txt", "renamed_inner.txt").isFailure)
        assertTrue(outsideSecret.exists())
        assertTrue(File(outsideSubdir, "inner.txt").exists())

        // deleteEntry: traversal & symlink escape rejection
        assertTrue(manager.deleteEntry(ws, "../outside_target").isFailure)
        assertTrue(manager.deleteEntry(ws, "link_file.txt").isFailure)
        assertTrue(manager.deleteEntry(ws, "link_dir/inner.txt").isFailure)
        assertTrue(outsideSecret.exists())
        assertTrue(File(outsideSubdir, "inner.txt").exists())

        // saveFileContent: traversal & symlink escape rejection
        assertTrue(manager.saveFileContent(ws.path, "../secret.txt", "overwritten").isFailure)
        assertTrue(manager.saveFileContent(ws.path, "link_file.txt", "overwritten").isFailure)
        assertTrue(manager.saveFileContent(ws.path, "link_dir/inner.txt", "overwritten").isFailure)
        assertEquals("top-secret", outsideSecret.readText())
        assertEquals("inner-secret", File(outsideSubdir, "inner.txt").readText())
    }

    @Test
    fun protectsGitAndGitChildrenWhileAllowingGitignore() = runBlocking {
        val fixture = createFixture()
        val manager = fixture.manager
        val ws = manager.createWorkspace("git-guard")
        val wsDir = File(ws.path)

        // Exact .git and .git/* must be rejected in createFile, createDirectory, and saveFileContent
        assertTrue(manager.createFile(ws.path, ".git", "ref", ws.path).isFailure)
        assertTrue(manager.createFile(ws.path, ".git/config", "[core]", ws.path).isFailure)
        assertTrue(manager.createFile(ws.path, "nested/.git/hooks/pre-commit", "#!/bin/sh", ws.path).isFailure)

        assertTrue(manager.createDirectory(ws.path, ".git", ws.path).isFailure)
        assertTrue(manager.createDirectory(ws.path, ".git/objects", ws.path).isFailure)

        val realGitDir = File(wsDir, ".git").apply { mkdirs() }
        val realGitHead = File(realGitDir, "HEAD").apply { writeText("ref: refs/heads/main\n") }
        assertTrue(manager.saveFileContent(ws.path, ".git", "bad").isFailure)
        assertTrue(manager.saveFileContent(ws.path, ".git/HEAD", "ref: refs/heads/pwn\n").isFailure)
        assertEquals("ref: refs/heads/main\n", realGitHead.readText())

        // .gitignore must be allowed for createFile and saveFileContent (and .github dir for createDirectory)
        val gitignoreCreate = manager.createFile(ws.path, ".gitignore", "build/\n", ws.path)
        assertTrue(gitignoreCreate.isSuccess)
        val gitignoreSave = manager.saveFileContent(ws.path, ".gitignore", "build/\n*.log\n")
        assertTrue(gitignoreSave.isSuccess)
        assertEquals("build/\n*.log\n", File(wsDir, ".gitignore").readText())

        val githubDirCreate = manager.createDirectory(ws.path, ".github/workflows", ws.path)
        assertTrue(githubDirCreate.isSuccess)
        assertTrue(File(wsDir, ".github/workflows").isDirectory)
    }

    @Test
    fun crudOperationsCaseOnlyRenameAndStructuredReadSave() = runBlocking {
        val fixture = createFixture()
        val manager = fixture.manager
        val ws = manager.createWorkspace("crud-ws")
        val wsDir = File(ws.path)

        // Create directory and file
        val dirRes = manager.createDirectory(ws.path, "src/main", ws.path)
        assertTrue(dirRes.isSuccess)
        assertTrue(File(wsDir, "src/main").isDirectory)

        val fileRes = manager.createFile(ws.path, "src/main/readme.md", "# Initial", ws.path)
        assertTrue(fileRes.isSuccess)
        assertEquals("# Initial", File(wsDir, "src/main/readme.md").readText())

        // Standard rename
        assertTrue(manager.renameEntry(ws, "src/main/readme.md", "notes.md").isSuccess)
        assertFalse(File(wsDir, "src/main/readme.md").exists())
        assertTrue(File(wsDir, "src/main/notes.md").exists())

        // Case-only rename
        assertTrue(manager.renameEntry(ws, "src/main/notes.md", "NOTES.md").isSuccess)
        val mainChildren = File(wsDir, "src/main").listFiles()?.map { it.name }.orEmpty()
        assertTrue(mainChildren.contains("NOTES.md"))
        assertFalse(mainChildren.contains("notes.md"))

        // Structured read & normal save
        val readBefore = manager.readFileContentStructured(
            filePath = File(wsDir, "src/main/NOTES.md").absolutePath,
            workspacePath = ws.path
        )
        assertNull(readBefore.error)
        assertFalse(readBefore.isTruncated)
        assertFalse(readBefore.isBinary)
        assertEquals("# Initial", readBefore.content)

        val saveRes = manager.saveFileContent(ws.path, "src/main/NOTES.md", "# Updated\nLine 2")
        assertTrue(saveRes.isSuccess)
        val savedItem = saveRes.getOrThrow()
        assertEquals("NOTES.md", savedItem.name)
        assertEquals("md", savedItem.extension)
        assertEquals("# Updated\nLine 2".toByteArray(Charsets.UTF_8).size.toLong(), savedItem.sizeBytes)

        val readAfter = manager.readFileContentStructured(
            filePath = File(wsDir, "src/main/NOTES.md").absolutePath,
            workspacePath = ws.path
        )
        assertEquals("# Updated\nLine 2", readAfter.content)

        // Truncated read + oversized save refusal
        val largeFile = File(wsDir, "large.txt").apply {
            writeText("A".repeat(200))
        }
        val truncatedRead = manager.readFileContentStructured(
            filePath = largeFile.absolutePath,
            maxBytes = 64,
            workspacePath = ws.path
        )
        assertNull(truncatedRead.error)
        assertTrue(truncatedRead.isTruncated)
        assertEquals(200L, truncatedRead.totalBytes)
        assertEquals(64, truncatedRead.content.length)

        val oversizedSave = manager.saveFileContent(
            workspacePath = ws.path,
            relativePath = "large.txt",
            content = "truncated-overwrite",
            maxBytes = 64
        )
        assertTrue("Saving over a file larger than maxBytes must be refused", oversizedSave.isFailure)
        assertEquals("A".repeat(200), largeFile.readText())

        // Symlink & .git rejections in readFileContentStructured / saveFileContent
        val outsideTarget = File(fixture.outsideDir, "outside.txt").apply { writeText("external") }
        val symlinkInside = File(wsDir, "sym.txt")
        Files.createSymbolicLink(symlinkInside.toPath(), outsideTarget.toPath())

        val symRead = manager.readFileContentStructured(symlinkInside.absolutePath, workspacePath = ws.path)
        assertNotNull(symRead.error)
        assertTrue(manager.saveFileContent(ws.path, "sym.txt", "bad").isFailure)

        File(wsDir, ".git").mkdirs()
        File(wsDir, ".git/config").writeText("[core]")
        assertTrue(manager.saveFileContent(ws.path, ".git/config", "bad").isFailure)

        // Delete file & directory
        assertTrue(manager.deleteEntry(ws, "large.txt").isSuccess)
        assertFalse(largeFile.exists())
        assertTrue(manager.deleteEntry(ws, "src").isSuccess)
        assertFalse(File(wsDir, "src").exists())
    }

    @Test
    fun searchFilesRecursiveMatchesNestedFilesWhileSkippingGitAndSymlinks() = runBlocking {
        val fixture = createFixture()
        val manager = fixture.manager
        val ws = manager.createWorkspace("search-ws")
        val wsDir = File(ws.path)

        File(wsDir, "src/feature").mkdirs()
        File(wsDir, "src/feature/TargetController.kt").writeText("class TargetController")
        File(wsDir, "docs").mkdirs()
        File(wsDir, "docs/target_guide.md").writeText("# Target")
        File(wsDir, ".gitignore").writeText("*.tmp")

        // .git contents must always be skipped even when showHidden = true
        File(wsDir, ".git/refs").mkdirs()
        File(wsDir, ".git/refs/target_branch").writeText("abc")

        // Excluded build directory must be skipped
        File(wsDir, "build/outputs").mkdirs()
        File(wsDir, "build/outputs/target_apk.txt").writeText("apk")

        // Symlink file and symlink directory pointing outside must be skipped
        val outsideSecretDir = File(fixture.outsideDir, "secret_dir").apply { mkdirs() }
        val outsideTarget = File(outsideSecretDir, "target_secret.txt").apply { writeText("secret") }
        Files.createSymbolicLink(File(wsDir, "target_symlink.txt").toPath(), outsideTarget.toPath())
        Files.createSymbolicLink(File(wsDir, "linked_dir").toPath(), outsideSecretDir.toPath())

        val publicResults = manager.searchFilesRecursive(
            rootPath = ws.path,
            workspacePath = ws.path,
            query = "target",
            showHidden = false
        )
        val publicRelPaths = publicResults.map { it.relativePath }
        assertEquals(
            listOf("docs/target_guide.md", "src/feature/TargetController.kt"),
            publicRelPaths
        )
        assertEquals("docs", publicResults[0].parentRelativePath)
        assertEquals("src/feature", publicResults[1].parentRelativePath)

        // With showHidden = true, hidden files match, but .git and symlinks are still skipped
        val hiddenResults = manager.searchFilesRecursive(
            rootPath = ws.path,
            workspacePath = ws.path,
            query = "git",
            showHidden = true
        )
        assertEquals(listOf(".gitignore"), hiddenResults.map { it.relativePath })
    }
}
