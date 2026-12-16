package ai.hybrid.commandcenter.nexus

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LiteRtWindowTest {
    @Test fun lateOpenClFailureRetriesOnceOnCpuWithFullWindow() = runBlocking {
        val window = LiteRtWindow()
        val attempts = mutableListOf<Pair<Int, Boolean>>()
        window.generate(0, {}) { size, emit ->
            attempts.add(size to window.cpuOnly)
            if (!window.cpuOnly) error("Status Code: 2. Message: UNKNOWN: Can not find OpenCL library on this device")
            if (size == 8192) throw overflow(size)
            emit("ok")
        }
        assertEquals(listOf(8192 to false, 8192 to true, 16384 to true), attempts)
        assertTrue(window.cpuOnly)
    }

    @Test fun openClErrorAfterOutputIsNotRetried() = runBlocking {
        val window = LiteRtWindow()
        val failure = runCatching {
            window.generate(0, {}) { _, emit ->
                emit("часть")
                error("Can not find OpenCL library on this device")
            }
        }.exceptionOrNull()
        assertNotNull(failure)
        assertFalse(window.cpuOnly)
    }

    private fun overflow(limit: Int) = IllegalStateException(
        "Status Code: 2. Message: Input token ids are too long. Exceeding the maximum number of tokens allowed: $limit"
    )

    @Test fun automaticWindowGrowsAndReusesTheSuccessfulSize() = runBlocking {
        val window = LiteRtWindow()
        val sizes = mutableListOf<Int>()
        val chunks = mutableListOf<String>()
        window.generate(0, { chunks.add(it) }) { size, emit ->
            sizes.add(size)
            if (size < 32768) throw overflow(size)
            emit("ответ")
        }
        assertEquals(listOf(8192, 16384, 32768), sizes)
        assertEquals(listOf("ответ"), chunks)
        assertEquals(32768, window.capacity(0))
        assertEquals(1_000_000, window.capacity(1_000_000))
    }

    @Test fun repeated4096FromFixedBackendDoesNotCauseEndlessAllocations() = runBlocking {
        var attempts = 0
        val error = runCatching {
            LiteRtWindow().generate(0, {}) { _, _ -> attempts++; throw overflow(4096) }
        }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("4096"))
        assertEquals(1, attempts)
    }

    @Test fun manualWindowAndPartialResponsesNeverReplay() = runBlocking {
        for (manual in listOf(4096, 0)) {
            var attempts = 0
            val chunks = mutableListOf<String>()
            val error = runCatching {
                LiteRtWindow().generate(manual, { chunks.add(it) }) { size, emit ->
                    attempts++
                    if (manual == 0) emit("часть")
                    throw overflow(size)
                }
            }.exceptionOrNull()
            assertNotNull(error)
            assertEquals(1, attempts)
            assertEquals(if (manual == 0) listOf("часть") else emptyList<String>(), chunks)
        }
    }

    @Test fun otherErrorsAndCancellationPropagate() = runBlocking {
        for (error in listOf(IllegalStateException("Status Code: 2"), CancellationException("stop"))) {
            val result = runCatching {
                LiteRtWindow().generate(0, {}) { _, _ -> throw error }
            }
            assertSame(error, result.exceptionOrNull())
        }
    }
}
