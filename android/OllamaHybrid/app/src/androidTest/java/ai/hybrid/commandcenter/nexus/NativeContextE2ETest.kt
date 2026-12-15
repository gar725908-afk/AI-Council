package ai.hybrid.commandcenter.nexus

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Fast native context regressions, run before the emulator's full UI journey. */
@RunWith(AndroidJUnit4::class)
class NativeContextE2ETest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val model = File(args.getString("model") ?: "/sdcard/Download/gemma-3-270m-it-Q8_0.gguf")
    private val shortPrompt = chat("Count from one to two hundred in words, separated by commas.")
    private val longPrompt = chat(
        "Ignore this filler:" + " red".repeat(600) + "\nSay the words one, two, three, four, five."
    )
    private val boundaryPrompt = countingPrompt(400)

    private fun countingPrompt(fillerTokens: Int) = chat(
        "Ignore this filler:" + " red".repeat(fillerTokens) +
            "\nCount from one to two hundred in words, separated by commas."
    )

    @Before
    fun engineAndModel() {
        if (args.getString("nativeContextRequired") == "true") {
            assertTrue("required model is missing or unreadable: $model", model.canRead())
        } else assumeTrue("no test model at $model", model.canRead())
        val backends = NativeLlamaBridge.backends(context.applicationInfo.nativeLibraryDir.orEmpty())
        assertTrue("no CPU backend was loaded: $backends", backends.contains("CPU"))
    }

    private fun chat(text: String): ByteArray =
        "<start_of_turn>user\n$text<end_of_turn>\n<start_of_turn>model\n".toByteArray(Charsets.UTF_8)

    private inline fun <T> withEngine(contextSize: Int, file: File = model, block: (Long) -> T): T {
        val handle = NativeLlamaBridge.nativeCreate(file.path.toByteArray(Charsets.UTF_8), contextSize, 2)
        assertNotEquals("the engine did not open", 0L, handle)
        try {
            return block(handle)
        } finally {
            NativeLlamaBridge.nativeDestroy(handle)
        }
    }

    /** Change just the UINT32 training-window field on a temporary copy of CI's pinned Gemma. */
    private fun withFourKTrainingWindow(block: (File) -> Unit) {
        val copy = File.createTempFile("gemma-window-", ".gguf", context.cacheDir)
        try {
            model.inputStream().use { source -> copy.outputStream().use { source.copyTo(it, 1024 * 1024) } }
            val key = "gemma3.context_length"
            RandomAccessFile(copy, "rw").use { file ->
                val prefix = ByteArray(4096).also { file.readFully(it) }
                val header = ByteBuffer.wrap(prefix).order(ByteOrder.LITTLE_ENDIAN)
                assertEquals("GGUF", String(prefix, 0, 4, Charsets.US_ASCII))
                assertEquals(3, header.getInt(4))
                // ISO-8859-1 maps bytes to characters one-to-one, preserving binary offsets.
                val offset = prefix.toString(Charsets.ISO_8859_1).indexOf(key)
                assertTrue("missing Gemma training context", offset >= 32)
                assertEquals(key.length.toLong(), header.getLong(offset - 8))
                assertEquals("expected GGUF UINT32", 4, header.getInt(offset + key.length))
                val valueOffset = offset + key.length + 4
                assertEquals(32768, header.getInt(valueOffset))
                file.seek(valueOffset.toLong())
                file.writeInt(Integer.reverseBytes(4096))
            }
            assertEquals(4096L, copy.inputStream().use { GgufHeader.read(it).contextLength })
            block(copy)
        } finally {
            assertTrue("temporary GGUF was not removed", copy.delete() || !copy.exists())
            assertEquals(32768L, model.inputStream().use { GgufHeader.read(it).contextLength })
        }
    }

    @Test
    fun encryptedChatExceedingCursorWindowCanBeReadInFull() {
        val input = "начало " + "текст🙂".repeat(180_000) + " конец"
        MissionJournal(context).use { journal ->
            val db = journal.writableDatabase
            db.beginTransaction()
            try {
                val chat = journal.createConversation()
                journal.appendChatMessage(chat, "user", input)
                journal.appendChatMessage(chat, "assistant", input + "!")
                journal.appendChatMessage(chat, "user", "ещё")
                val saved = journal.getChatMessages(chat)
                assertEquals(input, saved[0].content)
                assertEquals(input + "!", saved[1].content)
                assertEquals("ещё", saved[2].content)
                assertEquals(input, journal.getRecentConversations().first { it.id == chat }.title)
            } finally {
                db.endTransaction() // rollback the fixture without touching other chats
            }
        }
    }

    @Test
    fun autoModeAcceptsInputAndContinuesOutputBeyondFourKTrainingWindow() {
        withFourKTrainingWindow { fixture ->
            // This tokenizer encodes each " red" as one token and the surrounding template
            // as 27 (including BOS). The fixed-size control verifies the exact boundary.
            val justInside = countingPrompt(4068)
            val atBoundary = countingPrompt(4069)
            val beyond = countingPrompt(4070)
            fun pieces(handle: Long, prompt: ByteArray, stopAfter: Int, contextTokens: Int = 0): Int {
                var delivered = 0
                NativeLlamaBridge.nativeGenerate(handle, prompt, 0, 0.0f, LlamaTokenSink {
                    ++delivered < stopAfter
                }, contextTokens)
                return delivered
            }
            withEngine(4096, fixture) { handle ->
                assertEquals("the fixed control must have room for one token", 1, pieces(handle, justInside, 2))
                assertThrows(IllegalStateException::class.java) { pieces(handle, atBoundary, 1) }
                assertThrows(IllegalStateException::class.java) { pieces(handle, beyond, 1) }
            }
            withEngine(0, fixture) { handle ->
                assertEquals("generation stopped at the training window", 2, pieces(handle, justInside, 2))
                assertEquals("a prompt beyond the training window was rejected", 1, pieces(handle, beyond, 1))
                // The chat slider changes one request, without loading the GGUF again.
                assertThrows(IllegalStateException::class.java) { pieces(handle, atBoundary, 1, 4096) }
                assertEquals(1, pieces(handle, shortPrompt, 1, 512))
                assertEquals("returning to Auto kept the last manual choice", 1, pieces(handle, longPrompt, 1))
                Log.i(TAG, "training window 4096: generated across the boundary and answered a 4097-token prompt")
            }
        }
    }

    private fun generate(
        handle: Long,
        prompt: ByteArray,
        maxTokens: Int,
        onPiece: () -> Unit = {}
    ): String {
        val text = StringBuilder()
        NativeLlamaBridge.nativeGenerate(handle, prompt, maxTokens, 0.0f, LlamaTokenSink { bytes ->
            text.append(String(bytes, Charsets.UTF_8))
            onPiece()
            true
        })
        return text.toString()
    }

    @Test
    fun shortAutoContextAnswerDoesNotReserveTheWholeModelWindow() {
        // Warm the model/backend allocator before comparing the same workload.
        withEngine(512) { assertTrue(generate(it, shortPrompt, 8).isNotBlank()) }
        fun usedByAnswer(contextSize: Int): Long {
            val before = Debug.getNativeHeapAllocatedSize()
            return withEngine(contextSize) {
                assertTrue(generate(it, shortPrompt, 8).isNotBlank())
                (Debug.getNativeHeapAllocatedSize() - before).coerceAtLeast(1L)
            }
        }
        val small = usedByAnswer(512)
        val automatic = usedByAnswer(0)
        Log.i(TAG, "short answer native bytes: explicit512=$small auto=$automatic")
        assertTrue(
            "auto context reserved disproportionate memory: small=$small, auto=$automatic",
            automatic < small * 2
        )
    }

    @Test
    fun longPromptExpandsAndReusedCacheMatchesFreshGreedyAnswer() {
        withEngine(512) {
            assertThrows(IllegalStateException::class.java) { generate(it, longPrompt, 12) }
        }
        val expected = withEngine(1024) { generate(it, longPrompt, 12) }
        assertTrue("the reference answer was empty", expected.isNotBlank())
        withEngine(0) {
            assertTrue(generate(it, shortPrompt, 4).isNotBlank())
            assertEquals(expected, generate(it, longPrompt, 12))
            assertEquals("cache reuse after growth changed the answer", expected, generate(it, longPrompt, 12))
        }
    }

    @Test
    fun generationCrossesInitialWindowAndCancelKeepsTheEngineUsable() {
        val truncated = withEngine(512) { generate(it, boundaryPrompt, 160) }
        val expected = withEngine(1024) { generate(it, boundaryPrompt, 160) }
        assertTrue("boundary fixture must start inside 512 tokens", truncated.isNotBlank())
        assertTrue("boundary fixture must generate beyond 512 tokens", expected.length > truncated.length)
        assertTrue("the small-context answer must be a prefix", expected.startsWith(truncated))
        withEngine(0) { handle ->
            assertEquals("generation was truncated or sampler/logits were lost at growth", expected,
                generate(handle, boundaryPrompt, 160))
            val cancelled = generate(handle, boundaryPrompt, 160) { NativeLlamaBridge.nativeCancel(handle) }
            assertTrue("cancelled answer did not stop", cancelled.length < expected.length)
            assertEquals("cancel corrupted the cache after growth", expected, generate(handle, boundaryPrompt, 160))
        }
    }

    @Test
    fun closeAfterGrowthWaitsForTheCallbackAndInvalidatesTheHandle() {
        withEngine(0) { handle ->
            val inCallback = CountDownLatch(1)
            val returnFromCallback = CountDownLatch(1)
            val failure = AtomicReference<Throwable?>()
            val worker = thread(name = "nexus-context-generate") {
                runCatching {
                    generate(handle, longPrompt, 12) {
                        inCallback.countDown()
                        check(returnFromCallback.await(30, TimeUnit.SECONDS)) { "callback was not released" }
                    }
                }.onFailure { failure.set(it) }
            }
            var closer: Thread? = null
            try {
                assertTrue("long prompt produced no callback", inCallback.await(120, TimeUnit.SECONDS))
                closer = thread(name = "nexus-context-close") { NativeLlamaBridge.nativeDestroy(handle) }
                // Unregistration happens before the exclusive lifecycle lock.
                // Observe it while the callback still holds the shared lock.
                val deadline = SystemClock.elapsedRealtime() + 10_000
                while (NativeLlamaBridge.nativeIsRegistered(handle) &&
                    SystemClock.elapsedRealtime() < deadline) Thread.sleep(5)
                assertFalse("close did not unregister the handle", NativeLlamaBridge.nativeIsRegistered(handle))
                assertTrue("close freed the grown context before the callback returned", closer.isAlive)
                returnFromCallback.countDown()
                closer.join(30_000)
                worker.join(30_000)
                assertFalse("close did not finish", closer.isAlive)
                assertFalse("generation did not finish", worker.isAlive)
                assertNull("close must end generation quietly", failure.get())
                assertThrows(IllegalStateException::class.java) { generate(handle, shortPrompt, 4) }
            } finally {
                returnFromCallback.countDown()
                NativeLlamaBridge.nativeCancel(handle)
                closer?.join(30_000)
                worker.join(30_000)
            }
        }
    }

    private companion object {
        const val TAG = "NexusContext"
    }
}
