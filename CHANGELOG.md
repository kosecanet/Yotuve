# Cambios de yotuve

La sección de arriba es la de la próxima versión: se usa como notas al publicar.

## 30/12/2026 · Los vídeos ya no se paran al minuto

- YouTube corta los vídeos al minuto a algunas «visitas» anónimas, por rachas. La app usa la misma visita durante horas:
  si le tocaba una de esas, se paraban todos los vídeos. Ahora lo reconoce al pedir el enlace y cambia de visita.
- Si aun así YouTube rechaza un enlace a mitad, se pide otro y el vídeo sigue por el mismo punto, sin pararse.
- Sirve también para la música, los Shorts, las descargas y la pantalla web.
- «Medir velocidad» dice si la visita está limitada y si el vídeo llegaría hasta el final.

## 24/12/2026 · Arreglado un cierre al abrir vídeos

- La app se cerraba si un vídeo o una canción se paraba o se cambiaba por otro mientras aún se estaba cargando. Pasaba sobre
  todo con los vídeos infantiles, que tardan más. Venía de la versión 257, con los cambios para el coche.

## 23/12/2026 · Ayuda para Android Auto

- Menú ⋮ → «Android Auto»: dice si el coche ya ha abierto yotuve como app de música y, si no, los pasos para que aparezca,
  con un botón que lleva a los ajustes.
- La tarjeta pequeña del coche es el control general del móvil. La app completa se abre desde los 9 puntos → yotuve.

## 23/12/2026 · Icono nuevo

- Las barras de un ecualizador forman el triángulo de «play»: vídeo y música. Llena el círculo, así que se ve mejor en pequeño.
- También en la cabecera de la app, en las notificaciones y en la web.

## 23/12/2026 · «Ambiente» con las secciones de YouTube Music

- «Ambiente» y DJ Opus usan primero las listas que YouTube Music tiene ordenadas por ambientes y géneros (fiesta, relax,
  entrenar, rock, años 80…), hechas por ellos. Cuentan más que las listas de la gente.
- Si pides varias cosas a la vez («rock español años 80»), de esas secciones solo se usan las listas que lo cumplen todo;
  el resto se busca como hasta ahora.
- «Pop español» ya no se llena de pop en inglés.

## 23/12/2026 · DJ Opus, y «Ambiente» acierta más

**DJ Opus** (botón nuevo en Música; también en la web y en el coche)
- Cruza las canciones: la que acaba va bajando mientras la siguiente ya suena.
- A veces presenta la canción o cuenta un dato, con la voz del móvil y la música más baja mientras habla. Los datos salen
  de Wikipedia, y solo si el artículo es de esa canción o de ese artista; si no hay nada, no se inventa.
- En sus ajustes se elige cuánto habla (nada, poco, normal o en cada canción) y con qué voz.
- Con un ambiente puesto, elige él las canciones, y tu lista espera a que lo quites. Sin ambiente, mezcla tu lista.

**Ambiente**
- Antes buscaba la frase entre títulos de canciones: «para correr» traía canciones que se titulan así. Ahora busca listas
  de reproducción de ese ambiente y elige las canciones que están en varias.
- Las décadas ya no se comprueban con la fecha de subida a YouTube, que descartaba canciones de la época.
- Varía más de artista, no repite otra versión de la misma canción y evita lo que ha sonado estos días.

## 23/12/2026 · Descargas eligiendo calidad, y Android Auto para tocar

**Descargas, en la app y en la web**
- Vídeos (1080p, 720p, 480p, 360p) y solo sonido: M4A original, Opus, MP3 a 320 o a 192, y una ligera. Con el tamaño de
  cada una antes de empezar. Las canciones llevan título, artista y carátula.
- En Música: botón de descargar en cada canción y «Descargar la lista» en el menú ⋮. Siguen con el móvil bloqueado, con
  el avance en la notificación. Se guardan en Música/yotuve; los vídeos, en Descargas/yotuve.
