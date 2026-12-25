package com.guilherme.gwent

/** As mesmas checagens que o WhatsApp faz no som (StickerPackValidator oficial) + checagem de buracos. */
object OggCheck {
    class Result(val oggOpus: Boolean, val durationMs: Long, val pages: Int, val gaps: Int, val bytes: Int)

    private fun startsWith(b: ByteArray, off: Int, s: String) =
        b.size >= off + s.length && s.indices.all { b[off + it] == s[it].code.toByte() }

    private fun samplesOf(p: ByteArray): Int {
        val toc = p[0].toInt() and 0xFF
        val cfg = toc shr 3
        val c = toc and 3
        val fs10 = when { // duração do quadro em décimos de ms
            cfg < 12 -> intArrayOf(100, 200, 400, 600)[cfg % 4]
            cfg < 16 -> intArrayOf(100, 200)[cfg % 2]
            else -> intArrayOf(25, 50, 100, 200)[cfg % 4]
        }
        val n = when (c) { 0 -> 1; 1, 2 -> 2; else -> p[1].toInt() and 0x3F }
        return fs10 * 48 * n / 10
    }

    fun check(b: ByteArray): Result {
        val oggOpus = b.size >= 47 && startsWith(b, 0, "OggS") && startsWith(b, 28, "OpusHead")
        val preSkip = (b[38].toInt() and 0xFF) or ((b[39].toInt() and 0xFF) shl 8)
        var pos = 0
        val granules = ArrayList<Long>()
        val pageSamples = ArrayList<Int>()
        while (pos + 27 <= b.size && startsWith(b, pos, "OggS")) {
            var g = 0L
            for (k in 7 downTo 0) g = (g shl 8) or (b[pos + 6 + k].toLong() and 0xFF)
            val nseg = b[pos + 26].toInt() and 0xFF
            var body = pos + 27 + nseg
            var cur = 0
            var samples = 0
            for (i in 0 until nseg) {
                val l = b[pos + 27 + i].toInt() and 0xFF
                cur += l
                if (l < 255) {
                    if (granules.size >= 2) samples += samplesOf(b.copyOfRange(body, body + cur))
                    body += cur; cur = 0
                }
            }
            granules += g; pageSamples += samples
            pos = body
        }
        var gaps = 0
        var total = 0L
        for (i in 2 until granules.size) {
            total += pageSamples[i]
            val last = i == granules.size - 1
            if (!last && granules[i] != total) gaps++
            if (last && !(granules[i] <= total && granules[i] > total - 1920)) gaps++
        }
        if (pos != b.size) gaps++ // sobra de bytes = arquivo quebrado
        // duração do jeito do WhatsApp: granule da última página menos o pre-skip, a 48 kHz
        val dur = ((granules.lastOrNull() ?: 0L) - preSkip) * 1000 / 48000
        return Result(oggOpus, dur, granules.size, gaps, b.size)
    }
}
