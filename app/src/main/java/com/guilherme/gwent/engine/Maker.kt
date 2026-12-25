package com.guilherme.gwent.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

class TooBigException : Exception("Ficou pesada demais para o WhatsApp. Tente um trecho mais curto.")

/** Resultado pronto para ir para um pacote. */
class MadeSticker(
    val webp: ByteArray, val tray: ByteArray, val animated: Boolean, val sound: ByteArray? = null,
    /** Quadros por segundo e duração (ms) da animação que coube no limite. */
    val fps: Int = 0, val durationMs: Long = 0,
    /** Saiu no "modo fluido" (um pouco menor e mais suave para ter mais quadros). */
    val fluid: Boolean = false,
    /** Formato "Mais fluida (teste)": 384×384 e até 590 KB (fica num pacote separado). */
    val lite: Boolean = false,
    /** Laboratório: qual versão é ("" = normal); cada uma vai para o seu próprio pacote. */
    val tag: String = "",
    val label: String = "",
) {
    fun withSound(sound: ByteArray?) = MadeSticker(webp, tray, animated, sound, fps, durationMs, fluid, lite, tag, label)
}

/** Transforma a mídia + enquadramento + texto em arquivos que o WhatsApp aceita. */
/**
 * Formato da animação. O WhatsApp só aceita pacotes com 512×512 e até 500 KB (testado no celular dele
 * em 25/12: 384 px ou acima de 500 KB = pacote recusado). Todo quadro inteiro tirou as "rachaduras"
 * e quase não pesa mais.
 */
data class Format(val side: Int, val bytes: Int, val allKey: Boolean) {
    companion object {
        val NORMAL = Format(Limits.SIZE, Limits.ANIMATED_TARGET_BYTES, true)
    }
}

/** Visual "suavizado": vídeo ocupa [scale] do quadrado (resto transparente) e passa por [detail] px. */
data class Look(val scale: Float, val detail: Int)

object Maker {

    /** Figurinha parada: WebP 512×512 com até 100 KB. */
    fun makeStatic(bmp: Bitmap, srcW: Int, srcH: Int, framing: Framing, caption: Caption?): MadeSticker {
        val frame = Renderer.render(bmp, srcW, srcH, framing, caption)
        val webp = compressStatic(frame)
        return MadeSticker(webp, tray(frame), animated = false)
    }

    fun compressStatic(frame: Bitmap): ByteArray {
        // 1) sem perdas (fica perfeito em desenhos e recortes)
        val lossless = encode(frame, lossless = true, quality = 100)
        if (lossless.size <= Limits.STATIC_TARGET_BYTES) return lossless
        // 2) com perdas, baixando a qualidade até caber
        var q = 92
        while (q >= 10) {
            val b = encode(frame, lossless = false, quality = q)
            if (b.size <= Limits.STATIC_TARGET_BYTES) return b
            q -= if (q > 60) 8 else 10
        }
        throw TooBigException()
    }

    @Suppress("DEPRECATION")
    private fun encode(frame: Bitmap, lossless: Boolean, quality: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val fmt = if (Build.VERSION.SDK_INT >= 30) {
            if (lossless) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.WEBP_LOSSY
        } else Bitmap.CompressFormat.WEBP
        frame.compress(fmt, if (lossless) 100 else quality.coerceAtMost(99), out)
        return out.toByteArray()
    }