- Lo descargado suena desde el propio móvil en el modo música: sin conexión y sin gastar datos.
- Las descargas de más de un minuto se cortaban. Corregido.
- En la web se elige si guardar en el móvil o en el ordenador. Para el ordenador hay que instalar el
  `yotuve-puente` de esta versión en el Debian: el fichero pasa por él sin guardarse.

**Android Auto**
- Cuatro pestañas: Tu lista, Para ti, Me gusta y Ambientes, con carátulas (antes no salían en el coche).
- La cola se ve entera y se puede tocar cualquier canción. Botones de aleatorio, repetir, me gusta y no me gusta.
- Al conectar el coche, la lista aparece ya lista para darle a reproducir donde se quedó.

## 23/12/2026 · Vídeos infantiles sin pasar por yt-dlp, y yt-dlp más ágil en Android recientes

- YouTube no da los vídeos «para niños» a los clientes normales y acababan en yt-dlp (más de 20 s). Ahora se piden
  directamente con el cliente que sí los tiene; si fallara, a yt-dlp ya se le dice cuál usar.
- yt-dlp no se podía descomprimir en los Android recientes (rechazan su .zip porque lleva una línea delante) y arrancaba
  siempre de la forma lenta. Corregido.
- El medidor prueba también el último vídeo que dio problemas.

## 23/12/2026 · Arranque del vídeo más ágil

- El reproductor usa las conexiones que la app ya tiene abiertas, y con wifi se abren por adelantado las de los vídeos
  preparados: el primer dato no espera al saludo de seguridad.
- Preparar yt-dlp ya no compite con el primer vídeo al abrir la app: espera unos segundos, no bloquea mientras hace la
  prueba y, si falla, no lo repite en cada arranque.
- El medidor incluye lo que tarda en salir la imagen en el reproductor y por qué yt-dlp sigue en zip, si es el caso.

## 23/12/2026 · Medidor de velocidad

- «Medir velocidad» en el menú ⋮ del móvil y en Ajustes de la web: prueba cada paso por separado (conexión, enlaces
  directos, yt-dlp, descarga) y enseña lo que tardaron los últimos vídeos, con un botón para copiar el resultado.
  No incluye títulos ni enlaces, solo el identificador de los vídeos.
- Si el enlace directo no llega en 0,9 s, yt-dlp empieza a la vez y se usa el primero que acabe.

## 22/12/2026 · Los vídeos cargan antes

- Vuelven los enlaces directos: la app se presenta a YouTube con una «visita» anónima (lo mismo que hace yt-dlp, que
  abría la página entera en cada vídeo). Se abre una vez al iniciar y sirve para todos durante unas horas. Si YouTube
  los rechaza se usa yt-dlp como hasta ahora, y tras varios rechazos se deja de probar un rato para no perder tiempo.
- Lo que se empieza a pedir al tocar un vídeo se aprovecha al abrirlo (antes se pedía dos veces).
- Con wifi, los enlaces de los primeros recomendados y del siguiente vídeo se piden por adelantado.
- En la web se van pidiendo al pasar el ratón por un vídeo o pararse en él con el mando, y los enlaces llegan antes a la
  pantalla. En Ajustes se ve cuánto tardó el último vídeo y cómo se consiguió.
- En vídeos con doblajes se usa siempre el audio original.

## 22/12/2026 · Web: si YouTube rechaza un vídeo, se reintenta; la música no se para

- Cuando YouTube rechaza el enlace en la pantalla, la web pide otros al móvil (dos veces, de dos maneras) y sigue por
  donde iba. Con las canciones se reintenta una vez antes de pasar a la siguiente.
- Al cambiar el móvil de red se descartan los enlaces guardados: van atados a la conexión con la que se pidieron.
- Si no hay manera, se explica el motivo más habitual, con el detalle del fallo y un botón para abrirlo en YouTube.
- El aviso de «ha terminado la canción» se repite hasta que el móvil lo recoge, así que la música no se queda parada.
  Y si no encuentra una canción parecida, sigue con otra del mismo artista.

