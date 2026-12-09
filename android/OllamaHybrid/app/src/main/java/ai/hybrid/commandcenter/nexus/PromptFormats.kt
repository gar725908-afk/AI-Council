package ai.hybrid.commandcenter.nexus

/**
 * Turns a provider-neutral conversation into the exact text a local GGUF model
 * was trained on. A wrong format is the main reason small models "talk nonsense",
 * so every catalog model declares its [PromptStyle] and unknown files are
 * detected from the template stored inside the GGUF.
 */
object PromptFormats {
    /** Legacy constant retained for source compatibility; no history budget is applied. */
    const val DEFAULT_HISTORY_BUDGET_CHARS = Int.MAX_VALUE

    @Suppress("UNUSED_PARAMETER")
    fun fitHistory(messages: List<ProviderMessage>, budgetChars: Int = DEFAULT_HISTORY_BUDGET_CHARS): List<ProviderMessage> =
        messages

    /** Builds the prompt text, or returns null for [PromptStyle.NATIVE] (llama.cpp formats it itself). */
    fun build(style: PromptStyle, messages: List<ProviderMessage>): String? = when (style) {
        PromptStyle.QWEN_NOTHINK -> chatMl(messages, "")
        PromptStyle.CHATML -> chatMl(messages, "")
        PromptStyle.GEMMA4 -> gemma4(messages)
        PromptStyle.NATIVE -> null
    }

    /** Messages for llama.cpp's template engine: templates that ignore "system" still get the persona. */
    fun nativeMessages(messages: List<ProviderMessage>): List<ProviderMessage> {
        val system = messages.filter { it.role == "system" }.joinToString("\n\n") { it.content.trim() }
        val turns = messages.filter { it.role == "user" || it.role == "assistant" }
        if (system.isBlank()) return turns
        val firstUser = turns.indexOfFirst { it.role == "user" }
        if (firstUser < 0) return listOf(ProviderMessage("user", system)) + turns
        return turns.mapIndexed { index, message ->
            if (index == firstUser) ProviderMessage("user", system + "\n\n" + message.content) else message
        }
    }

    private fun chatMl(messages: List<ProviderMessage>, assistantPrefill: String): String = buildString {
        val system = messages.filter { it.role == "system" }.joinToString("\n\n") { it.content }
        if (system.isNotBlank()) {
            append("<|im_start|>system\n").append(system.trim()).append("<|im_end|>\n")
        }
        messages.filter { it.role == "user" || it.role == "assistant" }.forEach { message ->
            append("<|im_start|>").append(message.role).append('\n')
            append(message.content.trim()).append("<|im_end|>\n")
        }
        append("<|im_start|>assistant\n").append(assistantPrefill)
    }

    /** Mirrors the Gemma 4 chat template with thinking disabled; BOS is added by the tokenizer. */
    private fun gemma4(messages: List<ProviderMessage>): String = buildString {
        val system = messages.filter { it.role == "system" }.joinToString("\n\n") { it.content.trim() }
        if (system.isNotBlank()) append("<|turn>system\n").append(system).append("<turn|>\n")
        messages.filter { it.role == "user" || it.role == "assistant" }.forEach { message ->
            append("<|turn>").append(if (message.role == "assistant") "model" else "user").append('\n')
            append(message.content.trim()).append("<turn|>\n")
        }
        append("<|turn>model\n")
    }

    /**
     * Picks a style for a GGUF that is not in the catalog, from its architecture
     * and the chat template stored in the file.
     */
    fun detect(architecture: String?, chatTemplate: String?): PromptStyle {
        val arch = architecture.orEmpty().lowercase()
        val template = chatTemplate.orEmpty()
        return when {
            "<|turn>" in template || arch == "gemma4" -> PromptStyle.GEMMA4
            "<|im_start|>" in template && ("<think>" in template || arch.startsWith("qwen3") || arch.startsWith("qwen35")) ->
                PromptStyle.QWEN_NOTHINK
            "<|im_start|>" in template -> PromptStyle.CHATML
            template.isBlank() && (arch.startsWith("qwen3") || arch.startsWith("qwen35")) -> PromptStyle.QWEN_NOTHINK
            template.isBlank() && arch.startsWith("qwen") -> PromptStyle.CHATML
            else -> PromptStyle.NATIVE
        }
    }
}

/**
 * Cleans a token stream before the owner sees it: hides reasoning blocks,
 * drops control tags and stops at end-of-turn markers that some GGUFs forget
 * to flag as end-of-generation. Works across token boundaries by holding back
 * a possible tag prefix until the next chunk decides it.
 */
/** Transparent adapter retained for source compatibility; all model output passes through. */
class StreamSanitizer {
    var reachedStop: Boolean = false
        private set

    fun accept(chunk: String): String = chunk

    fun finish(): String = ""
}
