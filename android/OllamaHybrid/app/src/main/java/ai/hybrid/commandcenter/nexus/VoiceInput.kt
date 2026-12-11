package ai.hybrid.commandcenter.nexus

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.log10
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class VoiceInput(private val context: Context, private val scope: CoroutineScope) {
    sealed interface Event {
        data object Listening : Event
        data class Level(val rmsDb: Float) : Event
        data class Partial(val text: String) : Event
        data object Processing : Event
        data class Final(val text: String) : Event
        data class Error(val reason: String) : Event
    }

    private class Session {
        val finishing = AtomicBoolean()
        var job: Job? = null
    }

    private var active: Session? = null
    private var running: Job? = null

    fun start(onEvent: (Event) -> Unit) {
        val previous = running
        stop()
        val request = Session()
        active = request
        fun post(event: Event) {
            scope.launch(Dispatchers.Main.immediate) {
                if (active === request) onEvent(event)
            }
        }
        request.job = scope.launch(Dispatchers.Main.immediate) {
            previous?.join()
            val event = try {
                val transcript = recognize(request.finishing, ::post)
                if (transcript.isBlank()) Event.Error("Речь не распознана.") else Event.Final(transcript)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                Event.Error("Android отклонил доступ к микрофону.")
            } catch (error: Exception) {
                Event.Error(error.localizedMessage ?: "Не удалось распознать речь.")
            } catch (error: LinkageError) {
                android.util.Log.e("NexusSpeech", "Offline recognizer failed to load", error)
                Event.Error("Не удалось загрузить офлайн-распознавание.")
            }
            if (active === request) {
                active = null
                onEvent(event)
            }
        }
        running = request.job
    }

    /** Stop capturing, then decode the last buffered speech and complete this turn. */
    fun finish() {
        active?.finishing?.set(true)
    }

    fun stop() {
        val request = active
        active = null
        request?.job?.cancel()
    }

    private suspend fun recognize(finishing: AtomicBoolean, post: (Event) -> Unit): String =
        withContext(Dispatchers.IO) {
            coroutineScope {
                OfflineSpeechRecognition(context) { post(Event.Partial(it)) }.use { session ->
                    val audio = Channel<FloatArray>(Channel.UNLIMITED)
                    // Encoding can be slower than recording. Keep reading the mic while Whisper transcribes a segment.
                    val recorder = launch {
                        try {
                            captureMicrophone(finishing, { post(Event.Listening) }) { samples, db ->
                                audio.trySend(samples)
                                if (db != null) post(Event.Level(db))
                            }
                            audio.close()
                        } catch (error: Exception) {
                            audio.close(error)
                        }
                    }
                    try {
                        for (samples in audio) {
                            currentCoroutineContext().ensureActive()
                            session.accept(samples)
                            if (session.turnEnded) {
                                finishing.set(true)
                                break
                            }
                        }
                        post(Event.Processing)
                        session.finish()
                    } finally {
                        finishing.set(true)
                        audio.cancel()
                        withContext(NonCancellable) { recorder.cancelAndJoin() }
                    }
                }
            }
        }
}

@SuppressLint("MissingPermission")
private suspend fun captureMicrophone(
    finishing: AtomicBoolean,
    onStarted: () -> Unit,
    onFrame: (FloatArray, Float?) -> Unit
) {
    val channels = AudioFormat.CHANNEL_IN_MONO
    val encoding = AudioFormat.ENCODING_PCM_16BIT
    val minimum = AudioRecord.getMinBufferSize(SPEECH_SAMPLE_RATE, channels, encoding)
    if (minimum <= 0) throw IOException("Микрофон недоступен для записи.")
    val recording = AudioRecord.Builder()
        .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        .setAudioFormat(AudioFormat.Builder().setChannelMask(channels).setEncoding(encoding)
            .setSampleRate(SPEECH_SAMPLE_RATE).build())
        .setBufferSizeInBytes(maxOf(minimum * 2, SPEECH_FRAME_SIZE * 8))
        .build()
    try {
        if (finishing.get()) return
        recording.startRecording()
        if (recording.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            throw IOException("Android не запустил запись.")
        }
        onStarted()
        val frame = ShortArray(SPEECH_FRAME_SIZE)
        var filled = 0
        var frameNumber = 0
        fun emit() {
            val samples = FloatArray(frame.size) { frame[it] / 32_768f }
            val level = if (frameNumber++ % 2 == 0) {
                val rms = sqrt(samples.sumOf { (it * it).toDouble() } / samples.size)
                (20.0 * log10(rms.coerceAtLeast(0.001)) + 30.0).toFloat().coerceIn(-2f, 10f)
            } else null
            onFrame(samples, level)
        }
        while (!finishing.get()) {
            currentCoroutineContext().ensureActive()
            val count = recording.read(frame, filled, frame.size - filled, AudioRecord.READ_NON_BLOCKING)
            if (count < 0) throw IOException("Android прервал запись. Код ошибки $count.")
            if (count == 0) {
                delay(10)
            } else {
                filled += count
                if (filled == frame.size) {
                    emit()
                    filled = 0
                }
            }
        }
        if (filled > 0) {
            frame.fill(0, filled)
            emit()
        }
    } finally {
        try {
            if (recording.recordingState == AudioRecord.RECORDSTATE_RECORDING) recording.stop()
        } finally {
            recording.release()
        }
    }
}
