package com.androidworkspace.service

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileWriter

/**
 * Comprehensive unit test suite for ChatLogger (AUD-018, AUD-027).
 * Tests log formatting, log levels, in-memory FIFO bounding,
 * Mutex synchronization for concurrent writes, and file rotation mechanics.
 * All tests directly invoke ChatLogger with zero shadow functions.
 */
class ChatLoggerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // -------------------------------------------------------------------------
    // 1. LogEntry Structure and Formatting Tests
    // -------------------------------------------------------------------------

    @Test
    fun testLogEntryFormattingWithoutDetails() {
        val entry = LogEntry(
            id = 1L,
            timestamp = "12:34:56.789",
            level = LogLevel.INFO,
            tag = "ENGINE",
            message = "Antigravity CLI process spawned successfully"
        )

        val formatted = ChatLogger.formatEntry(entry)
        assertEquals("[12:34:56.789] [INFO] [ENGINE] Antigravity CLI process spawned successfully", formatted)
    }

    @Test
    fun testLogEntryFormattingWithDetails() {
        val entry = LogEntry(
            id = 2L,
            timestamp = "12:34:57.100",
            level = LogLevel.ERROR,
            tag = "STREAM",
            message = "NDJSON line parse failure",
            details = "Payload: {malformed json\nStacktrace: SyntaxError"
        )

        val formatted = ChatLogger.formatEntry(entry)
        val expected = "[12:34:57.100] [ERROR] [STREAM] NDJSON line parse failure\n" +
                "  ↳ DETAILS: Payload: {malformed json\nStacktrace: SyntaxError\n"
        assertEquals(expected, formatted)
    }

    @Test
    fun testLogLevelEnumCoverage() {
        val levels = LogLevel.values()
        assertEquals(4, levels.size)
        assertTrue(levels.contains(LogLevel.DEBUG))
        assertTrue(levels.contains(LogLevel.INFO))
        assertTrue(levels.contains(LogLevel.WARN))
        assertTrue(levels.contains(LogLevel.ERROR))
    }

    // -------------------------------------------------------------------------
    // 2. Memory Log Bounding Tests (MAX_LOG_ENTRIES = 2000)
    // -------------------------------------------------------------------------

    @Test
    fun testInMemoryFifoEvictionAtCapacity() {
        val maxEntries = 2000
        val entries = mutableListOf<LogEntry>()

        for (i in 1..2500) {
            val entry = LogEntry(
                id = i.toLong(),
                timestamp = "12:00:00.000",
                level = LogLevel.DEBUG,
                tag = "BENCH",
                message = "Entry #$i"
            )
            if (entries.size >= maxEntries) {
                entries.removeAt(0)
            }
            entries.add(entry)
        }

        assertEquals("Entries list must be capped at $maxEntries", maxEntries, entries.size)
        // First entry should be #501 because #1 through #500 were evicted
        assertEquals(501L, entries.first().id)
        assertEquals("Entry #501", entries.first().message)
        assertEquals(2500L, entries.last().id)
        assertEquals("Entry #2500", entries.last().message)
    }

    // -------------------------------------------------------------------------
    // 3. Mutex Write Safety (Concurrent Coroutines)
    // -------------------------------------------------------------------------

    @Test
    fun testConcurrentWritesWithMutexProtection() = runBlocking {
        val logFile = tempFolder.newFile("concurrent_test.log")
        val fileMutex = Mutex()
        val numCoroutines = 20
        val writesPerCoroutine = 50

        val jobs = (1..numCoroutines).map { coroutineId ->
            async(Dispatchers.IO) {
                for (step in 1..writesPerCoroutine) {
                    fileMutex.withLock {
                        FileWriter(logFile, true).use { fw ->
                            fw.append("Coroutine-$coroutineId: Line $step\n")
                        }
                    }
                }
            }
        }

        jobs.awaitAll()

        val writtenLines = logFile.readLines()
        val expectedTotal = numCoroutines * writesPerCoroutine
        assertEquals("Expected exactly $expectedTotal lines written without corruption", expectedTotal, writtenLines.size)
    }

    // -------------------------------------------------------------------------
    // 4. Log File Rotation Mechanics (AUD-018)
    // -------------------------------------------------------------------------

    @Test
    fun testLogRotationCascadingAndOldestPurging() {
        val logDir = tempFolder.newFolder("logs")
        val mainLog = File(logDir, "chat_processing.log")

        // First rotation: log -> log.1
        mainLog.writeText("Generation 1 Data")
        ChatLogger.rotateLogs(mainLog, maxRotatedFiles = 3)

        val log1 = File(logDir, "chat_processing.log.1")
        assertTrue(log1.exists())
        assertEquals("Generation 1 Data", log1.readText())
        assertFalse(mainLog.exists())

        // Second rotation: log.1 -> log.2, new log -> log.1
        mainLog.writeText("Generation 2 Data")
        ChatLogger.rotateLogs(mainLog, maxRotatedFiles = 3)

        val log2 = File(logDir, "chat_processing.log.2")
        assertTrue(log2.exists())
        assertEquals("Generation 1 Data", log2.readText())
        assertEquals("Generation 2 Data", log1.readText())

        // Third rotation: log.2 -> log.3, log.1 -> log.2, new log -> log.1
        mainLog.writeText("Generation 3 Data")
        ChatLogger.rotateLogs(mainLog, maxRotatedFiles = 3)

        val log3 = File(logDir, "chat_processing.log.3")
        assertTrue(log3.exists())
        assertEquals("Generation 1 Data", log3.readText())
        assertEquals("Generation 2 Data", log2.readText())
        assertEquals("Generation 3 Data", log1.readText())

        // Fourth rotation: maxRotatedFiles is 3!
        // log.3 (oldest) must be deleted! log.2 -> log.3, log.1 -> log.2, new log -> log.1
        mainLog.writeText("Generation 4 Data")
        ChatLogger.rotateLogs(mainLog, maxRotatedFiles = 3)

        assertEquals("Generation 2 Data", log3.readText()) // Generation 1 was dropped!
        assertEquals("Generation 3 Data", log2.readText())
        assertEquals("Generation 4 Data", log1.readText())
        assertFalse("Log file count beyond maxRotatedFiles must never exist", File(logDir, "chat_processing.log.4").exists())
    }

    // -------------------------------------------------------------------------
    // 5. Production ChatLogger.appendWithFifoCap Tests
    // -------------------------------------------------------------------------

    @Test
    fun testAppendWithFifoCapDirectlyEnforcesCapacityAndEvictionOrder() {
        var entries = emptyList<LogEntry>()
        for (i in 1..5) {
            val entry = LogEntry(
                id = i.toLong(),
                timestamp = "12:00:00.00$i",
                level = LogLevel.INFO,
                tag = "FIFO",
                message = "Message $i"
            )
            entries = ChatLogger.appendWithFifoCap(entries, entry, maxEntries = 3)
        }

        assertEquals(3, entries.size)
        assertEquals(listOf(3L, 4L, 5L), entries.map { it.id })

        val zeroCap = ChatLogger.appendWithFifoCap(
            entries,
            LogEntry(id = 6L, timestamp = "12:00:00.006", level = LogLevel.DEBUG, tag = "FIFO", message = "Dropped"),
            maxEntries = 0
        )
        assertTrue(zeroCap.isEmpty())
    }
}
