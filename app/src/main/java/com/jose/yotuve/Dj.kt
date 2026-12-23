package com.jose.yotuve

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * DJ Opus: enlaza las canciones cruzándolas (la que sale baja mientras la otra ya suena) y a veces las presenta o cuenta
 * un dato, con la música más baja mientras habla.
 *
 * Cómo se cruzan dos canciones: el reproductor de la app es uno, y es el que ven la notificación y el coche. Poco antes
 * del final, un segundo reproductor («cola») se prepara con la misma canción en ese punto, toma el relevo sin que se
 * note y la termina él, mientras el principal ya empieza la siguiente.
 */
@OptIn(UnstableApi::class)
object Dj {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    var on: Boolean by Shared(false); private set
    /** Cuánto habla: 0 nada (solo mezcla), 1 poco, 2 normal, 3 mucho. */
    var level: Int by Shared(2); private set
    /** Lo que está diciendo ahora, para enseñarlo en pantalla. */
    var saying by mutableStateOf<String?>(null); private set
    var fromWiki by mutableStateOf(false); private set
    /** El móvil no tiene voz en español: mezcla igual, pero callado. */
    var mute by mutableStateOf(false); private set

    private const val DUCK = 0.24f          // volumen de la música mientras habla
    private const val DUCK_MS = 500L
    const val TAIL_MS = 6_500L              // cuánto se oyen las dos a la vez
    private const val TAIL_TALK_MS = 4_500L

    private fun prefs() = App.instance.getSharedPreferences("dj", Context.MODE_PRIVATE)
    init { level = prefs().getInt("habla", 2).coerceIn(0, 3) }
    fun changeLevel(l: Int) { level = l.coerceIn(0, 3); prefs().edit().putInt("habla", level).apply(); plan = null; planJob?.cancel(); Music.replan(); Screen.musicChanged() }

    fun toggle() = set(!on)
    fun set(v: Boolean) {
        if (v == on) return
        on = v
        if (v) { since = 0; Music.djBegin() } else { hush(); planJob?.cancel(); plan = null; Music.djEnd(); release() }
        Screen.musicChanged()
    }

    // ---------- Qué va a decir (se prepara mientras suena la anterior)
    /** El paso a [to]. Sin [text], solo mezcla; sin [wav], no hay voz en este móvil (o habla la pantalla web). */
    class Plan(val to: Track, val text: String?, val wiki: Boolean, val wav: File?, val ms: Long)
    private val talk = DjTalk()
    private var plan: Plan? = null
    private var planJob: Job? = null
    private var since = 0      // canciones desde la última vez que habló

