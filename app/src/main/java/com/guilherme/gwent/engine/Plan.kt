package com.guilherme.gwent.engine

import kotlin.math.ceil
import kotlin.math.roundToInt

/** Regras do WhatsApp para figurinhas. */
object Limits {
    const val SIZE = 512
    const val TRAY = 96
    const val STATIC_MAX_BYTES = 100 * 1024
    const val ANIMATED_MAX_BYTES = 500 * 1024
    const val TRAY_MAX_BYTES = 50 * 1024
    const val MAX_DURATION_MS = 10_000L
    const val MAX_STICKERS = 30
    const val MIN_STICKERS = 3
    const val MAX_FPS = 30

    /** Margem de segurança abaixo do limite de 500 KB. */
    const val ANIMATED_TARGET_BYTES = ANIMATED_MAX_BYTES - 12 * 1024
    const val STATIC_TARGET_BYTES = STATIC_MAX_BYTES - 2 * 1024
}

/** Uma tentativa de compressão: quadros por segundo e qualidade (0–100). */
data class Attempt(val fps: Int, val quality: Float)

/** Lógica pura (testável) de como espremer uma animação no limite de tamanho. */
object Plan {

    /** Tentativas em ordem, da mais bonita (e pesada) para a mais leve. */
    fun attempts(maxFps: Int, minFps: Int = 0): List<Attempt> {
        val top = maxFps.coerceIn(1, Limits.MAX_FPS)
        if (minFps > 0) {
            // Prioridade "Fluidez": nunca abaixo de minFps; a qualidade pode cair bastante
            val floor = minOf(minFps, top)
            val fl = listOf(top, 24, minFps).filter { it in floor..top }.distinct()
            val l = mutableListOf<Attempt>()
            fl.forEachIndexed { i, f ->
                (if (i == 0) listOf(50f, 35f, 22f, 12f, 5f) else listOf(22f, 12f, 5f)).forEach { l += Attempt(f, it) }
            }
            return l
        }
        // fluidez primeiro: baixa a qualidade antes de tirar quadros (figurinha "travada" incomoda mais)
        val fpsList = listOf(top, 24, 20, 15, 12, 10, 8, 6).filter { it <= top }.distinct()
        val list = mutableListOf<Attempt>()
        fpsList.forEachIndexed { i, f ->
            val qs = if (i == 0) listOf(78f, 64f, 52f, 42f, 34f, 26f) else listOf(30f, 22f)
            qs.forEach { list += Attempt(f, it) }
        }
        val last = fpsList.last()
        list += Attempt(last, 15f)
        list += Attempt(last, 6f)
        return list
    }

    /** Quantas tentativas pular, conforme o quanto o arquivo passou do limite. */
    fun skip(size: Long, limit: Long): Int = when {
        size > limit * 3 -> 5
        size > limit * 2 -> 3
        size > limit * 1.4 -> 2
        else -> 1
    }

    /** Número de quadros de uma animação com essa duração e fps. */
    fun frameCount(durationMs: Long, fps: Int): Int = frameCount(durationMs, fps.toDouble())
    fun frameCount(durationMs: Long, fps: Double): Int =
        maxOf(1, ceil(durationMs * fps / 1000.0 - 1e-9).toInt())

    /** Momento (ms, a partir do início do trecho) do quadro k. */
    fun frameTime(k: Int, fps: Int): Int = frameTime(k, fps.toDouble())
    fun frameTime(k: Int, fps: Double): Int = (k * 1000.0 / fps).roundToInt()

    /** Velocidades oferecidas no editor. */
    val speeds = listOf(0.5f, 1f, 1.5f, 2f, 3f)

    /** Trecho máximo da mídia original para a figurinha não passar de 10 s. */
    fun maxSpan(speed: Float): Long = (Limits.MAX_DURATION_MS * speed).toLong()

    /**
     * Os quadros foram guardados a [storedFps]. Para montar a animação a [fps],
     * devolve qual quadro guardado usar em cada posição.
     */
    fun pick(storedCount: Int, storedFps: Int, durationMs: Long, fps: Int): List<Int> {
        val n = frameCount(durationMs, fps)
        return List(n) { k ->
            val t = k * 1000.0 / fps
            (t * storedFps / 1000.0).roundToInt().coerceIn(0, storedCount - 1)
        }
    }

    /** Abaixo disso a animação já parece travada. */
    const val SMOOTH_FPS = 12
    /** Prioridade "Fluidez": mínimo de quadros por segundo. */
    const val SMOOTH_MIN_FPS = 20

    /**
     * Se a figurinha precisou cair para [fps] para caber, sugere um trecho mais curto (ms, já na
     * velocidade da figurinha) que deve caber com ~15 fps. Null se não precisar.
     */
    fun shorterFor(fps: Int, durationMs: Long): Long? {
        if (fps >= SMOOTH_FPS || durationMs <= 1_500) return null
        val ms = (durationMs * fps / 15.0 / 500).toLong() * 500
        return ms.coerceAtLeast(1_000).takeIf { it < durationMs }
    }

    /** Duração inicial sugerida para um trecho (curto fica mais nítido). */
    fun defaultEnd(durationMs: Long): Long = minOf(durationMs, 5_000L)

    /** Corrige um trecho escolhido pelo usuário para caber nas regras. */
    fun clampRange(start: Long, end: Long, total: Long, maxSpan: Long = Limits.MAX_DURATION_MS): Pair<Long, Long> {
        val s = start.coerceIn(0, maxOf(0, total - 100))
        var e = end.coerceIn(s + 100, maxOf(s + 100, total))
        if (e - s > maxSpan) e = s + maxSpan
        return s to e
    }

    /** Quantas figurinhas repetir para o pacote chegar ao mínimo do WhatsApp. */
    fun padded(count: Int): List<Int> =
        if (count == 0) emptyList()
        else List(maxOf(count, Limits.MIN_STICKERS)) { it % count }
}
