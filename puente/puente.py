#!/usr/bin/env python3
"""Puente de yotuve: une la pantalla web (tele, ordenador, tablet) con el móvil.

Es un buzón en memoria por "temas" (pub/sub por HTTP, compatible con el formato de ntfy.sh):
  POST /<tema>        publica el cuerpo como mensaje
  GET  /<tema>/sse    recibe los mensajes (navegador, EventSource)
  GET  /<tema>/json   recibe los mensajes, una línea JSON por mensaje (app)
y un tubo para descargar en la pantalla lo que prepara el móvil:
  GET  /f             dice si admite envíos
  POST /f/<clave>     el móvil sube un fichero
  GET  /f/<clave>     el navegador lo recibe a la vez, una sola vez; no se guarda aquí
Los temas son aleatorios y secretos (van en el QR). No guarda nada en disco, no escribe registros y no
conserva mensajes: si nadie está escuchando, el mensaje se pierde. La IP solo se usa, en memoria, para limitar.
Solo usa la biblioteca estándar de Python 3.8 o posterior.
"""
import ipaddress
import json
import os
import queue
import re
import signal
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import quote, unquote


def _env(nombre, defecto):
    return os.environ.get("YOTUVE_PUENTE_" + nombre, defecto)


class Config:
    def __init__(self):
        self.puerto = int(_env("PUERTO", "8788"))
        self.direccion = _env("DIRECCION", "127.0.0.1")
        self.origenes = [o.strip().rstrip("/") for o in _env("ORIGENES", "https://kosecanet.github.io").split(",") if o.strip()]
        self.proxy = _env("PROXY", "1") == "1"
        self.por_minuto = int(_env("POR_MINUTO", "240"))     # mensajes publicados por minuto y dirección
        self.temas = int(_env("TEMAS", "3000"))              # temas abiertos a la vez
        self.escuchas = int(_env("ESCUCHAS", "600"))         # conexiones de escucha abiertas a la vez
        self.escuchas_ip = int(_env("ESCUCHAS_IP", "20"))    # ... por dirección
        self.max_bytes = int(_env("MAX_BYTES", "8192"))      # tamaño máximo de un mensaje
        self.envios = int(_env("ENVIOS", "6"))               # ficheros pasando a la vez (0 = no admitir envíos)
        self.envios_ip = int(_env("ENVIOS_IP", "2"))         # ... por dirección
        self.envio_mb = int(_env("ENVIO_MB", "4096"))        # tamaño máximo de un fichero
        self.espera = int(_env("ESPERA", "90"))              # segundos que un envío espera a que lo recojan


TEMA = re.compile(r"^[a-z0-9]{8,40}$")
CLAVE = re.compile(r"^[a-z0-9]{32,64}$")
TROZO = 65536


def grupo_ip(ip):
    """En IPv6 cada casa tiene miles de millones de direcciones: se limita por red /64, no por dirección suelta."""
    try:
        d = ipaddress.ip_address(ip)
    except ValueError:
        return "?"
    if d.version == 4:
        return str(d)
    if d.ipv4_mapped:
        return str(d.ipv4_mapped)
    return str(ipaddress.ip_network((d, 64), strict=False))


