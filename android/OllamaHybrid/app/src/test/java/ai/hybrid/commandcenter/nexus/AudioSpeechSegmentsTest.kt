package ai.hybrid.commandcenter.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSpeechSegmentsTest {
    private val voice = FloatArray(SPEECH_FRAME_SIZE) { 0.25f }
    private val silence = FloatArray(SPEECH_FRAME_SIZE)

    @Test
    fun resumesAfterSeveralSecondsBeforeEndingTheTurn() {
        val detector = AudioSpeechSegments()
        repeat(30) { detector.accept(voice, 0.9f) }
        val firstPause = List(120) { detector.accept(silence, 0.05f) }.filterNotNull()
        assertEquals(1, firstPause.size)
        assertFalse(detector.turnEnded)
        repeat(12) { detector.accept(voice, 0.9f) }
        repeat(120) { detector.accept(silence, 0.05f) }
        assertFalse(detector.turnEnded)
        repeat(68) { detector.accept(silence, 0.05f) }
        assertTrue(detector.turnEnded)
    }

    @Test
    fun longAudioIsSplitWithoutDroppingSpeechOrEndingTheTurn() {
        val detector = AudioSpeechSegments()
        val count = 2_000
        val waveform = List(count) { detector.accept(voice, 0.9f) }.filterNotNull()
        assertTrue(waveform.size > 1)
        assertFalse(detector.turnEnded)
        val last = detector.flush()
        assertNotNull(last)
        assertEquals(count * SPEECH_FRAME_SIZE, waveform.sumOf { it.size } + last!!.size)
    }

    @Test
    fun resamplesAcrossInputBuffersAndEmitsTheFinalPartialFrame() {
        val frames = mutableListOf<FloatArray>()
        val resampler = SpeechAudioFrames(frames::add)
        repeat(1_539) { resampler.accept(0.5f, 48_000) }
        resampler.finish()
        assertEquals(2, frames.size)
        assertTrue(frames[0].all { it == 0.5f })
        assertEquals(0.5f, frames[1][0], 0f)
        assertTrue(frames[1].drop(1).all { it == 0f })
    }
}
