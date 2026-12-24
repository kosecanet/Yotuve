package com.jose.yotuve

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Test
import java.lang.reflect.Proxy

/** Parado o terminado, nunca «cargando»: esa mezcla cerraba la app al parar un vídeo a media carga. */
class CalmPlayerTest {
    private fun fake(state: Int, loading: Boolean) = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Player::class.java)) { _, m, _ ->
        when (m.name) { "getPlaybackState" -> state; "isLoading" -> loading; else -> error(m.name) }
    } as Player

    @Test fun soloCargaSiEstaEnMarcha() {
        for (s in listOf(Player.STATE_IDLE, Player.STATE_BUFFERING, Player.STATE_READY, Player.STATE_ENDED)) for (l in listOf(true, false))
            assertEquals("estado $s, cargando $l", l && (s == Player.STATE_BUFFERING || s == Player.STATE_READY), CalmPlayer(fake(s, l)).isLoading)
    }
}
