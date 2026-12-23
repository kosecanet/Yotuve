package com.jose.yotuve

import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Cliente HTTP único para hablar con YouTube. Reutiliza la conexión ya abierta (HTTP/2: varias peticiones
 * a la vez por la misma conexión, sin repetir el saludo de seguridad), así buscar, pedir los enlaces y
 * pedir la ficha del vídeo no pagan cada una una conexión nueva.
 */
object Http {
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    /** Para el vídeo: las mismas conexiones, con más paciencia si la red va justa. */
    val media: OkHttpClient by lazy { client.newBuilder().readTimeout(15, TimeUnit.SECONDS).build() }

    /**
     * Abre dos conexiones (imagen y sonido) con el servidor de donde vendrá un vídeo, antes de que haga falta:
     * al empezar, el primer dato no espera al saludo de seguridad. No descarga nada del vídeo.
     */
    fun preconnect(mediaUrl: String) {
        val host = mediaUrl.toHttpUrlOrNull()?.takeIf { it.host.endsWith(".googlevideo.com") }?.host ?: return
        repeat(2) {
            media.newCall(Request.Builder().url("https://$host/generate_204").build()).enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {}
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) { response.close() }
            })
        }
    }

    private val JSON = "application/json".toMediaType()

    /** POST con JSON; devuelve el cuerpo. Lanza error si el código no es 200. */
    fun post(url: String, body: String, headers: Map<String, String>, what: String = "YouTube",
             readTimeoutMs: Long? = null): String {
        val req = Request.Builder().url(url).post(body.toRequestBody(JSON)).apply {
            headers.forEach { (k, v) -> header(k, v) }
        }.build()
        val c = if (readTimeoutMs != null) client.newBuilder().readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS).build() else client
        c.newCall(req).execute().use { r ->
            if (r.code != 200) error("$what respondió ${r.code}")
            return r.body?.string() ?: ""
        }
    }

    /** Abre ya la conexión con YouTube (DNS + cifrado) para que la primera petición real salga al momento. */
    fun warmUp() {
        runCatching {
            client.newCall(Request.Builder().url("https://www.youtube.com/generate_204").head().build()).execute().close()
        }
    }
}
