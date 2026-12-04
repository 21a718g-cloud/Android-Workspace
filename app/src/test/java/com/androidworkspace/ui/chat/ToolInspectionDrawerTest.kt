package com.androidworkspace.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolInspectionDrawerTest {

    @Test
    fun testExtractEditDiff_validEditFile() {
        val paramsJson = """
            {
                "Path": "/app/src/main/MainActivity.kt",
                "Target": "val x = 1\nval y = 2",
                "Replacement": "val x = 10\nval y = 20"
            }
        """.trimIndent()

        val diff = extractEditDiff("edit_file", paramsJson)
        assertNotNull(diff)
        assertEquals("/app/src/main/MainActivity.kt", diff!!.path)
        assertEquals(2, diff.targetLines.size)
        assertEquals("val x = 1", diff.targetLines[0])
        assertEquals("val y = 2", diff.targetLines[1])
        assertEquals(2, diff.replacementLines.size)
        assertEquals("val x = 10", diff.replacementLines[0])
        assertEquals("val y = 20", diff.replacementLines[1])
    }

    @Test
    fun testExtractEditDiff_nonEditTool_returnsNull() {
        val paramsJson = """{"Path": "/app/test.txt", "Target": "old", "Replacement": "new"}"""
        val diff = extractEditDiff("read_file", paramsJson)
        assertNull(diff)
    }

    @Test
    fun testExtractEditDiff_malformedJson_returnsNullGracefully() {
        val diff = extractEditDiff("edit_file", "{ not valid json ...")
        assertNull(diff)
    }

    @Test
    fun testExtractEditDiff_emptyJson_returnsNull() {
        val diff = extractEditDiff("edit_file", "")
        assertNull(diff)
    }

    @Test
    fun testIsUnifiedDiffOutput_detectsUnifiedDiff() {
        val diffOutput = """
            --- a/file.kt
            +++ b/file.kt
            @@ -1,4 +1,4 @@
            -fun old()
            +fun new()
        """.trimIndent()

        assertTrue(isUnifiedDiffOutput(diffOutput))
    }

    @Test
    fun testIsUnifiedDiffOutput_regularOutput_returnsFalse() {
        val regularOutput = "Build successful. 42 tests passed in 1.4s."
        assertFalse(isUnifiedDiffOutput(regularOutput))
    }

    @Test
    fun testIsUnifiedDiffOutput_blankOutput_returnsFalse() {
        assertFalse(isUnifiedDiffOutput(""))
        assertFalse(isUnifiedDiffOutput("   \n  "))
    }

    @Test
    fun testFormatJsonParameters_formatsJsonObject() {
        val raw = """{"foo":"bar","num":42}"""
        val formatted = formatJsonParameters(raw)
        assertTrue(formatted.contains("\n"))
        assertTrue(formatted.contains("  \"foo\": \"bar\""))
    }

    @Test
    fun testFormatJsonParameters_formatsJsonArray() {
        val raw = """[1,2,3]"""
        val formatted = formatJsonParameters(raw)
        assertTrue(formatted.contains("\n"))
    }

    @Test
    fun testFormatJsonParameters_malformedReturnsRawGracefully() {
        val raw = "Plain unformatted string"
        val formatted = formatJsonParameters(raw)
        assertEquals(raw, formatted)
    }
}