class Buzon:
    """Temas y quién escucha cada uno (todo en memoria)."""

    def __init__(self, cfg):
        self.cfg = cfg
        self.lock = threading.Lock()
        self.temas = {}      # tema -> set de colas
        self.por_ip = {}     # ip -> escuchas abiertas
        self.total = 0
        self.ventana = {}    # ip -> (inicio de minuto, publicados)
        self.ultimo = 0

    def suscribir(self, tema, ip):
        with self.lock:
            if self.total >= self.cfg.escuchas or self.por_ip.get(ip, 0) >= self.cfg.escuchas_ip:
                return None
            if tema not in self.temas and len(self.temas) >= self.cfg.temas:
                return None
            q = queue.Queue(maxsize=64)
            self.temas.setdefault(tema, set()).add(q)
            self.por_ip[ip] = self.por_ip.get(ip, 0) + 1
            self.total += 1
            return q

    def cerrar(self, tema, q, ip):
        with self.lock:
            s = self.temas.get(tema)
            if s is not None:
                s.discard(q)
                if not s:
                    del self.temas[tema]
            n = self.por_ip.get(ip, 0) - 1
            if n > 0:
                self.por_ip[ip] = n
            else:
                self.por_ip.pop(ip, None)
            self.total -= 1

    def permitir(self, ip):
        ahora = time.monotonic()
        with self.lock:
            ini, n = self.ventana.get(ip, (ahora, 0))
            if ahora - ini >= 60:
                ini, n = ahora, 0
            if n >= self.cfg.por_minuto:
                return False
            self.ventana[ip] = (ini, n + 1)
            if len(self.ventana) > 5000:   # limpieza para que no crezca sin límite
                self.ventana = {k: v for k, v in self.ventana.items() if ahora - v[0] < 60}
            return True

    def publicar(self, tema, mensaje):
        with self.lock:
            colas = list(self.temas.get(tema, ()))
            self.ultimo = max(self.ultimo + 1, int(time.time() * 1000))
            ident = str(self.ultimo)
        ev = {"id": ident, "time": int(time.time()), "event": "message", "topic": tema, "message": mensaje}
        for q in colas:
            try:
                q.put_nowait(ev)
            except queue.Full:
                pass   # quien no lee se queda sin mensajes; no frena a los demás
        return len(colas)


class Envio:
    """Un fichero que pasa del móvil al navegador: solo hay en memoria unos trozos (1 MB como mucho)."""

    def __init__(self, nombre, tam, ip):
        self.nombre = nombre
        self.tam = tam
        self.ip = ip
        self.cola = queue.Queue(maxsize=16)
        self.recogido = threading.Event()
        self.fin = threading.Event()
        self.ok = False
        self.roto = False


class Envios:
    def __init__(self, cfg):
        self.cfg = cfg
        self.cambio = threading.Condition()
        self.abiertos = {}   # clave -> Envio

    def abrir(self, clave, envio):
        """0 si se puede; si no, el código de error."""
        with self.cambio:
            if clave in self.abiertos:
                return 409
            if len(self.abiertos) >= self.cfg.envios:
                return 503
            if sum(1 for e in self.abiertos.values() if e.ip == envio.ip) >= self.cfg.envios_ip:
                return 429
            self.abiertos[clave] = envio
            self.cambio.notify_all()
            return 0

    def recoger(self, clave, espera):
        """El envío, para quien lo pide primero. None si no existe o ya lo ha recogido alguien."""
        with self.cambio:
            self.cambio.wait_for(lambda: clave in self.abiertos, timeout=espera)
            e = self.abiertos.get(clave)
            if e is None or e.recogido.is_set():
                return None
            e.recogido.set()
            return e

    def cerrar(self, clave):
        with self.cambio:
            self.abiertos.pop(clave, None)


def nombre_seguro(texto):
    """Nombre de fichero para Content-Disposition: sin rutas ni caracteres de control."""
    n = re.sub(r'[\x00-\x1f\x7f/\\]', " ", unquote(texto or "", errors="replace")).strip().strip(".")
    return n[:200] or "yotuve"


