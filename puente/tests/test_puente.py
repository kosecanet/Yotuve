import json, os, sys, threading, time, unittest, urllib.request, urllib.error, http.client
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
import puente


class PuenteTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        os.environ["YOTUVE_PUENTE_PUERTO"] = "0"
        os.environ["YOTUVE_PUENTE_ORIGENES"] = "https://kosecanet.github.io"
        os.environ["YOTUVE_PUENTE_POR_MINUTO"] = "50"
        os.environ["YOTUVE_PUENTE_MAX_BYTES"] = "4096"
        os.environ["YOTUVE_PUENTE_ESPERA"] = "2"
        os.environ["YOTUVE_PUENTE_ENVIO_MB"] = "50"
        cls.srv = puente.crear_servidor()
        cls.port = cls.srv.server_address[1]
        threading.Thread(target=cls.srv.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.srv.shutdown()

    def setUp(self):
        self.srv.buzon.ventana.clear()   # cada prueba parte sin mensajes contados

    def conn(self):
        return http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)

    def post(self, tema, cuerpo, origen=None):
        c = self.conn()
        h = {"Content-Type": "text/plain"}
        if origen: h["Origin"] = origen
        c.request("POST", "/" + tema, body=cuerpo.encode(), headers=h)
        r = c.getresponse(); d = r.read(); c.close()
        return r.status, d

    def escuchar(self, tema, modo, origen=None):
        c = self.conn()
        h = {"Origin": origen} if origen else {}
        c.request("GET", "/%s/%s" % (tema, modo), headers=h)
        return c, c.getresponse()

    def test_limite_por_red_ipv6(self):
        self.assertEqual(puente.grupo_ip("2001:db8:1:2::1"), puente.grupo_ip("2001:db8:1:2:ffff::9"))
        self.assertNotEqual(puente.grupo_ip("2001:db8:1:2::1"), puente.grupo_ip("2001:db8:1:3::1"))
        self.assertEqual(puente.grupo_ip("::ffff:10.0.0.1"), "10.0.0.1")
        self.assertEqual(puente.grupo_ip("basura"), "?")

    # ---- envío de ficheros
    def subir(self, clave, datos, nombre="cancion.m4a", tam=None):
        c = http.client.HTTPConnection("127.0.0.1", self.port, timeout=30)
        try:
            c.request("POST", "/f/" + clave, body=datos, headers={"X-Nombre": nombre, "Content-Length": str(tam or len(datos))})
            r = c.getresponse(); r.read(); return r.status
        except OSError:
            return -1
        finally:
            c.close()

    def bajar(self, clave):
        c = http.client.HTTPConnection("127.0.0.1", self.port, timeout=30)
        c.request("GET", "/f/" + clave); r = c.getresponse()
        return c, r

    def test_fichero_pasa_entero_y_una_sola_vez(self):
        k = "a" * 32; datos = os.urandom(3_000_001); st = []
        h = threading.Thread(target=lambda: st.append(self.subir(k, datos, "Canci%C3%B3n%20%2F%20de%20%22X%22.m4a"))); h.start()
        c, r = self.bajar(k)
        self.assertEqual(r.status, 200); self.assertEqual(r.getheader("Content-Length"), str(len(datos)))
        d = r.getheader("Content-Disposition")
        self.assertTrue(d.startswith("attachment;")); self.assertIn("filename*=UTF-8''Canci%C3%B3n", d); self.assertNotIn("/", d)
        self.assertEqual(r.getheader("X-Content-Type-Options"), "nosniff")
        c2, r2 = self.bajar(k); self.assertEqual(r2.status, 404); c2.close()   # la clave ya está usada
        self.assertEqual(r.read(), datos); c.close(); h.join(10)
        self.assertEqual(st, [200]); self.assertEqual(self.srv.envios.abiertos, {})

    def test_si_nadie_lo_recoge_se_avisa(self):
        self.assertEqual(self.subir("b" * 32, b"x" * 1000), 408); self.assertEqual(self.srv.envios.abiertos, {})

    def test_el_navegador_se_va_a_medias(self):
        k = "c" * 32; st = []
        h = threading.Thread(target=lambda: st.append(self.subir(k, b"x" * 40_000_000))); h.start()
        c, r = self.bajar(k); r.read(100_000); r.close(); c.close(); h.join(25)
        self.assertEqual(len(st), 1); self.assertNotEqual(st[0], 200); self.assertEqual(self.srv.envios.abiertos, {})

    def test_limites_de_envio(self):
        self.assertEqual(self.subir("corta", b"x"), 404)
        self.assertEqual(self.subir("d" * 32, b"x", tam=60 * 1024 * 1024), 413)
        hs = [threading.Thread(target=self.subir, args=(x * 32, b"x")) for x in "ef"]
        for h in hs: h.start()
        time.sleep(0.4); self.assertEqual(self.subir("g" * 32, b"x"), 429)   # dos por dirección
        for h in hs: h.join(5)
        c = self.conn(); c.request("GET", "/f", headers={"Origin": "https://kosecanet.github.io"}); r = c.getresponse()
        self.assertEqual((r.status, r.getheader("Access-Control-Allow-Origin")), (200, "https://kosecanet.github.io")); c.close()

    def test_inicio(self):
        c = self.conn(); c.request("GET", "/"); r = c.getresponse()
        self.assertEqual(r.status, 200); self.assertIn(b"Puente de yotuve", r.read())

    def test_json_publicar_y_recibir(self):
        c, r = self.escuchar("abcdefgh2345a", "json")
        self.assertEqual(r.status, 200)
        self.assertEqual(json.loads(r.fp.readline())["event"], "open")
        st, d = self.post("abcdefgh2345a", '{"t":"hola"}')
        self.assertEqual(st, 200); self.assertEqual(json.loads(d)["escuchando"], 1)
        ev = json.loads(r.fp.readline())
        self.assertEqual(ev["event"], "message"); self.assertEqual(json.loads(ev["message"]), {"t": "hola"})
        c.close()

    def test_sse_y_cors(self):
        o = "https://kosecanet.github.io"
        c, r = self.escuchar("sseprueba234b", "sse", o)
        self.assertEqual(r.getheader("Access-Control-Allow-Origin"), o)
        self.assertTrue(r.getheader("Content-Type").startswith("text/event-stream"))
        self.assertIn(b"event: open", r.fp.readline())
        r.fp.readline(); r.fp.readline()
        self.post("sseprueba234b", "x", o)
        self.assertIn(b"event: message", r.fp.readline())
        self.assertIn(b'"message":"x"', r.fp.readline())
        c.close()

    def test_temas_separados(self):
        c, r = self.escuchar("temauno23456a", "json"); r.fp.readline()
        st, d = self.post("temados23456a", "no debe llegar")
        self.assertEqual(json.loads(d)["escuchando"], 0)
        c.close()

    def test_origen_no_permitido(self):
        self.assertEqual(self.post("abcdefgh2345a", "x", "https://malo.example")[0], 403)
        c, r = self.escuchar("abcdefgh2345a", "json", "https://malo.example")
        self.assertEqual(r.status, 403)

    def test_preflight(self):
        c = self.conn(); c.request("OPTIONS", "/abcdefgh2345a", headers={"Origin": "https://kosecanet.github.io"})
        r = c.getresponse(); self.assertEqual(r.status, 204)
        self.assertEqual(r.getheader("Access-Control-Allow-Origin"), "https://kosecanet.github.io")

    def test_tema_invalido_y_grande(self):
        self.assertEqual(self.post("MAL", "x")[0], 404)
        self.assertEqual(self.post("abcdefgh2345a", "x" * 5000)[0], 413)

    def test_limite_por_minuto(self):
        codigos = {self.post("limitepruebaa1", "x")[0] for _ in range(60)}
        self.assertIn(429, codigos)


if __name__ == "__main__":
    unittest.main()
