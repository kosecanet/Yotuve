package com.jose.yotuve

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * ¿Ha admitido Android Auto a yotuve como app de música? Si no la admite, en el coche solo sale la tarjeta pequeña con
 * lo que suena en el móvil. La prueba de que sí es que Android Auto pida la biblioteca: se apunta cuándo lo hizo.
 */
object CarSeen {
    private fun prefs() = App.instance.getSharedPreferences("coche", Context.MODE_PRIVATE)
    private fun version(pkg: String) = runCatching { App.instance.packageManager.getPackageInfo(pkg, 0).versionName }.getOrNull()

    /** Android Auto acaba de pedir la biblioteca. */
    fun library() { prefs().edit().putLong("biblioteca", System.currentTimeMillis()).apply(); Diag.log("coche: Android Auto ha abierto la biblioteca") }
    val last get() = prefs().getLong("biblioteca", 0L)
    val lastText get() = last.takeIf { it > 0 }?.let { SimpleDateFormat("dd/MM 'a las' HH:mm", Locale.ROOT).format(Date(it)) }
    val auto get() = version(CarLink.AUTO)

    /** Quién instaló la app: Android Auto lo mira para decidir si la enseña. */
    private fun installer() = runCatching {
        if (Build.VERSION.SDK_INT >= 30) App.instance.packageManager.getInstallSourceInfo(App.instance.packageName).let { "${it.initiatingPackageName} / ${it.installingPackageName}" }
        else @Suppress("DEPRECATION") App.instance.packageManager.getInstallerPackageName(App.instance.packageName)
    }.getOrNull() ?: "?"

    fun summary() = "Android Auto ${auto ?: "no instalado"} · conectado=${if (CarLink.on) "sí" else "no"} · biblioteca abierta=${lastText ?: "nunca"} · instalada por ${installer()}"

    /** Los ajustes de Android Auto; si no se dejan abrir desde aquí, su ficha en los ajustes del móvil. */
    fun openSettings(ctx: Context) {
        val tries = listOf(Intent(Intent.ACTION_APPLICATION_PREFERENCES).setPackage(CarLink.AUTO),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${CarLink.AUTO}")))
        if (tries.none { i -> runCatching { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess })
            Toast.makeText(ctx, "No se pudieron abrir los ajustes de Android Auto", Toast.LENGTH_LONG).show()
    }
}

/** Menú → Android Auto: si el coche ya la ha abierto y, si no, qué hay que activar. */
@Composable
fun CarDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current; val clip = LocalClipboardManager.current
    LaunchedEffect(Unit) { CarLink.check() }
    val seen = remember { CarSeen.lastText }; val auto = remember { CarSeen.auto }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text("Android Auto") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(when {
                    auto == null -> "No encuentro Android Auto en este móvil."
                    seen != null -> "✓ Android Auto ha abierto yotuve como app de música (última vez: $seen)."
                    else -> "Android Auto todavía no ha abierto yotuve como app de música."
                }, fontWeight = FontWeight.SemiBold)
                Text("Si en el coche solo sale una tarjeta pequeña con la canción, es el control general del móvil. La app completa se abre " +
                    "desde los 9 puntos de la pantalla del coche → yotuve.", fontSize = 14.sp)
                Text("Si no está en los 9 puntos:", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                listOf("En los ajustes de Android Auto, baja a «Versión» y tócala 10 veces.",
                    "Menú ⋮ → Ajustes de desarrollador → activa «Fuentes desconocidas». No es la opción del móvil para instalar APK.",
                    "Vuelve atrás → «Personalizar menú de aplicaciones» → marca yotuve.",
                    "Desconecta el móvil del coche, reinícialo y vuelve a conectarlo.",
                ).forEachIndexed { i, s -> Row { Text("${i + 1}.", fontSize = 14.sp, modifier = Modifier.width(20.dp)); Text(s, fontSize = 14.sp) } }
                TextButton(onClick = {
                    clip.setText(AnnotatedString(CarSeen.summary())); Toast.makeText(ctx, "Datos copiados", Toast.LENGTH_SHORT).show()
                }, contentPadding = PaddingValues(0.dp)) { Text("Copiar datos para revisarlo") }
            }
        },
        confirmButton = { TextButton(enabled = auto != null, onClick = { CarSeen.openSettings(ctx) }) { Text("Abrir ajustes") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cerrar") } })
}