def crear_servidor(cfg=None):
    cfg = cfg or Config()
    buzon = Buzon(cfg)
    envios = Envios(cfg)

    class Manejador(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.0"
        timeout = 30
        server_version = "yotuve-puente"
        sys_version = ""

        def log_message(self, *a):   # sin registros
            pass

        # ---- utilidades
        def ip(self):
            if cfg.proxy:
                x = self.headers.get("X-Forwarded-For", "")
                if x:
                    return grupo_ip(x.split(",")[-1].strip())
            return grupo_ip(self.client_address[0])

        def origen_ok(self):
            o = self.headers.get("Origin")
            if not o or not cfg.origenes:
                return True
            return o.rstrip("/") in cfg.origenes

        def cabeceras_cors(self):
            o = self.headers.get("Origin")
            if o and self.origen_ok():
                self.send_header("Access-Control-Allow-Origin", o)
                self.send_header("Vary", "Origin")

        def responder(self, codigo, texto, tipo="text/plain; charset=utf-8"):
            cuerpo = texto.encode("utf-8")
            self.send_response(codigo)
            self.cabeceras_cors()
            self.send_header("Content-Type", tipo)
            self.send_header("Content-Length", str(len(cuerpo)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.end_headers()
            self.wfile.write(cuerpo)

        # ---- métodos
        def do_OPTIONS(self):
            if not self.origen_ok():
                return self.responder(403, "origen no permitido")
            self.send_response(204)
            self.cabeceras_cors()
            self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
            self.send_header("Access-Control-Allow-Headers", "Content-Type, Cache-Control")
            self.send_header("Access-Control-Max-Age", "86400")
            self.send_header("Content-Length", "0")
            self.end_headers()

        def do_GET(self):
            ruta = self.path.split("?", 1)[0]
            if ruta == "/":
                return self.responder(200, "Puente de yotuve\n")
            if ruta == "/f" and cfg.envios > 0:
                return self.responder(200, "envios")
            if ruta.startswith("/f/"):
                return self.entregar(ruta[3:])
            partes = ruta.strip("/").split("/")
            if len(partes) != 2 or partes[1] not in ("sse", "json") or not TEMA.match(partes[0]):
                return self.responder(404, "no existe")
            if not self.origen_ok():
                return self.responder(403, "origen no permitido")
            tema, modo = partes
            ip = self.ip()
            q = buzon.suscribir(tema, ip)
            if q is None:
                return self.responder(429, "demasiadas conexiones")
            try:
                self.send_response(200)
                self.cabeceras_cors()
                self.send_header("Content-Type", "text/event-stream; charset=utf-8" if modo == "sse" else "application/x-ndjson; charset=utf-8")
                self.send_header("Cache-Control", "no-store")
                self.send_header("X-Accel-Buffering", "no")   # nginx: no retener el flujo
                self.end_headers()
                self.enviar(modo, {"id": "open", "time": int(time.time()), "event": "open", "topic": tema})
                while True:
                    try:
                        ev = q.get(timeout=20)
                    except queue.Empty:
                        ev = {"id": "ka", "time": int(time.time()), "event": "keepalive", "topic": tema}
                    self.enviar(modo, ev)
            except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError, OSError):
                pass
            finally:
                buzon.cerrar(tema, q, ip)

        def enviar(self, modo, ev):
            datos = json.dumps(ev, separators=(",", ":"), ensure_ascii=False)
            if modo == "sse":
                self.wfile.write(("event: %s\ndata: %s\n\n" % (ev["event"], datos)).encode("utf-8"))
            else:
                self.wfile.write((datos + "\n").encode("utf-8"))
            self.wfile.flush()

        # ---- envío de ficheros: el móvil sube y el navegador baja a la vez
        def recibir(self, clave):
            if not CLAVE.match(clave) or cfg.envios <= 0:
                return self.responder(404, "no existe")
            if not self.origen_ok():
                return self.responder(403, "origen no permitido")
            try:
                n = int(self.headers.get("Content-Length", "-1"))
            except ValueError:
                n = -1
            if n <= 0:
                return self.responder(411, "falta Content-Length")
            if n > cfg.envio_mb * 1024 * 1024:
                return self.responder(413, "fichero demasiado grande")
            ip = self.ip()
            if not buzon.permitir(ip):
                return self.responder(429, "demasiadas peticiones")
            e = Envio(nombre_seguro(self.headers.get("X-Nombre")), n, ip)
            error = envios.abrir(clave, e)
            if error:
                return self.responder(error, "no se admite ahora")
            try:
                if not e.recogido.wait(cfg.espera):
                    with envios.cambio:   # justo ahora podría estar recogiéndolo alguien
                        tarde = not e.recogido.is_set()
                        if tarde:
                            envios.abiertos.pop(clave, None)
                    if tarde:
                        return self.responder(408, "nadie lo ha recogido")
                falta = n
                while falta > 0 and not e.roto:
                    trozo = self.rfile.read(min(TROZO, falta))
                    if not trozo:
                        break
                    falta -= len(trozo)
                    while not e.roto:
                        try:
                            e.cola.put(trozo, timeout=5)
                            break
                        except queue.Full:
                            pass   # el navegador va más lento que el móvil: se espera (si se cuelga, lo corta quien entrega)
                if falta > 0:
                    e.roto = True
                    return self.responder(502, "cortado")
                e.fin.wait(120)
                self.responder(200 if e.ok else 502, "ok" if e.ok else "cortado")
            except OSError:
                e.roto = True
            finally:
                envios.cerrar(clave)

        def entregar(self, clave):
            if not CLAVE.match(clave) or cfg.envios <= 0:
                return self.responder(404, "no existe")
            if not buzon.permitir(self.ip()):
                return self.responder(429, "demasiadas peticiones")
            e = envios.recoger(clave, min(20, cfg.espera))
            if e is None:
                return self.responder(404, "no existe o ya se ha descargado")
            try:
                self.connection.settimeout(60)
                self.send_response(200)
                self.send_header("Content-Type", "application/octet-stream")
                self.send_header("Content-Length", str(e.tam))
                ascii_ = re.sub(r'[^A-Za-z0-9 ._()-]', "_", e.nombre)
                self.send_header("Content-Disposition", "attachment; filename=\"%s\"; filename*=UTF-8''%s" % (ascii_, quote(e.nombre, safe="")))
                self.send_header("Cache-Control", "no-store")
                self.send_header("X-Content-Type-Options", "nosniff")
                self.send_header("Content-Security-Policy", "sandbox")
                self.send_header("X-Accel-Buffering", "no")
                self.end_headers()
                falta = e.tam
                callado = 0
                while falta > 0 and not e.roto:
                    try:
                        trozo = e.cola.get(timeout=5)
                    except queue.Empty:
                        callado += 5
                        if callado >= 60:
                            break
                        continue
                    callado = 0
                    self.wfile.write(trozo)
                    falta -= len(trozo)
                self.wfile.flush()
                e.ok = falta == 0
            except OSError:
                pass
            finally:
                if not e.ok:
                    e.roto = True
                e.fin.set()

        def do_POST(self):
            ruta = self.path.split("?", 1)[0].strip("/")
            if ruta.startswith("f/"):
                return self.recibir(ruta[2:])
            if not TEMA.match(ruta):
                return self.responder(404, "no existe")
            if not self.origen_ok():
                return self.responder(403, "origen no permitido")
            try:
                n = int(self.headers.get("Content-Length", "-1"))
            except ValueError:
                n = -1
            if n < 0:
                return self.responder(411, "falta Content-Length")
            if n > cfg.max_bytes:
                return self.responder(413, "mensaje demasiado grande")
            if not buzon.permitir(self.ip()):
                return self.responder(429, "demasiados mensajes")
            cuerpo = self.rfile.read(n).decode("utf-8", "replace")
            escuchando = buzon.publicar(ruta, cuerpo)
            self.responder(200, json.dumps({"ok": True, "escuchando": escuchando}), "application/json")

    class Servidor(ThreadingHTTPServer):
        daemon_threads = True
        request_queue_size = 128

    srv = Servidor((cfg.direccion, cfg.puerto), Manejador)
    srv.buzon = buzon
    srv.envios = envios
    return srv


def main():
    cfg = Config()
    srv = crear_servidor(cfg)
    signal.signal(signal.SIGTERM, lambda *a: threading.Thread(target=srv.shutdown, daemon=True).start())
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass
    return 0


if __name__ == "__main__":
    sys.exit(main())