    private fun key(t: Track) = "${t.title}|${t.artist}"
    private fun said(t: Track) = DjTalk.Said(t.title, t.artist, Music.ratingOf(t) == 1)
    private fun hour() = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)

    private var planning: String? = null
    fun prepare(from: Track?, to: Track) {
        if (!on || planning == key(to)) return
        planning = key(to); planJob?.cancel(); plan = null
        val speak = when (level) { 0 -> false; 1 -> since >= 3; 2 -> since >= 2 || (since == 1 && Math.random() < 0.7); else -> true }
        planJob = scope.launch {
            if (!speak) { plan = Plan(to, null, false, null, 0); return@launch }
            val f = DjFacts.of(to)
            plan = voiced(to, talk.bridge(from?.let(::said), said(to), f, Music.vibe, wantFact = Math.random() < 0.65))
        }
    }
    private suspend fun voiced(to: Track, l: DjTalk.Line): Plan {
        val v = if (Screen.on) null else DjVoice.make(l.text)
        mute = v == null && !Screen.on
        return Plan(to, l.text, l.wiki, v?.first, v?.second ?: 0)
    }
    /** Lo preparado para [to]; null si no hay nada preparado para esa canción. */
    fun planFor(to: Track) = plan?.takeIf { key(it.to) == key(to) }
    suspend fun helloPlan(to: Track) = if (level == 0) Plan(to, null, false, null, 0) else voiced(to, talk.hello(hour(), Music.vibe, said(to)))
    suspend fun vibePlan(to: Track) = if (level == 0) Plan(to, null, false, null, 0) else voiced(to, talk.newVibe(Music.vibe, said(to)))
    /** Ya se ha pasado a la canción: cuenta para saber cuándo toca volver a hablar. */
    fun done(p: Plan?) { since = if (p?.text != null && level > 0) 0 else since + 1; plan = null; planning = null }

    // ---------- Reproductores auxiliares: la cola de la que sale y la voz
    private var tail: ExoPlayer? = null
    private var voice: ExoPlayer? = null
    private fun aux(speech: Boolean) = ExoPlayer.Builder(App.instance).setAudioAttributes(androidx.media3.common.AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
        .setContentType(if (speech) C.AUDIO_CONTENT_TYPE_SPEECH else C.AUDIO_CONTENT_TYPE_MUSIC).build(), false).build()   // del foco de audio se ocupa el principal
    private val talking get() = voice?.let { it.playbackState == Player.STATE_BUFFERING || it.playbackState == Player.STATE_READY } == true

    private fun play(wav: File) {
        val v = voice ?: aux(true).also { voice = it }
        val u = Uri.fromFile(wav)
        v.setMediaSource(PlayerCache.localSource(App.instance, u, MediaItem.fromUri(u))); v.prepare(); v.play()
    }
    /** Silencio inmediato (saltar de canción, parar…). */
    fun hush() {
        talkJob?.cancel(); tail?.let { it.stop(); it.clearMediaItems() }; voice?.let { it.stop(); it.clearMediaItems() }
        saying = null
    }
    private fun release() { tail?.release(); tail = null; voice?.release(); voice = null; DjVoice.close() }

    private var talkJob: Job? = null
    /** Habla por encima de lo que suene (el saludo). */
    fun announce(to: Track?) {
        talkJob?.cancel()
        if (level == 0) return
        talkJob = scope.launch {
            val l = talk.hello(hour(), Music.vibe, to?.let(::said)); since = 0
            if (Screen.on) { Screen.say(l.text); return@launch }
            val v = DjVoice.make(l.text); mute = v == null
            if (v == null || !on) return@launch
            Music.volume(DUCK, DUCK_MS); show(l.text, false); play(v.first)
            while (talking) { follow(); delay(60) }
            saying = null; Music.volume(1f, 1600)
        }
    }
    /** Muestra de la voz elegida en los ajustes. */
    suspend fun sample() {
        val v = DjVoice.make("Hola, soy DJ Opus.") ?: return
        if (!on || saying != null) return
        val was = Music.active && PlayerHolder.current()?.isPlaying == true
        if (was) Music.volume(DUCK, 300)
        play(v.first); while (talking) delay(80)
        if (was) Music.volume(1f, 900)
    }
    /** Volumen con el que debe entrar una canción que empieza mientras el DJ habla. */
    val ceiling get() = if (talking) DUCK else 1f
    private fun show(t: String?, wiki: Boolean) { saying = t; fromWiki = wiki }

    /** Si se pausa la música, la cola y la voz también esperan. */
    private fun follow(): Boolean {
        val p = PlayerHolder.current()
        val go = !Music.active || (p != null && p.playWhenReady && p.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE)   // también si entra una llamada
        listOfNotNull(tail.takeIf { tailLive }, voice).forEach { if (it.playbackState != Player.STATE_IDLE && it.playWhenReady != go && it.playbackState != Player.STATE_ENDED) it.playWhenReady = go }
        if (!talking && saying != null) saying = null
        return go
    }
    private var tailLive = false   // la cola ya ha tomado el relevo; antes solo está preparada

    /** Cuánto habla sobre la que sale antes de que entre la otra. */
    fun over(p: Plan?): Long = if (p?.wav == null) 0 else DUCK_MS + (p.ms - 5_500).coerceIn(1_200, 9_000)
    fun tailMs(p: Plan?) = if (p?.wav == null) TAIL_MS else TAIL_TALK_MS

    /**
     * El paso de una canción a otra. En la posición [at] de la que suena entra la siguiente ([swap] la pone en el
     * reproductor principal, a volumen 0). [valid] deja de cumplirse si mientras tanto el oyente hace otra cosa.
     */
    suspend fun mix(p: ExoPlayer, out: MediaSource?, plan: Plan?, at: Long, valid: () -> Boolean, swap: () -> Unit) {
        talkJob?.cancel()   // si aún saludaba, la voz sigue; del volumen se ocupa ya esta mezcla
        val t = if (out != null) (tail ?: aux(false).also { tail = it }) else null
        fun check() { if (!valid()) throw CancellationException("cambio de planes") }
        suspend fun until(pos: Long) { while (true) { check(); follow(); val left = pos - p.currentPosition; if (left <= 0 || p.playbackState == Player.STATE_ENDED) return; delay(left.coerceIn(8, 120)) } }
        try {
            tailLive = false
            t?.run { stop(); setMediaSource(out!!, at); volume = 0f; playWhenReady = false; prepare() }
            if (plan?.wav != null) {
                until(at - over(plan))
                val v = p.volume; for (i in 1..12) { check(); p.volume = v + (DUCK * 1.3f - v) * i / 12; delay(DUCK_MS / 12) }
                show(plan.text, plan.wiki); play(plan.wav)
            }
            until(at); check()
            val v0 = p.volume
            // Relevo: la cola suena ya igual que el principal; en 100 ms cambia quién se oye
            val ready = t?.playbackState == Player.STATE_READY
            if (ready) {
                tailLive = true; t!!.play(); var w = 0; while (t.currentPosition <= at && w < 240) { delay(12); w += 12 }
                for (i in 1..5) { t.volume = v0 * i / 5; p.volume = v0 * (5 - i) / 5; delay(20) }
            }
            check(); swap()
            val len = tailMs(plan).toFloat(); var gone = 0f; var up = 0f; var g = 0f; var spoke = talking; var last = android.os.SystemClock.elapsedRealtime()
            while (true) {
                delay(40); if (!valid()) return
                val now = android.os.SystemClock.elapsedRealtime(); val dt = (now - last).toFloat(); last = now
                if (!follow()) continue
                gone += dt; if (p.isPlaying) up += dt
                t?.volume = if (gone >= len) 0f else v0 * cos(gone / len * PI / 2).toFloat()
                if (talking) { spoke = true; g = (g + dt / 1500 * DUCK).coerceAtMost(DUCK) }
                else { g = if (spoke) (g + dt / 1700).coerceAtMost(1f) else sin((up / len).coerceAtMost(1f) * PI / 2).toFloat().let { if (up >= len) 1f else it } }
                p.volume = g
                if (gone >= len && g >= 1f && !talking) return
            }
        } finally { tailLive = false; tail?.let { it.stop(); it.clearMediaItems() }; if (!talking) saying = null }
    }
}

