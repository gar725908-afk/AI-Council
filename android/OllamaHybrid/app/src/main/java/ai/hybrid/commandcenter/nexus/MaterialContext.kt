package ai.hybrid.commandcenter.nexus

/** Serializes the full attachment with its source and the owner's question. */
object MaterialContext {

    const val MATERIAL_BEGIN = "<<<МАТЕРИАЛ ИЗ АРХИВА>>>"
    const val MATERIAL_END = "<<<КОНЕЦ МАТЕРИАЛА>>>"
    const val DEFAULT_MAX_CHARS = Int.MAX_VALUE

    @Suppress("UNUSED_PARAMETER")
    fun buildPrompt(name: String, text: String, maxChars: Int = DEFAULT_MAX_CHARS): String {
        val sourceName = name.trim().ifBlank { "материал" }
        return buildString {
            appendLine(MATERIAL_BEGIN)
            appendLine("Источник: $sourceName")
            appendLine(text)
            appendLine(MATERIAL_END)
            appendLine()
            append("Вопрос: ")
        }
    }
}
