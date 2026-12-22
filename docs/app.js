/* yotuve · pantalla web. Este archivo: enlace con el móvil (puente), peticiones al móvil y reproductor.
   La interfaz (inicio, búsqueda, música…) está en ui.js. El móvil hace el trabajo y guarda los datos;
   aquí solo se pide y se muestra. */
(function () {
  'use strict';
  const $ = (id) => document.getElementById(id);
  // El puente no se puede cambiar desde la dirección de la página: un enlace trampa se llevaría el código vinculado
  const SRV = (window.YOTUVE_SRV || 'https://yotuve.canetloroig.info').replace(/\/+$/, '');
  const LS = (() => { try { return window.localStorage; } catch (e) { return null; } })();
  const get = (k) => { try { return LS && LS.getItem(k); } catch (e) { return null; } };
  const set = (k, v) => { try { LS && LS.setItem(k, v); } catch (e) {} };

  const YV = window.YV = { phone: null, cur: null, online: false, kind: 'desktop', on: {} };
  const emit = (n, a) => { try { YV.on[n] && YV.on[n](a); } catch (e) { console.error(e); } };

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
  const KIND = YV.kind = kind();
  document.body.classList.remove('kind-desktop'); document.body.classList.add('kind-' + KIND);

  // ---------- Código de vinculación (persistente en este navegador)
  const ALPHA = 'abcdefghjkmnpqrstuvwxyz23456789';
  function newId() {
    const a = new Uint32Array(12); (window.crypto || window.msCrypto).getRandomValues(a);
    return Array.from(a, (n) => ALPHA[n % ALPHA.length]).join('');
  }
  let ID = get('yv_id');
  if (!ID || !/^[a-z0-9]{12}$/.test(ID)) { ID = newId(); set('yv_id', ID); }
  let linked = get('yv_linked') === '1';

  function drawQr() {
    $('code').textContent = ID.replace(/(.{4})/g, '$1-').replace(/-$/, '');
    const qr = qrcode(0, 'M'); qr.addData(JSON.stringify({ y: 1, t: ID, s: SRV })); qr.make();
    const n = qr.getModuleCount(), px = 8, c = $('qr');
    c.width = c.height = n * px;
    const g = c.getContext('2d'); g.fillStyle = '#fff'; g.fillRect(0, 0, c.width, c.height); g.fillStyle = '#000';
    for (let r = 0; r < n; r++) for (let k = 0; k < n; k++) if (qr.isDark(r, k)) g.fillRect(k * px, r * px, px, px);
  }

  function show(which) {   // 'pair' (QR) o 'app' (la interfaz)
    $('pair').classList.toggle('hidden', which !== 'pair');
    $('shell').classList.toggle('hidden', which !== 'app');
    document.body.classList.toggle('in-app', which === 'app');
    if (which === 'pair') { stopPlayback(true); $('player').classList.add('hidden'); }
  }
  function setNet(text, cls) { const e = $('net'); e.textContent = text; e.className = 'status ' + (cls || ''); }
  function home() { show(linked ? 'app' : 'pair'); if (linked) emit('home'); }
  YV.linked = () => linked;

  // ---------- Enlace con el móvil
  let es = null, esT = 0, esWait = 2000;
  let parts = {};
  function connect() {
    if (es) es.close();
    clearTimeout(esT); parts = {};   // los mensajes a medias de la conexión anterior ya no se completarán
    es = new EventSource(SRV + '/' + ID + 'a/sse');
    es.onopen = () => { esWait = 2000; setNet(linked ? 'Conectado' : 'Esperando al móvil…', linked ? 'ok' : ''); send({ t: 'hello', kind: KIND, w: screen.width, h: screen.height, playing: YV.cur ? YV.cur.id : null }); emit('conn', true); };
    es.onerror = () => { setNet('Sin conexión con el puente; reintentando…', 'bad'); emit('conn', false);
      // Si el puente contesta con un error, el navegador se rinde: se vuelve a intentar desde aquí
      if (es.readyState === 2) { clearTimeout(esT); esT = setTimeout(connect, esWait); esWait = Math.min(esWait * 2, 60000); } };
    es.onmessage = (ev) => {
      let m; try { m = JSON.parse(ev.data); } catch (e) { return; }
      if (m.event && m.event !== 'message') return;
      let d; try { d = JSON.parse(m.message); } catch (e) { return; }
      if (d && d.p) handlePart(d); else handle(d);
    };
  }
  function handlePart(d) {
    if (!(d.n > 0 && d.n <= 200 && d.i >= 0 && d.i < d.n) || typeof d.d !== 'string') return;
    const ks = Object.keys(parts); if (!parts[d.p] && ks.length >= 30) delete parts[ks[0]];   // no acumular mensajes incompletos
    const e = parts[d.p] || (parts[d.p] = { n: d.n, got: 0, a: [] });
    if (e.a[d.i] === undefined) { e.a[d.i] = d.d; e.got++; }
    if (e.got >= e.n) { delete parts[d.p]; try { handle(JSON.parse(e.a.join(''))); } catch (x) {} }
  }
  function send(o) {
    return fetch(SRV + '/' + ID + 'b', { method: 'POST', body: JSON.stringify(o) }).catch(() => {});
  }
  YV.send = send;

  // ---------- Peticiones al móvil (rpc)
  let seq = 0; const pend = {};
  YV.rpc = function (m, a, timeout) {
    return new Promise((resolve, reject) => {
      const i = ++seq;
      const to = setTimeout(() => { delete pend[i]; setOnline(false); reject(new Error('El móvil no responde')); }, timeout || 30000);
      pend[i] = { ok: (d) => { clearTimeout(to); resolve(d); }, ko: (e) => { clearTimeout(to); reject(new Error(e)); } };
      send({ t: 'rpc', i: i, m: m, a: a || {} });
    });
  };
  function setOnline(v) { if (YV.online !== v) { YV.online = v; emit('online', v); } }

  function handle(d) {
    if (!d || !d.t) return;
    if (d.t === 'res') {
      setOnline(true);
      const p = pend[d.i]; if (!p) return; delete pend[d.i];
      if (d.ok) p.ok(d.d); else p.ko(d.e || 'error');
    } else if (d.t === 'link') {
      const was = linked; linked = true; set('yv_linked', '1'); YV.phone = d.name || 'tu móvil'; setOnline(true);
      setNet('Conectado', 'ok'); if (!was || $('shell').classList.contains('hidden')) home();
    } else if (d.t === 'bye') {
      unlinkLocal();
    } else if (d.t === 'play') {
      if (!linked) { linked = true; set('yv_linked', '1'); home(); }
      setOnline(true); start(d);
    } else if (d.t === 'cmd') { command(d); }
  }
  function unlinkLocal() {
    stopPlayback(true); linked = false; set('yv_linked', '0'); ID = newId(); set('yv_id', ID); drawQr(); connect(); home();
  }
  YV.unlink = function () { byes.push({ id: ID, ts: Date.now() }); saveByes(); flushByes(); unlinkLocal(); };

  // Despedidas pendientes: si el móvil no estaba escuchando al desvincular, se repite el aviso hasta que lo reciba.
  // El puente contesta cuántos escuchaban («escuchando»); se deja de insistir a los 7 días.
  let byes = []; try { byes = JSON.parse(get('yv_byes') || '[]').filter((b) => b && /^[a-z0-9]{12}$/.test(b.id)); } catch (e) { byes = []; }
  const saveByes = () => set('yv_byes', JSON.stringify(byes));
  function flushByes() {
    byes = byes.filter((b) => Date.now() - b.ts < 7 * 864e5).slice(-10); saveByes();
    byes.slice().forEach((b) => {
      fetch(SRV + '/' + b.id + 'b', { method: 'POST', body: '{"t":"bye"}' }).then((r) => r.json())
        .then((r) => { if (r.escuchando > 0) { byes = byes.filter((x) => x.id !== b.id); saveByes(); } }).catch(() => {});
    });
  }
  setInterval(() => { if (byes.length) flushByes(); }, 15000);
  if (byes.length) flushByes();

  // ---------- Reproducción
  const vid = $('vid'), aud = $('aud'), player = $('player');
  let sep = false, lastSt = 0, hideT = 0, syncT = 0, lock = null;
  const isMusic = () => !!(YV.cur && YV.cur.mode === 'music');
  const master = () => isMusic() ? aud : vid;
  YV.master = master;

  function pickVideo(d) {
    const want = Math.min(1080, Math.round(Math.max(screen.height, window.innerHeight) * (window.devicePixelRatio || 1)));
    const hs = (d.hs || []).slice().sort((a, b) => a.h - b.h);
    if (d.a && hs.length) {
      const ok = hs.filter((x) => x.h <= Math.max(want, 360));
      return (ok.length ? ok[ok.length - 1] : hs[0]).u;
    }
    return d.v;
  }

  function start(d) {
    stopPlayback(true);
    YV.cur = d; sep = !!(d.a && d.mode !== 'music');
    const music = d.mode === 'music';
    $('ttl').textContent = d.title || ''; $('sub').textContent = d.ch || '';
    $('spin').classList.remove('hidden'); $('msg').classList.add('hidden'); $('next').classList.add('hidden');
    player.classList.toggle('hidden', music); vid.classList.toggle('hidden', music);
    const pos = Math.max(0, d.pos || 0);
    if (music) { aud.src = d.a; aud.currentTime = pos; }
    else {
      vid.src = pickVideo(d); if (sep) aud.src = d.a;
      vid.currentTime = pos; if (sep) aud.currentTime = pos;
    }
    master().play().catch(() => { showMsg('Pulsa la pantalla para empezar (el navegador pide un toque)'); });
    if (sep) aud.play().catch(() => {});
    clearInterval(syncT); syncT = setInterval(tick, 500);
    wake(); poke();
    emit('play', d);
  }

  function stopPlayback(silent) {
    if (!silent && YV.cur) report('st');
    clearInterval(syncT);
    [vid, aud].forEach((e) => { try { e.pause(); } catch (x) {} e.removeAttribute('src'); try { e.load(); } catch (x) {} });
    const had = YV.cur; YV.cur = null;
    if (lock) { lock.release().catch(() => {}); lock = null; }   // sin nada sonando, la pantalla puede apagarse
    player.classList.add('hidden');
    if (!silent && had) emit('stop', had);
  }
  YV.stop = () => stopPlayback(false);

  function showMsg(t) { const m = $('msg'); m.textContent = t; m.classList.remove('hidden'); }
  function fmt(s) { s = Math.max(0, Math.floor(s || 0)); const h = Math.floor(s / 3600), m = Math.floor(s % 3600 / 60), x = s % 60;
    return (h ? h + ':' + String(m).padStart(2, '0') : m) + ':' + String(x).padStart(2, '0'); }
  YV.fmt = fmt;

  function tick() {
    const cur = YV.cur; if (!cur) return;
    const m = master();
    if (sep && !vid.paused && !aud.paused && Math.abs(aud.currentTime - vid.currentTime) > 0.35) aud.currentTime = vid.currentTime;
    const dur = m.duration || cur.dur || 0, pos = m.currentTime || 0;
    YV.pos = pos; YV.dur = dur; YV.paused = m.paused;
    $('fill').style.width = dur ? Math.min(100, pos / dur * 100) + '%' : '0';
    $('tcur').textContent = fmt(pos); $('tdur').textContent = fmt(dur);
    YVicon.set($('b-play'), m.paused ? 'play' : 'pause');
    player.classList.toggle('paused', m.paused);
    emit('tick', { pos: pos, dur: dur, paused: m.paused });
    if (!m.paused && Date.now() - lastSt > 60000) report('st');   // como mucho cada minuto
  }
  function report(t) {
    const m = master(); lastSt = Date.now();
    send({ t: t, id: YV.cur && YV.cur.id, pos: Math.floor(m.currentTime || 0), dur: Math.floor(m.duration || 0), playing: !m.paused });
  }

  vid.addEventListener('waiting', () => { $('spin').classList.remove('hidden'); if (sep) aud.pause(); });
  vid.addEventListener('playing', () => { $('spin').classList.add('hidden'); $('msg').classList.add('hidden'); if (sep) { aud.currentTime = vid.currentTime; aud.play().catch(() => {}); } });
  vid.addEventListener('pause', () => { if (sep) aud.pause(); if (YV.cur) report('st'); });
  vid.addEventListener('play', () => { if (sep && aud.paused) aud.play().catch(() => {}); });
  vid.addEventListener('seeking', () => { if (sep) aud.currentTime = vid.currentTime; });
  aud.addEventListener('pause', () => { if (isMusic()) report('st'); });
  function onEnd() { const c = YV.cur; if (c) { send({ t: 'end', id: c.id }); emit('ended', c); } }
  vid.addEventListener('ended', () => { if (YV.cur && !isMusic()) onEnd(); });
  aud.addEventListener('ended', () => { if (isMusic()) onEnd(); });
  function onErr(e) {
    if (!YV.cur || !e.target.getAttribute('src')) return;
    $('spin').classList.add('hidden');
    showMsg('No se pudo reproducir aquí. YouTube a veces rechaza el enlace fuera del móvil; prueba otro vídeo.');
    send({ t: 'err', id: YV.cur.id, m: (e.target.error && e.target.error.code) ? 'media ' + e.target.error.code : 'error' });
    emit('error', YV.cur);
  }
  vid.addEventListener('error', onErr); aud.addEventListener('error', onErr);

  // ---------- Mandos
  function command(d) {
    if (!YV.cur) return;
    const m = master();
    switch (d.c) {
      case 'pause': m.pause(); break;
      case 'play': m.play().catch(() => {}); break;
      case 'toggle': YV.toggle(); break;
      case 'seek': YV.seekBy(+d.v || 0); break;
      case 'seekto': YV.seekTo(+d.v || 0); break;
      case 'vol': vid.volume = aud.volume = Math.max(0, Math.min(1, +d.v)); break;
      case 'stop': stopPlayback(false); break;
    }
    tick();
  }
  YV.toggle = () => { const m = master(); if (m.paused) m.play().catch(() => {}); else m.pause(); tick(); };
  YV.seekTo = (s) => { const m = master(); m.currentTime = Math.max(0, s); if (sep) aud.currentTime = vid.currentTime; };
  YV.seekBy = (s) => YV.seekTo((master().currentTime || 0) + s);
  function poke() {
    const ui = $('ui'); ui.classList.remove('off'); clearTimeout(hideT);
    hideT = setTimeout(() => { if (YV.cur && !master().paused) ui.classList.add('off'); }, 3500);
  }
  YV.poke = poke;
  YV.fullscreen = function () {
    const d = document, el = d.documentElement;
    if (d.fullscreenElement) d.exitFullscreen(); else if (el.requestFullscreen) el.requestFullscreen().catch(() => {});
  };
  async function wake() {
    try {
      if (!navigator.wakeLock || (lock && !lock.released)) return;
      const l = await navigator.wakeLock.request('screen');
      if (YV.cur && !lock) lock = l; else if (l !== lock) l.release().catch(() => {});
    } catch (e) {}
  }
  document.addEventListener('visibilitychange', () => { if (!document.hidden && YV.cur) wake(); });

  player.addEventListener('mousemove', poke);
  player.addEventListener('touchstart', poke, { passive: true });
  player.addEventListener('click', (e) => {
    if (e.target.closest('button') || e.target.closest('.bar')) return;
    if (player.classList.contains('mode-mini')) { emit('openplayer'); return; }
    if (!$('ui').classList.contains('off') || master().paused) YV.toggle(); poke();
  });
  $('b-play').onclick = YV.toggle;
  $('b-back').onclick = () => { YV.seekBy(-10); poke(); };
  $('b-fwd').onclick = () => { YV.seekBy(10); poke(); };
  $('b-fs').onclick = () => emit('fs');
  $('b-x').onclick = () => YV.stop();
  $('bar').addEventListener('click', (e) => {
    const r = $('bar').getBoundingClientRect(), dur = master().duration || 0;
    if (dur) YV.seekTo((e.clientX - r.left) / r.width * dur);
  });
  $('reset').onclick = (e) => { e.preventDefault(); YV.unlink(); };

  YV.srv = SRV;
  drawQr(); home(); connect();
})();