## 22/12/2026 · Música: canciones automáticas también en aleatorio y desde la web

- En aleatorio suenan todas sin repetirse y, al acabar, se añaden canciones parecidas (antes no se añadía ninguna).
- La web ve al momento las canciones que se añaden solas y los cambios hechos en el móvil.
- Bajo la lista se dice qué pasará al terminar. Con «repetir» puesto no se añaden canciones: hay un botón para quitarlo.
- Al quitar o mover canciones ya no puede sonar la que estaba preparada antes del cambio.

## 22/12/2026 · Web: resultados de música en ventana flotante

- Al buscar una canción en Música, los resultados salen en una ventana por delante de la lista, hasta el fondo de la
  pantalla y con su propio desplazamiento. Se cierra con la X, con Esc (o Atrás en la tele) o pulsando fuera.
- La carátula ya no lleva franjas negras.

## 22/12/2026 · Web: volumen y letra de las canciones

- Control de volumen con silencio en Música, en la barra de música y en el reproductor de vídeo. Se recuerda, y es solo
  de esa pantalla: no toca el del móvil. Tecla M para silenciar.
- Letra de la canción en Música, pestaña «Letra» o el botón del micrófono. Si trae tiempos, resalta el verso que suena y
  al pulsar uno salta a él; si va desfasada se ajusta con − y +. Las letras son de LRCLIB (gratuito, sin cuenta).
- «Vaciar lista» en Música, con confirmación (vacía la misma lista que ves en el móvil).
- La barra de avance de la música ya se puede pulsar para saltar, y muestra los tiempos.

## 22/12/2026 · Web sin saltos, móvil bloqueado y recomendados rehechos

Pantalla web
- Vídeo sin saltos: imagen y sonido se esperan el uno al otro en vez de saltar para alcanzarse, y si la conexión no da
  abasto baja la calidad sola. En Ajustes de la web se puede fijar un máximo (720p, 480p o 360p).
- El móvil puede estar bloqueado: mientras hay una pantalla vinculada, un aviso fijo mantiene yotuve despierta (con
  botón para desvincular). Al vincular, Android pregunta si la app puede funcionar sin restricciones de batería.
- Ninguna petición se pierde: si el móvil estaba dormido o cambiando de red, la web la repite hasta que la recoge.

Recomendados del inicio
- Rehechos: entra lo que es de un canal que ves o comparte un tema de verdad con lo tuyo. Antes bastaba una palabra
  corriente («años», «cuenta»), y por ahí se colaban los vídeos de chistes.
- Pesa más lo que has visto últimamente que un vídeo largo de hace tiempo, y las búsquedas cuentan solo 14 días.
- Lo que ves en la web también cuenta. En la web, al pasar el ratón por un vídeo se ve por qué se propone.

## 22/12/2026 · Web con nuevo diseño y desvinculación fiable

- La web estrena diseño: tipografía Figtree (incluida en la página), iconos dibujados en vez de emojis, tarjetas más
  grandes, barras de desplazamiento discretas, «Seguir viendo» con flechas y barra de música flotante.
- Al desvincular desde la web, el móvil se entera siempre: si no estaba conectado en ese momento, el aviso se repite
  hasta que le llega. El móvil muestra un mensaje y deja de usar la pantalla.
- El móvil detecta en menos de un minuto si su conexión con la pantalla se ha cortado (por ejemplo al pasar de wifi a
  datos) y la rehace solo.

## 22/12/2026 · Auditoría de seguridad y repaso del código

Seguridad
- Lo que pide la pantalla web se comprueba antes de usarlo: solo identificadores y direcciones de YouTube llegan a yt-dlp.
- La web y la app solo hablan con el puente configurado: ni un enlace ni un QR pueden desviarlas a otro servidor.
- Las actualizaciones se comprueban con la huella SHA-256 que publica GitHub antes de instalarlas.
- La web solo carga código propio (CSP) y el código de vinculación ya no entra en la copia de seguridad del móvil.
- Puente: límite por red en IPv6 y servicio más aislado. Compilación con versiones fijadas.

