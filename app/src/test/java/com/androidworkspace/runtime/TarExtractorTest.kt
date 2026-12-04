package com.androidworkspace.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.GZIPOutputStream

class TarExtractorTest {

    @Test
    fun testOctalParsing() {
        val header = ByteArray(512)
        // Write octal "0000755" at offset 100
        val octalStr = "0000755\u0000"
        System.arraycopy(octalStr.toByteArray(), 0, header, 100, octalStr.length)

        // Read octal using reflection or extraction
        val method = TarExtractor.javaClass.getDeclaredMethod("readOctal", ByteArray::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        method.isAccessible = true
        val result = method.invoke(TarExtractor, header, 100, 8) as Long
        assertEquals(493L, result) // 0755 in decimal is 493
    }

    @Test
    fun testPaxParsing() {
        val paxPayload = "24 path=usr/bin/python3\n20 linkpath=/bin/sh\n"
        val method = TarExtractor.javaClass.getDeclaredMethod("parsePax", String::class.java, String::class.java)
        method.isAccessible = true

        val path = method.invoke(TarExtractor, paxPayload, "path") as? String
        val link = method.invoke(TarExtractor, paxPayload, "linkpath") as? String

        assertEquals("usr/bin/python3", path)
        assertEquals("/bin/sh", link)
    }

    @Test
    fun testStripLeadingComponents() {
        val method = TarExtractor.javaClass.getDeclaredMethod("stripLeadingComponents", String::class.java, Int::class.javaPrimitiveType)
        method.isAccessible = true

        val res1 = method.invoke(TarExtractor, "a/b/c/d.txt", 1) as String
        val res2 = method.invoke(TarExtractor, "a/b/c/d.txt", 2) as String
        val res3 = method.invoke(TarExtractor, "/a/b/c/d.txt", 0) as String

        assertEquals("b/c/d.txt", res1)
        assertEquals("c/d.txt", res2)
        assertEquals("/a/b/c/d.txt", res3)
    }

    @Test
    fun testLexicalPathNormalizationAgainstZipSlip() {
        val destPath = java.nio.file.Paths.get("/data/data/com.termux/files/home/storage/pictures/AgyConsole/alpine").toAbsolutePath().normalize()

        // Valid relative paths
        val valid1 = destPath.resolve("bin/busybox".trimStart('/')).normalize()
        assertTrue(valid1.startsWith(destPath))

        val valid2 = destPath.resolve("./usr/bin/python3".trimStart('/')).normalize()
        assertTrue(valid2.startsWith(destPath))

        // Malicious directory traversal paths
        val malicious1 = destPath.resolve("../../../../etc/passwd".trimStart('/')).normalize()
        assertFalse(malicious1.startsWith(destPath))

        val malicious2 = destPath.resolve("a/../../../../bin/sh".trimStart('/')).normalize()
        assertFalse(malicious2.startsWith(destPath))
    }

    @Test
    fun testRealTarExtraction() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "tar_extract_test_${System.currentTimeMillis()}")
        tempDir.mkdirs()
        try {
            val archiveFile = File(tempDir, "sample.tar")
            val destDir = File(tempDir, "output")
            destDir.mkdirs()

            val content = "Hello Antigravity Engine\n"
            val contentBytes = content.toByteArray(Charsets.UTF_8)

            // Construct valid 512-byte POSIX tar block
            val header = ByteArray(512)
            "sample.txt".toByteArray(Charsets.US_ASCII).copyInto(header, 0)
            "0000644 ".toByteArray(Charsets.US_ASCII).copyInto(header, 100) // mode
            String.format("%011o ", contentBytes.size).toByteArray(Charsets.US_ASCII).copyInto(header, 124) // size
            "00000000000 ".toByteArray(Charsets.US_ASCII).copyInto(header, 136) // mtime
            header[156] = '0'.code.toByte() // regular file

            FileOutputStream(archiveFile).use { out ->
                out.write(header)
                out.write(contentBytes)
                val pad = 512 - (contentBytes.size % 512)
                if (pad in 1..511) {
                    out.write(ByteArray(pad))
                }
                // Two zero blocks at end of tar
                out.write(ByteArray(1024))
            }

            val result = TarExtractor.extract(archiveFile, destDir)
            assertTrue("Extraction should succeed", result.isSuccess)
            val extractedFile = File(destDir, "sample.txt")
            assertTrue("Extracted file should exist", extractedFile.exists())
            assertEquals(content, extractedFile.readText())
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
