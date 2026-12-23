# Puente de yotuve

Une la **pantalla web** de yotuve (tele, ordenador o tablet) con la app del móvil. Es un buzón en memoria:
el móvil y la web se escriben mensajes por un tema aleatorio y secreto que va en el QR. No guarda nada en
disco, no escribe registros y no conserva mensajes (si nadie escucha, se pierden). La IP solo se usa, en
memoria, para limitar mensajes por minuto.

Es un único archivo de Python 3 (`puente.py`) sin dependencias, empaquetado como servicio de Debian.

## En tu Debian (paquete .deb)
1. Descarga `yotuve-puente_X_all.deb` de la última versión publicada en
   <https://github.com/kosecanet/Yotuve/releases> y ejecuta `sudo apt install ./yotuve-puente_X_all.deb`.
   Queda como servicio (`yotuve-puente`), arrancado, y escucha solo en `127.0.0.1:8788` (no abre nada hacia fuera).
2. Publícalo con HTTPS en `https://yotuve.canetloroig.info` (ver ISPConfig, abajo).
3. Comprueba: `systemctl status yotuve-puente` y `curl http://127.0.0.1:8788/` (responde «Puente de yotuve»).
4. Ajustes en `/etc/default/yotuve-puente` (y `sudo systemctl restart yotuve-puente`).
5. Para actualizar, instala el `.deb` nuevo encima.

### ISPConfig
Crea un **Sitio web** propio para `yotuve.canetloroig.info` (no «Sub-dominio para sitio web»), con SSL y
Let's Encrypt, y en **Opciones → Directivas Apache** pon:

```apache
ProxyPreserveHost On
ProxyPass        /.well-known/acme-challenge/ !
SetEnv no-gzip 1
ProxyTimeout 3600
ProxyPass        /    http://127.0.0.1:8788/
ProxyPassReverse /    http://127.0.0.1:8788/
```

La línea `acme-challenge` es imprescindible: sin ella Let's Encrypt no puede validar el dominio.
(Si ya usas el puente de Polis, este va en otro puerto —8788— y otro subdominio, no se pisan.)

## Ajustes (`/etc/default/yotuve-puente`)
| Variable | Por defecto | Qué hace |
|---|---|---|
| `YOTUVE_PUENTE_PUERTO` | 8788 | Puerto local |
| `YOTUVE_PUENTE_DIRECCION` | 127.0.0.1 | Dirección en la que escucha |
| `YOTUVE_PUENTE_ORIGENES` | `https://kosecanet.github.io` | Webs que pueden usarlo (separadas por comas; vacío = cualquiera) |
| `YOTUVE_PUENTE_PROXY` | 1 | Detrás de un proxy: toma la IP de `X-Forwarded-For` |
| `YOTUVE_PUENTE_POR_MINUTO` | 240 | Mensajes por minuto y dirección |
| `YOTUVE_PUENTE_TEMAS` | 3000 | Temas abiertos a la vez |
| `YOTUVE_PUENTE_ESCUCHAS` | 600 | Conexiones de escucha a la vez |
| `YOTUVE_PUENTE_ESCUCHAS_IP` | 20 | Conexiones de escucha por dirección |
| `YOTUVE_PUENTE_MAX_BYTES` | 8192 | Tamaño máximo de un mensaje |
| `YOTUVE_PUENTE_ENVIOS` | 6 | Ficheros pasando a la vez (0 = no admitir envíos) |
| `YOTUVE_PUENTE_ENVIOS_IP` | 2 | Ficheros a la vez por dirección |
| `YOTUVE_PUENTE_ENVIO_MB` | 4096 | Tamaño máximo de un fichero |
| `YOTUVE_PUENTE_ESPERA` | 90 | Segundos que un envío espera a que lo recojan |

## Descargar en el ordenador
Cuando se pide desde la web guardar un vídeo o una canción en el ordenador, el móvil prepara el fichero y lo sube a
`POST /f/<clave>` mientras el navegador lo baja de `GET /f/<clave>`. Pasa de uno a otro por la memoria, en trozos (como
mucho 1 MB a la vez): **no se guarda en el servidor**. La clave es aleatoria, la conocen solo el móvil y esa pantalla, y
vale una vez. `GET /f` dice si el puente lo admite.

Con Apache no hace falta cambiar nada; con nginx, añade `client_max_body_size 0; proxy_request_buffering off;`.

## Protocolo
Compatible con el formato de ntfy.sh: `POST /<tema>` publica el cuerpo; `GET /<tema>/sse` (navegador) y
`GET /<tema>/json` (app) reciben. Los temas son 8–40 letras minúsculas o cifras. Pruebas: `python3 -m unittest discover -s puente/tests`.
