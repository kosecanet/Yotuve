package com.jose.yotuve

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val SSub = Color(0xFFAAAAAA)

/** Vincular (escaneando el QR de la web o escribiendo el código) o desvincular la pantalla web. */
@Composable
fun ScreenDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var code by remember { mutableStateOf("") }
    fun doLink(text: String) {
        if (Screen.link(text)) { Toast.makeText(ctx, "Pantalla vinculada", Toast.LENGTH_SHORT).show(); ScreenService.askUnrestricted(ctx); onDismiss() }
        else Toast.makeText(ctx, "Ese código no es válido", Toast.LENGTH_SHORT).show()
    }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(if (Screen.on) "Pantalla vinculada" else "Vincular pantalla") },
        text = {
            Column {
                if (Screen.on) {
                    val what = when (Screen.kind) { "tv" -> "una tele"; "tablet" -> "una tablet"; "desktop" -> "un ordenador"; "phone" -> "otro móvil"; else -> "la pantalla" }
                    Text("Lo que reproduzcas aquí se verá y oirá en $what. El móvil hace de mando.")
                    Spacer(Modifier.height(8.dp))
                    Text("Puedes bloquear el móvil: yotuve sigue atendiendo a la pantalla (verás un aviso fijo).", color = SSub, fontSize = 12.sp)
                    if (!ScreenService.unrestricted(ctx)) {
                        Spacer(Modifier.height(10.dp))
                        Text("Android puede dormir la app para ahorrar batería y la pantalla dejaría de responder.", fontSize = 13.sp)
                        TextButton(onClick = { ScreenService.askUnrestricted(ctx); onDismiss() }) { Text("Permitir en segundo plano") }
                    }
                } else {
                    Text("Abre la página de yotuve en la tele, el ordenador o la tablet:", fontSize = 14.sp)
                    Text("kosecanet.github.io/Yotuve", color = Color(0xFF8AB4F8), fontSize = 14.sp)
                    Spacer(Modifier.height(10.dp))
                    Button(onClick = {
                        try {
                            com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(ctx).startScan()
                                .addOnSuccessListener { b -> doLink(b.rawValue ?: "") }
                                .addOnFailureListener { Toast.makeText(ctx, "No se pudo abrir el escáner; escribe el código", Toast.LENGTH_LONG).show() }
                        } catch (e: Exception) { Toast.makeText(ctx, "Escáner no disponible; escribe el código", Toast.LENGTH_LONG).show() }
                    }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.QrCodeScanner, null); Spacer(Modifier.width(8.dp)); Text("Escanear el QR")
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(value = code, onValueChange = { code = it }, singleLine = true,
                        label = { Text("o escribe el código") }, placeholder = { Text("abcd-efgh-jkmn") },
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None),
                        modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            if (Screen.on) TextButton(onClick = { Screen.unlink(); onDismiss() }) { Text("Desvincular") }
            else TextButton(onClick = { doLink(code) }, enabled = code.isNotBlank()) { Text("Vincular") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cerrar") } })
}

/** Sustituye al reproductor del móvil mientras el vídeo se ve en la pantalla vinculada. */
@Composable
fun ScreenOverlay(vm: MainVM) {
    Column(Modifier.fillMaxSize().background(Color.Black)
        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(Icons.Default.ScreenShare, null, tint = Color.White, modifier = Modifier.size(36.dp))
        Text("Reproduciendo en la pantalla", color = Color.White, fontSize = 14.sp)
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { Screen.cmd("seek", -10.0) }) { Icon(Icons.Default.Replay10, "Atrás 10 s", tint = Color.White) }
            IconButton(onClick = { Screen.cmd("toggle") }) {
                Icon(if (Screen.paused) Icons.Default.PlayArrow else Icons.Default.Pause, "Pausa", tint = Color.White, modifier = Modifier.size(36.dp))
            }
            IconButton(onClick = { Screen.cmd("seek", 10.0) }) { Icon(Icons.Default.Forward10, "Adelante 10 s", tint = Color.White) }
            TextButton(onClick = { vm.screenFail(silent = true) }) { Text("Ver en el móvil", color = Color(0xFF8AB4F8), fontSize = 12.sp) }
        }
    }
}
