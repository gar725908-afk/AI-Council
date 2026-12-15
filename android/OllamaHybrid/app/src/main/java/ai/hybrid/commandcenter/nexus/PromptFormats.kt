package ai.hybrid.commandcenter.nexus

/**
 * Turns a provider-neutral conversation into the exact text a local GGUF model
 * was trained on. A wrong format is the main reason small models "talk nonsense",
 * so every catalog model declares its [PromptStyle] and unknown files are
 * detected from the template stored inside the GGUF.
 */
object PromptFormats {
    /** Builds the prompt text, or returns null for [PromptStyle.NATIVE] (llama.cpp formats it itself). */
    fun build(style: PromptStyle, messages: List<ProviderMessage>): String? = when (style) {
        PromptStyle.QWEN_NOTHINK, PromptStyle.CHATML -> chatMl(messages)
        PromptStyle.GEMMA4 -> gemma4(messages)
        PromptStyle.NATIVE -> null
    }

    // Some built-in llama.cpp and Gemma templates only recognize two turn roles.
    // Label plain-text tool data explicitly so those templates cannot discard it.
    private fun portableTurns(messages: List<ProviderMessage>): List<ProviderMessage> =
        messages.mapNotNull { message ->
            when (message.role) {
                "user", "assistant" -> message
                "tool" -> ProviderMessage("user", "[tool]\n" + message.content)
                else -> null
            }
        }

    /** Templates without a system role receive supplied system text in their first user turn. */
    fun nativeMessages(messages: List<ProviderMessage>): List<ProviderMessage> {
        val system = messages.filter { it.role == "system" }.joinToString("\n\n") { it.content }
        val turns = portableTurns(messages)
        if (system.isBlank()) return turns
        val firstUser = turns.indexOfFirst { it.role == "user" }
        if (firstUser < 0) return listOf(ProviderMessage("user", system)) + turns
        return turns.mapIndexed { index, message ->
            if (index == firstUser) ProviderMessage("user", system + "\n\n" + message.content) else message
        }
    }

    private fun chatMl(messages: List<ProviderMessage>): String = buildString {
        val system = messages.filter { it.role == "system" }.joinToString("\n\n") { it.content }
        if (system.isNotBlank()) {
            append("<|im_start|>system\n").append(system).append("<|im_end|>\n")
        }
        messages.filter { it.role != "system" }.forEach { message ->
            append("<|im_start|>").append(message.role).append('\n')
            append(message.content).append("<|im_end|>\n")
        }
        append("<|im_start|>assistant\n")
    }

    /** Formats a Gemma 4 conversation; BOS is added by the tokenizer. */
    private fun gemma4(messages: List<ProviderMessage>): String = buildString {
        val system = messages.filter { it.role == "system" }.joinToString("\n\n") { it.content }
        if (system.isNotBlank()) append("<|turn>system\n").append(system).append("<turn|>\n")
        portableTurns(messages).forEach { message ->
            append("<|turn>").append(if (message.role == "assistant") "model" else "user").append('\n')
            append(message.content).append("<turn|>\n")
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
