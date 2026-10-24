package io.github.androiddesktop

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class ShizukuBootstrapTest {
    @Test
    fun observationTimeoutKeepsStartPendingUntilAuthenticatedReadiness() {
        val lease = CoreStartLease()

        assertTrue(lease.beginRequest())
        assertEquals(
            "A UI observation timeout must not end the start lifecycle",
            CoreStartLease.Phase.STARTING,
            lease.phase(),
        )
        assertFalse(
            "A normal UI timeout must not unbind a UserService that is still starting",
            lease.resetAllowed(force = false),
        )
        assertTrue(
            "An explicit stale-owner reset still needs a forced escape hatch",
            lease.resetAllowed(force = true),
        )

        lease.markReady()
        assertEquals(CoreStartLease.Phase.READY, lease.phase())
        assertTrue(lease.resetAllowed(force = false))
    }

    @Test
    fun repeatedObservationDoesNotCreateAnotherStartRequest() {
        val lease = CoreStartLease()

        assertTrue(lease.beginRequest())
        assertFalse(lease.beginRequest())
        assertEquals(CoreStartLease.Phase.STARTING, lease.phase())

        lease.markTerminal()
        assertTrue(lease.beginRequest())
    }

    @Test
    fun stateWaiterReturnsAsSoonAsCoreBecomesReady() {
        val lease = CoreStartLease()
        assertTrue(lease.beginRequest())
        val observed = AtomicReference<CoreStartLease.Phase?>(null)
        val waiter = Thread { observed.set(lease.awaitSettled(5_000)) }
        val startedAt = System.nanoTime()
        waiter.start()
        Thread.sleep(120L)

        lease.markReady()
        waiter.join(1_500L)

        assertEquals(CoreStartLease.Phase.READY, observed.get())
        assertTrue(
            "READY must wake the bounded state waiter",
            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt) < 1_500L,
        )
    }

    @Test
    fun stateWaiterIsBoundedAndReportsCurrentPhase() {
        val lease = CoreStartLease()
        assertTrue(lease.beginRequest())
        val startedAt = System.nanoTime()

        assertEquals(CoreStartLease.Phase.STARTING, lease.awaitSettled(60))
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt) < 1_500L)
        assertEquals(CoreStartLease.Phase.STARTING, lease.phase())
    }

    @Test
    fun lateBindAndReadyReachAvailabilitySubscribersOnce() {
        val events = CopyOnWriteArrayList<String>()
        val session = CoreStartSession { reason -> events += reason }

        assertTrue(session.beginAuthorization())
        assertFalse("A second caller joins the same authorization", session.beginAuthorization())
        assertEquals(CoreStartSession.Phase.WAITING_BIND, session.phase())

        assertTrue("A late bind must advance the pending authorization", session.onUserServiceConnected())
        assertFalse("Repeated bind callbacks must not restart it", session.onUserServiceConnected())
        assertEquals(CoreStartSession.Phase.STARTING, session.phase())

        assertTrue(session.markReady())
        assertFalse("READY is broadcast once", session.markReady())
        assertEquals(listOf("user-service-connected", "core-ready"), events)
    }

    @Test
    fun terminalStartReleasesWaiters() {
        val lease = CoreStartLease()
        assertTrue(lease.beginRequest())
        val observed = AtomicReference<CoreStartLease.Phase?>(null)
        val waiter = Thread { observed.set(lease.awaitSettled(5_000)) }
        waiter.start()
        Thread.sleep(120L)

        lease.markTerminal()
        waiter.join(1_500L)

        assertEquals(CoreStartLease.Phase.TERMINAL, observed.get())
    }
}
