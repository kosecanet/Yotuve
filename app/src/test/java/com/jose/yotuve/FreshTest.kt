package com.jose.yotuve

import android.app.Application
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.*
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Un YouTube de mentira que corta los enlaces limitados a partir de un punto, como el de verdad. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, manifest = Config.NONE)
class FreshTest {
    private val v = ByteArray(3_000_000) { (it * 31 + it / 251).toByte() }; private val a = ByteArray(700_000) { (it * 17 + it / 97).toByte() }
    private lateinit var srv: HttpServer; private var port = 0
    private val refused = AtomicInteger(); private val uas = ConcurrentHashMap.newKeySet<String>(); private val asked = AtomicInteger()
    private val old = Links.source

    @Before fun up() {
        srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0); port = srv.address.port; srv.executor = Executors.newCachedThreadPool()
        srv.createContext("/videoplayback") { x ->
            val q = x.requestURI.query; val data = if ("itag=137" in q) v else a
            val r = Regex("bytes=(\\d+)-(\\d*)").find(x.requestHeaders.getFirst("Range") ?: "bytes=0-")!!
            val from = r.groupValues[1].toInt(); val to = r.groupValues[2].toIntOrNull()?.coerceAtMost(data.size - 1) ?: (data.size - 1)
            x.requestHeaders["User-Agent"].orEmpty().let { uas += it.joinToString("|") }
            val bad = "gen=dead" in q || ("52227522" in q && to > data.size / 3)
            if (bad) { refused.incrementAndGet(); x.sendResponseHeaders(403, -1) }
            else { x.responseHeaders.add("Content-Range", "bytes $from-$to/${data.size}"); x.sendResponseHeaders(206, (to - from + 1).toLong()); runCatching { x.responseBody.use { it.write(data, from, to - from + 1) } } }
            x.close()
        }
        srv.start()
    }
    @After fun down() { srv.stop(0); Links.source = old }

    private fun url(itag: Int, fexp: String, gen: String) = "http://127.0.0.1:$port/videoplayback?itag=$itag&clen=${if (itag == 137) v.size else a.size}&dur=${itag}.5&c=VISIONOS&fexp=$fexp&gen=$gen"
    private fun st(fexp: String, gen: String, ua: String? = "vision") = Streams(url(137, fexp, gen), url(140, fexp, gen), "t", listOf(VFormat(1080, url(137, fexp, gen))), ua)
    private fun fresh() = FreshDataSource(OkHttpDataSource.Factory(Http.media).createDataSource(), "vision", "chrome")
    /** A trozos, como el reproductor con DASH. */
    private fun chunks(make: () -> DataSource, u: String, size: Int, step: Int): ByteArray {
        val out = ByteArrayOutputStream(); val buf = ByteArray(9000)
        for (p in 0 until size step step) {
            val n = minOf(step, size - p); val s = make()
            s.open(DataSpec(Uri.parse(u), p.toLong(), n.toLong())); while (true) { val r = s.read(buf, 0, buf.size); if (r == C.RESULT_END_OF_INPUT) break; out.write(buf, 0, r) }; s.close()
        }
        return out.toByteArray()
    }
    private fun video(id: String) = Video(id, "t", "c", 60, null, "")

    @Test fun antesSeCortaba() {
        val e = runCatching { chunks({ OkHttpDataSource.Factory(Http.media).createDataSource() }, url(137, "52227522", "0"), v.size, 200_000) }.exceptionOrNull()
        println("ANTES: $e"); assertTrue(e is HttpDataSource.InvalidResponseCodeException)
    }

    @Test fun imagenYSonidoSiguenConUnaSolaPeticion() {
        Links.source = { _, _, _, _ -> asked.incrementAndGet(); delay(900); st("1", "nuevo") }
        val s = st("52227522", "0"); Links.put(video("aaaaaaaaaa1"), s)
        val got = arrayOfNulls<ByteArray>(2); val err = CopyOnWriteArrayList<Throwable>()
        listOf(thread { try { got[0] = chunks(::fresh, s.video, v.size, 200_000) } catch (e: Throwable) { err += e } },
            thread { try { got[1] = chunks(::fresh, s.audio!!, a.size, 50_000) } catch (e: Throwable) { err += e } }).forEach { it.join() }
        println("AHORA: errores=$err rechazos=${refused.get()} peticiones=${asked.get()} ua=$uas")
        assertTrue(err.isEmpty()); assertArrayEquals(v, got[0]); assertArrayEquals(a, got[1]); assertEquals(1, asked.get()); assertEquals(setOf("vision"), uas.toSet())
    }

    @Test fun laMusicaDeUnTironYConYtdlp() {
        Links.source = { _, _, _, _ -> asked.incrementAndGet(); st("1", "ytdlp", null) }
        val s = st("52227522", "0"); Links.put(video("aaaaaaaaaa2"), s)
        assertArrayEquals(a, chunks(::fresh, s.audio!!, a.size, a.size)); assertTrue("chrome" in uas); assertEquals(1, asked.get())
    }

    @Test fun conLaCachePorEncima() {
        Links.source = { _, _, _, _ -> asked.incrementAndGet(); st("1", "nuevo") }
        val s = st("52227522", "0"); Links.put(video("aaaaaaaaaa3"), s); val ctx = RuntimeEnvironment.getApplication()
        val cache = SimpleCache(java.io.File(ctx.cacheDir, "v"), NoOpCacheEvictor(), StandaloneDatabaseProvider(ctx))
        val f = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory { fresh() }.setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            .setCacheKeyFactory { it.key ?: "gv-" + LinkInfo.file(it.uri.toString()) }
        assertArrayEquals(v, chunks(f::createDataSource, s.video, v.size, 200_000))
        val before = refused.get(); assertArrayEquals(v, chunks(f::createDataSource, url(137, "9", "dead"), v.size, 170_000))   // ya está todo en la caché
        assertEquals(before, refused.get()); cache.release()
    }

    @Test fun siNoHayRemedioFallaPronto() {
        Links.source = { _, _, _, _ -> asked.incrementAndGet(); st("1", "dead" ) }
        val s = st("1", "dead&x=1"); Links.put(video("aaaaaaaaaa4"), s)
        repeat(6) { assertTrue(runCatching { chunks(::fresh, s.video, v.size, 200_000) }.exceptionOrNull() is HttpDataSource.InvalidResponseCodeException) }
        println("SIN REMEDIO: peticiones=${asked.get()} rechazos=${refused.get()}"); assertTrue(asked.get() <= 3)
        Links.source = { _, _, _, _ -> null }; val z = st("1", "dead"); Links.put(video("aaaaaaaaaa5"), z)
        assertTrue(runCatching { chunks(::fresh, z.video, v.size, 200_000) }.exceptionOrNull() is HttpDataSource.InvalidResponseCodeException)
    }

    @Test fun alSaltarSeSueltaLaEspera() {
        Links.source = { _, _, _, _ -> delay(20_000); null }
        val s = st("1", "dead"); Links.put(video("aaaaaaaaaa6"), s); var e: Throwable? = null
        val t = thread { e = runCatching { chunks(::fresh, s.video, v.size, 200_000) }.exceptionOrNull() }
        Thread.sleep(500); val t0 = System.currentTimeMillis(); t.interrupt(); t.join(3000)
        println("INTERRUMPIDO: $e en ${System.currentTimeMillis() - t0} ms"); assertTrue(e is java.io.InterruptedIOException)
    }

    @Test fun enSegundoPlanoAntesDelCorte() {
        Links.source = { _, _, _, _ -> asked.incrementAndGet(); delay(100); st("1", "nuevo") }
        val s = st("52227522", "0"); Links.put(video("aaaaaaaaaa7"), s); Links.heal("aaaaaaaaaa7", true); Links.heal("aaaaaaaaaa7", true); Thread.sleep(600)
        assertArrayEquals(v, chunks(::fresh, s.video, v.size, 200_000)); assertEquals(0, refused.get()); assertEquals(1, asked.get())
    }
}