Arreglos
- yt-dlp podía quedarse bloqueado si coincidían dos actualizaciones o se cerraba un vídeo a mitad de una.
- La música podía dejar de pasar a la siguiente si Android cerraba y reabría el reproductor.
- Desde el coche o la web, añadir una canción con la app cerrada podía borrar la lista guardada.
- Desvincular desde la web desvincula también el móvil, y al vincular otra pantalla ya no se corta la nueva.
- Sin conexión, la música para tras 4 fallos seguidos en vez de saltar canciones sin fin.
- La web se reconecta sola si el puente falla, y deja apagarse la pantalla cuando no suena nada.
- Menos memoria y batería: cachés con límite y sin trabajo repetido en segundo plano.

## 22/12/2026 · Toda la app en la pantalla web

- La web vinculada ya no es solo un reproductor: tiene la interfaz completa con el estilo de la app. Inicio con
  «Seguir viendo» y recomendados, buscador con sugerencias y voz, ficha del vídeo (descripción, comentarios,
  relacionados), canal, historial y modo música (lista, siguiente/anterior, me gusta/no me gusta, aleatorio,
  repetir, ambiente y añadir canciones buscando o dictando).
- El móvil hace todo el trabajo y guarda los datos (historial, posiciones, lista de música); la web pide y muestra.
  El móvil debe estar encendido, con conexión y con yotuve abierto o en segundo plano; si no responde, la web avisa.
- Se adapta a tele (se maneja con el mando: flechas, OK y Atrás), ordenador y tablet. Al acabar un vídeo, pasa solo
  al siguiente relacionado (se puede cancelar o desactivar en Ajustes).

## 21/12/2026 · Puente propio para la pantalla web (Debian)

- Nueva carpeta `puente/`: servicio para tu Debian (paquete `yotuve-puente_…_all.deb`, un solo archivo de Python,
  sin registros ni disco) que une la pantalla web con el móvil. Va en `https://yotuve.canetloroig.info`
  (puerto local 8788, no choca con el de Polis). Cada versión publica el `.deb`.
- La pantalla web y la app lo usan por defecto en vez del servicio público ntfy.sh: sin límite diario de mensajes.
- Instalación y ajustes de ISPConfig en `puente/README.md`.

## 21/12/2026 · Pantalla web vinculada por QR

- Nueva página web (carpeta `docs`, para GitHub Pages): muestra un QR; en el móvil, menú ⋮ → «Vincular pantalla»
  y escaneas (o escribes el código).
- Lo que reproduzcas (vídeos y música) se ve y se oye en esa pantalla; el móvil hace de mando: pausa, ±10 s y
  «Ver en el móvil». Se adapta a tele (mando a distancia), ordenador y tablet, con el mismo estilo que la app.
- Enlace por un tema privado del servicio gratuito ntfy.sh (sin servidor propio). Si la pantalla no puede
  reproducir un vídeo (YouTube a veces rechaza enlaces fuera del móvil) sigue en el móvil por donde iba.

## 21/12/2026 · Música: reintento cuando una canción no suena

- Si una canción falla (enlace caducado o rechazado por YouTube), ya no salta directamente: la reintenta una vez
  con un enlace nuevo, pidiendo solo el audio por otro método.
- Si aun así no suena, el aviso dice el motivo del fallo (por ejemplo «HTTP 403») para saber qué pasa.
- La extracción de vídeo acepta también audio que no sea m4a si no hay otro.

## 21/12/2026 · Inicio: sin vídeos virales que no tienen que ver contigo

- Un recomendado solo va delante si es de un canal que ya ves o comparte palabras con lo que has visto (30 s o más)
  o buscado. Los que YouTube mete por ser virales (chistes, etc.) sin relación contigo van al final y como mucho 3.

## 21/12/2026 · Añadir canciones por voz y desde Android Auto

