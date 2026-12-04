package com.androidworkspace.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for Chat slash command parsing and routing (AUD-016, AUD-027).
 * Tests ChatSlashCommandParser directly with zero shadow functions.
 */
class ChatSlashCommandTest {

    // -------------------------------------------------------------------------
    // 1. Prompt Interception vs Normal User Messages
    // -------------------------------------------------------------------------

    @Test
    fun testNormalUserPromptsAreNotInterceptedAsSlashCommands() {
        assertFalse("Hello there".trim().startsWith("/"))
        assertFalse("How do I use /bin/sh in Linux?".trim().startsWith("/"))
        assertFalse("Write a python script".trim().startsWith("/"))

        assertNull(ChatSlashCommandParser.parse("Hello there"))
        assertNull(ChatSlashCommandParser.parse("How do I use /bin/sh?"))
        assertNull(ChatSlashCommandParser.parse(""))
        assertNull(ChatSlashCommandParser.parse("   "))
    }

    @Test
    fun testSlashPrefixIsDetectedEvenWithSurroundingWhitespace() {
        val parsed = ChatSlashCommandParser.parse("   /clear   ")
        assertNotNull(parsed)
        assertTrue(parsed is SlashCommand.ClearOrReset)
    }

    // -------------------------------------------------------------------------
    // 2. Individual Slash Commands Parsing & Routing
    // -------------------------------------------------------------------------

    @Test
    fun testClearAndResetCommands() {
        assertEquals(SlashCommand.ClearOrReset, ChatSlashCommandParser.parse("/clear"))
        assertEquals(SlashCommand.ClearOrReset, ChatSlashCommandParser.parse("/reset"))
        assertEquals(SlashCommand.ClearOrReset, ChatSlashCommandParser.parse("/CLEAR"))
        assertEquals(SlashCommand.ClearOrReset, ChatSlashCommandParser.parse("/Reset"))
        assertEquals(SlashCommand.ClearOrReset, ChatSlashCommandParser.parse("  /clear  "))
        assertEquals(SlashCommand.ClearOrReset, ChatSlashCommandParser.parse("  /reset  "))
    }

    @Test
    fun testHelpCommand() {
        assertEquals(SlashCommand.Help, ChatSlashCommandParser.parse("/help"))
        assertEquals(SlashCommand.Help, ChatSlashCommandParser.parse("/HELP"))
        assertEquals(SlashCommand.Help, ChatSlashCommandParser.parse("  /help  "))
    }

    @Test
    fun testStatusCommand() {
        assertEquals(SlashCommand.Status, ChatSlashCommandParser.parse("/status"))
        assertEquals(SlashCommand.Status, ChatSlashCommandParser.parse("/STATUS"))
        assertEquals(SlashCommand.Status, ChatSlashCommandParser.parse(" /status "))
    }

    @Test
    fun testCostCommand() {
        assertEquals(SlashCommand.Cost, ChatSlashCommandParser.parse("/cost"))
        assertEquals(SlashCommand.Cost, ChatSlashCommandParser.parse("/COST"))
        assertEquals(SlashCommand.Cost, ChatSlashCommandParser.parse("  /cost  "))
    }

    @Test
    fun testModelCommandWithAndWithoutArguments() {
        // Without argument
        val emptyModel = ChatSlashCommandParser.parse("/model")
        assertTrue(emptyModel is SlashCommand.Model)
        assertEquals("", (emptyModel as SlashCommand.Model).modelId)

        val emptyModelSpaced = ChatSlashCommandParser.parse("  /model   ")
        assertTrue(emptyModelSpaced is SlashCommand.Model)
        assertEquals("", (emptyModelSpaced as SlashCommand.Model).modelId)

        // With argument
        val specificModel = ChatSlashCommandParser.parse("/model gemini-2.5-pro")
        assertTrue(specificModel is SlashCommand.Model)
        assertEquals("gemini-2.5-pro", (specificModel as SlashCommand.Model).modelId)

        // With extra internal and trailing whitespace
        val spaceModel = ChatSlashCommandParser.parse("/model     claude-3-5-sonnet-20241022   ")
        assertTrue(spaceModel is SlashCommand.Model)
        assertEquals("claude-3-5-sonnet-20241022", (spaceModel as SlashCommand.Model).modelId)
    }

    @Test
    fun testBoostCommand() {
        assertEquals(SlashCommand.Boost, ChatSlashCommandParser.parse("/boost"))
        assertEquals(SlashCommand.Boost, ChatSlashCommandParser.parse("/BOOST"))
        assertEquals(SlashCommand.Boost, ChatSlashCommandParser.parse("  /boost  "))
        assertEquals(SlashCommand.Boost, ChatSlashCommandParser.parse("/boost scan for bugs"))
    }

