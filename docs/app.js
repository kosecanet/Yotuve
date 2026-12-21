/* yotuve · pantalla: recibe del móvil lo que se reproduce y lo muestra aquí.
   Enlace: un tema privado en el puente (pub/sub por HTTP, ver /puente). El móvil escribe en <id>a y esta página en <id>b. */
(function () {
  'use strict';
  const $ = (id) => document.getElementById(id);
  const DEFAULT_SRV = window.YOTUVE_SRV || 'https://yotuve.canetloroig.info';
  const LS = (() => { try { return window.localStorage; } catch (e) { return null; } })();
  const get = (k) => { try { return LS && LS.getItem(k); } catch (e) { return null; } };
  const set = (k, v) => { try { LS && LS.setItem(k, v); } catch (e) {} };

  // ---------- Tipo de pantalla: tele, ordenador, tablet o móvil
  function kind() {
    const ua = navigator.userAgent || '';
    const touch = (navigator.maxTouchPoints || 0) > 0;
    const w = Math.max(screen.width, window.innerWidth), h = Math.min(screen.height, window.innerHeight);
    if (/Web0S|webOS|NetCast|Tizen|SMART-TV|SmartTV|HbbTV|BRAVIA|AFTT|AFTM|Android TV|GoogleTV|CrKey|VIDAA/i.test(ua)) return 'tv';
    if (touch && Math.min(w, h) < 600) return 'phone';
    if (touch && Math.min(w, h) < 1100) return 'tablet';
    return 'desktop';
  }
  const KIND = kind();
  document.body.className = 'kind-' + KIND;

  // ---------- Código de vinculación (persistente en este navegador)
  const ALPHA = 'abcdefghjkmnpqrstuvwxyz23456789';
  function newId() {
    const a = new Uint32Array(12); (window.crypto || window.msCrypto).getRandomValues(a);
    return Array.from(a, (n) => ALPHA[n % ALPHA.length]).join('');
  }
  const q = new URLSearchParams(location.search);
  let SRV = (q.get('srv') || DEFAULT_SRV).replace(/\/+$/, '');
  set('yv_srv', SRV);
  let ID = get('yv_id');
  if (!ID || !/^[a-z0-9]{12}$/.test(ID)) { ID = newId(); set('yv_id', ID); }
  let linked = get('yv_linked') === '1';

  function drawQr() {
    $('code').textContent = ID.replace(/(.{4})/g, '$1-').replace(/-$/, '');
    const payload = JSON.stringify({ y: 1, t: ID, s: SRV });
    const qr = qrcode(0, 'M'); qr.addData(payload); qr.make();
    const n = qr.getModuleCount(), px = 8, quiet = 0, c = $('qr');
    c.width = c.height = n * px + quiet * 2;
    const g = c.getContext('2d'); g.fillStyle = '#fff'; g.fillRect(0, 0, c.width, c.height); g.fillStyle = '#000';
    for (let r = 0; r < n; r++) for (let k = 0; k < n; k++) if (qr.isDark(r, k)) g.fillRect(k * px + quiet, r * px + quiet, px, px);
  }

  // ---------- Pantallas
  function show(which) {
    ['pair', 'idle', 'player'].forEach((s) => $(s).classList.toggle('hidden', s !== which));
  }
  function setNet(text, cls) { const e = $('net'); e.textContent = text; e.className = 'status ' + (cls || ''); }
  function home() { show(linked ? 'idle' : 'pair'); }

  // ---------- Enlace con el móvil
  const topicIn = () => ID + 'a', topicOut = () => ID + 'b';
  let es = null, retry = 0;
  const parts = {};

  function connect() {
    if (es) es.close();
    es = new EventSource(SRV + '/' + topicIn() + '/sse');
    es.onopen = () => { retry = 0; setNet(linked ? 'Conectado' : 'Esperando al móvil…', linked ? 'ok' : ''); send({ t: 'hello', kind: KIND, w: screen.width, h: screen.height, playing: cur ? cur.id : null }); };
    es.onerror = () => { setNet('Sin conexión con el servicio de enlace; reintentando…', 'bad'); };
    es.onmessage = (ev) => {
      let m; try { m = JSON.parse(ev.data); } catch (e) { return; }
      if (m.event && m.event !== 'message') return;
      let d; try { d = JSON.parse(m.message); } catch (e) { return; }
      if (d && d.p) { handlePart(d); } else handle(d);
    };
  }
  function handlePart(d) {
    const e = parts[d.p] || (parts[d.p] = { n: d.n, got: 0, a: [] });
    if (!e.a[d.i]) { e.a[d.i] = d.d; e.got++; }
    if (e.got >= e.n) { delete parts[d.p]; try { handle(JSON.parse(e.a.join(''))); } catch (x) {} }
  }
  function send(o) {
    fetch(SRV + '/' + topicOut(), { method: 'POST', body: JSON.stringify(o) }).catch(() => {});
  }

  function handle(d) {
    if (!d || !d.t) return;
    if (d.t === 'link') {
      linked = true; set('yv_linked', '1'); $('idle-title').textContent = 'Vinculada con ' + (d.name || 'tu móvil');
      if (!playing) home(); setNet('Conectado', 'ok');
    } else if (d.t === 'bye') {
      stop(); linked = false; set('yv_linked', '0'); ID = newId(); set('yv_id', ID); drawQr(); connect(); home();
    } else if (d.t === 'play') {
      linked = true; set('yv_linked', '1'); start(d);
    } else if (d.t === 'cmd') { command(d); }
  }

  // ---------- Reproducción
  const vid = $('vid'), aud = $('aud');
  let cur = null, playing = false, sep = false, lastSt = 0, hideT = 0, syncT = 0;

  function pickVideo(d) {
    // Calidad según la pantalla (hasta 1080p); si el móvil no mandó lista, el enlace principal
    const want = Math.min(1080, Math.round(Math.max(screen.height, window.innerHeight) * (window.devicePixelRatio || 1)));
    const hs = (d.hs || []).slice().sort((a, b) => a.h - b.h);
    if (d.a && hs.length) {
      const ok = hs.filter((x) => x.h <= Math.max(want, 360));
      return (ok.length ? ok[ok.length - 1] : hs[0]).u;
    }
    return d.v;
  }

  function start(d) {
    stop(true);
    cur = d; playing = true; sep = !!(d.a && d.mode !== 'music');
    show('player');
    $('ttl').textContent = d.title || ''; $('sub').textContent = d.ch || '';
    const music = d.mode === 'music';
    $('cover').classList.toggle('hidden', !music); vid.classList.toggle('hidden', music);
    if (music) $('art').src = d.thumb || '';
    $('spin').classList.remove('hidden'); $('msg').classList.add('hidden');
    const pos = Math.max(0, d.pos || 0);
    if (music) {
      aud.src = d.a; aud.currentTime = pos; vid.removeAttribute('src');
    } else {
      vid.src = pickVideo(d);
      if (sep) { aud.src = d.a; } else { aud.removeAttribute('src'); }
      vid.currentTime = pos; if (sep) aud.currentTime = pos;
    }
    const m = master();
    m.play().catch(() => { showMsg('Pulsa la pantalla para empezar (el navegador pide un toque)'); });
    if (sep) aud.play().catch(() => {});
    clearInterval(syncT); syncT = setInterval(tick, 500);
    wake(); poke();
  }
  const master = () => (cur && cur.mode === 'music') ? aud : vid;

  function stop(silent) {
    if (!silent && cur) report('st');
    clearInterval(syncT);
    [vid, aud].forEach((e) => { try { e.pause(); } catch (x) {} e.removeAttribute('src'); try { e.load(); } catch (x) {} });
    if (!silent) { cur = null; playing = false; home(); }
  }

  function showMsg(t) { const m = $('msg'); m.textContent = t; m.classList.remove('hidden'); }
  function fmt(s) { s = Math.max(0, Math.floor(s || 0)); const h = Math.floor(s / 3600), m = Math.floor(s % 3600 / 60), x = s % 60;
    return (h ? h + ':' + String(m).padStart(2, '0') : m) + ':' + String(x).padStart(2, '0'); }

  function tick() {
    const m = master(); if (!cur) return;
    if (sep && !vid.paused && !aud.paused && Math.abs(aud.currentTime - vid.currentTime) > 0.35) aud.currentTime = vid.currentTime;
    const dur = m.duration || cur.dur || 0, pos = m.currentTime || 0;
    $('fill').style.width = dur ? Math.min(100, pos / dur * 100) + '%' : '0';
    $('tcur').textContent = fmt(pos); $('tdur').textContent = fmt(dur);
    $('b-play').textContent = m.paused ? '▶' : '❚❚';
    $('player').classList.toggle('paused', m.paused);
    if (!m.paused && Date.now() - lastSt > 60000) report('st');   // cada minuto como mucho (el servicio limita los mensajes)
  }
  function report(t) {
    const m = master(); lastSt = Date.now();
    send({ t: t, id: cur && cur.id, pos: Math.floor(m.currentTime || 0), dur: Math.floor(m.duration || 0), playing: !m.paused });
  }

  // Sincronía vídeo + audio separados
  vid.addEventListener('waiting', () => { $('spin').classList.remove('hidden'); if (sep) aud.pause(); });
  vid.addEventListener('playing', () => { $('spin').classList.add('hidden'); $('msg').classList.add('hidden'); if (sep) { aud.currentTime = vid.currentTime; aud.play().catch(() => {}); } });
  vid.addEventListener('pause', () => { if (sep) aud.pause(); if (cur) report('st'); });
  vid.addEventListener('play', () => { if (sep && aud.paused) aud.play().catch(() => {}); });
  vid.addEventListener('seeking', () => { if (sep) aud.currentTime = vid.currentTime; });
  aud.addEventListener('playing', () => { if (cur && cur.mode === 'music') $('spin').classList.add('hidden'); });
  aud.addEventListener('waiting', () => { if (cur && cur.mode === 'music') $('spin').classList.remove('hidden'); });
  aud.addEventListener('pause', () => { if (cur && cur.mode === 'music') report('st'); });
  function onEnd() { if (cur) { const id = cur.id; send({ t: 'end', id: id }); } }
  vid.addEventListener('ended', () => { if (cur && cur.mode !== 'music') onEnd(); });
  aud.addEventListener('ended', () => { if (cur && cur.mode === 'music') onEnd(); });
  function onErr(e) {
    if (!cur || !(e.target.getAttribute('src'))) return;
    $('spin').classList.add('hidden');
    showMsg('No se pudo reproducir aquí. YouTube a veces rechaza el enlace fuera del móvil; prueba otro vídeo.');
    send({ t: 'err', id: cur.id, m: (e.target.error && e.target.error.code) ? 'media ' + e.target.error.code : 'error' });
  }
  vid.addEventListener('error', onErr); aud.addEventListener('error', onErr);

  // ---------- Mandos: móvil, teclado/mando de la tele, ratón o toque
  function command(d) {
    if (!cur) return;
    const m = master();
    switch (d.c) {
      case 'pause': m.pause(); break;
      case 'play': m.play().catch(() => {}); break;
      case 'toggle': toggle(); break;
      case 'seek': seekBy(+d.v || 0); break;
      case 'seekto': seekTo(+d.v || 0); break;
      case 'vol': vid.volume = aud.volume = Math.max(0, Math.min(1, +d.v)); break;
      case 'stop': stop(); break;
    }
    tick();
  }
  function toggle() { const m = master(); if (m.paused) m.play().catch(() => {}); else m.pause(); }
  function seekTo(s) { const m = master(); m.currentTime = Math.max(0, s); if (sep) aud.currentTime = vid.currentTime; }
  function seekBy(s) { seekTo((master().currentTime || 0) + s); }
  function poke() {
    const ui = $('ui'); ui.classList.remove('off'); clearTimeout(hideT);
    hideT = setTimeout(() => { if (cur && !master().paused) ui.classList.add('off'); }, 3500);
  }
  function fullscreen() {
    const d = document, el = d.documentElement;
    if (d.fullscreenElement) d.exitFullscreen(); else if (el.requestFullscreen) el.requestFullscreen().catch(() => {});
  }
  document.addEventListener('keydown', (e) => {
    if (!cur) return;
    poke();
    const k = e.key;
    if (k === ' ' || k === 'Enter' || k === 'MediaPlayPause' || k === 'k') { e.preventDefault(); toggle(); }
    else if (k === 'ArrowRight' || k === 'MediaTrackNext' || k === 'l') seekBy(10);
    else if (k === 'ArrowLeft' || k === 'MediaTrackPrevious' || k === 'j') seekBy(-10);
    else if (k === 'ArrowUp') vid.volume = aud.volume = Math.min(1, master().volume + 0.1);
    else if (k === 'ArrowDown') vid.volume = aud.volume = Math.max(0, master().volume - 0.1);
    else if (k === 'f') fullscreen();
    else if (k === 'Escape' || k === 'Backspace' || k === 'MediaStop' || k === 'XF86Back' || e.keyCode === 461 || e.keyCode === 10009) stop();
    else return;
    tick();
  });
  $('player').addEventListener('mousemove', poke);
  $('player').addEventListener('touchstart', poke, { passive: true });
  $('player').addEventListener('click', (e) => {
    if (e.target.closest('button') || e.target.closest('.bar')) return;
    if (!$('ui').classList.contains('off') || master().paused) toggle(); poke(); tick();
  });
  $('b-play').onclick = () => { toggle(); tick(); };
  $('b-back').onclick = () => { seekBy(-10); poke(); };
  $('b-fwd').onclick = () => { seekBy(10); poke(); };
  $('b-fs').onclick = fullscreen;
  $('bar').addEventListener('click', (e) => {
    const r = $('bar').getBoundingClientRect(), dur = master().duration || 0;
    if (dur) seekTo((e.clientX - r.left) / r.width * dur);
  });

  // ---------- Vincular / desvincular
  function reset(e) {
    if (e) e.preventDefault();
    stop(); linked = false; set('yv_linked', '0'); ID = newId(); set('yv_id', ID); drawQr(); connect(); home();
  }
  $('reset').onclick = reset;
  $('unlink').onclick = reset;

  async function wake() { try { if (navigator.wakeLock) await navigator.wakeLock.request('screen'); } catch (e) {} }
  document.addEventListener('visibilitychange', () => { if (!document.hidden && cur) wake(); });

  drawQr(); home(); connect();
  setInterval(() => { if (cur) tick(); }, 1000);
})();
