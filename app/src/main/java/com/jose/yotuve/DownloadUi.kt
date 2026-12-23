package com.jose.yotuve

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val DRed = Color(0xFFF2383A)
private val DSub = Color(0xFFAAAAAA)

/** Lo que se ha pedido descargar o compartir, a falta de elegir la calidad: un vídeo, una canción o una lista. */
data class DlAsk(val video: Video? = null, val track: Track? = null, val list: List<Track>? = null, val share: Boolean = false)

/** Va una sola vez, en la pantalla principal: pregunta la calidad y abre el menú de compartir al terminar. */
@Composable
fun DownloadHost() {
    val ctx = LocalContext.current
    Downloads.ask?.let { a -> key(a) { DownloadDialog(a) { Downloads.ask = null } } }
    val share = Downloads.toShare
    LaunchedEffect(share) {
        val uri = share?.uri?.let { Uri.parse(it) } ?: return@LaunchedEffect
        Downloads.toShare = null
        val i = Intent(Intent.ACTION_SEND).setType(ctx.contentResolver.getType(uri) ?: if (share.video) "video/mp4" else "audio/*")
            .putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, share.title).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        i.clipData = android.content.ClipData.newRawUri(share.title, uri)
        runCatching { ctx.startActivity(Intent.createChooser(i, "Compartir")) }
    }
}

@Composable
private fun DownloadDialog(a: DlAsk, onDismiss: () -> Unit) {
    val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    val id = a.video?.id ?: a.track?.id
    val secs = a.video?.duration ?: a.track?.duration ?: a.list?.sumOf { it.duration ?: 210L }
    var st by remember { mutableStateOf<Streams?>(null) }
    var busy by remember { mutableStateOf(id != null) }
    LaunchedEffect(id) {
        if (id == null) return@LaunchedEffect
        try { st = Repo.fastStreams(a.video ?: Video(id, a.track!!.title, a.track.artist, a.track.duration, null, "")) }
        catch (e: CancellationException) { throw e } catch (_: Exception) { }   // se ofrecen igual, sin saber el tamaño
        busy = false
    }
    val videos = if (a.video == null) emptyList() else st?.let { DlPlan.video(it) } ?: if (busy) emptyList() else listOf(1080, 720, 480, 360).map { DlChoice("v$it", "${it}p", "", null) }
    val audios = DlPlan.audio(st, secs)
    val all = videos + audios
    var picked by remember { mutableStateOf<String?>(null) }
    val sel = picked?.takeIf { k -> all.any { it.key == k } } ?: Downloads.lastChoice(a.video != null).takeIf { k -> all.any { it.key == k } }
        ?: (if (videos.isNotEmpty()) videos.firstOrNull { it.key == "v720" } ?: videos.first() else audios.first()).key

    fun go() {
        val l = a.list
        if (l != null) {
            val n = Downloads.addAll(l, sel)
            Toast.makeText(ctx, if (n == 0) "Ya las tienes todas en esa calidad" else if (n == 1) "Descargando 1 canción" else "Descargando $n canciones", Toast.LENGTH_SHORT).show()
            onDismiss(); return
        }
        scope.launch {
            val have = Downloads.savedUri(id, sel)
            if (have != null) {
                if (a.share) Downloads.toShare = Dl("", id, a.video?.title ?: a.track!!.title, "", null, sel, Dl.State.DONE, uri = have.toString())
                else Toast.makeText(ctx, "Ya está guardada en " + (if (DlPlan.isVideo(sel)) "Descargas/yotuve" else "Música/yotuve"), Toast.LENGTH_LONG).show()
            } else if (a.video != null) Downloads.add(a.video, sel, a.share) else Downloads.add(a.track!!, sel, a.share)
            onDismiss()
        }
    }

    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(if (a.share) "Compartir" else if (a.list != null) "Descargar la lista" else "Descargar") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                Text(a.list?.let { "${it.size} canciones · se guardan en Música/yotuve" } ?: a.video?.title ?: a.track?.title ?: "",
                    color = DSub, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(8.dp))
                if (a.video != null) {
                    Head("Vídeo")
                    if (busy) Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = DRed, strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)); Text("Mirando qué calidades hay…", fontSize = 13.sp) }
                    videos.forEach { Choice(it, it.key == sel, Downloads.has(id, it.key)) { picked = it.key } }
                    Head("Solo sonido")
                }
                audios.forEach { Choice(it, it.key == sel, Downloads.has(id, it.key)) { picked = it.key } }
                if (!Repo.unmetered()) Text("Estás con datos móviles.", color = Color(0xFFFFC46B), fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
            }
        },
        confirmButton = { TextButton(enabled = !(busy && a.video != null && picked == null), onClick = { go() }) { Text(if (a.share) "Compartir" else "Descargar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } })
}

@Composable
private fun Head(t: String) = Text(t, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))

@Composable
private fun Choice(c: DlChoice, on: Boolean, have: Boolean, pick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = pick).padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = on, onClick = pick, colors = RadioButtonDefaults.colors(selectedColor = DRed), modifier = Modifier.size(40.dp))
        Column(Modifier.weight(1f)) {
            Text(c.label, fontSize = 15.sp)
            val note = listOfNotNull(c.note.ifBlank { null }, if (have) "ya descargada" else null).joinToString(" · ")
            if (note.isNotEmpty()) Text(note, color = DSub, fontSize = 12.sp, lineHeight = 15.sp)
        }
        fmtSize(c.size)?.let { Text(it, color = DSub, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp)) }
    }
}

