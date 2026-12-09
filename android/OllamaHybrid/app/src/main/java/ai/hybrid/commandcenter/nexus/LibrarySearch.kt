package ai.hybrid.commandcenter.nexus

/**
 * Lexical search over imported materials with real citations: every match
 * carries its source item and character position, and the snippet is an
 * exact quote from the stored text — never a paraphrase (handoff 4.7:
 * search with citation of the source).
 */
object LibrarySearch {

    data class Doc(val id: String, val name: String, val text: String)

    data class Match(
        val itemId: String,
        val itemName: String,
        val score: Int,
        val snippet: String,
        val positionChars: Int
    )

    private const val MIN_TERM_LENGTH = 1

    fun terms(query: String): List<String> = query
        .lowercase()
        .split(Regex("[^\\p{L}\\p{N}]+"))
        .filter { it.length >= MIN_TERM_LENGTH }
        .distinct()

    @Suppress("UNUSED_PARAMETER")
    fun search(docs: List<Doc>, query: String, limit: Int = Int.MAX_VALUE): List<Match> {
        val queryTerms = terms(query)
        if (queryTerms.isEmpty()) return emptyList()
        return docs.mapNotNull { doc -> scoreDoc(doc, queryTerms) }
            .sortedWith(compareByDescending<Match> { it.score }.thenBy { it.itemName })
    }

    private fun scoreDoc(doc: Doc, queryTerms: List<String>): Match? {
        val lower = doc.text.lowercase()
        var score = 0
        var firstPosition = -1
        for (term in queryTerms) {
            var index = lower.indexOf(term)
            if (index >= 0 && (firstPosition == -1 || index < firstPosition)) {
                firstPosition = index
            }
            while (index >= 0) {
                score++
                index = lower.indexOf(term, index + term.length)
            }
        }
        if (score == 0 || firstPosition < 0) return null
        return Match(
            itemId = doc.id,
            itemName = doc.name,
            score = score,
            snippet = snippetAt(doc.text, firstPosition),
            positionChars = firstPosition
        )
    }

    /** Returns the complete source text; no excerpt length budget is applied. */
    @Suppress("UNUSED_PARAMETER")
    fun snippetAt(text: String, position: Int): String = text
}
}
