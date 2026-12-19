package de.nicola.sprechklart

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder

/** Decode a user-selected document locally and pass bounded mono segments to Whisper. */
internal object AudioImport {
    fun transcribe(context: Context, uri: Uri, cancelled: () -> Boolean): String {
        require(uri.scheme == "content") { "Bitte eine Audiodatei über die Dateiauswahl öffnen." }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val index = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("Keine Audiospur gefunden.")
            extractor.selectTrack(index)
            val track = extractor.getTrackFormat(index)
            val mime = requireNotNull(track.getString(MediaFormat.KEY_MIME))
            val codec = MediaCodec.createDecoderByType(mime)
            try {
                codec.configure(track, null, null, 0)
                codec.start()
                return decode(context, extractor, codec, track, cancelled)
            } finally { codec.release() }
        } finally { extractor.release() }
    }

    private fun decode(context: Context, source: MediaExtractor, codec: MediaCodec, track: MediaFormat, cancelled: () -> Boolean): String {
        val info = MediaCodec.BufferInfo()
        var format = track
        var phase = 0L
        var sum = 0f
        var frames = 0
        val samples = FloatArray(16000 * 60)
        val parts = mutableListOf<String>()
        var count = 0
        var endOfInput = false
        fun flush() {
            if (count < 4800) { count = 0; return }
            val chunk = samples.copyOf(count)
            try {
                if (cancelled()) throw InterruptedException()
                val part = Engine.transcribe(context, chunk)
                if (part.isNotBlank()) parts.add(part)
            } finally { chunk.fill(0f); count = 0 }
        }
        try {
            while (!cancelled()) {
                if (!endOfInput) {
                    val slot = codec.dequeueInputBuffer(10000)
                    if (slot >= 0) {
                        val input = requireNotNull(codec.getInputBuffer(slot))
                        val size = source.readSampleData(input, 0)
                        endOfInput = size < 0
                        codec.queueInputBuffer(slot, 0, maxOf(0,size), if (endOfInput) 0 else source.sampleTime,
                            if (endOfInput) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        if (!endOfInput) source.advance()
                    }
                }
                val slot = codec.dequeueOutputBuffer(info, 10000)
                if (slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    format = codec.outputFormat
                    phase = 0; sum = 0f; frames = 0
                }
                if (slot < 0) continue
                try {
                    if (info.size > 0) {
                        val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        val encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) format.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                        require(rate > 0 && channels > 0 && encoding in listOf(AudioFormat.ENCODING_PCM_16BIT, AudioFormat.ENCODING_PCM_FLOAT)) { "Audioformat wird nicht unterstützt." }
                        val pcm = requireNotNull(codec.getOutputBuffer(slot)).duplicate().order(ByteOrder.nativeOrder())
                        pcm.position(info.offset); pcm.limit(info.offset + info.size)
                        val frameSize = channels * if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
                        while (pcm.remaining() >= frameSize) {
                            var mono = 0f
                            repeat(channels) { mono += if (encoding == AudioFormat.ENCODING_PCM_FLOAT) pcm.float else pcm.short / 32768f }
                            mono /= channels
                            sum += mono; frames++; phase += 16000L
                            if (phase >= rate) {
                                val value = sum / frames
                                while (phase >= rate) {
                                    samples[count++] = value; phase -= rate
                                    if (count == samples.size) flush()
                                }
                                sum = 0f; frames = 0
                            }
                        }
                    }
                } finally { codec.releaseOutputBuffer(slot, false) }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                    flush()
                    return parts.joinToString("\n\n")
                }
            }
            throw InterruptedException()
        } finally { samples.fill(0f) }
    }
}