    /** Ícone 96×96 do pacote (PNG). */
    fun tray(frame: Bitmap): ByteArray {
        val small = Bitmap.createScaledBitmap(frame, Limits.TRAY, Limits.TRAY, true)
        val out = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.PNG, 100, out)
        var bytes = out.toByteArray()
        if (bytes.size > Limits.TRAY_MAX_BYTES) {
            val o2 = ByteArrayOutputStream()
            @Suppress("DEPRECATION")
            small.compress(Bitmap.CompressFormat.WEBP, 80, o2)
            bytes = o2.toByteArray()
        }
        return bytes
    }

    /**
     * Figurinha animada: WebP animado 512×512, até 10 s e 500 KB.
     * [progress] vai de 0 a 1.
     */
    fun makeAnimated(
        source: MediaSource,
        startMs: Long,
        endMs: Long,
        framing: Framing,
        caption: Caption?,
        cacheDir: File,
        progress: (Float) -> Unit,
        cancelled: () -> Boolean = { false },
        speed: Float = 1f,
        format: Format = Format.NORMAL,
        smooth: Boolean = false,
    ): MadeSticker {
        if (smooth) {
            // Prioridade "Fluidez": garante pelo menos SMOOTH_MIN_FPS, perdendo nitidez aos poucos
            val n = SMOOTH_LOOKS.size
            for ((i, look) in SMOOTH_LOOKS.withIndex()) {
                val made = try {
                    runAnimated(source, startMs, endMs, framing, caption, cacheDir, { progress((i + it) / (n + 1)) },
                        cancelled, speed, look, format, minFps = Plan.SMOOTH_MIN_FPS)
                } catch (e: TooBigException) { null }
                if (made != null) { progress(1f); return made }
            }
            // nem assim coube: segue o caminho normal (vai sair com menos quadros)
        }
        // 1ª tentativa: tamanho e nitidez normais
        val normal = try {
            runAnimated(source, startMs, endMs, framing, caption, cacheDir, { progress(it * 0.6f) }, cancelled, speed, null, format)
        } catch (e: TooBigException) { null }
        if (normal != null && normal.fps >= Plan.SMOOTH_FPS) { progress(1f); return normal }
        // Ficaria travada: "modo fluido" — figurinha um pouco menor e mais suave, quadros mesclados
        val fluid = try {
            runAnimated(source, startMs, endMs, framing, caption, cacheDir, { progress(0.6f + it * 0.4f) }, cancelled, speed, FLUID_LOOK, format)
        } catch (e: TooBigException) { null }
        progress(1f)
        return when {
            fluid != null && (normal == null || fluid.fps > normal.fps) -> fluid
            normal != null -> normal
            else -> throw TooBigException()
        }
    }

    /** No modo fluido, o vídeo ocupa 81% do quadrado (o resto fica transparente) e é suavizado a 288 px. */
    const val FLUID_SCALE = 0.81f
    private val FLUID_LOOK = Look(FLUID_SCALE, 288)
    /** Prioridade "Fluidez": degraus de suavização, do mais nítido ao mais suave. */
    private val SMOOTH_LOOKS = listOf(Look(1f, 320), Look(FLUID_SCALE, 288), Look(0.7f, 256), Look(0.6f, 224))

    private fun runAnimated(
        source: MediaSource, startMs: Long, endMs: Long, framing0: Framing, caption: Caption?,
        cacheDir: File, progress: (Float) -> Unit, cancelled: () -> Boolean, speed: Float, look: Look?,
        format: Format = Format.NORMAL, minFps: Int = 0,
    ): MadeSticker {
        val fluid = look != null
        val out = format.side            // lado do arquivo final
        val target = format.bytes
        val (s, e) = Plan.clampRange(startMs, endMs, source.durationMs, Plan.maxSpan(speed))
        // duração da figurinha (o trecho fica mais curto ou mais longo conforme a velocidade)
        val duration = minOf(Limits.MAX_DURATION_MS, Math.round((e - s) / speed.toDouble()).coerceAtLeast(100))
        val storedFps = (source.nativeFps * speed).roundToInt().coerceIn(4, Limits.MAX_FPS)
        val total = Plan.frameCount(duration, storedFps)
        val framing = if (look != null) Framing(framing0.scale * look.scale, framing0.dx * look.scale, framing0.dy * look.scale) else framing0
        val store = FrameStore(File(cacheDir, "frames.raw"), out)
        var trayBytes: ByteArray? = null
        try {
            // 1) desenha todos os quadros uma vez e guarda num arquivo temporário
            val canvasBmp = Bitmap.createBitmap(Limits.SIZE, Limits.SIZE, Bitmap.Config.ARGB_8888)
            val px = IntArray(out * out)
            val soften = Paint(Paint.FILTER_BITMAP_FLAG)
            source.forEachFrame(s, e, storedFps / speed.toDouble()) { bmp, k ->
                if (k >= total) return@forEachFrame
                if (cancelled()) throw InterruptedException()
                if (look != null) {
                    Renderer.render(bmp, source.width, source.height, framing, null, canvasBmp)
                    // suaviza: reduz e amplia de volta (tira detalhe fino, que é o que mais pesa)
                    val small = Bitmap.createScaledBitmap(canvasBmp, look.detail, look.detail, true)
                    canvasBmp.eraseColor(0)
                    val c = Canvas(canvasBmp)
                    c.drawBitmap(small, null, android.graphics.Rect(0, 0, Limits.SIZE, Limits.SIZE), soften)
                    small.recycle()
                    if (caption != null && caption.visible) Renderer.drawCaption(c, caption) // texto continua nítido
                } else {
                    Renderer.render(bmp, source.width, source.height, framing, caption, canvasBmp)
                }
                if (k == 0) trayBytes = tray(canvasBmp)
                if (out == Limits.SIZE) {
                    canvasBmp.getPixels(px, 0, out, 0, 0, out, out)
                } else {
                    // desenha em 512 (texto e enquadramento iguais) e reduz para o tamanho final
                    val scaled = Bitmap.createScaledBitmap(canvasBmp, out, out, true)
                    scaled.getPixels(px, 0, out, 0, 0, out, out)
                    scaled.recycle()
                }
                store.write(px)
                progress(0.45f * (k + 1) / total)
            }
            if (store.count == 0) throw UnsupportedMediaException("Não consegui ler os quadros.")

            // 2) tenta comprimir, baixando qualidade/fps até caber
            val attempts = Plan.attempts(storedFps, minFps)
            var i = 0
            var tried = 0
            while (i < attempts.size) {
                val a = attempts[i]
                val bytes = encode(store, storedFps, duration, a, cancelled, blend = fluid || a.fps <= 15, size = out, allKey = format.allKey) { f ->
                    val base = 0.45f + 0.55f * (tried / 3f).coerceAtMost(0.85f)
                    progress((base + f * 0.15f).coerceAtMost(0.98f))
                }
                tried++
                if (bytes.size <= target) {
                    progress(1f)
                    return MadeSticker(bytes, trayBytes!!, animated = true, fps = a.fps, durationMs = duration, fluid = fluid)
                }
                i += Plan.skip(bytes.size.toLong(), target.toLong())
                if (i >= attempts.size && attempts.last() != a) i = attempts.size - 1
            }
            throw TooBigException()
        } finally {
            store.close()
        }
    }

    private fun encode(
        store: FrameStore, storedFps: Int, duration: Long, a: Attempt,
        cancelled: () -> Boolean, blend: Boolean = false, size: Int = Limits.SIZE, allKey: Boolean = false,
        progress: (Float) -> Unit,
    ): ByteArray {
        val picks = Plan.pick(store.count, storedFps, duration, a.fps)
        // quadro-chave no máximo a cada ~4 s (e no mínimo a cada ~2 s);
        // no formato de teste, todo quadro é inteiro (como na figurinha do outro app: sem "rachaduras")
        val kmax = if (allKey) 1 else maxOf(8, a.fps * 4)
        val kmin = if (allKey) 0 else kmax / 2 + 1
        val enc = NativeWebp.encoderNew(size, size, kmin, kmax)
        if (enc == 0L) throw IllegalStateException("Falha ao iniciar o codificador")
        try {
            val px = IntArray(size * size)
            val mix = if (blend) Blender(px.size) else null
            picks.forEachIndexed { k, idx ->
                if (cancelled()) throw InterruptedException()
                if (mix != null) mix.read(store, storedFps, a.fps, k, px) else store.read(idx, px)
                val method = if (picks.size > 150) 3 else 4 // compressão melhor (arquivo menor) sem demorar demais
                if (!NativeWebp.encoderAdd(enc, px, Plan.frameTime(k, a.fps), a.quality, method)) {
                    throw IllegalStateException("Falha ao montar a animação")
                }
                progress((k + 1f) / picks.size)
            }
            val end = maxOf(duration.toInt(), Plan.frameTime(picks.size - 1, a.fps) + 10)
            return NativeWebp.encoderFinish(enc, end) ?: throw IllegalStateException("Falha ao finalizar a animação")
        } finally {
            NativeWebp.encoderFree(enc)
        }
    }
}

