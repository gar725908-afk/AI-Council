package ai.hybrid.commandcenter.nexus

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Streams PCM from a user-selected file using the codecs installed on the device. */
internal fun decodeLocalAudio(
    context: Context,
    uri: Uri,
    checkActive: () -> Unit,
    onSample: (Float, Int) -> Unit
) {
    val source = MediaExtractor()
    try {
        val file = context.contentResolver.openAssetFileDescriptor(uri, "r")
            ?: throw IOException("Не удалось открыть аудиофайл.")
        file.use {
            if (it.declaredLength < 0) source.setDataSource(it.fileDescriptor)
            else source.setDataSource(it.fileDescriptor, it.startOffset, it.declaredLength)
        }
        val track = (0 until source.trackCount).firstOrNull {
            source.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: throw IOException("В файле нет звуковой дорожки.")
        val format = source.getTrackFormat(track)
        val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
        source.selectTrack(track)
        if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) {
            readRawAudio(source, format, checkActive, onSample)
            return
        }
        val decoder = MediaCodec.createDecoderByType(mime)
        try {
            decoder.configure(format, null, null, 0)
            decoder.start()
            decodeAudioTrack(source, decoder, format, checkActive, onSample)
        } finally {
            decoder.release()
        }
    } finally {
        source.release()
    }
}

private fun decodeAudioTrack(
    source: MediaExtractor,
    decoder: MediaCodec,
    track: MediaFormat,
    checkActive: () -> Unit,
    onSample: (Float, Int) -> Unit
) {
    val info = MediaCodec.BufferInfo()
    var inputDone = false
    var outputFormat = track
    while (true) {
        checkActive()
        if (!inputDone) {
            val index = decoder.dequeueInputBuffer(10_000)
            if (index >= 0) {
                val input = checkNotNull(decoder.getInputBuffer(index))
                val count = source.readSampleData(input, 0)
                if (count < 0) {
                    decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    decoder.queueInputBuffer(index, 0, count, source.sampleTime, 0)
                    source.advance()
                }
            }
        }
        val index = decoder.dequeueOutputBuffer(info, 10_000)
        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) outputFormat = decoder.outputFormat
        if (index < 0) continue
        try {
            if (info.size > 0) {
                val output = checkNotNull(decoder.getOutputBuffer(index))
                output.position(info.offset)
                output.limit(info.offset + info.size)
                readPcm(output, outputFormat, onSample)
            }
        } finally {
            decoder.releaseOutputBuffer(index, false)
        }
        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
    }
}

private fun readRawAudio(
    source: MediaExtractor,
    format: MediaFormat,
    checkActive: () -> Unit,
    onSample: (Float, Int) -> Unit
) {
    val suggested = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
        format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
    } else 0
    val sample = ByteBuffer.allocateDirect(suggested.coerceAtLeast(64 * 1024))
    while (true) {
        checkActive()
        sample.clear()
        val size = source.readSampleData(sample, 0)
        if (size < 0) return
        sample.position(0)
        sample.limit(size)
        readPcm(sample, format, onSample)
        source.advance()
    }
}

private fun readPcm(buffer: ByteBuffer, format: MediaFormat, onSample: (Float, Int) -> Unit) {
    val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
    val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
    // getInteger(key, fallback) was added in API 29.
    val encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
        format.getInteger(MediaFormat.KEY_PCM_ENCODING)
    } else AudioFormat.ENCODING_PCM_16BIT
    require(channels > 0 && rate > 0) { "В аудиодорожке указаны неверные параметры." }
    val bytesPerSample = when (encoding) {
        AudioFormat.ENCODING_PCM_8BIT -> 1
        AudioFormat.ENCODING_PCM_16BIT -> 2
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
        AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 4
        else -> throw IOException("Формат звукового потока не поддерживается.")
    }
    buffer.order(ByteOrder.LITTLE_ENDIAN)
    while (buffer.remaining() / bytesPerSample >= channels) {
        var mono = 0f
        repeat(channels) {
            mono += when (encoding) {
                AudioFormat.ENCODING_PCM_8BIT -> ((buffer.get().toInt() and 0xff) - 128) / 128f
                AudioFormat.ENCODING_PCM_16BIT -> buffer.short / 32_768f
                AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                    val low = buffer.get().toInt() and 0xff
                    val middle = buffer.get().toInt() and 0xff
                    val high = buffer.get().toInt()
                    ((high shl 16) or (middle shl 8) or low) / 8_388_608f
                }
                AudioFormat.ENCODING_PCM_32BIT -> buffer.int / 2_147_483_648f
                else -> buffer.float
            }
        }
        onSample(mono / channels, rate)
    }
}
