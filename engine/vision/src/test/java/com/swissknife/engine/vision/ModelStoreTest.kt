package com.swissknife.engine.vision

import com.swissknife.engine.vision.ModelStore.Companion.toHex
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.MessageDigest

class ModelStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val a = ByteArray(200_000) { (it % 251).toByte() }
    private val b = ByteArray(1_000) { 7 }
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()
    private val modelA = ModelFile("a.tflite", "mem://a", a.size.toLong(), sha(a))
    private val modelB = ModelFile("b.tflite", "mem://b", b.size.toLong(), sha(b))

    private fun store(served: Map<String, ByteArray>) =
        ModelStore(tmp.root) { url -> ByteArrayInputStream(served[url] ?: throw IOException("404 $url")) }

    @Test fun `downloads, verifies and reports overall progress`() = runBlocking {
        val s = store(mapOf("mem://a" to a, "mem://b" to b))
        assertEquals(201_000L, s.missingBytes(listOf(modelA, modelB)))
        val seen = mutableListOf<Pair<Long, Long>>()
        s.download(listOf(modelA, modelB)) { done, total -> seen += done to total }
        assertTrue(s.allInstalled(listOf(modelA, modelB)))
        assertEquals(0L to 201_000L, seen.first())
        assertEquals(201_000L to 201_000L, seen.last())
        assertTrue("monotonic", seen.zipWithNext().all { (x, y) -> y.first >= x.first })
        assertEquals(0L, s.missingBytes(listOf(modelA, modelB)))
    }

    @Test fun `a corrupted file is rejected and not installed`() = runBlocking {
        val bad = a.copyOf().also { it[100] = 99 }
        val s = store(mapOf("mem://a" to bad))
        try {
            s.download(listOf(modelA)); fail("expected checksum failure")
        } catch (e: ChecksumMismatchException) {
            assertEquals("a.tflite", e.file)
        }
        assertFalse(s.isInstalled(modelA))
        assertFalse(tmp.root.resolve("a.tflite").exists())
        assertFalse(tmp.root.resolve("a.tflite.part").exists())
    }

    @Test fun `a truncated download is rejected`() = runBlocking {
        val s = store(mapOf("mem://a" to a.copyOf(1000)))
        try { s.download(listOf(modelA)); fail() } catch (e: IOException) { assertTrue(e.message!!.contains("ended early")) }
        assertFalse(s.isInstalled(modelA))
    }

    @Test fun `already installed files are not downloaded again`() = runBlocking {
        var opened = 0
        val s = ModelStore(tmp.root) { opened++; ByteArrayInputStream(b) }
        s.download(listOf(modelB))
        s.download(listOf(modelB))
        assertEquals(1, opened)
    }

    @Test fun `delete removes the files`() = runBlocking {
        val s = store(mapOf("mem://b" to b))
        s.download(listOf(modelB))
        s.delete(listOf(modelB))
        assertFalse(s.isInstalled(modelB))
        assertEquals(0, tmp.root.listFiles()!!.size)
    }

    @Test fun `a file swapped on disk no longer counts as installed`() = runBlocking {
        val s = store(mapOf("mem://b" to b))
        s.download(listOf(modelB))
        tmp.root.resolve("b.tflite").writeBytes(ByteArray(10))
        assertFalse(s.isInstalled(modelB))
    }
}