/**
 * Mescla os quadros guardados que caem no intervalo de cada quadro da figurinha (até 4): com menos
 * quadros por segundo, o movimento fica com um leve "borrão" em vez de pular — parece mais fluido.
 */
private class Blender(size: Int) {
    private val acc = IntArray(size * 4)
    private val tmp = IntArray(size)

    fun read(store: FrameStore, storedFps: Int, fps: Int, k: Int, out: IntArray) {
        val i0 = (k * storedFps.toDouble() / fps).roundToInt().coerceIn(0, store.count - 1)
        val i1 = ((k + 1) * storedFps.toDouble() / fps).roundToInt().coerceIn(i0 + 1, store.count)
        val m = minOf(4, i1 - i0)
        if (m <= 1) { store.read(i0, out); return }
        java.util.Arrays.fill(acc, 0)
        for (j in 0 until m) {
            store.read(i0 + j * (i1 - i0) / m, tmp)
            var q = 0
            for (c in tmp) {
                acc[q] += c ushr 24; acc[q + 1] += (c shr 16) and 0xFF
                acc[q + 2] += (c shr 8) and 0xFF; acc[q + 3] += c and 0xFF
                q += 4
            }
        }
        var q = 0
        for (p in out.indices) {
            out[p] = ((acc[q] / m) shl 24) or ((acc[q + 1] / m) shl 16) or ((acc[q + 2] / m) shl 8) or (acc[q + 3] / m)
            q += 4
        }
    }
}

/** Guarda quadros 512×512 num arquivo temporário (para não estourar a memória). */
class FrameStore(private val file: File, side: Int = Limits.SIZE) : AutoCloseable {
    private val frameBytes = side * side * 4
    private val raf = RandomAccessFile(file, "rw").apply { setLength(0) }
    private val buf: ByteBuffer = ByteBuffer.allocateDirect(frameBytes).order(ByteOrder.nativeOrder())
    var count = 0; private set

    fun write(px: IntArray) {
        buf.clear()
        buf.asIntBuffer().put(px)
        buf.position(0).limit(frameBytes)
        raf.channel.write(buf, count.toLong() * frameBytes)
        count++
    }

    fun read(i: Int, into: IntArray) {
        buf.clear()
        var pos = i.toLong() * frameBytes
        while (buf.hasRemaining()) {
            val n = raf.channel.read(buf, pos)
            if (n <= 0) break
            pos += n
        }
        buf.flip()
        buf.asIntBuffer().get(into)
    }

    override fun close() {
        try { raf.close() } catch (_: Exception) {}
        file.delete()
    }
}
