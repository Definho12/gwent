package com.guilherme.gwent

import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.guilherme.gwent.data.Packs
import com.guilherme.gwent.data.StickerProvider
import com.guilherme.gwent.engine.Audio
import com.guilherme.gwent.engine.Caption
import com.guilherme.gwent.engine.Framing
import com.guilherme.gwent.engine.GifSource
import com.guilherme.gwent.engine.Limits
import com.guilherme.gwent.engine.Links
import com.guilherme.gwent.engine.PinterestPrivateException
import com.guilherme.gwent.engine.MadeSticker
import com.guilherme.gwent.engine.Maker
import com.guilherme.gwent.engine.NativeWebp
import com.guilherme.gwent.engine.Sources
import com.guilherme.gwent.engine.StaticSource
import com.guilherme.gwent.engine.VideoSource
import com.guilherme.gwent.engine.WebpSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Teste de ponta a ponta do motor, rodando num emulador no GitHub. */
@RunWith(AndroidJUnit4::class)
class EngineTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val testCtx = InstrumentationRegistry.getInstrumentation().context

    private fun asset(name: String): Uri {
        val f = File(ctx.cacheDir, name)
        testCtx.assets.open(name).use { input -> f.outputStream().use { input.copyTo(it) } }
        return Uri.fromFile(f)
    }

    private fun checkAnimated(name: String, made: MadeSticker, ms: Long): Int {
        val h = NativeWebp.decoderNew(made.webp)
        assertTrue("$name: decodificar", h != 0L)
        val info = NativeWebp.decoderInfo(h)!!
        val px = IntArray(info[0] * info[1])
        var last = 0
        while (true) { val t = NativeWebp.decoderNext(h, px); if (t < 0) break; last = t }
        NativeWebp.decoderFree(h)
        Report.log("$name: ${made.webp.size / 1024} KB, ${info[0]}x${info[1]}, ${info[2]} quadros, ${last} ms, feito em ${ms} ms")
        assertEquals(512, info[0]); assertEquals(512, info[1])
        assertTrue("$name: precisa ser animada", info[2] > 1)
        assertTrue("$name: tamanho", made.webp.size <= Limits.ANIMATED_MAX_BYTES)
        assertTrue("$name: duração", last <= Limits.MAX_DURATION_MS)
        checkTray(name, made)
        return last
    }

    private fun checkTray(name: String, made: MadeSticker) {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(made.tray, 0, made.tray.size, o)
        assertEquals("$name: ícone", 96, o.outWidth)
        assertTrue("$name: ícone pesado", made.tray.size <= Limits.TRAY_MAX_BYTES)
    }

    private fun animate(name: String, startMs: Long, endMs: Long, caption: Caption? = null): MadeSticker {
        val src = Sources.open(ctx, asset(name))
        Report.log("$name: ${src.javaClass.simpleName} ${src.width}x${src.height}, ${src.durationMs} ms, ${src.nativeFps} fps")
        val t0 = SystemClock.elapsedRealtime()
        val made = Maker.makeAnimated(src, startMs, endMs, Framing.fill(src.width, src.height), caption, ctx.cacheDir, {})
        val ms = SystemClock.elapsedRealtime() - t0
        src.close()
        checkAnimated(name, made, ms)
        return made
    }

    @Test fun photoBecomesStaticSticker() {
        val src = Sources.open(ctx, asset("photo.jpg"))
        assertTrue(src is StaticSource)
        assertEquals(1600, src.width)
        val t0 = SystemClock.elapsedRealtime()
        val made = Maker.makeStatic(src.frameAt(0, 2048), src.width, src.height, Framing.fill(src.width, src.height), Caption("Bom dia grupo"))
        Report.log("photo.jpg: ${made.webp.size / 1024} KB em ${SystemClock.elapsedRealtime() - t0} ms")
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(made.webp, 0, made.webp.size, o)
        assertEquals(512, o.outWidth); assertEquals(512, o.outHeight)
        assertTrue(made.webp.size <= Limits.STATIC_MAX_BYTES)
        checkTray("photo", made)
        Report.saveSticker("static.webp", made.webp)
    }

    @Test fun gif() {
        val src = Sources.open(ctx, asset("anim.gif"))
        assertTrue(src is GifSource); src.close()
        animate("anim.gif", 0, 10_000)
    }

    @Test fun animatedWebp() {
        val src = Sources.open(ctx, asset("anim.webp"))
        assertTrue(src is WebpSource); src.close()
        animate("anim.webp", 0, 10_000)
    }

    @Test fun video() {
        val src = Sources.open(ctx, asset("clip.mp4"))
        assertTrue(src is VideoSource); src.close()
        val made = animate("clip.mp4", 0, 4_000, Caption("Kkkkk"))
        Report.saveSticker("video.webp", made.webp)
        // fluidez: vídeo de 30 fps tem que sair com pelo menos 20 quadros por segundo
        val h = NativeWebp.decoderNew(made.webp)
        val frames = NativeWebp.decoderInfo(h)!![2]
        NativeWebp.decoderFree(h)
        Report.log("clip.mp4: ${frames / 4.0} quadros por segundo")
        assertTrue("clip.mp4 travado: ${frames / 4.0} fps", frames / 4.0 >= 20)
    }

    /** Gravação grande (2560×1440 a 60 fps, como a do ShadowPlay): rápida e sem quadros repetidos. */
    @Test fun bigVideo60fps() {
        val src = Sources.open(ctx, asset("big60.mp4"))
        Report.log("big60: ${src.width}x${src.height}, ${src.durationMs} ms, ${src.nativeFps} fps")
        val hashes = ArrayList<Int>()
        val t0 = SystemClock.elapsedRealtime()
        src.forEachFrame(0, 2_000, 30.0) { b, _ ->
            val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
            hashes += px.contentHashCode()
            if (hashes.size == 30) Report.saveSticker("big60-quadro.png", java.io.ByteArrayOutputStream().also {
                b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray())
        }
        val ms = SystemClock.elapsedRealtime() - t0
        val repeats = hashes.zipWithNext().count { (a, b) -> a == b }
        Report.log("big60: ${hashes.size} quadros em $ms ms, repetidos=$repeats")
        src.close()
        assertEquals(60, hashes.size)
        assertEquals("quadros repetidos (figurinha travada)", 0, repeats)
        animate("big60.mp4", 0, 2_000)
    }

    /** Vídeo com movimento médio: com a mescla de quadros já tem que sair com ≥12 fps. */
    @Test fun mediumMotion() {
        val src = Sources.open(ctx, asset("medio.mp4"))
        val t0 = SystemClock.elapsedRealtime()
        val made = Maker.makeAnimated(src, 0, 4_000, Framing.fill(src.width, src.height), null, ctx.cacheDir, {})
        src.close()
        Report.log("movimento médio: fluid=${made.fluid}, ${made.fps} fps, ${made.webp.size / 1024} KB, em ${SystemClock.elapsedRealtime() - t0} ms")
        checkAnimated("medio.mp4", made, SystemClock.elapsedRealtime() - t0)
        assertTrue("travado: ${made.fps} fps", made.fps >= 12)
    }

    /** Vídeo que mexe demais (chiadeira): só o modo fluido resolve, e tem que dar ≥12 fps. */
    @Test fun fluidMode() {
        val src = Sources.open(ctx, asset("noise.mp4"))
        val t0 = SystemClock.elapsedRealtime()
        val made = Maker.makeAnimated(src, 0, 4_000, Framing.fill(src.width, src.height), Caption("Teste"), ctx.cacheDir, {})
        src.close()
        Report.log("modo fluido: fluid=${made.fluid}, ${made.fps} fps, ${made.webp.size / 1024} KB, em ${SystemClock.elapsedRealtime() - t0} ms")
        checkAnimated("medio.mp4", made, SystemClock.elapsedRealtime() - t0)
        Report.saveSticker("fluido.webp", made.webp)
        assertTrue("devia usar o modo fluido", made.fluid)
        assertTrue("modo fluido travado: ${made.fps} fps", made.fps >= 12)
    }

    /** Formato "Mais fluida (teste)": 384 px, todos os quadros inteiros, até 590 KB, 10 s. */
    @Test fun liteFormat() {
        val src = Sources.open(ctx, asset("medio.mp4"))
        val t0 = SystemClock.elapsedRealtime()
        val made = Maker.makeAnimated(src, 0, src.durationMs, Framing.fill(src.width, src.height), Caption("Teste"), ctx.cacheDir, {}, lite = true)
        src.close()
        val ms = SystemClock.elapsedRealtime() - t0
        val b = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(made.webp, 0, made.webp.size, b)
        Report.log("formato fluido (teste): ${b.outWidth}x${b.outHeight}, ${made.fps} fps, ${made.durationMs} ms, ${made.webp.size / 1024} KB, fluid=${made.fluid}, em $ms ms")
        Report.saveSticker("lite.webp", made.webp)
        assertTrue(made.lite)
        assertEquals(384, b.outWidth)
        assertTrue("grande demais: ${made.webp.size}", made.webp.size <= com.guilherme.gwent.engine.Limits.LITE_TARGET_BYTES)
    }

    /** Laboratório: as versões sem regras saem do tamanho pedido e cabem no limite de cada uma. */
    @Test fun labFormats() {
        for (f in com.guilherme.gwent.engine.Format.LAB) {
            val src = Sources.open(ctx, asset("noise.mp4"))
            val t0 = SystemClock.elapsedRealtime()
            val made = Maker.makeAnimated(src, 0, src.durationMs, Framing.fill(src.width, src.height), null, ctx.cacheDir, {}, format = f)
            src.close()
            val b = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(made.webp, 0, made.webp.size, b)
            Report.log("lab ${f.label}: ${b.outWidth}px, ${made.fps} fps, ${made.webp.size / 1024} KB, fluid=${made.fluid}, em ${SystemClock.elapsedRealtime() - t0} ms")
            assertEquals(f.side, b.outWidth)
            assertEquals(f.tag, made.tag)
            assertTrue(made.webp.size <= f.bytes)
        }
    }

    @Test fun rotatedVideo() {
        val src = Sources.open(ctx, asset("rotated.mp4"))
        Report.log("rotated.mp4: ${src.width}x${src.height}")
        assertEquals(720, src.width); assertEquals(1280, src.height)
        val f = src.frameAt(500, 800)
        Report.log("rotated.mp4 quadro: ${f.width}x${f.height}")
        assertTrue(f.height > f.width)
        src.close()
        animate("rotated.mp4", 0, 3_000)
    }

    /** Link real que o Guilherme mandou (pin com GIF). */
    @Test fun pinterestLink() {
        val link = "https://pin.it/3A3P3jqK9"
        val media = try { Links.findMedia(link) } catch (e: Exception) { Report.log("pinterest: ERRO ${e.javaClass.simpleName}: ${e.message}"); throw e }
        Report.log("pinterest: mídia = $media")
        Links.trace.forEach { Report.log("pinterest · $it") }
        val f = Links.fetch(link, File(ctx.cacheDir, "links")) {}
        Report.log("pinterest: baixou ${f.name} (${f.length() / 1024} KB)")
        val src = Sources.open(ctx, Uri.fromFile(f))
        Report.log("pinterest: ${src.javaClass.simpleName} ${src.width}x${src.height}, ${src.durationMs} ms, ${src.nativeFps} fps")
        assertTrue("pinterest: precisa ser animado", src.animated)
        val t0 = SystemClock.elapsedRealtime()
        val made = Maker.makeAnimated(src, 0, minOf(src.durationMs, 5_000), Framing.fit(src.width, src.height), null, ctx.cacheDir, {})
        src.close()
        checkAnimated("pinterest", made, SystemClock.elapsedRealtime() - t0)
        Report.saveSticker("pinterest.webp", made.webp)
    }

    /** Segundo link real que ele mandou: pin escondido (sem conta) → tem que pedir login, nunca a imagem genérica. */
    @Test fun pinterestPrivatePin() {
        val link = "https://pin.it/7vJj846RC"
        var err: Exception? = null
        try {
            Report.log("pinterest2: mídia = ${Links.findMedia(link)}")
        } catch (e: Exception) { err = e }
        Links.trace.forEach { Report.log("pinterest2 · $it") }
        Report.log("pinterest2: ${err?.javaClass?.simpleName}: ${err?.message}")
        assertTrue("pinterest2: devia pedir login", err is PinterestPrivateException)
    }

    @Test fun speed() {
        val v = Sources.open(ctx, asset("clip.mp4"))
        val fast = Maker.makeAnimated(v, 0, 4_000, Framing.fill(v.width, v.height), null, ctx.cacheDir, {}, speed = 2f)
        v.close()
        val fastMs = checkAnimated("clip.mp4 2x", fast, 0)
        assertTrue("2x: ~2 s, deu $fastMs", fastMs in 1800..2200)
        val g = Sources.open(ctx, asset("anim.gif"))
        val slow = Maker.makeAnimated(g, 0, g.durationMs, Framing.fill(g.width, g.height), null, ctx.cacheDir, {}, speed = 0.5f)
        val expected = g.durationMs * 2
        g.close()
        val slowMs = checkAnimated("anim.gif 0.5x", slow, 0)
        assertTrue("0.5x: ~$expected ms, deu $slowMs", slowMs in (expected - 250)..(expected + 250))
        // 3x num trecho de 30 s ficaria com 10 s; aqui o vídeo tem 4 s
        val v3 = Sources.open(ctx, asset("clip.mp4"))
        val f3 = Maker.makeAnimated(v3, 0, 4_000, Framing.fill(v3.width, v3.height), null, ctx.cacheDir, {}, speed = 3f)
        v3.close()
        checkAnimated("clip.mp4 3x", f3, 0)
    }

    /** Figurinha com som: áudio no tempo certo, Opus mono 48 kHz, sem buracos, regras do WhatsApp. */
    @Test fun soundSticker() {
        val uri = asset("clip_audio.mp4")
        assertTrue("clip_audio tem som", Audio.hasAudio(ctx, uri))
        assertTrue("clip sem som", !Audio.hasAudio(ctx, asset("clip.mp4")))

        // o apito está em 2,0–2,5 s do vídeo; cortando de 1,5 s, ele tem que cair em 0,5–1,0 s
        val pcm = Audio.extract(ctx, uri, 1_500, 4_000)
        assertEquals("amostras de 2,5 s a 48 kHz", 120_000, pcm.size)
        fun rms(fromMs: Int, toMs: Int): Double {
            var s = 0.0
            for (i in fromMs * 48 until toMs * 48) s += pcm[i].toDouble() * pcm[i]
            return Math.sqrt(s / ((toMs - fromMs) * 48))
        }
        val before = rms(300, 480); val during = rms(520, 980); val after = rms(1_020, 1_200)
        Report.log("som: rms antes=${before.toInt()} durante=${during.toInt()} depois=${after.toInt()}")
        assertTrue("apito no lugar certo", during > before * 8 && during > after * 8)
        // borda do apito com precisão de ~10 ms
        var edge = -1
        for (ms in 400 until 700) if (rms(ms, ms + 5) > during / 3) { edge = ms; break }
        Report.log("som: apito começa em $edge ms (esperado 500)")
        assertTrue("começo do apito em ${edge} ms", edge in 485..515)

        val t0 = SystemClock.elapsedRealtime()
        val opus = Audio.makeSound(ctx, uri, 1_500, 4_000)
        val r = OggCheck.check(opus)
        Report.log("som: ${r.bytes} bytes, ${r.durationMs} ms, ${r.pages} páginas, buracos=${r.gaps}, OggOpus=${r.oggOpus}, em ${SystemClock.elapsedRealtime() - t0} ms")
        assertTrue(r.oggOpus); assertEquals(0, r.gaps); assertEquals(2_500L, r.durationMs)
        assertTrue(r.bytes <= Audio.MAX_SOUND_BYTES)
        Report.saveSticker("som.opus", opus)

        // 10 s cravados (limite) e 2x de velocidade
        val ten = OggCheck.check(Audio.makeSound(ctx, uri, 0, 6_000, 0.6f))
        Report.log("som 0,6x de 6 s: ${ten.durationMs} ms, ${ten.bytes} bytes, buracos=${ten.gaps}")
        assertEquals(10_000L, ten.durationMs); assertEquals(0, ten.gaps)
        val fast = OggCheck.check(Audio.makeSound(ctx, uri, 1_000, 5_000, 2f))
        assertEquals(2_000L, fast.durationMs); assertEquals(0, fast.gaps)

        // vai para um pacote: provider entrega o som, completa o pacote e muda a versão
        val v = Sources.open(ctx, uri)
        val made = Maker.makeAnimated(v, 1_500, 4_000, Framing.fill(v.width, v.height), null, ctx.cacheDir, {}).withSound(opus)
        v.close()
        val pack0 = Packs.create(ctx, true, "Com som")
        val pack = Packs.add(ctx, made, pack0.id)
        assertTrue("versão mudou", pack.version > pack0.version)
        val auth = StickerProvider.authority(ctx.packageName)
        val rows = mutableListOf<Pair<String, String>>()
        ctx.contentResolver.query(Uri.parse("content://$auth/stickers/${pack.id}"), null, null, null, null)!!.use { c ->
            val si = c.getColumnIndexOrThrow("sticker_sound_file_name")
            while (c.moveToNext()) rows += c.getString(0) to c.getString(si)
        }
        Report.log("som no provider: $rows")
        assertEquals("pacote completado até 3", 3, rows.size)
        rows.forEach { (img, snd) ->
            assertTrue(snd.endsWith(".opus") && snd.length <= 128)
            ctx.contentResolver.openAssetFileDescriptor(Uri.parse("content://$auth/stickers_asset/${pack.id}/$snd"), "r")!!.use {
                assertEquals(opus.size.toLong(), it.length)
            }
            ctx.contentResolver.openAssetFileDescriptor(Uri.parse("content://$auth/stickers_asset/${pack.id}/$img"), "r")!!.close()
        }
        assertEquals("audio/ogg", ctx.contentResolver.getType(Uri.parse("content://$auth/stickers_asset/${pack.id}/${rows[0].second}")))
        ctx.contentResolver.query(Uri.parse("content://$auth/metadata/${pack.id}"), null, null, null, null)!!.use { c ->
            c.moveToFirst()
            assertEquals(pack.version.toString(), c.getString(c.getColumnIndexOrThrow("image_data_version")))
        }
        Packs.deletePack(ctx, pack.id)
    }

    /** O vídeo que ele pediu para testar (se estiver nos assets de teste). */
    @Test fun mamatoFluida() {
        val name = "mamato-fluida.mp4"
        if (!testCtx.assets.list("")!!.contains(name)) { Report.log("mamato: arquivo não está nos testes"); return }
        val uri = asset(name)
        val v = Sources.open(ctx, uri)
        val end = minOf(v.durationMs, 10_000L)
        Report.log("mamato: ${v.width}x${v.height}, ${v.durationMs} ms, ${v.nativeFps} fps, som=${Audio.hasAudio(ctx, uri)}")
        val t0 = SystemClock.elapsedRealtime()
        val made = Maker.makeAnimated(v, 0, end, Framing.fill(v.width, v.height), null, ctx.cacheDir, {})
        v.close()
        checkAnimated("mamato", made, SystemClock.elapsedRealtime() - t0)
        val opus = Audio.makeSound(ctx, uri, 0, end)
        val r = OggCheck.check(opus)
        Report.log("mamato som: ${r.bytes} bytes, ${r.durationMs} ms, buracos=${r.gaps}")
        assertTrue(r.oggOpus); assertEquals(0, r.gaps); assertEquals(end, r.durationMs)
        Report.saveSticker("mamato.webp", made.webp)
        Report.saveSticker("mamato.opus", opus)
    }

    @Test fun providerServesPackToWhatsApp() {
        val src = Sources.open(ctx, asset("photo.jpg"))
        val made = Maker.makeStatic(src.frameAt(0, 2048), src.width, src.height, Framing.fit(src.width, src.height), null)
        val pack = Packs.add(ctx, made, Packs.create(ctx, false, "Teste").id)
        val auth = StickerProvider.authority(ctx.packageName)
        val cr = ctx.contentResolver
        cr.query(Uri.parse("content://$auth/metadata/${pack.id}"), null, null, null, null)!!.use { c ->
            assertEquals(1, c.count); c.moveToFirst()
            assertEquals("Teste", c.getString(c.getColumnIndexOrThrow("sticker_pack_name")))
            assertEquals(0, c.getInt(c.getColumnIndexOrThrow("animated_sticker_pack")))
            val tray = c.getString(c.getColumnIndexOrThrow("sticker_pack_icon"))
            cr.openAssetFileDescriptor(Uri.parse("content://$auth/stickers_asset/${pack.id}/$tray"), "r")!!.use {
                assertTrue(it.length > 0)
            }
        }
        val names = mutableListOf<String>()
        cr.query(Uri.parse("content://$auth/stickers/${pack.id}"), null, null, null, null)!!.use { c ->
            while (c.moveToNext()) names += c.getString(0)
        }
        Report.log("provider: ${names.joinToString()}")
        assertEquals(3, names.size)
        assertEquals(3, names.toSet().size)
        names.forEach { n ->
            cr.openAssetFileDescriptor(Uri.parse("content://$auth/stickers_asset/${pack.id}/$n"), "r")!!.use {
                assertEquals(made.webp.size.toLong(), it.length)
            }
        }
        Packs.deletePack(ctx, pack.id)
    }
}

object Report {
    private val dir get() = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "shots").apply { mkdirs() }
    @Synchronized fun log(s: String) {
        android.util.Log.i("GwentTest", s)
        File(dir, "log.txt").appendText(s + "\n")
    }
    fun saveSticker(name: String, bytes: ByteArray) = File(dir, name).writeBytes(bytes)
    fun file(name: String) = File(dir, name)
}
