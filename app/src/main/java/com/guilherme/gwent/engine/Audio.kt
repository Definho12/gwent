package com.guilherme.gwent.engine

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Ponte para o codificador Opus (código em app/src/main/cpp/opus_core.c). */
object NativeOpus {
    init {
        System.loadLibrary("gwentwebp")
    }

    /** PCM 16 bits, mono, 48 kHz → arquivo .opus (Ogg Opus) completo. */
    @JvmStatic external fun encode(pcm: ShortArray, bitrate: Int): ByteArray?
}

class NoAudioException : Exception("Esse vídeo não tem som.")

/** Som das figurinhas: tira o áudio do trecho do vídeo e transforma no .opus que o WhatsApp aceita. */
object Audio {
    const val RATE = 48_000
    const val BITRATE = 32_000
    const val MAX_SOUND_BYTES = 256 * 1024
    const val MAX_SOUND_MS = 10_000L

    /** O arquivo tem uma faixa de áudio que o Android consegue ler? */
    fun hasAudio(context: Context, uri: Uri): Boolean {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(context, uri, null)
            audioTrack(ex) >= 0
        } catch (e: Exception) {
            false
        } finally {
            ex.release()
        }
    }

    private fun audioTrack(ex: MediaExtractor): Int {
        for (i in 0 until ex.trackCount) {
            val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) return i
        }
        return -1
    }

    /**
     * Som do trecho [startMs, endMs) do vídeo, já na [speed] escolhida (mais rápido = mais agudo),
     * em mono 48 kHz com volume ajustado. Sai com exatamente a duração da figurinha.
     */
    fun extract(context: Context, uri: Uri, startMs: Long, endMs: Long, speed: Float = 1f): ShortArray {
        val (rate, src) = decode(context, uri, startMs, endMs)
        val outMs = min(MAX_SOUND_MS, Math.round((endMs - startMs) / speed.toDouble()))
        val outN = (outMs * RATE / 1000).toInt()
        val mono = resample(src, rate, outN, speed)
        return toPcm16(normalize(mono))
    }

    /** Som pronto (.opus) ou null se o vídeo não tiver áudio. */
    fun makeSound(context: Context, uri: Uri, startMs: Long, endMs: Long, speed: Float = 1f): ByteArray {
        val pcm = extract(context, uri, startMs, endMs, speed)
        val bytes = NativeOpus.encode(pcm, BITRATE) ?: throw IllegalStateException("Falha ao gravar o som")
        if (bytes.size > MAX_SOUND_BYTES) throw IllegalStateException("Som grande demais")
        return bytes
    }

    /** Decodifica o áudio do trecho para mono (float), devolvendo a taxa original. */
    private fun decode(context: Context, uri: Uri, startMs: Long, endMs: Long): Pair<Int, FloatArray> {
        val ex = MediaExtractor()
        ex.setDataSource(context, uri, null)
        val track = audioTrack(ex)
        if (track < 0) { ex.release(); throw NoAudioException() }
        ex.selectTrack(track)
        val format = ex.getTrackFormat(track)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val startUs = startMs * 1000
        val endUs = endMs * 1000
        ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        // cada amostra vai para a posição do seu próprio horário: sem atraso nem adiantamento,
        // e se o áudio começar depois do vídeo (ou acabar antes), fica silêncio ali
        var out = FloatArray(((endMs - startMs) * rate / 1000).toInt())
        var outRate = rate
        var pcmFloat = false
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        try {
            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0 || ex.sampleTime > endUs + 200_000) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = codec.outputFormat
                        rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        if (rate != outRate) { outRate = rate; out = FloatArray(((endMs - startMs) * rate / 1000).toInt()) }
                        pcmFloat = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    }
                    outIdx >= 0 -> {
                        if (info.size > 0) {
                            val buf = codec.getOutputBuffer(outIdx)!!.order(ByteOrder.nativeOrder())
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            val frames = info.size / ((if (pcmFloat) 4 else 2) * channels)
                            val t0 = info.presentationTimeUs
                            // posição da primeira amostra deste pedaço dentro do trecho
                            val base = Math.round((t0 - startUs) * rate / 1_000_000.0).toInt()
                            for (i in 0 until frames) {
                                var sum = 0f
                                for (c in 0 until channels) {
                                    sum += if (pcmFloat) buf.float else buf.short / 32768f
                                }
                                val idx = base + i
                                if (idx >= 0 && idx < out.size) out[idx] = sum / channels
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
        } finally {
            try { codec.stop() } catch (_: Exception) {}
            codec.release()
            ex.release()
        }
        return rate to out
    }

    /**
     * Converte para 48 kHz em [outN] amostras, tocando [speed] vezes mais rápido.
     * Interpolação linear; ao encolher, faz média da janela (evita chiado).
     */
    fun resample(src: FloatArray, srcRate: Int, outN: Int, speed: Float): FloatArray {
        val out = FloatArray(outN)
        if (src.isEmpty()) return out
        val step = srcRate.toDouble() * speed / RATE // amostras da origem por amostra de saída
        for (i in 0 until outN) {
            val pos = i * step
            if (step > 1.0) {
                val a = floor(pos).toInt()
                val b = min(src.size, floor(pos + step).toInt().coerceAtLeast(a + 1))
                var s = 0f
                var n = 0
                for (k in a until b) if (k in src.indices) { s += src[k]; n++ }
                out[i] = if (n > 0) s / n else 0f
            } else {
                val a = floor(pos).toInt()
                val f = (pos - a).toFloat()
                val x0 = src.getOrElse(a) { 0f }
                val x1 = src.getOrElse(a + 1) { x0 }
                out[i] = x0 + (x1 - x0) * f
            }
        }
        return out
    }

    /** Deixa o volume parecido com o das outras figurinhas (nem estourado, nem baixinho). */
    fun normalize(x: FloatArray): FloatArray {
        if (x.isEmpty()) return x
        var sq = 0.0
        var peak = 0f
        for (v in x) { sq += v * v; peak = max(peak, abs(v)) }
        val rms = sqrt(sq / x.size).toFloat()
        if (rms < 1e-4f) return x // silêncio
        val target = 0.12f // ≈ -18 dBFS
        var gain = target / rms
        gain = min(gain, 0.89f / peak) // pico no máximo em -1 dBFS
        gain = gain.coerceIn(0.25f, 8f)
        return FloatArray(x.size) { (x[it] * gain).coerceIn(-1f, 1f) }
    }

    fun toPcm16(x: FloatArray): ShortArray = ShortArray(x.size) { (x[it] * 32767f).roundToInt().toShort() }
}
