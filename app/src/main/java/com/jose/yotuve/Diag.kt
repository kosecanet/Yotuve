package com.jose.yotuve

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Medidor de carga: apunta cuánto tarda cada vídeo y, a petición, prueba cada paso por separado. Solo en memoria. */
object Diag {
    @Volatile var links = ""
    @Volatile var text = ""
    @Volatile var t0 = 0L
    /** Último vídeo que YouTube no dio a los clientes normales (suele ser infantil): también se prueba. */
    @Volatile var hard: Video? = null

    private val lines = ArrayDeque<String>()
    /** Un apunte. Sin títulos ni enlaces: solo el id del vídeo, tiempos y motivos. */
    fun log(s: String) {
        val at = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())
        synchronized(lines) { lines += "$at $s"; while (lines.size > 40) lines.removeFirst() }
    }
    private fun history() = synchronized(lines) { lines.toList() }

    private val running = Mutex()

    /** Ejecuta [f] con tope de tiempo y lo escribe con lo que ha tardado. Lo que se cuelga no para la prueba. */
    private suspend fun step(out: StringBuilder, name: String, limitMs: Long, f: suspend () -> String) {
        val t = System.currentTimeMillis()
        val job = App.instance.scope.async { try { f() } catch (e: Throwable) { "ERROR ${e.javaClass.simpleName}: ${(e.message ?: "").lineSequence().first().take(120)}" } }
        val r = withTimeoutOrNull(limitMs) { job.await() } ?: "SIN RESPUESTA"
        out.append(name).append(": ").append(System.currentTimeMillis() - t).append(" ms · ").append(r).append('\n')
    }

    private fun get(url: String, ua: String? = null, range: String? = null): Triple<Int, Long, Int> {
        val t = System.currentTimeMillis()
        val req = Request.Builder().url(url).apply { ua?.let { header("User-Agent", it) }; range?.let { header("Range", it) } }.build()
        Http.client.newCall(req).execute().use { r -> val first = System.currentTimeMillis() - t; return Triple(r.code, first, r.body?.bytes()?.size ?: 0) }
    }

    /** ¿El enlace se deja descargar, y a qué velocidad? (los primeros 512 KB) */
    private fun check(st: Streams): String {
        val t = System.currentTimeMillis(); val (code, first, size) = get(st.videoFor(720), st.ua, "bytes=0-524287")
        val ms = (System.currentTimeMillis() - t).coerceAtLeast(1)
        // El último trozo del fichero: si lo rechaza, el vídeo se cortaría al minuto
        val url = st.audio ?: st.video; val len = Regex("[?&]clen=(\\d+)").find(url)?.groupValues?.get(1)?.toLongOrNull()
        val end = len?.let { val c = get(url, st.ua, "bytes=${it - 1}-${it - 1}").first; if (c == 206) ", entero" else ", SE CORTA (HTTP $c al final)" } ?: ""
        return "HTTP $code$end${if (st.limited) ", visita limitada" else ""}, primer dato $first ms, ${size / 1024} KB en $ms ms (${size * 8L / ms} kbit/s), calidades ${st.videos.joinToString("/") { it.height.toString() }.ifBlank { "única" }}${if (st.dash != null) ", DASH" else ""}"
    }

    /** Lo que tarda el reproductor de verdad, sin sonido ni imagen en pantalla, desde que tiene el enlace. */
    private suspend fun firstFrame(v: Video, st: Streams): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
        val p = PlayerCache.newPlayer(App.instance)
        try {
            p.volume = 0f; p.setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, false)   // sin cortar lo que suene
            p.setMediaSource(PlayerCache.source(App.instance, v, st, st.videoFor(720)), 30_000); p.prepare()
            val t = System.currentTimeMillis()
            while (p.playbackState != androidx.media3.common.Player.STATE_READY) {
                p.playerError?.let { return@withContext "ERROR ${it.errorCodeName}" }
                if (System.currentTimeMillis() - t > 12_000) return@withContext "no arranca en 12 s"
                kotlinx.coroutines.delay(10)
            }
            "lista${p.videoFormat?.let { " a ${it.height}p" } ?: ""}"
        } finally { p.release() }
    }

    /** Prueba completa (unos 30 s). [progress]: por dónde va. */
    suspend fun measure(progress: (String) -> Unit = {}): String = running.withLock {
        val ctx = App.instance; val o = StringBuilder()
        val pi = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0) }.getOrNull()
        o.append("yotuve ${pi?.versionName} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} · ${SimpleDateFormat("dd/MM HH:mm", Locale.ROOT).format(Date())}\n")
        o.append("red: ${if (Repo.unmetered()) "wifi" else "datos"} · yt-dlp ${runCatching { YoutubeDL.getInstance().versionName(ctx) }.getOrNull() ?: "?"} (${if (YtdlpDir.unpackedRoot() != null) "carpeta" else "zip" + (YtdlpDir.problem?.let { ": $it" } ?: "")})")
        o.append(" · listo=${App.ready} · directo=${if (Innertube.directResting) "en pausa" else "activo"} · pantalla web=${if (Screen.on) "sí" else "no"}\n${CarSeen.summary()}\n\n")

        val before = history()   // antes de la prueba, para no mezclar
        progress("Midiendo la conexión…")
        for (i in 1..2) step(o, "YouTube, ida y vuelta $i", 8000) { "HTTP ${get("https://www.youtube.com/generate_204").first}" }
        if (Screen.on) step(o, "Puente", 8000) { "HTTP ${get(Screen.SRV + "/").first}" }
        progress("Abriendo la visita…")
        step(o, "Visita en uso", 9000) { Innertube.probe("visionos", Video("jNQXAC9IVRw", "", "", null, null, "")).let { (s, why) ->
            if (s == null) why else if (s.limited) "LIMITADA al primer minuto" else "normal" } }
        step(o, "Visita nueva", 12_000) { YtVisit.get(0)?.describe() ?: "no se pudo abrir" }

        val list = (FeedCache.load().take(3).ifEmpty { History.list().take(3) }).ifEmpty { listOf(Video("jNQXAC9IVRw", "", "", null, null, "")) }
        val hardOne = hard; val all = if (hardOne != null) list.take(2) + hardOne else list
        all.forEachIndexed { n, v ->
            val kid = v === hardOne
            progress("Vídeo ${n + 1} de ${all.size}…")
            o.append("\nvídeo ${v.id}${if (kid) " (rechazado por los clientes normales)" else ""}\n")
            // El orden se alterna: el segundo encuentra la conexión ya abierta y juega con ventaja
            for (who in (if (kid) listOf("visionos", "ios_producer") else listOf("visionos", "android_vr")).let { if (n % 2 == 1 && !kid) it.reversed() else it }) {
                var st: Streams? = null
                step(o, "  directo $who", 9000) { val r = Innertube.probe(who, v); st = r.first; if (r.first != null) "OK" else r.second.ifBlank { "nada" } }
                st?.let { s -> step(o, "    descarga", 12_000) { check(s) }; step(o, "    imagen en el reproductor", 15_000) { firstFrame(v, s) } }
            }
            if (n < 1 || kid) {
                var st: Streams? = null
                step(o, "  yt-dlp completo", 40_000) { st = Repo.measureYtdlp(v); "OK" }
                st?.let { s -> step(o, "    descarga", 12_000) { check(s) } }
            }
        }
        progress("Arranque de yt-dlp…")
        o.append('\n')
        step(o, "Arranque de yt-dlp (--version)", 20_000) {
            YoutubeDL.getInstance().execute(YoutubeDLRequest(emptyList<String>()).apply { addOption("--version") }).out.trim() }
        o.append("\nÚltimos vídeos:\n").append(before.ifEmpty { listOf("(ninguno desde que se abrió la app)") }.joinToString("\n"))
        o.toString()
    }
}

/** Ventana con la prueba de velocidad y el botón de copiar. */
@Composable
fun DiagDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current; val clip = LocalClipboardManager.current
    var state by remember { mutableStateOf("Empezando…") }
    var result by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { result = try { Diag.measure { state = it } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { "La prueba falló: $e" } }
    AlertDialog(onDismissRequest = { if (result != null) onDismiss() },
        title = { Text("Medir velocidad") },
        text = {
            val r = result
            if (r == null) Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                CircularProgressIndicator(); Spacer(Modifier.height(14.dp)); Text(state)
                Spacer(Modifier.height(6.dp)); Text("Tarda alrededor de medio minuto. No cierres la app.", fontSize = 12.sp)
            } else SelectionContainer(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(r, fontSize = 11.sp, lineHeight = 15.sp, fontFamily = FontFamily.Monospace)
            }
        },
        confirmButton = { TextButton(enabled = result != null, onClick = {
            clip.setText(AnnotatedString(result ?: "")); android.widget.Toast.makeText(ctx, "Resultado copiado", android.widget.Toast.LENGTH_SHORT).show()
        }) { Text("Copiar resultado") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cerrar") } })
}
