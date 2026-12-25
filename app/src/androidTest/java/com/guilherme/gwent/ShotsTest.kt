package com.guilherme.gwent

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Test
import org.junit.runner.RunWith

/** Abre o app como se a mídia viesse do "Compartilhar", cria figurinhas e tira prints. */
@RunWith(AndroidJUnit4::class)
class ShotsTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val device = UiDevice.getInstance(inst)

    private fun publish(asset: String, mime: String, video: Boolean): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gwent_${SystemClock.uptimeMillis()}_$asset")
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, if (video) "Movies/GwentTest" else "Pictures/GwentTest")
        }
        val col = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = ctx.contentResolver.insert(col, values)!!
        ctx.contentResolver.openOutputStream(uri)!!.use { out -> inst.context.assets.open(asset).use { it.copyTo(out) } }
        return uri
    }

    private fun share(uri: Uri, mime: String) {
        // Abre pelo shell (como faria outro app), sem travar o teste se algo der errado
        val cmd = "am start -a android.intent.action.SEND -t $mime --eu android.intent.extra.STREAM $uri " +
            "--grant-read-uri-permission -n ${ctx.packageName}/.MainActivity"
        inst.uiAutomation.executeShellCommand(cmd).close()
    }

    /** Espera um elemento, fechando avisos de "não está respondendo" do emulador. */
    private fun waitFor(sel: androidx.test.uiautomator.BySelector, ms: Long): androidx.test.uiautomator.UiObject2? {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) {
            device.findObject(By.text("Wait"))?.click()
            device.findObject(sel)?.let { return it }
            SystemClock.sleep(500)
        }
        return null
    }

    private fun need(what: String, found: Any?) {
        if (found == null) {
            device.takeScreenshot(Report.file("erro-$what.png"))
            Report.file("erro-$what.xml").outputStream().use { device.dumpWindowHierarchy(it) }
            throw AssertionError(what)
        }
    }

    private fun shot(name: String) {
        SystemClock.sleep(1200)
        device.findObject(By.text("Wait"))?.let { it.click(); SystemClock.sleep(800) }
        device.takeScreenshot(Report.file(name))
    }

    /** Vídeo que mexe demais: tem que avisar e oferecer trecho menor (que sai fluido). */
    @Test fun choppyWarning() {
        val video = publish("noise.mp4", "video/mp4", true)
        share(video, "video/mp4")
        need("editor-ruido", waitFor(By.text("Criar figurinha"), 20_000))
        SystemClock.sleep(1500)
        waitFor(By.text("Criar figurinha"), 5_000)?.click()
        // com o modo fluido, ou sai direto (pacote) ou avisa para encurtar
        val first = waitFor(By.textContains("WhatsApp"), 240_000)
        shot("13-aviso-ou-pacote.png")
        val redo = device.findObject(By.textStartsWith("Refazer com"))
        Report.log("ruído: ${if (redo != null) "avisou ('${redo.text}')" else if (first != null) "saiu direto fluida" else "nada"}")
        redo?.click()
        val t0 = SystemClock.elapsedRealtime()
        // refeita: ou vai para o pacote, ou (se ainda pesada) avisa de novo
        val end = waitFor(By.textContains("WhatsApp"), 180_000)
        Report.log("refeita em ${SystemClock.elapsedRealtime() - t0} ms; pacote aberto=${end != null}")
        shot("14-depois-de-refazer.png")
    }

    @Test fun soundFlow() {
        val video = publish("clip_audio.mp4", "video/mp4", true)
        share(video, "video/mp4")
        need("editor-som", waitFor(By.text("Criar figurinha"), 20_000))
        device.findObject(By.scrollable(true))?.scroll(androidx.test.uiautomator.Direction.DOWN, 1f)
        need("editor-som", waitFor(By.text("Com som"), 5_000))
        device.findObject(By.scrollable(true))?.scroll(androidx.test.uiautomator.Direction.DOWN, 1f)
        shot("10-editor-com-som.png")
        waitFor(By.text("Criar figurinha"), 5_000)?.click()
        need("pacote-som", waitFor(By.textContains("WhatsApp"), 90_000))
        shot("11-pacote-com-som.png")
        waitFor(By.text("♪"), 5_000)?.click()
        need("ouvir", waitFor(By.text("Ouvir som ♪"), 5_000))
        shot("12-ouvir-som.png")
        device.pressBack()
    }

    @Test fun flow() {
        // Vídeo → figurinha animada
        val video = publish("clip.mp4", "video/mp4", true)
        share(video, "video/mp4")
        need("editor", waitFor(By.text("Criar figurinha"), 20_000))
        SystemClock.sleep(2500)
        shot("1-editor-video.png")
        SystemClock.sleep(300)
        device.takeScreenshot(Report.file("1b-editor-video.png")) // deve ser outro quadro (prévia tocando)
        waitFor(By.text("Criar figurinha"), 5_000)?.click()
        SystemClock.sleep(1500)
        shot("2-criando.png")
        val t0 = SystemClock.elapsedRealtime()
        need("pacote", waitFor(By.textContains("WhatsApp"), 120_000))
        Report.log("fluxo vídeo: ${SystemClock.elapsedRealtime() - t0} ms até abrir o pacote")
        shot("3-pacote-animadas.png")

        // Foto → figurinha com texto
        val photo = publish("photo.jpg", "image/jpeg", false)
        share(photo, "image/jpeg")
        need("editor2", waitFor(By.text("Criar figurinha"), 20_000))
        SystemClock.sleep(1500)
        waitFor(By.text("Texto"), 5_000)?.click()
        val field = waitFor(By.clazz("android.widget.EditText"), 5_000)
        field?.text = "Bom dia grupo"
        shot("4-editor-foto-texto.png")
        waitFor(By.text("Criar figurinha"), 5_000)?.click()
        need("pacote2", waitFor(By.textContains("WhatsApp"), 60_000))
        shot("5-pacote-normais.png")

        // GIF → mais uma no pacote de animadas
        val gif = publish("anim.gif", "image/gif", false)
        share(gif, "image/gif")
        need("editor2", waitFor(By.text("Criar figurinha"), 20_000))
        SystemClock.sleep(1500)
        shot("6-editor-gif.png")
        waitFor(By.text("Criar figurinha"), 5_000)?.click()
        need("pacote2", waitFor(By.textContains("WhatsApp"), 60_000))
        SystemClock.sleep(1500)
        device.pressBack()
        SystemClock.sleep(1500)
        shot("7-inicio.png")

        // Pin escondido → mensagem + botão de login → página de login do Pinterest
        inst.uiAutomation.executeShellCommand(
            "am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT https://pin.it/7vJj846RC -n ${ctx.packageName}/.MainActivity"
        ).close()
        val login = waitFor(By.text("Entrar no Pinterest"), 40_000)
        shot("8-pin-escondido.png")
        login?.click()
        SystemClock.sleep(6000)
        shot("9-login-pinterest.png")
    }
}
