package com.opensab.app.source.music

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidWakeLockSeamTest {

    private class FailingLock(
        var acquireFailure: Throwable? = null,
        var releaseFailure: Throwable? = null,
    ) : WakeLockSeam {
        override var isHeld = false
            private set

        // Fails after taking the lock, the case that could leave it held.
        override fun acquire(timeoutMs: Long) {
            isHeld = true
            acquireFailure?.let { throw it }
        }

        override fun release() {
            isHeld = false
            releaseFailure?.let { throw it }
        }
    }

    @Test
    fun cancellationWhileAcquiringPropagatesWithoutLeavingTheLockHeld() {
        val cancellation = CancellationException("Session closed")
        val lock = FailingLock(acquireFailure = cancellation)

        val thrown = assertThrows(CancellationException::class.java) {
            AndroidWakeLockSeam(lock).acquire(1_000L)
        }

        assertSame(cancellation, thrown)
        assertFalse(lock.isHeld)
    }

    @Test
    fun cancellationWhileReleasingPropagates() {
        val cancellation = CancellationException("Session closed")
        val lock = FailingLock(releaseFailure = cancellation)
        val seam = AndroidWakeLockSeam(lock)
        seam.acquire(1_000L)

        val thrown = assertThrows(CancellationException::class.java) { seam.release() }

        assertSame(cancellation, thrown)
        assertFalse(lock.isHeld)
    }

    @Test
    fun otherAcquireFailuresAreAbsorbedAndTheLockCanStillBeReleased() {
        val lock = FailingLock(acquireFailure = SecurityException("WAKE_LOCK denied"))
        val seam = AndroidWakeLockSeam(lock)

        seam.acquire(1_000L)
        assertTrue(seam.isHeld)
        seam.release()

        assertFalse(lock.isHeld)
    }

    @Test
    fun otherReleaseFailuresAreAbsorbed() {
        val lock = FailingLock(releaseFailure = RuntimeException("WakeLock under-locked"))
        val seam = AndroidWakeLockSeam(lock)
        seam.acquire(1_000L)

        seam.release()

        assertFalse(lock.isHeld)
    }
}