- «Añadir canciones» tiene un botón de micrófono: dices la canción o el artista y busca solo.
- En Android Auto, elegir un resultado de la búsqueda (por texto o por voz, «pon …») lo añade SIEMPRE al final de
  la lista, sin cortar la que suena. Solo si no suena música, empieza esa canción. Las que ya estaban en la lista
  salen con ✓ y no se duplican.

## 21/12/2026 · Android Auto: me gusta y no me gusta en el coche

- La pantalla de reproducción del coche tiene ahora los botones «Me gusta» y «No me gusta» del modo música
  (el activo se ve relleno). «No me gusta» salta a la siguiente, como en la app. Se refrescan solos al cambiar de
  canción o al valorar desde el móvil.
- El tamaño de esa pantalla y si se puede tocar con el coche en marcha lo decide Android Auto y el coche, no la app.

## 20/12/2026 · Inicio: menos virales, más relevantes

- El orden de las propuestas del inicio daba demasiado peso a las visitas, así que vídeos virales (chistes, etc.)
  adelantaban a los relacionados de verdad con lo que ves. Ahora manda el orden de relevancia de YouTube; las visitas
  y la fecha solo desempatan, y suben los vídeos nuevos de canales que ya ves.

## 20/12/2026 · Android Auto (audio)

- El modo música se ve en la pantalla del coche como una app de música: carpeta «Mi música» con tu lista,
  botones de siguiente/anterior que usan esa lista, carátula y título, y búsqueda por voz («pon …»).
- Siguiente/anterior también funcionan ahora en la notificación y en la pantalla de bloqueo.
- Si cierras la app desde recientes mientras usas Android Auto, la música ya no se corta.
- Vídeo en la pantalla del coche: no disponible (Google solo lo abrirá para el coche aparcado, Android 17+, a apps
  que lo soliciten). Para ver Android Auto con la app instalada desde aquí hay que activar «Fuentes desconocidas».

## 18/12/2026 · yt-dlp arranca antes (código compilado guardado)

- yt-dlp venía en un .zip y Python lo recompilaba entero en cada vídeo. Ahora la app lo descomprime en una carpeta
  y Python guarda el código compilado: las siguientes ejecuciones arrancan bastante antes.
- Se hace solo: al abrir la app tras instalar esta versión y después de cada actualización de yt-dlp (que sigue
  comprobándose al iniciar, como mucho cada 12 h). La primera vez tarda unos segundos en segundo plano y alguna
  búsqueda puede esperar un momento.
- Si la carpeta no arrancara, la app vuelve al .zip original sin perder nada.
- Reparación: si yt-dlp queda dañado, se restaura el .zip incluido en la app sin reiniciar.

## 18/12/2026 · yt-dlp sin manifiestos HLS/DASH

- YouTube ya no da enlaces directos (android_vr pide sesión incluso en videoclips normales), así que los vídeos se
  obtienen con yt-dlp. En ese modo ya no se descargan los manifiestos HLS/DASH, que la app no usa: algo menos de espera.

## 18/12/2026 · Se deshace la prueba de yt-dlp con JavaScript

- La prueba de ir directo a los clientes web con JavaScript tardó 27 s en un vídeo que con el modo completo de
  siempre tarda unos 4 s: se deshace y vuelve el comportamiento anterior.

## 18/12/2026 · Vuelve el salto del modo rápido de yt-dlp

- Probado visionOS como segundo cliente directo: YouTube también pide sesión para esos vídeos, así que se quita.
- Corregido: el salto del modo rápido de yt-dlp (cuando YouTube pide sesión) dejó de activarse por un cambio mío
  en el mensaje de error y volvía a perder 3 s.

## 18/12/2026 · Recomendaciones solo con lo visto y lo buscado

- El inicio solo usa los vídeos que has visto de verdad (30 s o más) y las búsquedas que has hecho tú. Tocar un
  vídeo y salir, o los vídeos precargados, ya no cuentan (sí se excluyen para no repetirlos).
