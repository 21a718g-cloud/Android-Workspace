package com.androidworkspace.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EcosystemManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // =========================================================================
    // 1. CLI Name & Flag-Injection Validation
    // =========================================================================

    @Test
    fun testIsValidEcosystemName_validAndInvalidCases() {
        assertTrue(isValidEcosystemName("filesystem"))
        assertTrue(isValidEcosystemName("my-plugin@marketplace"))
        assertTrue(isValidEcosystemName("github_mcp"))

        assertFalse(isValidEcosystemName(""))
        assertFalse(isValidEcosystemName("   "))
        assertFalse(isValidEcosystemName("--help"))
        assertFalse(isValidEcosystemName("-e"))
        assertFalse(isValidEcosystemName("foo bar"))
        assertFalse(isValidEcosystemName("foo\u0000bar"))
    }

    // =========================================================================
    // 2. OAuth URL Validation
    // =========================================================================

    @Test
    fun testIsSafeOAuthUrl_allowsHttpsAndLoopbackOnly() {
        assertTrue(isSafeOAuthUrl("https://mcp.example.com/oauth"))
        assertTrue(isSafeOAuthUrl("http://localhost:8080/mcp"))
        assertTrue(isSafeOAuthUrl("http://127.0.0.1:3000/callback"))

        assertFalse(isSafeOAuthUrl("http://example.com/mcp"))
        assertFalse(isSafeOAuthUrl("javascript:alert(1)"))
        assertFalse(isSafeOAuthUrl("file:///etc/passwd"))
        assertFalse(isSafeOAuthUrl(""))
        assertFalse(isSafeOAuthUrl("not a url"))
    }

    // =========================================================================
    // 3. MCP List Output Parsing
    // =========================================================================

    @Test
    fun testParseMcpListOutput_emptyAndNoServers() {
        assertTrue(parseMcpListOutput("").isEmpty())
        assertTrue(parseMcpListOutput("No MCP servers configured.").isEmpty())
    }

    @Test
    fun testParseMcpListOutput_textLines() {
        val output = """
            Configured MCP servers:
            ✓ fs: npx -y @modelcontextprotocol/server-filesystem /work
            ✗ api: https://api.example.com/mcp (http) [disabled]
        """.trimIndent()

        val parsed = parseMcpListOutput(output)
        assertEquals(2, parsed.size)

        assertEquals("fs", parsed[0].name)
        assertEquals("stdio", parsed[0].transport)
        assertTrue(parsed[0].enabled)

        assertEquals("api", parsed[1].name)
        assertEquals("http", parsed[1].transport)
        assertEquals("https://api.example.com/mcp", parsed[1].target)
        assertFalse(parsed[1].enabled)
    }

    @Test
    fun testParseMcpListOutput_jsonArray() {
        val json = """
            [
              {"name": "gh", "type": "stdio", "command": "docker run ghcr.io/github/mcp", "enabled": true},
              {"name": "remote", "url": "https://remote.dev/mcp", "disabled": true}
            ]
        """.trimIndent()

        val parsed = parseMcpListOutput(json)
        assertEquals(2, parsed.size)
        assertEquals("gh", parsed[0].name)
        assertEquals("stdio", parsed[0].transport)
        assertTrue(parsed[0].enabled)

        assertEquals("remote", parsed[1].name)
        assertEquals("http", parsed[1].transport)
        assertEquals("https://remote.dev/mcp", parsed[1].target)
        assertFalse(parsed[1].enabled)
    }

    // =========================================================================
    // 4. Plugin List JSON Parsing
    // =========================================================================

    @Test
    fun testParsePluginListJson_validAndMalformed() {
        assertTrue(parsePluginListJson("").isEmpty())
        assertTrue(parsePluginListJson("[]").isEmpty())
        assertTrue(parsePluginListJson("{not-json").isEmpty())

        val json = """
            [
              {
                "name": "android-tools",
                "marketplace": "official",
                "version": "1.2.0",
                "description": "Android helpers",
                "enabled": true
              },
              {
                "name": "legacy-lint",
                "source": "community",
                "disabled": true
              }
            ]
        """.trimIndent()

        val plugins = parsePluginListJson(json)
        assertEquals(2, plugins.size)
        assertEquals("android-tools", plugins[0].name)
        assertEquals("official", plugins[0].marketplace)
        assertEquals("1.2.0", plugins[0].version)
        assertTrue(plugins[0].enabled)

        assertEquals("legacy-lint", plugins[1].name)
        assertEquals("community", plugins[1].marketplace)
        assertFalse(plugins[1].enabled)
    }

    // =========================================================================
    // 5. hooks.json Validation
    // =========================================================================

    @Test
    fun testValidateHooksJson() {
        assertNull(validateHooksJson("""{"hooks": {}}"""))
        assertNull(validateHooksJson("""[{"event": "PreToolUse"}]"""))

        assertNotNull(validateHooksJson(""))
        assertNotNull(validateHooksJson("   "))
        assertNotNull(validateHooksJson("not json"))
        assertNotNull(validateHooksJson("""{"hooks": """))
    }

    // =========================================================================
    // 6. Path-Traversal Protection
    // =========================================================================

    @Test
    fun testResolveSafeChildFile_preventsTraversal() {
        val baseDir = tempFolder.newFolder("rules")

        val safe = resolveSafeChildFile(baseDir, "my-rule.md")
        assertNotNull(safe)
        assertTrue(safe!!.canonicalPath.startsWith(baseDir.canonicalPath + File.separator))

        assertNull(resolveSafeChildFile(baseDir, ""))
        assertNull(resolveSafeChildFile(baseDir, "   "))
        assertNull(resolveSafeChildFile(baseDir, "../secret.md"))
        assertNull(resolveSafeChildFile(baseDir, "sub/file.md"))
        assertNull(resolveSafeChildFile(baseDir, "sub\\file.md"))
        assertNull(resolveSafeChildFile(baseDir, "bad\u0000.md"))
    }
}