    @Test
    fun testCompactCommand() {
        assertEquals(SlashCommand.Compact, ChatSlashCommandParser.parse("/compact"))
        assertEquals(SlashCommand.Compact, ChatSlashCommandParser.parse("/COMPACT"))
        assertEquals(SlashCommand.Compact, ChatSlashCommandParser.parse("  /compact  "))
    }

    @Test
    fun testLogoutCommand() {
        assertEquals(SlashCommand.Logout, ChatSlashCommandParser.parse("/logout"))
        assertEquals(SlashCommand.Logout, ChatSlashCommandParser.parse("/LOGOUT"))
        assertEquals(SlashCommand.Logout, ChatSlashCommandParser.parse("  /logout  "))
    }

    @Test
    fun testVoiceCommand() {
        assertEquals(SlashCommand.Voice(""), ChatSlashCommandParser.parse("/voice"))
        assertEquals(SlashCommand.Voice(""), ChatSlashCommandParser.parse("/VOICE"))
        assertEquals(SlashCommand.Voice(""), ChatSlashCommandParser.parse("  /voice  "))
        assertEquals(SlashCommand.Voice("live"), ChatSlashCommandParser.parse("/voice live"))
        assertEquals(SlashCommand.Voice("dictate"), ChatSlashCommandParser.parse("/voice dictate"))
        assertEquals(SlashCommand.Voice("tts on"), ChatSlashCommandParser.parse("/voice tts on"))
        assertEquals(SlashCommand.Voice("tts off"), ChatSlashCommandParser.parse("/voice tts off"))
        assertEquals(SlashCommand.Voice("off"), ChatSlashCommandParser.parse("/voice off"))
    }

    @Test
    fun testLoginCommand() {
        assertEquals(SlashCommand.Login, ChatSlashCommandParser.parse("/login"))
        assertEquals(SlashCommand.Login, ChatSlashCommandParser.parse("/LOGIN"))
        assertEquals(SlashCommand.Login, ChatSlashCommandParser.parse("  /login  "))
    }

    @Test
    fun testAntigravityCommandsParsing() {
        // Teamwork
        val teamwork = ChatSlashCommandParser.parse("/teamwork scan for bugs")
        assertTrue(teamwork is SlashCommand.Teamwork)
        assertEquals("scan for bugs", (teamwork as SlashCommand.Teamwork).task)

        val teamworkEmpty = ChatSlashCommandParser.parse("/teamwork")
        assertTrue(teamworkEmpty is SlashCommand.Teamwork)
        assertEquals("", (teamworkEmpty as SlashCommand.Teamwork).task)

        // Terminal
        val term = ChatSlashCommandParser.parse("/terminal ls -la")
        assertTrue(term is SlashCommand.Terminal)
        assertEquals("ls -la", (term as SlashCommand.Terminal).command)

        val termEmpty = ChatSlashCommandParser.parse("/terminal")
        assertTrue(termEmpty is SlashCommand.Terminal)
        assertEquals("", (termEmpty as SlashCommand.Terminal).command)

        // Goal, Plan, Schedule, Browser
        val goal = ChatSlashCommandParser.parse("/goal release 1.2.1")
        assertTrue(goal is SlashCommand.Goal)
        assertEquals("release 1.2.1", (goal as SlashCommand.Goal).milestone)

        val plan = ChatSlashCommandParser.parse("/plan architecture refactor")
        assertTrue(plan is SlashCommand.Plan)
        assertEquals("architecture refactor", (plan as SlashCommand.Plan).planText)

        val sched = ChatSlashCommandParser.parse("/schedule */5 * * * *")
        assertTrue(sched is SlashCommand.Schedule)
        assertEquals("*/5 * * * *", (sched as SlashCommand.Schedule).scheduleText)

        val browser = ChatSlashCommandParser.parse("/browser kotlinlang.org")
        assertTrue(browser is SlashCommand.Browser)
        assertEquals("kotlinlang.org", (browser as SlashCommand.Browser).query)

        // AGY CLI 1.5.10 extensions: GrillMe, Learn, Workflow, Swarm
        val grill = ChatSlashCommandParser.parse("/grill-me my plan")
        assertTrue(grill is SlashCommand.GrillMe)
        assertEquals("my plan", (grill as SlashCommand.GrillMe).topic)

        val learn = ChatSlashCommandParser.parse("/learn always run unit tests")
        assertTrue(learn is SlashCommand.Learn)
        assertEquals("always run unit tests", (learn as SlashCommand.Learn).lesson)

        val wf = ChatSlashCommandParser.parse("/workflow audit.py")
        assertTrue(wf is SlashCommand.Workflow)
        assertEquals("audit.py", (wf as SlashCommand.Workflow).scriptOrArgs)

        val swarm = ChatSlashCommandParser.parse("/swarm review pull request")
        assertTrue(swarm is SlashCommand.Swarm)
        assertEquals("review pull request", (swarm as SlashCommand.Swarm).task)
    }