/** La voz del móvil (la de «Texto a voz» de Android), convertida a fichero para poder mezclarla con la música. */
object DjVoice {
    private var tts: TextToSpeech? = null
    private var ready: CompletableDeferred<Boolean>? = null
    private val waiting = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private var n = 0
    private fun prefs() = App.instance.getSharedPreferences("dj", Context.MODE_PRIVATE)

    private suspend fun engine(): TextToSpeech? {
        ready?.let { d -> return if (withTimeoutOrNull(12_000) { d.await() } == true) tts else null }
        val d = CompletableDeferred<Boolean>(); ready = d
        val t = TextToSpeech(App.instance) { st -> d.complete(st == TextToSpeech.SUCCESS) }; tts = t
        if (withTimeoutOrNull(12_000) { d.await() } != true) { d.complete(false); ready = null; tts = null; runCatching { t.shutdown() }; return null }
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { waiting.remove(id ?: "")?.complete(true) }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { waiting.remove(id ?: "")?.complete(false) }
            override fun onError(id: String?, code: Int) { waiting.remove(id ?: "")?.complete(false) }
        })
        return t
    }

    /** Voces en español instaladas: primero las de España y las que no necesitan conexión, de mejor a peor. */
    suspend fun voices(): List<Voice> {
        val t = engine() ?: return emptyList()
        return withContext(Dispatchers.IO) { runCatching { t.voices?.toList() }.getOrNull() ?: emptyList() }
            .filter { it.locale.language == "es" && it.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true }
            .sortedWith(compareBy<Voice> { if (it.locale.country == "ES") 0 else 1 }.thenBy { if (it.isNetworkConnectionRequired) 1 else 0 }.thenByDescending { it.quality }.thenBy { it.name })
    }
    fun chosen(): String? = prefs().getString("voz", null)
    fun choose(name: String) { prefs().edit().putString("voz", name).apply() }

    /** El texto hablado y cuánto dura; null si el móvil no puede. */
    suspend fun make(text: String): Pair<File, Long>? = runCatching {
        val t = engine() ?: return null
        val l = voices(); val v = l.firstOrNull { it.name == chosen() } ?: l.firstOrNull()
        if (v != null) t.voice = v else if (t.setLanguage(Locale("es", "ES")) < TextToSpeech.LANG_AVAILABLE) return null
        t.setSpeechRate(1.04f)
        val dir = File(App.instance.cacheDir, "dj").apply { mkdirs() }
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(4)?.forEach { it.delete() }
        val id = "dj${++n}"; val f = File(dir, "$id-${System.currentTimeMillis()}.wav")
        val d = CompletableDeferred<Boolean>(); waiting[id] = d
        if (t.synthesizeToFile(text, Bundle(), f, id) != TextToSpeech.SUCCESS) { waiting.remove(id); return null }
        if (withTimeoutOrNull(20_000) { d.await() } != true) { waiting.remove(id); return null }
        withContext(Dispatchers.IO) { wavMs(f) }?.let { f to it }
    }.onFailure { if (it is CancellationException) throw it }.getOrNull()

    /** Duración de un WAV por su cabecera (bytes por segundo en la posición 28). */
    private fun wavMs(f: File): Long? {
        if (f.length() < 2_000) return null
        val h = ByteArray(32); f.inputStream().use { if (it.read(h) < 32) return null }
        val rate = java.nio.ByteBuffer.wrap(h, 28, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
        return if (rate > 0) (f.length() - 44) * 1000 / rate else null
    }

    fun close() { ready = null; tts?.let { runCatching { it.stop(); it.shutdown() } }; tts = null }
}
