package com.limcore.vpn.vpn

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class LogSnapshotTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun tailAndWholeReportHaveIndependentByteLimits() {
        val a = folder.newFile()
        val b = folder.newFile()
        a.writeText("one\ntwo\n")
        b.writeText("тест")
        assertEquals("two\n", LogSnapshot.tail(a, 6))
        assertEquals("one\ntwo\n", LogSnapshot.tail(a, 8))
        assertEquals("", LogSnapshot.tail(a, 0))
        val sources = mapOf("a" to a, "b" to b, "missing" to folder.root.resolve("gone"))
        assertTrue(runCatching { LogSnapshot.report(sources, 15) }.isFailure)
        assertEquals(mapOf("a" to "one\ntwo\n", "b" to "тест", "missing" to ""), LogSnapshot.report(sources, 16))
    }

    @Test fun truncationAndAppendDuringReadStayBounded() {
        val file = folder.newFile()
        val stopped = AtomicBoolean()
        val writer = thread {
            val block = ByteArray(4096) { 97 }
            RandomAccessFile(file, "rw").use { out ->
                while (!stopped.get()) {
                    out.setLength(0)
                    out.write(block)
                }
            }
        }
        try {
            repeat(500) {
                assertTrue(LogSnapshot.tail(file, 64).length <= 64)
                assertTrue(LogSnapshot.report(mapOf("app" to file), 4096).getValue("app").length <= 4096)
            }
        } finally {
            stopped.set(true)
            writer.join()
        }
        assertTrue(file.delete())
        assertEquals("", LogSnapshot.tail(file, 1024))
    }
}
