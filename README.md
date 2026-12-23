# yotuve ▶️

YouTube simplificado para Android: **sin anuncios**, rápido y ligero.
Usa [yt-dlp](https://github.com/yt-dlp/yt-dlp) y ffmpeg (vía [youtubedl-android](https://github.com/JunkFood02/youtubedl-android)) para reproducir y descargar.

## Funciones
- **Pantalla web** (`/docs`, GitHub Pages): abre la página en tele, ordenador o tablet, escanea su QR desde el menú ⋮ → «Vincular pantalla» y tendrás toda la app (inicio, búsqueda, vídeo, música, historial) en esa pantalla, sin anuncios; el móvil hace el trabajo.
- **Inicio** con recomendaciones según lo que ves (variadas y priorizando lo más nuevo), **Seguir viendo** y **Shorts**.
- **Buscador** con las sugerencias de YouTube y resultados paginados.
- **Reproductor** sin anuncios: calidad automática según el tamaño, pantalla completa, ventana flotante,
  sigue sonando con el móvil bloqueado, recuerda por dónde ibas y pasa al siguiente vídeo con cuenta atrás.
- **Bloqueo para niños** en pantalla completa (mantener 5 s el candado).
- **Descargar** vídeos (MP4 hasta 1080p, en `Descargas/yotuve`) y música o solo el sonido (M4A original, Opus o MP3, en
  `Música/yotuve`, con título y carátula), eligiendo calidad; también la lista entera, con el móvil bloqueado. Lo descargado
  suena sin conexión en el modo música. Y **compartir** el archivo o el enlace.
- Desde la **web**: guardar en el móvil o en el ordenador (para esto, el puente tiene que ser el de la versión 255 o posterior).
- **Enviar a la TV**: Chromecast / Google TV o duplicar pantalla.
- **Android Auto** (solo audio): el modo música es una app de música en la pantalla del coche, con las pestañas «Tu lista»,
  «Para ti», «Me gusta» y «Ambientes», la cola (se puede tocar cualquier canción), aleatorio, repetir, me gusta y búsqueda
  por voz. Como la app no viene de Google Play, hay que activar *Fuentes desconocidas* en los ajustes de desarrollador
  de Android Auto (tocar 10 veces «Versión e información de permisos» en sus ajustes; luego, menú ⋮).
  Se abre desde los 9 puntos de la pantalla del coche → yotuve; en la app, menú ⋮ → «Android Auto» dice si el coche ya la ha
  abierto y qué falta por activar.
  El vídeo en la pantalla del coche no es posible todavía para apps propias: Google lo abre para el coche aparcado
  este año (Android 17 o superior) solo a las apps que lo solicitan.
- **DJ Opus**, en Música (también en la web y en el coche): cruza las canciones, las presenta con la voz del móvil y a veces cuenta
  un dato de Wikipedia. Se puede elegir cuánto habla. Con un **ambiente** («años 80», «para correr»…) elige él las canciones.
- **Comentarios**, descripción y página del **canal**.
- Botón **Atrás** con historial completo.
- **Se actualiza sola**: yt-dlp en segundo plano y la propia app desde las Releases de este repositorio.

## Compilar con GitHub
1. Cada `push` a `main` lanza **Actions → "Compilar APK y publicar Release"** (también a mano con *Run workflow*).
2. Al terminar, el APK aparece en **Releases** como `yotuve-arm64-v8a-1.N.apk` (casi todos los móviles)
   y `yotuve-universal-1.N.apk`.
3. La versión sube sola en cada compilación y la app avisa de que hay una nueva para instalarla encima.

Para compilar en local: `./gradlew assembleRelease`.

### Firma
El repo incluye `app/yotuve.jks` (contraseña `yotuve123`) para que las actualizaciones lleven siempre la misma
firma. La autoactualización necesita que el repositorio sea **público** para consultar las Releases;
ten en cuenta que entonces la clave también es pública.

### QuickJS
El flujo de GitHub compila [QuickJS-ng](https://github.com/quickjs-ng/quickjs) para Android (arm64) y lo incluye
como `libqjs.so`. yt-dlp lo usa solo cuando un vídeo falla (p. ej. vídeos «para niños»). Si su compilación falla,
el APK se genera igualmente sin él.

## Estructura
- `app/src/main/java/com/jose/yotuve/`
  - `MainActivity.kt` → pantallas (inicio, búsqueda, reproductor) y lógica de navegación.
  - `Repo.kt` / `Details.kt` → llamadas a yt-dlp (vídeo, relacionados, comentarios, canal).
  - `Downloads.kt` / `DlPlan.kt` / `DownloadUi.kt` / `DownloadService.kt` → descargas: cola, calidades, ventana y aviso.
  - `AutoLibrary.kt` / `CarLink.kt` → lo que se ve en Android Auto.
  - `Dj.kt` / `DjTalk.kt` / `DjFacts.kt` → DJ Opus: mezcla y voz, lo que dice, y de dónde salen los datos.
  - `VibePlan.kt` / `VibePool.kt` → «Ambiente»: qué listas buscar y cómo elegir de ellas.
  - `Innertube.kt` → búsqueda directa en YouTube (rápida y con fecha de subida).
  - `PlayerCache.kt` / `PlaybackService.kt` / `Quality.kt` → reproductor, caché, segundo plano y calidad.
  - `Shorts.kt`, `Social.kt`, `Cast.kt`, `Updater.kt`, `History.kt` → Shorts, comentarios/canal, TV, actualizaciones, historial.
- `app/src/main/res/` → icono (barras de ecualizador en forma de «play», sobre degradado coral).
- `.github/workflows/build.yml` → compilación y publicación.
