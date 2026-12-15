package ai.hybrid.commandcenter.nexus

import android.content.Context
import androidx.core.content.edit

// llama_pos is signed and the backend rounds the requested size up to 256.
const val MAX_CHAT_CONTEXT_TOKENS = Int.MAX_VALUE - 255

/** Zero is Auto. Existing and newly created conversations need no migration. */
internal class ChatContextStore(context: Context) {
    private val settings = context.applicationContext.getSharedPreferences("nexus_chat_context", Context.MODE_PRIVATE)

    fun read(id: String): Int = settings.getInt(id, 0)

    fun save(id: String, tokens: Int) {
        require(tokens in 0..MAX_CHAT_CONTEXT_TOKENS)
        settings.edit { if (tokens == 0) remove(id) else putInt(id, tokens) }
    }

    fun clear() = settings.edit { clear() }
}
