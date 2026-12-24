package com.jose.yotuve

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.SilenceMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.io.IOException
import java.time.Duration
import kotlin.random.Random

/** El reproductor del coche con ExoPlayer de verdad: parar, fallar y cambiar de vídeo a media carga no debe romperlo. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, manifest = Config.NONE)
class CarPlayerTest {
    /** slow: no termina nunca de llegar; bad: datos que no son vídeo; else: error de red. */
    private class Src(val kind: String) : BaseDataSource(true) {
        override fun open(d: DataSpec): Long { if (kind == "net") throw IOException("403"); return C.LENGTH_UNSET.toLong() }
        override fun read(b: ByteArray, o: Int, n: Int): Int { if (kind == "slow") { Thread.sleep(20); return minOf(n, 1) }; return minOf(n, 64) }
        override fun getUri(): Uri = Uri.parse("http://x/$kind")
        override fun close() {}
    }
    private fun src(kind: String): MediaSource = if (kind == "ok") SilenceMediaSource(300_000)
        else ProgressiveMediaSource.Factory(DataSource.Factory { Src(kind) }).setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(0)).createMediaSource(MediaItem.fromUri("http://x/$kind"))

    private val main get() = shadowOf(Looper.getMainLooper())
    private fun turn(n: Int = 1) = repeat(n) { Thread.sleep(2); ShadowSystemClock.advanceBy(Duration.ofMillis(15)); main.idle() }
    private fun exo() = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()

    @After fun clean() { Music.active = false; Music.queue = emptyList(); Music.index = -1; Music.loading = false }

    /** Lo que pasó en el móvil: se para un vídeo que aún se está descargando. */
    private fun stopWhileLoading(p: ExoPlayer): Boolean {
        p.setMediaSource(src("slow")); p.prepare(); p.play()
        var n = 0; while (!p.isLoading && n++ < 500) turn()
        assertTrue("no llegó a cargar", p.isLoading)
        p.stop(); val mixed = p.isLoading && p.playbackState == Player.STATE_IDLE
        turn(5); return mixed
    }

    @Test fun elDeAntesFalla() {
        val p = exo(); val old = object : ForwardingSimpleBasePlayer(p) {}
        old.playbackState; old.addListener(object : Player.Listener {})
        val e = runCatching { println("mezcla=" + stopWhileLoading(p)) }.exceptionOrNull()
        println("ANTES: $e"); assertTrue("$e", e is IllegalArgumentException)
    }

    @Test fun elNuevoAguanta() {
        val p = exo(); val car = CarPlayer(p); car.playbackState; car.addListener(object : Player.Listener {})
        println("mezcla=" + stopWhileLoading(p))
        assertEquals(Player.STATE_IDLE, car.playbackState); assertFalse(car.isLoading)
        p.setMediaSource(src("ok")); p.prepare(); turn(20)
        assertNotEquals(Player.STATE_IDLE, car.playbackState); assertNull(car.playerError)
        p.release()
    }

    @Test fun conErrorTambien() {
        val p = exo(); val car = CarPlayer(p); car.playbackState; car.addListener(object : Player.Listener {})
        for (k in listOf("bad", "net")) {
            p.setMediaSource(MergingMediaSource(src("slow"), src(k))); p.prepare(); p.play()
            var n = 0; while (p.playerError == null && n++ < 1000) turn()
            assertNotNull(k, p.playerError); turn(3)
            assertEquals(Player.STATE_IDLE, car.playbackState); assertNotNull(car.playerError); assertFalse(car.isLoading)
        }
        p.release()
    }

    private fun shake(seed: Int, make: (ExoPlayer) -> ForwardingSimpleBasePlayer): Throwable? {
        val r = Random(seed); val p = exo(); val car = make(p)
        return runCatching {
            car.playbackState; car.addListener(object : Player.Listener {})
            val q = List(4) { Track(null, "Canción $it", "Grupo", 200L) }
            repeat(80) {
                when (r.nextInt(13)) {
                    0, 1, 2 -> { val k = listOf("slow", "bad", "net", "ok"); val a = src(k[r.nextInt(4)])
                        p.setMediaSource(if (r.nextBoolean()) MergingMediaSource(a, src(k[r.nextInt(4)])) else a, r.nextLong(0, 400)); p.prepare(); p.playWhenReady = r.nextBoolean() }
                    3 -> p.stop(); 4 -> p.clearMediaItems(); 5 -> { p.stop(); p.clearMediaItems() }
                    6 -> p.seekTo(r.nextLong(0, 400)); 7 -> p.playWhenReady = r.nextBoolean(); 8 -> p.prepare()
                    9 -> p.repeatMode = r.nextInt(3)
                    10 -> { Music.queue = if (r.nextInt(3) == 0) emptyList() else q.take(1 + r.nextInt(4)); Music.index = r.nextInt(5) - 1 }
                    11 -> { Music.active = r.nextBoolean(); Music.loading = r.nextBoolean(); PlayerHolder.loadedId = if (r.nextBoolean()) "music" else null }
                    12 -> (car as? CarPlayer)?.changed()
                }
                if (r.nextInt(3) > 0) turn(r.nextInt(1, 4))
                car.playbackState; car.currentPosition; car.bufferedPosition; car.duration; car.currentMediaItem
            }
        }.exceptionOrNull().also { runCatching { p.release() }; clean() }
    }

    @Test fun alAzar() {
        val before = (1..25).mapNotNull { s -> shake(s) { object : ForwardingSimpleBasePlayer(it) {} }?.message }
        println("AL AZAR, antes: ${before.size} de 25 fallan ${before.groupingBy { it }.eachCount()}")
        val now = (1..80).mapNotNull { s -> shake(s) { CarPlayer(it) }?.let { e -> "$s: ${e.stackTraceToString().take(900)}" } }
        println("AL AZAR, ahora: ${now.size} de 80 fallan"); now.take(3).forEach(::println)
        val log = Diag::class.java.getDeclaredField("lines").apply { isAccessible = true }.get(Diag); println("avisos: $log")
        assertTrue(before.isNotEmpty()); assertTrue(now.isEmpty())
    }
}