- Las búsquedas (las últimas 3) también dan propuestas del inicio: vídeos populares de este mes sobre eso.
- Los Shorts del inicio siguen la misma regla.

## 18/12/2026 · Los vídeos arrancan antes tras buscar

- Una única conexión compartida con YouTube (HTTP/2, ya abierta al iniciar la app): buscar, pedir los enlaces
  y pedir la ficha del vídeo no repiten el saludo de seguridad cada vez.
- Al abrir un vídeo manda el vídeo: la ficha (descripción, fecha, recomendados) se pide cuando ya está sonando.
- La ficha pide sus dos partes a la vez en lugar de una detrás de otra.
- La versión del cliente de YouTube se lee al iniciar, no al primer vídeo.
- Un fallo de reproducción ya no desactiva el enlace directo durante 1 h para toda la app (eso mandaba todos los
  vídeos por yt-dlp, de 9 a 12 s). Ahora solo se usa yt-dlp en ese vídeo, tras dos fallos seguidos.
- Si YouTube rechaza el enlace directo de un vídeo (pide sesión), se salta el modo rápido de yt-dlp, que usa el
  mismo cliente y fallaba igual (3 s perdidos): va directo a la extracción completa.
- Medidor en el menú ⋮: tras abrir un vídeo muestra cómo se obtuvieron los enlaces (directo / yt-dlp, y el motivo
  si el directo falla), cuánto tardó cada paso y cuándo apareció la imagen.
- Precarga más ligera: solo los enlaces de los 3 primeros resultados (con wifi) y se corta al abrir un vídeo.
  Ya no se descargan trozos de vídeo por adelantado.

## 17/11/2026 · Inicio por minutos vistos y modo música más compacto

- Inicio: de tus últimos 50 vídeos se cogen los 5 en los que más minutos has pasado y de ellos salen las
  10 propuestas (2 de cada uno), populares y recientes, sin repetir lo visto. La app cuenta ya los minutos
  vistos de cada vídeo.
- Menú ⋮: quitado «Modo música» (ya tiene su botón fuera).
- Modo música más compacto: carátula pequeña junto al título, controles y ambiente en una línea; la lista ocupa
  el resto y se desplaza por su cuenta (caben bastantes más canciones a la vista).
- Ambiente: ahora mira primero las etiquetas, el género, la descripción y el año de cada canción (y luego el
  título). Entiende décadas («años 80», «80s», «ochenta», «1985») y estados de ánimo o géneros en español
  («alegre», «tranquilo», «fiesta», «para correr», «rock»…).

## 16/11/2026 · Ambiente para las canciones auto

- Barra de texto «Ambiente» en el modo música: una frase (p. ej. «años 80», «alegre», «para correr») que guía
  las canciones que se añaden solas, mezclándola con el estilo de lo que suena y de lo que te gusta.
- Al cambiarla, las canciones auto que aún no han sonado se rehacen con el nuevo ambiente.
- Lista: arrastrar (desde ≡ o manteniendo pulsada la canción) para moverla y deslizar a un lado para quitarla.

## 16/11/2026 · Modo música con YouTube Music

- Las canciones «auto» salen de la radio de YouTube Music: solo canciones (grabaciones de estudio primero y
  videoclips oficiales), nada de vídeos de usuarios, podcasts ni entrevistas.
- Las canciones de Spotify y el botón «+» buscan en YouTube Music (solo canciones).
- Botones de la lista vacía rehechos (uno debajo de otro, a todo el ancho); sin canción no salen la duración
  ni los botones de valorar.

## 16/11/2026 · Canciones «auto» como un DJ

- Estilo parecido pero variando de artista (penaliza repetir los artistas de las últimas canciones).
- Prioriza las canciones más populares y las grabaciones de estudio (audio oficial y canales «- Topic»).
- Descarta directos, conciertos, sesiones, karaoke, covers, versiones aceleradas/8D y recopilatorios.

## 16/11/2026 · Me gusta / No me gusta y radio infinita en el modo música