/** Avance de las descargas en marcha, con cancelar; y las que fallaron, con reintentar. */
@Composable
fun DownloadBar(modifier: Modifier = Modifier) {
    val list = Downloads.items; val left = list.count { it.active }; val bad = list.filter { it.state == Dl.State.ERROR }
    if (left == 0 && bad.isEmpty()) return
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color(0xFF1E1E1E)).padding(start = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (left > 0) {
            val d = Downloads.current ?: list.first { it.active }
            Column(Modifier.weight(1f)) {
                Text(d.title, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(d.label + if (left > 1) " · quedan $left" else "", color = DSub, fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                if (d.state == Dl.State.DOWN || d.state == Dl.State.SEND) LinearProgressIndicator(progress = { d.progress }, color = DRed, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(color = DRed, modifier = Modifier.fillMaxWidth())
            }
            TextButton(onClick = { Downloads.cancelAll() }) { Text("Cancelar", fontSize = 13.sp) }
        } else {
            Column(Modifier.weight(1f)) {
                Text(if (bad.size == 1) "No se pudo descargar «${bad[0].title}»" else "${bad.size} canciones no se pudieron descargar", fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(bad.last().label, color = DSub, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (bad.any { it.send == null }) TextButton(onClick = { Downloads.retryFailed() }) { Text("Reintentar", fontSize = 13.sp) }
            IconButton(onClick = { Downloads.clearDone() }) { Icon(Icons.Default.Close, "Quitar aviso", modifier = Modifier.size(18.dp)) }
        }
    }
}

/** Botón de descargar una canción: enseña si está en marcha (tocar cancela) o si ya está guardada. */
@Composable
fun SongDownload(t: Track, tint: Color = DSub, size: Int = 36) {
    val d = Downloads.of(t)?.takeIf { it.active }
    IconButton(onClick = { if (d != null) Downloads.cancel(d.key) else Downloads.ask = DlAsk(track = t) }, modifier = Modifier.size(size.dp)) {
        when {
            d == null && Downloads.hasAudio(t.id) -> Icon(Icons.Default.DownloadDone, "Descargada", tint = DRed, modifier = Modifier.size(18.dp))
            d == null -> Icon(Icons.Default.Download, "Descargar", tint = tint, modifier = Modifier.size(18.dp))
            d.state == Dl.State.DOWN -> CircularProgressIndicator(progress = { d.progress }, color = DRed, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            d.state == Dl.State.WAIT -> Icon(Icons.Default.HourglassEmpty, "En cola: tocar para quitarla", tint = DSub, modifier = Modifier.size(16.dp))
            else -> CircularProgressIndicator(color = DRed, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
        }
    }
}
