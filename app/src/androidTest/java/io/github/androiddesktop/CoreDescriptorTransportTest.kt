package io.github.androiddesktop

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class CoreDescriptorTransportTest {
    @Test
    fun transferredDescriptorCarriesDuplexPayload() = withDescriptor { connection, peer ->
        val received = ByteArray(96 * 1024)
        val payload = ByteArray(received.size) { (it % 251).toByte() }
        val worker = Thread {
            DataInputStream(peer.inputStream).readFully(received)
            DataOutputStream(peer.outputStream).apply { writeInt(received.size); flush() }
        }.apply { start() }
        connection.outputStream.write(payload)
        assertEquals(payload.size, DataInputStream(connection.inputStream).readInt())
        worker.join(2_000)
        assertFalse(worker.isAlive)
        assertArrayEquals(payload, received)
    }

    @Test
    fun transferredDescriptorPreservesReadTimeout() = withDescriptor { connection, _ ->
        connection.soTimeout = 80
        val started = SystemClock.uptimeMillis()
        try { connection.inputStream.read(); fail("An idle socket must time out") }
        catch (_: SocketTimeoutException) {
            assertTrue(SystemClock.uptimeMillis() - started in 50..2_000)
        }
    }

    @Test
    fun closingTransferredDescriptorWakesBlockedReader() = withDescriptor { connection, _ ->
        connection.soTimeout = 0
        val entered = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        val worker = Thread {
            entered.countDown()
            try { connection.inputStream.read() }
            catch (_: java.io.IOException) { }
            finally { stopped.countDown() }
        }.apply { start() }
        assertTrue(entered.await(1, TimeUnit.SECONDS))
        Thread.sleep(60)
        connection.close()
        assertTrue("Closing a window must release its blocked stream reader", stopped.await(2, TimeUnit.SECONDS))
        worker.join(500)
    }

    private fun withDescriptor(block: (CoreLocalTransport.Connection, Peer) -> Unit) {
        val pair = ParcelFileDescriptor.createSocketPair()
        try {
            CoreLocalTransport.Connection(ParcelFileDescriptor.dup(pair[0].fileDescriptor), 2_000).use { connection ->
                block(connection, Peer(pair[1]))
            }
        } finally {
            pair.forEach { it.close() }
        }
    }

    private class Peer(descriptor: ParcelFileDescriptor) {
        val inputStream = ParcelFileDescriptor.AutoCloseInputStream(descriptor)
        val outputStream = ParcelFileDescriptor.AutoCloseOutputStream(descriptor)
    }
}