- Botones **Me gusta** y **No me gusta** en la canción que suena; se guarda un registro en el móvil.
- «No me gusta» salta la canción en el momento y no vuelve a sonar ni a añadirse sola.
- Al acabarse la lista se va añadiendo una canción **relacionada**, una tras otra y sin repetir, elegida a partir
  de la que suena y de las que te gustan, con prioridad para tus artistas favoritos (marcadas como «auto»).

## 16/11/2026 · Modo música, menú con versión e inicio según tus 50 últimos vídeos

- **Modo música** (icono de nota arriba o menú): solo sonido, con lista que se puede importar de Spotify
  (lista, álbum o canción; se leen los nombres y el sonido sale de YouTube) o de YouTube (lista o vídeo),
  añadir canciones buscando, y editar (subir, bajar, quitar). Controles tipo Spotify (aleatorio, anterior,
  play/pausa, siguiente, repetir), barra de progreso, fundido entre canciones, sigue sonando con la pantalla
  bloqueada y barra pequeña en las demás pantallas. Botón «A música» en cada vídeo.
- **Menú** (⋮ o mantener pulsado el logo): versión actual con enlace a sus novedades y a todas las versiones.
- **Inicio**: analiza tus últimos 50 vídeos, saca los temas y canales que se repiten y muestra novedades
  del último mes sobre ellos con bastantes visualizaciones; descarta lo poco visto y lo ya visto.

## 16/11/2026 · Inicio basado en lo último que has visto

- El inicio mezcla lo que YouTube recomienda para tus 3 últimos vídeos (el más reciente pesa más) con lo más
  visto esta semana sobre sus temas: tendencias sobre lo que ves.
- Se carga por peticiones directas a YouTube (más rápido, sin Python); sin repetir lo visto y con variedad de canales.

## 16/11/2026 · Calidad adaptativa (arranque casi inmediato)

- El reproductor recibe todas las calidades a la vez (DASH, como NewPipe): empieza en una calidad baja para
  arrancar al instante y sube sola, sin cortes, según la conexión y el tamaño en pantalla.
- Búfer mínimo para empezar a reproducir: 0,4 s (antes 0,7 s).
- Al abrir la app se deja preparada la conexión con YouTube: el primer vídeo arranca antes.

## 16/11/2026 · Vídeos que arrancan mucho antes

- El vídeo es lo primero: los enlaces se piden directamente a YouTube (una petición, sin arrancar Python/yt-dlp).
  yt-dlp queda de respaldo si un vídeo no los da o fallan.
- La información del vídeo se carga después, en paralelo, sin retrasar la reproducción.
- Los recomendados se cargan los últimos, cuando el vídeo ya suena, y salen de la propia respuesta de YouTube
  (sin Python); siguen con variedad de canales y priorizando lo nuevo.

## 16/11/2026 · Minirreproductor y carga rápida

- Vídeo minimizado abajo a la derecha (por encima del teclado) al buscar, ir al inicio o abrir un canal;
  tocarlo lo vuelve a abrir y la X lo cierra.
- Fundido de sonido al cambiar de vídeo: el anterior baja poco a poco y el nuevo entra subiendo.
- Carga de vídeos más rápida: modo rápido de yt-dlp (un solo cliente, sin descargar la página web) y los datos
  del vídeo (descripción, fecha, canal, suscriptores, «me gusta») directamente de YouTube en paralelo.
- Si el modo rápido solo da 360p, la calidad sube sola en segundo plano sin cortar el vídeo.
- Precarga al tocar un vídeo (antes de soltar el dedo).

## 1.202
- Repositorio reorganizado (código en la raíz, README, gradlew).
- QuickJS incluido para vídeos «para niños» o con restricciones.
- Búsqueda directa en YouTube (más rápida y con fecha de subida).
- Historial para el botón atrás, comentarios y canal paginados, tiempo máximo en las cargas.
- Siguiente vídeo con cuenta atrás, «Volver a ver», recuperación de enlaces caducados.
