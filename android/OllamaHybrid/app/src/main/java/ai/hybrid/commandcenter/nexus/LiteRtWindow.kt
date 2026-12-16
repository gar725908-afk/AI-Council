package ai.hybrid.commandcenter.nexus

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One per loaded model. Called under the engine lifecycle lock. */
internal class LiteRtWindow {
    private var automatic = 8192

    fun capacity(selection: Int): Int = if (selection == 0) automatic else selection

    suspend fun generate(
        selection: Int,
        send: suspend (String) -> Unit,
        attempt: suspend (Int, suspend (String) -> Unit) -> Unit
    ) {
        var size = capacity(selection)
        while (true) {
            currentCoroutineContext().ensureActive()
            var emitted = false
            try {
                attempt(size) { chunk ->
                    if (chunk.isNotEmpty()) {
                        emitted = true
                        send(chunk)
                    }
                }
                if (selection == 0) automatic = size
                return
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                if (emitted) throw error
                val reported = generateSequence<Throwable>(error) { it.cause }
                    .mapNotNull { overflow.find(it.message.orEmpty())?.groupValues?.get(1)?.toIntOrNull() }
                    .firstOrNull() ?: throw error
                if (reported < size) {
                    throw IllegalStateException(
                        "LiteRT принял окно $reported вместо запрошенных $size токенов. " +
                            "История сохранена. Попробуй другую модель или GGUF.", error
                    )
                }
                if (selection != 0) throw IllegalStateException(
                    "Запрос не помещается в выбранное окно $selection токенов. " +
                        "Увеличь контекст или выбери ∞.", error
                )
                val next = (reported.toLong() * 2).coerceAtMost(MAX_CHAT_CONTEXT_TOKENS.toLong()).toInt()
                if (next <= size) throw error
                size = next
            }
        }
    }

    private companion object {
        val overflow = Regex("""Input token ids are too long\.\s*Exceeding the maximum number of tokens allowed:\s*(\d+)""", RegexOption.IGNORE_CASE)
    }
}
