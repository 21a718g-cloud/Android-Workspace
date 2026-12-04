package com.androidworkspace.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Unit tests verifying deployment and integrity of the automated Progress Narration rule
 * in EnvironmentBootstrapper.
 */
class EnvironmentBootstrapperTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun testWriteRuleToDirectoryCreatesSingleCanonicalAgentsRulesWithoutDuplication() {
        val rootDir = tempFolder.newFolder("mock_workspace")
        val success = EnvironmentBootstrapper.writeRuleToDirectory(rootDir)
        assertTrue("writeRuleToDirectory should return true on success", success)

        val agentsRuleFile = File(rootDir, EnvironmentBootstrapper.AGENTS_RULE_PATH)
        assertTrue(".agents/rules file must exist at ${agentsRuleFile.path}", agentsRuleFile.exists())
        assertEquals(EnvironmentBootstrapper.PROGRESS_NARRATION_RULE, agentsRuleFile.readText())

        val agentsAlpineRuleFile = File(rootDir, EnvironmentBootstrapper.AGENTS_ALPINE_ENV_RULE_PATH)
        assertTrue(".agents/rules alpine file must exist at ${agentsAlpineRuleFile.path}", agentsAlpineRuleFile.exists())
        assertEquals(EnvironmentBootstrapper.ALPINE_ENVIRONMENT_RULE, agentsAlpineRuleFile.readText())

        // Must NOT create duplicate copies in GEMINI.md, AGENTS.md, or .gemini/rules/
        assertFalse("GEMINI.md must not be created as a duplicate", File(rootDir, EnvironmentBootstrapper.GEMINI_MD_FILE).exists())
        assertFalse("AGENTS.md must not be created as a duplicate", File(rootDir, EnvironmentBootstrapper.AGENTS_MD_FILE).exists())
        assertFalse("Legacy .gemini/rules/progress-narration.md must not be created", File(rootDir, EnvironmentBootstrapper.PROGRESS_NARRATION_RULE_PATH).exists())
        assertFalse("Legacy .gemini/rules/alpine-environment.md must not be created", File(rootDir, EnvironmentBootstrapper.ALPINE_ENV_RULE_PATH).exists())
    }

    @Test
    fun testExistingCustomGeminiMdIsPreservedWithoutAppendingDuplicates() {
        val rootDir = tempFolder.newFolder("mock_custom_workspace")
        val existingGeminiMd = File(rootDir, EnvironmentBootstrapper.GEMINI_MD_FILE)
        val customText = "# Custom Project Instructions\n\nDo not delete this text.\n"
        existingGeminiMd.writeText(customText)

        val success = EnvironmentBootstrapper.writeRuleToDirectory(rootDir)
        assertTrue(success)

        assertEquals("Custom GEMINI.md must remain untouched", customText, existingGeminiMd.readText())
    }

    @Test
    fun testRuleContentEnforcesProgressNarrationDirectives() {
        val content = EnvironmentBootstrapper.PROGRESS_NARRATION_RULE

        // Must specify always_on rule behavior
        assertTrue("Rule must declare trigger: always_on", content.contains("trigger: always_on"))

        // Must require mandatory visible progress updates before tool calls
        assertTrue("Rule must instruct mandatory pre-tool visible update",
            content.contains("Mandatory Pre-Tool Visible Update", ignoreCase = true))

        // Must demand 1-sentence concise updates (Claude-style)
        assertTrue("Rule must enforce 1-sentence length",
            content.contains("1 concise sentence", ignoreCase = true))

        // Must forbid silent execution without visible text
        assertTrue("Rule must forbid silent execution without preceding visible text",
            content.contains("Never execute tools silently without preceding visible text", ignoreCase = true))

        // Must instruct present continuous tense
        assertTrue("Rule must instruct present continuous tense",
            content.contains("present continuous", ignoreCase = true))

        // Must forbid leaking chain-of-thought tokens
        assertTrue("Rule must forbid chain-of-thought leakage",
            content.contains("chain-of-thought", ignoreCase = true))
    }

    @Test
    fun testWriteRuleIdempotencyAndOverwriteDetection() {
        val rootDir = tempFolder.newFolder("mock_home")
        val ruleFile = File(rootDir, EnvironmentBootstrapper.AGENTS_RULE_PATH)

        // Initial deployment
        assertTrue(EnvironmentBootstrapper.writeRuleToDirectory(rootDir))
        assertTrue(ruleFile.exists())

        // Calling again with matching content succeeds idempotently
        assertTrue(EnvironmentBootstrapper.writeRuleToDirectory(rootDir))
        assertEquals(EnvironmentBootstrapper.PROGRESS_NARRATION_RULE, ruleFile.readText())

        // If rule was modified or corrupted, re-deployment restores expected content
        ruleFile.writeText("Corrupted or stale content")
        assertEquals("Corrupted or stale content", ruleFile.readText())

        assertTrue(EnvironmentBootstrapper.writeRuleToDirectory(rootDir))
        assertEquals(EnvironmentBootstrapper.PROGRESS_NARRATION_RULE, ruleFile.readText())
    }

    @Test
    fun testLegacyAutoGeneratedDuplicatesAreCleanedUp() {
        val rule = EnvironmentBootstrapper.ALPINE_ENVIRONMENT_RULE
        assertTrue("Alpine rule must declare trigger: always_on", rule.contains("trigger: always_on"))
        assertTrue("Alpine rule must reference apk add", rule.contains("apk add <package>"))
        assertTrue("Alpine rule must reference /sbin/apk", rule.contains("/sbin/apk"))
        assertTrue("Alpine rule must forbid pkg, apt, apt-get", rule.contains("Do not use `pkg`, `apt`, or `apt-get`."))

        val rootDir = tempFolder.newFolder("mock_upgrade_workspace")
        val oldGeminiMd = File(rootDir, EnvironmentBootstrapper.GEMINI_MD_FILE)
        val oldAgentsMd = File(rootDir, EnvironmentBootstrapper.AGENTS_MD_FILE)
        val oldLegacyRule = File(rootDir, EnvironmentBootstrapper.PROGRESS_NARRATION_RULE_PATH)
        oldGeminiMd.writeText(EnvironmentBootstrapper.PROGRESS_NARRATION_BODY)
        oldAgentsMd.writeText(EnvironmentBootstrapper.PROGRESS_NARRATION_BODY)
        oldLegacyRule.parentFile?.mkdirs()
        oldLegacyRule.writeText(EnvironmentBootstrapper.PROGRESS_NARRATION_RULE)

        assertTrue(EnvironmentBootstrapper.writeRuleToDirectory(rootDir))
        assertFalse("Auto-generated duplicate GEMINI.md should be removed", oldGeminiMd.exists())
        assertFalse("Auto-generated duplicate AGENTS.md should be removed", oldAgentsMd.exists())
        assertFalse("Auto-generated legacy .gemini/rules/progress-narration.md should be removed", oldLegacyRule.exists())
        assertTrue("Canonical .agents/rules/progress-narration.md must remain", File(rootDir, EnvironmentBootstrapper.AGENTS_RULE_PATH).exists())
        assertTrue("Canonical .agents/rules/alpine-environment.md must remain", File(rootDir, EnvironmentBootstrapper.AGENTS_ALPINE_ENV_RULE_PATH).exists())
    }
}