    @Test
    fun testUnknownSlashCommandHandledSafely() {
        val unknown1 = ChatSlashCommandParser.parse("/unknownCommand")
        assertTrue(unknown1 is SlashCommand.Unknown)
        assertEquals("/unknowncommand", (unknown1 as SlashCommand.Unknown).commandName)

        val unknown2 = ChatSlashCommandParser.parse("/exit now")
        assertTrue(unknown2 is SlashCommand.Unknown)
        assertEquals("/exit", (unknown2 as SlashCommand.Unknown).commandName)

        val unknown3 = ChatSlashCommandParser.parse("/")
        assertTrue(unknown3 is SlashCommand.Unknown)
        assertEquals("/", (unknown3 as SlashCommand.Unknown).commandName)
    }

    @Test
    fun testThinkingCommandParsing() {
        val empty = ChatSlashCommandParser.parse("/thinking")
        assertTrue(empty is SlashCommand.Thinking)
        assertEquals("", (empty as SlashCommand.Thinking).mode)

        val on = ChatSlashCommandParser.parse("/thinking on")
        assertTrue(on is SlashCommand.Thinking)
        assertEquals("on", (on as SlashCommand.Thinking).mode)

        val off = ChatSlashCommandParser.parse("/thinking   off  ")
        assertTrue(off is SlashCommand.Thinking)
        assertEquals("off", (off as SlashCommand.Thinking).mode)
    }

    @Test
    fun testBtwCommand() {
        val empty = ChatSlashCommandParser.parse("/btw")
        assertTrue(empty is SlashCommand.Btw)
        assertEquals("", (empty as SlashCommand.Btw).question)

        val withQuestion = ChatSlashCommandParser.parse("/btw what is this?")
        assertTrue(withQuestion is SlashCommand.Btw)
        assertEquals("what is this?", (withQuestion as SlashCommand.Btw).question)
    }

    @Test
    fun testContextCommand() {
        assertEquals(SlashCommand.Context, ChatSlashCommandParser.parse("/context"))
        assertEquals(SlashCommand.Context, ChatSlashCommandParser.parse("/CONTEXT"))
        assertEquals(SlashCommand.Context, ChatSlashCommandParser.parse("  /context  "))
    }

    @Test
    fun testUsageCommand() {
        assertEquals(SlashCommand.Usage, ChatSlashCommandParser.parse("/usage"))
        assertEquals(SlashCommand.Usage, ChatSlashCommandParser.parse("/USAGE"))
        assertEquals(SlashCommand.Usage, ChatSlashCommandParser.parse("  /usage  "))
    }

    @Test
    fun testPluginCommandParsing() {
        val simple = ChatSlashCommandParser.parse("/plugin:cmd")
        assertTrue(simple is SlashCommand.PluginCommand)
        assertEquals(
            SlashCommand.PluginCommand(
                pluginName = "plugin",
                commandName = "cmd",
                args = "",
                rawCommand = "/plugin:cmd"
            ),
            simple
        )

        val withArgs = ChatSlashCommandParser.parse("  /plugin:cmd some args  ")
        assertTrue(withArgs is SlashCommand.PluginCommand)
        assertEquals(
            SlashCommand.PluginCommand(
                pluginName = "plugin",
                commandName = "cmd",
                args = "some args",
                rawCommand = "/plugin:cmd"
            ),
            withArgs
        )

        val mixedCase = ChatSlashCommandParser.parse("/My-Plugin_1:Do_Cmd-2 arg1 arg2")
        assertEquals(
            SlashCommand.PluginCommand(
                pluginName = "My-Plugin_1",
                commandName = "Do_Cmd-2",
                args = "arg1 arg2",
                rawCommand = "/My-Plugin_1:Do_Cmd-2"
            ),
            mixedCase
        )
    }

    @Test
    fun testMalformedPluginCommandsFallBackToUnknown() {
        val missingPlugin = ChatSlashCommandParser.parse("/:foo")
        assertTrue(missingPlugin is SlashCommand.Unknown)
        assertEquals("/:foo", (missingPlugin as SlashCommand.Unknown).commandName)

        val missingCmd = ChatSlashCommandParser.parse("/foo:")
        assertTrue(missingCmd is SlashCommand.Unknown)
        assertEquals("/foo:", (missingCmd as SlashCommand.Unknown).commandName)

        val extraSlash = ChatSlashCommandParser.parse("/a/b:c")
        assertTrue(extraSlash is SlashCommand.Unknown)
        assertEquals("/a/b:c", (extraSlash as SlashCommand.Unknown).commandName)

        val urlLike = ChatSlashCommandParser.parse("/https://example.com")
        assertTrue(urlLike is SlashCommand.Unknown)
        assertEquals("/https://example.com", (urlLike as SlashCommand.Unknown).commandName)
    }
}
