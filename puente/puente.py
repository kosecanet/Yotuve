#!/usr/bin/env python3
"""Puente de yotuve: une la pantalla web (tele, ordenador, tablet) con el móvil.

Es un buzón en memoria por "temas" (pub/sub por HTTP, compatible con el formato de ntfy.sh):
  POST /<tema>        publica el cuerpo como mensaje
  GET  /<tema>/sse    recibe los mensajes (navegador, EventSource)
  GET  /<tema>/json   recibe los mensajes, una línea JSON por mensaje (app)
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


TEMA = re.compile(r"^[a-z0-9]{8,40}$")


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


def crear_servidor(cfg=None):
    cfg = cfg or Config()
    buzon = Buzon(cfg)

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

        def do_POST(self):
            ruta = self.path.split("?", 1)[0].strip("/")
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
