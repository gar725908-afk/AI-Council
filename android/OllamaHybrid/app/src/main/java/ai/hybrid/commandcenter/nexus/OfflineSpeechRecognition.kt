package ai.hybrid.commandcenter.nexus

import android.content.Context
import android.net.Uri
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One session owns its detector and native recognizer on a background worker. */
internal class OfflineSpeechRecognition(
    private val context: Context,
    private val onText: (String) -> Unit
) : AutoCloseable {
    private val detector = Vad(
        assetManager = context.assets,
        config = VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(model = "$ASSET_DIR/silero_vad.onnx"))
    )
    private val segments = AudioSpeechSegments()
    private var recognizer: OfflineRecognizer? = null
    private val transcript = StringBuilder()

    val turnEnded: Boolean get() = segments.turnEnded && transcript.isNotBlank()

    fun accept(samples: FloatArray) {
        segments.accept(samples, detector.compute(samples))?.let(::decode)
    }

    fun finish(): String {
        segments.flush()?.let(::decode)
        return transcript.toString()
    }

    private fun decode(samples: FloatArray) {
        val engine = recognizer ?: OfflineRecognizer(
            assetManager = context.assets,
            config = OfflineRecognizerConfig(
                modelConfig = OfflineModelConfig(
                    whisper = OfflineWhisperModelConfig(
                        encoder = "$ASSET_DIR/base-encoder.int8.onnx",
                        decoder = "$ASSET_DIR/base-decoder.int8.onnx",
                        language = "ru",
                        task = "transcribe"
                    ),
                    tokens = "$ASSET_DIR/base-tokens.txt",
                    numThreads = 2,
                    modelType = "whisper"
                )
            )
        ).also { recognizer = it }
        val stream = engine.createStream()
        val text = try {
            stream.acceptWaveform(samples, SPEECH_SAMPLE_RATE)
            engine.decode(stream)
            engine.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
        if (text.isNotBlank()) {
            if (transcript.isNotEmpty()) transcript.append(' ')
            transcript.append(text)
            onText(transcript.toString())
        }
    }

    override fun close() {
        try {
            recognizer?.release()
        } finally {
            detector.release()
        }
    }

    private companion object {
        const val ASSET_DIR = "nexus-speech"
    }
}

internal object AudioTranscription {
    private val extensions = setOf("aac", "amr", "flac", "m4a", "mka", "mp3", "oga", "ogg", "opus", "wav", "weba", "3ga")

    fun isAudio(name: String, mime: String?): Boolean =
        mime?.startsWith("audio/") == true || name.substringAfterLast('.', "").lowercase() in extensions

    suspend fun transcribe(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        val task = coroutineContext
        OfflineSpeechRecognition(context) { }.use { session ->
            val frames = SpeechAudioFrames {
                task.ensureActive()
                session.accept(it)
            }
            decodeLocalAudio(context, uri, { task.ensureActive() }, frames::accept)
            frames.finish()
            task.ensureActive()
            session.finish()
        }
    }
}
