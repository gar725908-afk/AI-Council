package ai.hybrid.commandcenter.nexus

internal const val SPEECH_SAMPLE_RATE = 16_000
internal const val SPEECH_FRAME_SIZE = 512

/** Cuts audio for the recognizer while keeping the conversation open across short pauses. */
internal class AudioSpeechSegments {
    private val leading = ArrayDeque<FloatArray>()
    private val active = ArrayList<FloatArray>()
    private var speechFrames = 0
    private var silenceFrames = 0
    private var heardSpeech = false
    private var quietFrames = 0

    val turnEnded: Boolean
        get() = heardSpeech && quietFrames * SPEECH_FRAME_SIZE >= SPEECH_SAMPLE_RATE * 6

    fun accept(samples: FloatArray, probability: Float): FloatArray? {
        require(samples.size == SPEECH_FRAME_SIZE)
        val speaking = probability >= if (active.isEmpty()) 0.5f else 0.35f
        if (speaking) {
            quietFrames = 0
            silenceFrames = 0
            if (active.isEmpty()) {
                active.addAll(leading)
                leading.clear()
            }
            speechFrames++
            if (speechFrames >= 3) heardSpeech = true
        } else {
            if (heardSpeech && !turnEnded) quietFrames++
            if (active.isEmpty()) {
                if (leading.size == 8) leading.removeFirst()
                leading.addLast(samples)
                return null
            }
            silenceFrames++
        }
        active.add(samples)
        // Whisper reads up to 30 seconds at a time. This splits a continuous recording without ending the turn.
        return if (silenceFrames >= 20 || active.size * SPEECH_FRAME_SIZE >= 24 * SPEECH_SAMPLE_RATE) flush() else null
    }

    fun flush(): FloatArray? {
        val size = active.size - (silenceFrames - 4).coerceAtLeast(0)
        val result = if (speechFrames >= 3 && size > 0) {
            FloatArray(size * SPEECH_FRAME_SIZE).also { waveform ->
                repeat(size) { index -> active[index].copyInto(waveform, index * SPEECH_FRAME_SIZE) }
            }
        } else null
        active.clear()
        speechFrames = 0
        silenceFrames = 0
        return result
    }
}

/** Converts mono PCM to 16 kHz and feeds exact-size frames across arbitrary decoder buffers. */
internal class SpeechAudioFrames(private val onFrame: (FloatArray) -> Unit) {
    private var sourceRate = 0
    private var windowUnits = 0
    private var weightedSum = 0f
    private var frame = FloatArray(SPEECH_FRAME_SIZE)
    private var frameSize = 0

    fun accept(sample: Float, sampleRate: Int) {
        require(sampleRate > 0)
        if (sourceRate != sampleRate) {
            finishWindow()
            sourceRate = sampleRate
        }
        var units = SPEECH_SAMPLE_RATE
        while (units > 0) {
            val length = minOf(units, sourceRate - windowUnits)
            weightedSum += sample * length
            windowUnits += length
            units -= length
            if (windowUnits == sourceRate) finishWindow()
        }
    }

    fun finish() {
        finishWindow()
        if (frameSize > 0) {
            onFrame(frame)
            frame = FloatArray(SPEECH_FRAME_SIZE)
            frameSize = 0
        }
    }

    private fun finishWindow() {
        if (windowUnits == 0) return
        frame[frameSize++] = weightedSum / windowUnits
        weightedSum = 0f
        windowUnits = 0
        if (frameSize == frame.size) {
            val complete = frame
            frame = FloatArray(SPEECH_FRAME_SIZE)
            frameSize = 0
            onFrame(complete)
        }
    }
}
