package com.opensab.sab.session.projection

import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.protocol.projection.Receipt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class ActiveIndicatorsPublisherSuppressionTest {
    @Test
    fun suppressionDrainsTheWriterAndARestoreFailureLeavesTheMaskDirty() = runTest {
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val recorder = RecordingScreenProjector()
        val projector = object : ScreenProjector by recorder {
            var attempts = 0

            override suspend fun updateActiveIndicators(mask: Int): Result<Receipt> {
                attempts++
                entered.complete(Unit)
                resume.await()
                if (attempts == 2) return Result.failure(IllegalStateException("restore failed"))
                return recorder.updateActiveIndicators(mask)
            }
        }
        val publisher = ActiveIndicatorsPublisher(projector)
        val writing = async { publisher.set(ActiveIndicator.PHONE, true) }
        entered.await()
        val suppression = async { publisher.setSuppressed(true) }
        yield()
        assertEquals(false, suppression.isCompleted)
        resume.complete(Unit)
        writing.await()
        suppression.await()
        publisher.refresh()
        assertEquals(1, projector.attempts)
        publisher.setSuppressed(false)
        publisher.set(ActiveIndicator.PHONE, true)
        assertEquals(3, projector.attempts)
    }

    @Test
    fun restoresTheLatestMaskExactlyOnceAndAllowsOrdinaryUpdates() = runTest {
        val projector = RecordingScreenProjector()
        val publisher = ActiveIndicatorsPublisher(projector)
        publisher.setSuppressed(true)
        publisher.set(ActiveIndicator.MESSAGE, true)
        publisher.refresh()
        assertEquals(setOf(ActiveIndicator.MESSAGE), publisher.state.value)
        assertEquals(0, projector.indicatorMasks.size)
        val latest = publisher.mask
        withTimeout(1000) { publisher.setSuppressed(false) }
        publisher.set(ActiveIndicator.MESSAGE, false)
        assertEquals(listOf(latest, 0), projector.indicatorMasks)
        publisher.setSuppressed(true)
        publisher.clear()
        publisher.refresh()
        assertEquals(listOf(latest, 0, 0), projector.indicatorMasks)
    }
}
