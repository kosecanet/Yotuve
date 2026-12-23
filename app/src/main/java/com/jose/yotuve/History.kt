package com.jose.yotuve

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Historial local de vídeos vistos (los últimos 50), base de las recomendaciones del inicio. */
object History {
    private fun prefs() = App.instance.getSharedPreferences("historial", Context.MODE_PRIVATE)

    fun list(): List<Video> = runCatching {
        val arr = JSONArray(prefs().getString("vistos", "[]"))
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            Video(o.getString("id"), o.optString("t"), o.optString("c"), null, null,
                "https://i.ytimg.com/vi/${o.getString("id")}/hqdefault.jpg")
        }
    }.getOrDefault(emptyList())

    /** Cuándo se vio por última vez (ms), o null en los anteriores a esta versión. */
    fun watchedAt(id: String): Long? = prefs().getLong("t_$id", 0L).takeIf { it > 0 }

    @Synchronized fun add(v: Video) {
        val all = (listOf(v) + list().filter { it.id != v.id }).take(50)
        val arr = JSONArray()
        all.forEach { arr.put(JSONObject().put("id", it.id).put("t", it.title).put("c", it.channel)) }
        val keep = all.map { "t_${it.id}" }.toSet()
        prefs().edit().putString("vistos", arr.toString()).putLong("t_${v.id}", System.currentTimeMillis()).apply {
            prefs().all.keys.filter { it.startsWith("t_") && it !in keep }.forEach { remove(it) }   // solo las de la lista
        }.apply()
    }
}

/** Tiempo visto de cada vídeo (segundos acumulados), para saber qué te interesa de verdad. */
object WatchTime {
    private fun prefs() = App.instance.getSharedPreferences("tiempo_visto", Context.MODE_PRIVATE)
    fun add(id: String, seconds: Int) { prefs().edit().putInt(id, get(id) + seconds).apply() }
    fun get(id: String): Int = prefs().getInt(id, 0)

    /** Segundos que de verdad has visto de un vídeo (si no hay medida, hasta donde lo dejaste). */
    fun seconds(id: String): Int = get(id).takeIf { it > 0 } ?: (Positions.get(id) / 1000).toInt()

    /** Mínimo para que un vídeo cuente como "visto" en las recomendaciones (tocarlo y salir no cuenta). */
    const val MIN_SECONDS = 30
}

/** Búsquedas que has hecho tú (últimas 20, sin repetir): también guían las recomendaciones. */
object Searches {
    private fun prefs() = App.instance.getSharedPreferences("busquedas", Context.MODE_PRIVATE)

    fun list(n: Int = 20): List<String> = runCatching {
        val arr = JSONArray(prefs().getString("q", "[]"))
        List(arr.length()) { arr.getString(it) }.take(n)
    }.getOrDefault(emptyList())

    private fun dates() = runCatching { JSONObject(prefs().getString("fechas", "{}")!!) }.getOrDefault(JSONObject())

    /** Las de los últimos [days] días. Las antiguas, sin fecha guardada, no cuentan: podían mandar en el inicio para siempre. */
    fun recent(days: Int, n: Int): List<String> {
        val at = dates(); val min = System.currentTimeMillis() - days * 86_400_000L
        return list().filter { at.optLong(it) >= min }.take(n)
    }

    @Synchronized fun add(q: String) {
        val t = q.trim().take(80)
        if (t.length < 3) return
        val all = (listOf(t) + list().filter { !it.equals(t, ignoreCase = true) }).take(20)
        val at = dates(); val now = System.currentTimeMillis()
        val o = JSONObject(); all.forEach { q -> (if (q == t) now else at.optLong(q)).takeIf { it > 0 }?.let { o.put(q, it) } }
        prefs().edit().putString("q", JSONArray(all).toString()).putString("fechas", o.toString()).apply()
    }
}

/** Punto de reproducción de cada vídeo, para continuar donde lo dejaste. */
object Positions {
    private fun prefs() = App.instance.getSharedPreferences("posiciones", Context.MODE_PRIVATE)

    /** Posición guardada en ms (0 si no hay o si ya lo terminaste). */
    fun get(id: String): Long = prefs().getLong("p_$id", 0L)

    fun save(id: String, pos: Long, dur: Long) {
        if (pos < 10_000) return                          // menos de 10 s: no merece la pena
        if (dur > 0 && pos > dur - 20_000) { clear(id); return } // casi terminado: se da por visto
        prefs().edit().putLong("p_$id", pos).putLong("d_$id", dur).apply()
    }

    fun clear(id: String) { prefs().edit().remove("p_$id").remove("d_$id").apply() }

    /** Progreso 0..1 para la barra roja de la miniatura, o null. */
    fun progress(id: String): Float? {
        val p = get(id); val d = prefs().getLong("d_$id", 0L)
        return if (p > 0 && d > 0) (p.toFloat() / d).coerceIn(0f, 1f) else null
    }
}

/** Último inicio cargado: se muestra al instante al abrir la app mientras se refresca. */
object FeedCache {
    private fun prefs() = App.instance.getSharedPreferences("inicio", Context.MODE_PRIVATE)
    fun save(list: List<Video>) {
        val arr = JSONArray()
        list.take(40).forEach {
            arr.put(JSONObject().put("id", it.id).put("t", it.title).put("c", it.channel)
                .put("d", it.duration ?: -1).put("v", it.views ?: -1).put("ts", it.timestamp ?: 0))
        }
        prefs().edit().putString("lista2", arr.toString()).apply()
    }
    fun load(): List<Video> = runCatching {
        val arr = JSONArray(prefs().getString("lista2", "[]"))
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i); val id = o.getString("id")
            Video(id, o.optString("t"), o.optString("c"), o.optLong("d").takeIf { it >= 0 },
                o.optLong("v").takeIf { it >= 0 }, "https://i.ytimg.com/vi/$id/hqdefault.jpg",
                o.optLong("ts").takeIf { it > 0 })
        }
    }.getOrDefault(emptyList())
}
