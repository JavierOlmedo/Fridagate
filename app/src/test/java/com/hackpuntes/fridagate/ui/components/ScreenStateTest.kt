package com.hackpuntes.fridagate.ui.components

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenStateTest {

    @Test
    fun logKeepsTheNewestLines() {
        val log = OperationLog(maxLines = 3)
        repeat(5) { log.add("line $it") }
        assertEquals(listOf("line 2", "line 3", "line 4"), log.lines.value.map { it.substringAfter("] ") })
        assertTrue(log.lines.value.first(), Regex("^\\[\\d\\d:\\d\\d:\\d\\d] line 2$").matches(log.lines.value.first()))
    }

    @Test
    fun staysBusyUntilTheLastOperationEnds() = runBlocking {
        val busy = BusyTracker()
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        val firstJob = launch(start = CoroutineStart.UNDISPATCHED) { busy.track { first.await() } }
        val secondJob = launch(start = CoroutineStart.UNDISPATCHED) { busy.track { second.await() } }
        assertTrue(busy.isBusy.value)

        first.complete(Unit)
        firstJob.join()
        assertTrue("the second one is still running", busy.isBusy.value)

        second.complete(Unit)
        secondJob.join()
        assertFalse(busy.isBusy.value)
    }

    @Test
    fun aFailureOrACancellationDoesNotLeaveItBusy() = runBlocking {
        val busy = BusyTracker()
        runCatching { busy.track { error("boom") } }
        assertFalse(busy.isBusy.value)

        val job = launch(start = CoroutineStart.UNDISPATCHED) { busy.track { CompletableDeferred<Unit>().await() } }
        assertTrue(busy.isBusy.value)
        job.cancel()
        job.join()
        assertFalse(busy.isBusy.value)
    }
}
