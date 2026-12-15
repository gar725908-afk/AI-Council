package ai.hybrid.commandcenter.nexus

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnDeviceGatewayTest {
    @Test fun queuedRequestCannotInterruptAnActiveAnswer(): Unit = runBlocking {
        withTimeout(5_000) {
            val queue = LocalGenerationQueue()
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val events = mutableListOf<String>()
            val first = async {
                queue.stream {
                    send("one")
                    started.complete(Unit)
                    finish.await()
                    send("two")
                    close()
                    awaitClose { events += "first released" }
                }.toList()
            }
            started.await()
            val next = async(start = CoroutineStart.UNDISPATCHED) {
                queue.stream {
                    events += "second acquired"
                    send("three")
                    close()
                }.toList()
            }
            yield()
            assertTrue(events.isEmpty())
            finish.complete(Unit)
            assertEquals(listOf("one", "two"), first.await())
            assertEquals(listOf("three"), next.await())
            assertEquals(listOf("first released", "second acquired"), events)
        }
    }

    @Test fun cancellingAWaiterDoesNotCancelTheOwnerAndStoppingTheOwnerReleasesTheQueue(): Unit = runBlocking {
        withTimeout(5_000) {
            val queue = LocalGenerationQueue()
            val started = CompletableDeferred<Unit>()
            val released = CompletableDeferred<Unit>()
            val active = async {
                queue.stream {
                    started.complete(Unit)
                    awaitClose { released.complete(Unit) }
                }.toList()
            }
            started.await()
            val waiter = async(start = CoroutineStart.UNDISPATCHED) {
                queue.stream { error("Cancelled waiter must not enter the engine") }.toList()
            }
            waiter.cancelAndJoin()
            assertFalse(released.isCompleted)
            val next = async(start = CoroutineStart.UNDISPATCHED) {
                queue.stream {
                    assertTrue(released.isCompleted)
                    send("next")
                    close()
                }.toList()
            }
            active.cancelAndJoin()
            assertEquals(listOf("next"), next.await())
        }
    }

    private val toolText = "  результат 🧮\n" + "абв".repeat(12_000) + "\n  "
    private val history = listOf(
        ProviderMessage("user", "question"),
        ProviderMessage("assistant", "call"),
        ProviderMessage("tool", toolText),
        ProviderMessage("assistant", "second call"),
        ProviderMessage("tool", " final result\n")
    )

    @Test fun everyGgufTemplateKeepsIntermediateAndFinalToolTextInOrder() {
        for (style in listOf(PromptStyle.CHATML, PromptStyle.QWEN_NOTHINK, PromptStyle.GEMMA4)) {
            val prompt = checkNotNull(PromptFormats.build(style, history))
            var offset = 0
            for (message in history) {
                val found = prompt.indexOf(message.content, offset)
                assertTrue("Missing ${message.role} in $style", found >= offset)
                offset = found + message.content.length
            }
        }
        val turns = PromptFormats.nativeMessages(history)
        assertEquals(history.size, turns.size)
        history.zip(turns).forEach { (message, turn) -> assertTrue(turn.content.endsWith(message.content)) }
    }

    @Test fun explicitSystemTextKeepsItsOwnWhitespaceInEveryGgufFormat() {
        val text = "  формат\n\t"
        val messages = listOf(ProviderMessage("system", text)) + history
        for (style in listOf(PromptStyle.CHATML, PromptStyle.QWEN_NOTHINK, PromptStyle.GEMMA4)) {
            assertTrue(checkNotNull(PromptFormats.build(style, messages)).contains(text))
        }
        assertTrue(PromptFormats.nativeMessages(messages).first().content.startsWith(text))
    }
}
