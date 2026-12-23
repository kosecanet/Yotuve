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
  let es = null, esT = 0, esWait = 2000, lastEv = Date.now();
  // El puente da señales cada 20 s: si calla, la conexión está muerta (portátil suspendido, cambio de red…)
  setInterval(() => { if (Date.now() - lastEv > 55000) { lastEv = Date.now(); connect(); } }, 5000);
  let parts = {};
  function connect() {
    if (es) es.close();
    clearTimeout(esT); parts = {};   // los mensajes a medias de la conexión anterior ya no se completarán
    es = new EventSource(SRV + '/' + ID + 'a/sse');
    es.onopen = (ev) => { if (ev instanceof MessageEvent) return;   // el puente también manda un mensaje llamado «open»
      lastEv = Date.now(); esWait = 2000; setNet(linked ? 'Conectado' : 'Esperando al móvil…', linked ? 'ok' : ''); send({ t: 'hello', kind: KIND, w: screen.width, h: screen.height, playing: YV.cur ? YV.cur.id : null }); emit('conn', true); };
    es.onerror = () => { setNet('Sin conexión con el puente; reintentando…', 'bad'); emit('conn', false);
      // Si el puente contesta con un error, el navegador se rinde: se vuelve a intentar desde aquí
      if (es.readyState === 2) { clearTimeout(esT); esT = setTimeout(connect, esWait); esWait = Math.min(esWait * 2, 60000); } };
    es.addEventListener('keepalive', () => { lastEv = Date.now(); });
    es.onmessage = (ev) => {
      lastEv = Date.now();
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
  // El móvil acusa recibo de cada petición. Si no llega (estaba dormido o cambiando de red), se repite con el mismo
  // número hasta que la recoja; él no la hace dos veces. «acks» = esta versión de la app acusa recibo.
  let seq = 0, acks = get('yv_acks') === '1'; const pend = {};
  const SID = newId();   // distingue esta carga de la página de las anteriores
  function push(p) {
    p.sent = Date.now();
    fetch(SRV + '/' + ID + 'b', { method: 'POST', body: p.body }).then((r) => r.json()).then((r) => {
      p.lost = r.escuchando === 0;   // nadie escuchaba: el móvil no está conectado
      if (p.lost && !p.ack && Date.now() - p.t0 > 5000) setOnline(false);
    }).catch(() => { p.lost = true; });
  }
  setInterval(() => {
    const now = Date.now();
    for (const i in pend) { const p = pend[i]; if (p.ack) continue;
      if (acks && now - p.t0 > 9000) setOnline(false);
      if ((acks || p.lost) && now - p.sent > 3000) push(p); }
  }, 1000);
  const repush = () => { for (const i in pend) { const p = pend[i]; if (!p.ack && (acks || p.lost) && Date.now() - p.sent > 700) push(p); } };
  YV.rpc = function (m, a, timeout, onAck) {
    return new Promise((resolve, reject) => {
      const i = ++seq;
      const p = pend[i] = { t0: Date.now(), body: JSON.stringify({ t: 'rpc', i: i, s: SID, m: m, a: a || {} }), onAck: onAck };
      const to = setTimeout(() => {
        delete pend[i]; if (!p.ack) setOnline(false);
        reject(new Error(p.ack ? 'El móvil está tardando demasiado. Inténtalo otra vez.' : 'El móvil no responde'));
      }, timeout || 30000);
      p.ok = (d) => { clearTimeout(to); resolve(d); }; p.ko = (e) => { clearTimeout(to); reject(new Error(e)); };
      push(p);
    });
  };
  function setOnline(v) { if (YV.online !== v) { YV.online = v; emit('online', v); } }

  function handle(d) {
    if (!d || !d.t) return;
    if (d.t === 'ack') {
      if (d.s !== SID) return;
      if (!acks) { acks = true; set('yv_acks', '1'); }
      setOnline(true); const p = pend[d.i]; if (p && !p.ack) { p.ack = true; if (p.onAck) p.onAck(); }
    } else if (d.t === 'res') {
      if (d.s && d.s !== SID) return;
      setOnline(true);
      const p = pend[d.i]; if (!p) return; delete pend[d.i];
      if (d.ok) p.ok(d.d); else p.ko(d.e || 'error');
    } else if (d.t === 'link') {
      const was = linked; linked = true; set('yv_linked', '1'); YV.phone = d.name || 'tu móvil'; setOnline(true);
      setNet('Conectado', 'ok'); if (!was || $('shell').classList.contains('hidden')) home(); else { repush(); emit('phone'); }
    } else if (d.t === 'music') {
      emit('music');
    } else if (d.t === 'bye') {
      unlinkLocal();
    } else if (d.t === 'play') {
      if (!linked) { linked = true; set('yv_linked', '1'); home(); }
      setOnline(true); start(d);
    } else if (d.t === 'cmd') { command(d);
    } else if (d.t === 'say') { freeTalk(d.say);
    } else if (d.t === 'mix') { mixNow(d); }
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
  const vid = $('vid'), player = $('player');
  // Dos reproductores de sonido: DJ Opus termina una canción en uno mientras la siguiente ya suena en el otro
  let aud = $('aud'); const auds = [aud, aud.cloneNode(false)]; auds[1].removeAttribute('id'); aud.after(auds[1]);
  const other = () => (aud === auds[0] ? auds[1] : auds[0]);
  let sep = false, lastSt = 0, hideT = 0, syncT = 0, lock = null;
  const isMusic = () => !!(YV.cur && YV.cur.mode === 'music');
  const master = () => isMusic() ? aud : vid;
  YV.master = master;

  function pickVideo(d) {
    const max = +(get('yvp_maxq') || 0) || 1080;
    const want = Math.min(max, autoQ, Math.round(Math.max(screen.height, window.innerHeight) * (window.devicePixelRatio || 1)));
    const hs = (d.hs || []).slice().sort((a, b) => a.h - b.h);
    if (d.a && hs.length) {
      const ok = hs.filter((x) => x.h <= Math.max(want, 360));
      const x = ok.length ? ok[ok.length - 1] : hs[0]; curH = x.h; return x.u;
    }
    curH = 0; return d.v;
  }

  // Imagen y sonido vienen de YouTube en dos ficheros. Van juntos así: suenan solo cuando los dos tienen datos; si uno
  // se queda sin ellos, el otro le espera parado; y los desajustes pequeños se corrigen variando un pelo la velocidad
  // del sonido (no se nota). Saltar para alcanzarse, como antes, obligaba a descargar otra vez y encadenaba cortes.
  let want = false, holdT = 0, jumpT = 0, stalls = [], holding = false, curH = 0, autoQ = 1080, startAt = 0;
  const ready = (e) => e.readyState >= 3 || e.ended;
  /** Segundos ya descargados por delante. */
  function ahead(e) {
    const t = e.currentTime, b = e.buffered;
    for (let i = 0; i < b.length; i++) if (b.start(i) <= t + 0.2 && b.end(i) > t) return b.end(i) >= (e.duration || 1e9) - 0.3 ? 1e9 : b.end(i) - t;
    return 0;
  }
  function hold(on) { if (holding !== on) { holding = on; if (on) holdT = Date.now(); } $('spin').classList.toggle('hidden', !on); }
  function sync() {
    if (!YV.cur || !sep) return;
    if (!want) { if (!vid.paused) vid.pause(); if (!aud.paused) aud.pause(); hold(false); return; }
    if (vid.ended) return;
    const drift = aud.currentTime - vid.currentTime;   // > 0: el sonido va por delante
    if (!vid.seeking && !aud.seeking && !aud.ended && Math.abs(drift) > 0.6 && Date.now() - jumpT > 2500) { jumpT = Date.now(); aud.currentTime = vid.currentTime; }
    if (ready(vid) && ready(aud) && !vid.seeking && !aud.seeking) {
      // Tras un corte se junta un colchón antes de seguir: mejor una pausa que muchas seguidas
      if (holding && Date.now() - holdT < 6000 && Math.min(ahead(vid), ahead(aud)) < (vid.currentTime - startAt > 1 ? 2 : 0.6)) return;
      hold(false);
      if (vid.paused) vid.play().catch(needTap);
      if (aud.paused && !aud.ended) aud.play().catch(needTap);
      aud.playbackRate = Math.abs(drift) < 0.04 ? 1 : Math.max(0.94, Math.min(1.06, 1 - drift * 0.25));
    } else {
      if (!holding) { if (vid.currentTime > 1 && !vid.seeking && Date.now() - seekT > 4000) stalled(); }
      hold(true); if (!vid.paused) vid.pause(); if (!aud.paused) aud.pause();
      if (Date.now() - holdT > 7000 && Date.now() - seekT > 7000) { holdT = Date.now(); lower(); }
    }
  }
  let seekT = 0;
  /** Un corte por falta de datos: con dos en un minuto, se baja un escalón de calidad (y se recuerda en esta visita). */
  function stalled() { const now = Date.now(); stalls = stalls.filter((t) => now - t < 60000); stalls.push(now); if (stalls.length >= 2) lower(); }
  function lower() {
    const d = YV.cur, hs = ((d && d.hs) || []).map((x) => x.h).filter((x) => x < curH).sort((a, b) => b - a);
    if (!hs.length || d.failed || vid.error || vid.readyState === 0) return;   // sin un solo dato no es lentitud: es que no hay enlace
    autoQ = hs[0]; stalls = [];
    const pos = vid.currentTime; vid.src = pickVideo(d); vid.currentTime = pos; seekT = Date.now();
    emit('quality', curH);
  }
  function needTap() { if (YV.cur) { want = false; showMsg('Pulsa la pantalla para empezar (el navegador pide un toque)'); hold(false); } }
  setInterval(sync, 200);

  function start(d) {
    stopPlayback(true);
    want = true; stalls = []; seekT = jumpT = Date.now(); holding = false;
    YV.cur = d; sep = !!(d.a && d.mode !== 'music');
    if (YV.clock && YV.clock.id === d.id && !YV.clock.msg) YV.clock.msg = Date.now();
    const music = d.mode === 'music';
    $('ttl').textContent = d.title || ''; $('sub').textContent = d.ch || '';
    $('spin').classList.remove('hidden'); $('msg').classList.add('hidden'); $('next').classList.add('hidden');
    player.classList.toggle('hidden', music); vid.classList.toggle('hidden', music);
    const pos = startAt = Math.max(0, d.pos || 0);
    if (music) { aud.src = d.a; aud.currentTime = pos; }
    else {
      vid.src = pickVideo(d); if (sep) aud.src = d.a;
      vid.currentTime = pos; if (sep) aud.currentTime = pos;
    }
    if (sep) sync(); else master().play().catch(needTap);
    clearInterval(syncT); syncT = setInterval(tick, 500);
    wake(); poke();
    emit('play', d);
  }

  function stopPlayback(silent) {
    if (!silent && YV.cur) report('st');
    djReset(); clearInterval(syncT); want = false; aud.playbackRate = 1; $('spin').classList.add('hidden');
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
    const dur = m.duration || cur.dur || 0, pos = m.currentTime || 0;
    YV.pos = pos; YV.dur = dur; const paused = sep ? !want : m.paused; YV.paused = paused;
    $('fill').style.width = dur ? Math.min(100, pos / dur * 100) + '%' : '0';
    $('tcur').textContent = fmt(pos); $('tdur').textContent = fmt(dur);
    YVicon.set($('b-play'), paused ? 'play' : 'pause');
    player.classList.toggle('paused', paused);
    if (pos > startAt + 8) delete tries[cur.id];   // se ve bien: los fallos anteriores no cuentan
    emit('tick', { pos: pos, dur: dur, paused: paused });
    if (!m.paused && Date.now() - lastSt > 60000) report('st');   // como mucho cada minuto
  }
  function report(t) {
    const m = master(); lastSt = Date.now();
    send({ t: t, id: YV.cur && YV.cur.id, pos: Math.floor(m.currentTime || 0), dur: Math.floor(m.duration || 0), playing: sep ? want : !m.paused });
  }

  vid.addEventListener('waiting', () => { if (sep) sync(); else $('spin').classList.remove('hidden'); });
  vid.addEventListener('canplay', sync); auds.forEach((a) => { a.addEventListener('waiting', sync); a.addEventListener('canplay', sync); });
  YV.loads = [];
  // Medidor: cuánto ha tardado el último vídeo en verse (sale en Ajustes)
  vid.addEventListener('playing', () => {
    const k = YV.clock; if (!k || !YV.cur || k.id !== YV.cur.id) return; YV.clock = null;
    const s = (ms) => (ms / 1000).toFixed(1).replace('.', ',') + ' s', now = Date.now();
    setTimeout(() => {
      const at = (x) => x ? s(x - k.t0) : '?';
      YV.loads.push(new Date(k.t0).toTimeString().slice(0, 8) + ' ' + k.id + ' el móvil lo recoge a los ' + at(k.ack) + ', enlaces a los ' + at(k.msg) + ', imagen a los ' + at(now) + ' (' + (curH || '?') + 'p)' + (tries[k.id] ? ', reintentos ' + tries[k.id] : '') + (k.how ? ' · ' + k.how : ''));
      if (YV.loads.length > 12) YV.loads.shift();
      YV.last = 'imagen a los ' + s(now - k.t0) + (k.how ? ' · ' + k.how : ''); }, 1500);
  });
  vid.addEventListener('playing', () => { $('spin').classList.add('hidden'); $('msg').classList.add('hidden'); });
  vid.addEventListener('pause', () => { if (YV.cur && !sep) report('st'); });
  auds.forEach((a) => a.addEventListener('pause', () => { if (a === aud && isMusic()) report('st'); }));
  function onEnd() { const c = YV.cur; if (c) { ended(c, false); emit('ended', c); } }
  vid.addEventListener('ended', () => { if (YV.cur && !isMusic()) onEnd(); });
  auds.forEach((a) => a.addEventListener('ended', () => { if (a !== aud || !isMusic()) return; if (mix && !mix.swapped) swap(); else onEnd(); }));
  // YouTube rechaza a veces un enlace: se piden otros al móvil (dos veces, de dos maneras) antes de rendirse
  const tries = {};
  function onErr(e) {
    const c = YV.cur, el = e.target; if (el !== vid && el !== aud) { if (nx) nx = null; return; } if (!c || c.failed || !el.getAttribute('src')) return;
    c.failed = true;   // imagen y sonido fallan a la vez: se atiende una sola vez
    const pos = Math.max(vid.currentTime || 0, startAt), why = detail(el, c);
    if (isMusic()) { ended(c, true, why); emit('error', c); return; }
    want = false; try { vid.pause(); aud.pause(); } catch (x) {}
    const n = tries[c.id] = (tries[c.id] || 0) + 1;
    if (n > 2) { giveUp(c, why); return; }
    showMsg('YouTube ha rechazado el enlace. Pido otro al móvil…'); $('spin').classList.add('hidden');
    YV.rpc('play', { id: c.id, t: c.title || '', c: c.ch || '', pos: Math.floor(pos), retry: n }, 90000)
      .catch((x) => { if (YV.cur === c) giveUp(c, why + ' · ' + x.message); });
  }
  function giveUp(c, why) {
    delete tries[c.id]; $('spin').classList.add('hidden');
    showMsg('YouTube no deja ver este vídeo aquí. Lo más habitual es que el móvil y esta pantalla estén en conexiones distintas (por ejemplo, el móvil con datos): prueba con los dos en el mismo wifi.');
    const m = $('msg'), a = document.createElement('a'), d = document.createElement('div');
    a.href = 'https://www.youtube.com/watch?v=' + encodeURIComponent(c.id); a.target = '_blank'; a.rel = 'noopener'; a.textContent = 'Abrir en YouTube'; a.className = 'btn';
    a.onclick = (x) => x.stopPropagation(); d.className = 'cm'; d.textContent = 'Detalle: ' + why; m.append(a, d);
    ended(c, true, why); emit('error', c);
  }
  /** Datos del fallo sin nada privado: código, formato, tipo de enlace y si va por IPv4 o IPv6. */
  function detail(el, c) {
    let q = new URLSearchParams(); try { q = new URL(el.src).searchParams; } catch (x) {}
    return [el === vid ? 'imagen' : 'sonido', 'código ' + ((el.error && el.error.code) || '?'), 'formato ' + (q.get('itag') || '?'), q.get('c') || '?',
      /:/.test(q.get('ip') || '') ? 'IPv6' : 'IPv4', el.error && el.error.message ? el.error.message.slice(0, 80) : ''].filter(Boolean).join(' · ');
  }
  /** Fin o fallo de lo que sonaba. Se insiste hasta que el móvil lo recoge; si es una versión antigua de la app, como antes. */
  function ended(c, err, why) {
    const old = () => send({ t: err ? 'err' : 'end', id: c.id, m: why || '' });
    if (!acks) { old(); return; }
    YV.rpc('ended', { id: c.id, err: !!err }, 120000).catch((e) => { if (/desconocido/.test(e.message)) old(); });
  }
  vid.addEventListener('error', onErr); auds.forEach((a) => a.addEventListener('error', onErr));

  // ---------- Mandos
  function command(d) {
    if (!YV.cur) return;
    const m = master();
    switch (d.c) {
      case 'pause': setPlay(false); break;
      case 'play': setPlay(true); break;
      case 'toggle': YV.toggle(); break;
      case 'seek': YV.seekBy(+d.v || 0); break;
      case 'seekto': YV.seekTo(+d.v || 0); break;
      case 'vol': YV.setVol(+d.v || 0); break;
      case 'stop': stopPlayback(false); break;
    }
    tick();
  }
  function setPlay(on) {
    const c = YV.cur;
    if (c && c.failed) { if (on && !isMusic() && !tries[c.id]) { c.failed = false; onErr({ target: vid }); } return; }   // tras un fallo: volver a intentarlo
    if (sep) { want = on; $('msg').classList.add('hidden'); sync(); report('st'); return; }
    const m = master(); if (on) m.play().catch(() => {}); else m.pause();
  }
  // Volumen de esta pantalla (se recuerda). El oído no es lineal: al cuadrado, la mitad del mando suena a la mitad.
  let vol = parseFloat(get('yvp_vol')); if (!(vol >= 0 && vol <= 1)) vol = 1;
  let muted = get('yvp_mute') === '1';
  let gain = 1, gainOut = 0;   // los mueve DJ Opus: el de la que suena y el de la que se va
  function levels() { aud.volume = Math.max(0, Math.min(1, vol * vol * gain)); other().volume = Math.max(0, Math.min(1, vol * vol * gainOut)); }
  function applyVol() { vid.volume = vol * vol; levels(); vid.muted = muted; auds.forEach((a) => { a.muted = muted; }); emit('vol', { v: muted ? 0 : vol }); }
  YV.setVol = (v) => { vol = Math.max(0, Math.min(1, v)); muted = false; set('yvp_vol', String(vol)); set('yvp_mute', '0'); applyVol(); };
  YV.mute = () => { muted = !muted; if (!muted && vol < 0.05) { vol = 0.5; set('yvp_vol', '0.5'); } set('yvp_mute', muted ? '1' : '0'); applyVol(); };
  YV.vol = () => (muted ? 0 : vol);
  // En iPhone y iPad el volumen solo se cambia con los botones: ahí no se enseña el mando
  YV.canVol = (() => { const a = document.createElement('audio'); a.volume = 0.5; return a.volume === 0.5; })();
  applyVol();

  // ---------- DJ Opus: cruza las canciones y habla con la voz del navegador. Lo que dice lo escribe el móvil
  const DUCK = 0.24, dj = YV.dj = { on: false };
  let nx = null, asked = null, mix = null, talk = null, djT = Date.now();
  const synth = window.speechSynthesis || null; if (synth) { try { synth.getVoices(); } catch (e) {} }   // algunas se cargan tarde
  const estimate = (t) => t.length / 14.5 + 0.4;
  function esVoice() {
    let l = []; try { l = synth ? synth.getVoices().filter((v) => /^es/i.test(v.lang)) : []; } catch (e) {}
    const p = (v) => (/^es[-_]ES/i.test(v.lang) ? 4 : 0) + (/natural|neural|online|premium|enhanced/i.test(v.name) ? 3 : 0) + (/google/i.test(v.name) ? 1 : 0);
    return l.sort((a, b) => p(b) - p(a))[0] || null;
  }
  /** Dice un texto. Sin voz en español, solo lo enseña. «voz»: se está oyendo, hay que bajar la música. */
  function speak(text) {
    const v = esVoice(), k = { voz: !!v, on: true, end: 0 };
    const stop = () => { if (!k.on) return; k.on = false; k.voz = false; clearTimeout(k.end); if (talk === k) { talk = null; emit('say', ''); } };
    k.stop = () => { if (v) try { synth.cancel(); } catch (e) {} stop(); };
    k.end = setTimeout(stop, estimate(text) * (v ? 2200 : 1000) + 1500);   // por si el navegador no avisa de que ha acabado
    if (v) {
      try { synth.cancel(); synth.resume(); } catch (e) {}
      // Por frases: hay navegadores que cortan los textos largos a los 15 segundos
      const parts = text.match(/[^.!?]+[.!?]*\s*/g) || [text];
      parts.forEach((p, i) => { const u = new SpeechSynthesisUtterance(p); u.voice = v; u.lang = v.lang; u.rate = 1.04; u.volume = muted ? 0 : Math.min(1, 0.35 + vol * 0.65);
        if (i === parts.length - 1) u.onend = stop; u.onerror = (e) => { if (e.error !== 'interrupted') stop(); }; synth.speak(u); });
    }
    if (talk) talk.stop(); talk = k; emit('say', text); return k;
  }
  /** El saludo: por encima de lo que suene. */
  function freeTalk(text) { if (typeof text === 'string' && text) speak(text.slice(0, 600)); }
  function djReset() {
    if (mix) { if (talk) talk.stop(); mix = null; }
    nx = null; asked = null; gain = 1; gainOut = 0;
    const o = other(); if (o.getAttribute('src')) { try { o.pause(); } catch (e) {} o.removeAttribute('src'); try { o.load(); } catch (e) {} }
    levels();
  }
  function prime(d, cur) { nx = d; nx.cur = cur; const o = other(); o.src = d.a; o.preload = 'auto'; try { o.load(); } catch (e) {} }
  function begin() {
    const t = nx.say && esVoice() ? estimate(nx.say) : 0;
    mix = { d: nx, say: nx.say, over: t ? 0.5 + Math.max(1.2, Math.min(9, t - 5.5)) : 0, len: t ? 4.5 : 6.5, t: 0, swapped: false, from: 1 }; nx = null;
  }
  function mixNow(d) {
    if (!d.a || !d.id) return;
    if (!isMusic() || !YV.canVol || aud.paused) { start(Object.assign({}, d, { t: 'play', mode: 'music', pos: 0 })); if (d.say) speak(d.say); YV.rpc('dj.went', { id: d.id, n: d.n }, 20000).catch(() => {}); return; }
    if (mix) djReset(); dj.on = true; prime(d, YV.cur); const mine = nx, t0 = Date.now();
    const go = () => { if (nx !== mine || mix) return; if (other().readyState >= 2 || Date.now() - t0 > 5000) begin(); else setTimeout(go, 150); }; go();
  }
  /** La siguiente pasa a ser «la que suena»; la anterior sigue en el otro reproductor, bajando. */
  function swap() {
    const d = mix.d, old = aud; mix.swapped = true; mix.t = 0; mix.from = gain; gainOut = gain; gain = 0;
    aud = other(); try { aud.currentTime = 0; } catch (e) {} levels(); aud.play().catch(() => { if (aud.error) return; needTap(); });
    if (old.ended) gainOut = 0;
    startAt = 0; asked = null; YV.cur = { t: 'play', mode: 'music', id: d.id, title: d.title, ch: d.ch, a: d.a, thumb: d.thumb, pos: 0 };
    YV.rpc('dj.went', { id: d.id, n: d.n }, 60000).catch(() => {});
    emit('play', YV.cur); tick();
  }
  setInterval(() => {
    const now = Date.now(), dt = Math.min(0.5, (now - djT) / 1000); djT = now;
    const c = YV.cur, o = other();
    if (!c || !isMusic()) return;
    if (mix) {
      if (aud.paused && !aud.ended && aud.readyState >= 3) {   // en pausa: todo espera
        if (mix.swapped && !o.paused) o.pause(); if (talk && talk.voz && !mix.held) { mix.held = true; try { synth.pause(); } catch (e) {} } return;
      }
      if (mix.held) { mix.held = false; try { synth.resume(); } catch (e) {} }
      mix.t += dt; const voz = !!(talk && talk.voz);
      if (!mix.swapped) {
        if (mix.over) { gain = Math.max(DUCK * 1.3, gain - dt / 0.5 * 0.7); if (mix.t >= 0.5 && !mix.spoke) { mix.spoke = true; speak(mix.say); } }
        if (mix.t >= mix.over) swap();
      } else {
        const x = mix.t / mix.len;
        if (o.getAttribute('src')) { if (x >= 1 || o.ended) { o.pause(); o.removeAttribute('src'); o.load(); gainOut = 0; } else { if (o.paused) o.play().catch(() => {}); gainOut = mix.from * Math.cos(x * Math.PI / 2); } }
        if (voz) { mix.spoke = true; gain = Math.min(DUCK, gain + dt / 1.5 * DUCK); }
        else gain = mix.spoke ? Math.min(1, gain + dt / 1.7) : x >= 1 ? 1 : Math.sin(x * Math.PI / 2);
        if (x >= 1 && gain >= 1 && !voz) { mix = null; gainOut = 0; }
      }
      levels(); return;
    }
    // Saludo sobre la música, y vuelta al volumen normal
    const to = talk && talk.voz ? DUCK : 1; if (gain !== to) { gain = to < gain ? Math.max(to, gain - dt * 1.6) : Math.min(to, gain + dt / 1.6); levels(); }
    if (!dj.on || !YV.canVol || c.failed || aud.paused || !(aud.duration > 40)) return;
    const left = aud.duration - aud.currentTime;
    if (left < 30 && asked !== c && !nx) { asked = c;
      YV.rpc('dj.next', { id: c.id }, 12000).then((d) => { if (d && d.a && d.id && YV.cur === c && dj.on && !mix) prime(d, c); }).catch(() => {}); }
    if (nx && nx.cur === c) { const t = nx.say && esVoice() ? estimate(nx.say) : 0, lead = (t ? 4.5 + 0.5 + Math.max(1.2, Math.min(9, t - 5.5)) : 6.5) + 0.4; if (left <= lead && o.readyState >= 2) begin(); }
  }, 50);

  YV.toggle = () => { setPlay(sep ? !want : master().paused); tick(); };
  YV.seekTo = (s) => {
    const m = master(); s = Math.max(0, s); seekT = jumpT = Date.now();
    m.currentTime = s; if (sep) { aud.currentTime = s; want = true; sync(); }
  };
  /** Cambiar la calidad máxima en Ajustes: se aplica también a lo que esté puesto. */
  YV.requality = () => { autoQ = 1080; const d = YV.cur; if (d && sep && !d.failed) { const p = vid.currentTime; vid.src = pickVideo(d); vid.currentTime = p; seekT = Date.now(); } };
  YV.quality = () => curH;
  YV.seekBy = (s) => YV.seekTo((master().currentTime || 0) + s);
  function poke() {
    const ui = $('ui'); ui.classList.remove('off'); clearTimeout(hideT);
    hideT = setTimeout(() => { if (YV.cur && !YV.paused) ui.classList.add('off'); }, 3500);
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
    if (!$('ui').classList.contains('off') || YV.paused) YV.toggle(); poke();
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
