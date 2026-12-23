/* yotuve · interfaz web: inicio, búsqueda, ficha del vídeo, canal, música, historial y ajustes.
   Pide todo al móvil con YV.rpc (ver app.js) y lo pinta con el estilo de la app. */
(function () {
  'use strict';
  const YV = window.YV; if (!YV) return;
  const $ = (id) => document.getElementById(id);
  const view = $('view'), player = $('player'), vid = $('vid');
  const TV = YV.kind === 'tv';
  const LS = (() => { try { return window.localStorage; } catch (e) { return null; } })();
  const pref = (k, d) => { try { const v = LS && LS.getItem('yvp_' + k); return v === null ? d : v; } catch (e) { return d; } };
  const setPref = (k, v) => { try { LS && LS.setItem('yvp_' + k, v); } catch (e) {} };

  // ---------- Utilidades
  function h(tag, attrs) {
    const e = document.createElement(tag);
    if (attrs) for (const k in attrs) {
      const v = attrs[k]; if (v == null || v === false) continue;
      if (k === 'class') e.className = v; else if (k === 'text') e.textContent = v; else if (k === 'icon') YVicon.set(e, v);
      else if (k.slice(0, 2) === 'on') e.addEventListener(k.slice(2), v); else e.setAttribute(k, v === true ? '' : v);
    }
    for (let i = 2; i < arguments.length; i++) { const c = arguments[i]; if (c == null || c === false) continue; e.append(c.nodeType ? c : document.createTextNode(c)); }
    return e;
  }
  function fill(el) { el.replaceChildren.apply(el, Array.prototype.slice.call(arguments, 1).filter((x) => x != null && x !== false)); return el; }
  function views(n) {
    if (n == null) return '';
    const f = (x) => x.toFixed(1).replace('.', ',').replace(',0', '');
    return (n >= 1e6 ? f(n / 1e6) + ' M' : n >= 1e4 ? Math.round(n / 1e3) + ' mil' : n >= 1e3 ? f(n / 1e3) + ' mil' : String(n)) + ' visualizaciones';
  }
  const subs = (n) => !n ? '' : (n >= 1e6 ? (n / 1e6).toFixed(1).replace('.', ',').replace(',0', '') + ' M' : n >= 1e3 ? Math.round(n / 1e3) + ' mil' : n) + ' suscriptores';
  const thumb = (id) => 'https://i.ytimg.com/vi/' + id + '/hqdefault.jpg';
  const cache = {};   // id -> tarjeta (para abrir la ficha con su título al instante)
  function remember(list) { (list || []).forEach((c) => { cache[c.id] = c; }); return list || []; }
  const esc = encodeURIComponent;

  // ---------- Tarjetas
  function card(c, opt) {
    opt = opt || {};
    const meta = [c.v != null ? views(c.v) : null, c.a].filter(Boolean).join(' · ');
    const a = h('a', { class: 'card' + (opt.row ? ' row' : ''), href: '#/watch/' + c.id, title: c.t + (c.w ? '\n' + c.w : '') },
      h('div', { class: 'th' },
        h('img', { src: thumb(c.id), alt: '', loading: 'lazy' }),
        c.d ? h('span', { class: 'dur', text: YV.fmt(c.d) }) : null,
        c.p ? h('div', { class: 'prog' }, h('i', { style: 'width:' + Math.round(c.p * 100) + '%' })) : null),
      h('div', { class: 'ci' }, h('div', { class: 'ct', text: c.t }), c.c ? h('div', { class: 'cm', text: c.c }) : null, meta ? h('div', { class: 'cm', text: meta }) : null));
    // Antes de pulsar: el móvil va pidiendo los enlaces mientras se apunta, y desde que se aprieta el botón
    let tm = 0; const soon = (ms) => () => { clearTimeout(tm); tm = setTimeout(() => warm(c, false), ms); }, no = () => clearTimeout(tm);
    a.addEventListener('pointerenter', (e) => { if (e.pointerType === 'mouse') soon(150)(); }); a.addEventListener('pointerleave', no);
    a.addEventListener('focus', soon(500)); a.addEventListener('blur', no);
    a.addEventListener('pointerdown', (e) => { if (!e.button && e.pointerType === 'mouse') { no(); warm(c, true); } });
    return a;
  }
  const warmed = {}; let canWarm = true;
  function warm(c, now) {
    const lv = now ? 2 : 1, w = warmed[c.id];
    if (!canWarm || (w && w.lv >= lv && Date.now() - w.at < 36e5) || (YV.cur && YV.cur.id === c.id)) return;
    warmed[c.id] = { lv: lv, at: Date.now() };
    YV.rpc('warm', { id: c.id, t: c.t, c: c.c, now: now }, 40000).catch((e) => { if (/desconocido/.test(e.message)) canWarm = false; });
  }
  function grid(list) { const g = h('div', { class: 'grid' }); remember(list).forEach((c) => g.append(card(c))); return g; }
  // Fila que se desliza: sin barra, con flechas que aparecen solo si hay más hacia ese lado
  function scroller(row) {
    const go = (d) => () => row.scrollBy({ left: d * row.clientWidth * 0.85, behavior: 'smooth' });
    const l = h('button', { class: 'arr l', icon: 'left', tabindex: '-1', 'aria-label': 'Anteriores', onclick: go(-1) });
    const r = h('button', { class: 'arr r', icon: 'right', tabindex: '-1', 'aria-label': 'Más', onclick: go(1) });
    const box = h('div', { class: 'hbox' }, row, l, r);
    const upd = () => {
      box.classList.toggle('more-l', row.scrollLeft > 4);
      box.classList.toggle('more-r', row.scrollLeft + row.clientWidth < row.scrollWidth - 4);
    };
    row.addEventListener('scroll', upd, { passive: true });
    if (window.ResizeObserver) new ResizeObserver(upd).observe(row); else setTimeout(upd, 100);
    return box;
  }
  const spinner = (t) => h('div', { class: 'loading' }, h('div', { class: 'spin2' }), t ? h('div', { text: t }) : null);
  function errBox(msg, retry) {
    return h('div', { class: 'err' }, h('div', { text: msg }), retry ? h('button', { text: 'Reintentar', onclick: retry, 'data-f': true }) : null);
  }

  // ---------- Router (#/…)
  let token = 0, route = { name: 'home' }, lastRoute = null;
  function parse() {
    const p = (location.hash || '#/').replace(/^#\/?/, '').split('/');
    const n = p[0] || 'home', raw = p.slice(1).join('/');
    let arg = raw; try { arg = decodeURIComponent(raw); } catch (e) {}
    return { name: n, arg: arg };
  }
  function nav(name) { document.querySelectorAll('#nav a').forEach((a) => a.classList.toggle('on', a.dataset.nav === name)); }

  function render() {
    if (!YV.linked()) return;
    const r = route = parse(), t = ++token;
    if (lastRoute && lastRoute.name === 'watch' && r.name !== 'watch') leaveWatch();
    lastRoute = r;
    view.className = 'v-' + r.name;
    view.scrollTop = 0; window.scrollTo(0, 0);
    view.replaceChildren();
    nav(r.name === 'search' ? '' : r.name);
    if (r.name !== 'search') $('q').value = r.name === 'home' ? '' : $('q').value;
    ({ home: vHome, search: vSearch, watch: vWatch, channel: vChannel, music: vMusic, history: vHistory, config: vConfig }[r.name] || vHome)(r.arg, t);
    updateMode(); paintBar();
    if (TV) setTimeout(() => focusFirst(), 50);
  }
  window.addEventListener('hashchange', render);
  YV.on.home = () => { render(); };

  // ---------- Inicio
  function vHome(_, t) {
    const box = h('div', { class: 'page' }); view.append(box);
    function paint(d) {
      if (t !== token) return;
      box.replaceChildren();
      if (d.cont && d.cont.length) {
        box.append(h('h2', { text: 'Seguir viendo' }));
        const row = h('div', { class: 'hrow' }); remember(d.cont).forEach((c) => row.append(card(c))); box.append(scroller(row));
      }
      box.append(h('h2', { text: 'Recomendados' }), grid(d.items));
    }
    box.append(spinner('Pidiendo tu inicio al móvil…'));
    YV.rpc('home', { cache: true }).then((d) => {
      paint(d);
      YV.rpc('home', {}, 60000).then((n) => { if (t === token && JSON.stringify(n.items.map((x) => x.id)) !== JSON.stringify(d.items.map((x) => x.id))) paint(n); }).catch(() => {});
    }).catch((e) => { if (t === token) { box.replaceChildren(errBox(e.message, () => render())); } });
  }

  // ---------- Búsqueda
  function vSearch(q, t) {
    $('q').value = q;
    const box = h('div', { class: 'page' }, h('h2', { text: 'Resultados de «' + q + '»' })); view.append(box);
    const g = h('div', { class: 'grid' }), more = h('div', { class: 'more' }); box.append(g, more);
    let n = 0, busy = false, done = false;
    function load() {
      if (busy || done || t !== token) return; busy = true;
      more.replaceChildren(spinner());
      YV.rpc('search', { q: q, start: n + 1, user: n === 0 }, 60000).then((d) => {
        if (t !== token) return;
        const items = remember(d.items).filter((c) => !g.querySelector('[href="#/watch/' + c.id + '"]'));
        items.forEach((c) => g.append(card(c))); n += d.items.length; busy = false;
        if (!d.items.length) { done = true; more.replaceChildren(n ? h('div', { class: 'cm', text: 'No hay más resultados' }) : h('div', { class: 'cm', text: 'Sin resultados' })); }
        else { more.replaceChildren(h('button', { text: 'Más resultados', onclick: load, 'data-f': true })); observe(); }
      }).catch((e) => { busy = false; if (t === token) more.replaceChildren(errBox(e.message, load)); });
    }
    let io = null;
    function observe() {
      if (!('IntersectionObserver' in window)) return;
      if (io) io.disconnect(); io = new IntersectionObserver((es) => { if (es[0].isIntersecting) load(); }, { rootMargin: '400px' });
      io.observe(more);
    }
    load();
  }
  $('sform').addEventListener('submit', (e) => {
    e.preventDefault(); const q = $('q').value.trim(); if (!q) return;
    sugSeq++; clearTimeout(sugT); $('sug').classList.add('hidden'); $('q').blur();
    location.hash = '#/search/' + esc(q);
  });
  let sugT = 0, sugSeq = 0;
  $('q').addEventListener('input', () => {
    clearTimeout(sugT); const q = $('q').value.trim();
    if (q.length < 2) { $('sug').classList.add('hidden'); return; }
    const my = ++sugSeq;
    sugT = setTimeout(() => {
      YV.rpc('suggest', { q: q }, 8000).then((d) => {
        if (my !== sugSeq) return;
        const ul = $('sug'); ul.replaceChildren();
        (d.items || []).forEach((s) => ul.append(h('li', { text: s, tabindex: '0', onmousedown: (e) => { e.preventDefault(); $('q').value = s; $('sform').requestSubmit(); } })));
        ul.classList.toggle('hidden', !ul.children.length);
      }).catch(() => {});
    }, 250);
  });
  $('q').addEventListener('blur', () => setTimeout(() => { sugSeq++; $('sug').classList.add('hidden'); }, 150));
  const SR = window.SpeechRecognition || window.webkitSpeechRecognition;
  if (SR) {
    $('mic').classList.remove('hidden');
    $('mic').onclick = () => voice((t) => { $('q').value = t; $('sform').requestSubmit(); });
  }
  function voice(cb) {
    if (!SR) return;
    const r = new SR(); r.lang = 'es-ES'; r.interimResults = false; r.maxAlternatives = 1;
    r.onresult = (e) => { const t = e.results[0][0].transcript; if (t) cb(t); };
    r.onerror = () => {}; try { r.start(); } catch (e) {}
  }

  // ---------- Ficha del vídeo (+ reproductor junto a ella)
  let watchId = null, related = [], nextTimer = 0;
  function leaveWatch() { clearInterval(nextTimer); $('next').classList.add('hidden'); }

  function vWatch(id, t) {
    watchId = id;
    const c = cache[id] || { id: id, t: '', c: '' };
    const stage = h('div', { id: 'stage', class: 'stage' }, h('div', { class: 'stage-ph' }, YV.cur && YV.cur.id === id ? null : spinner('Avisando al móvil…')));
    const info = h('div', { class: 'winfo' });
    const rel = h('div', { class: 'wrel' });
    view.append(h('div', { class: 'watch' }, h('div', { class: 'wmain' }, stage, info), rel));
    info.append(h('h1', { class: 'wt', text: c.t || (YV.cur && YV.cur.id === id ? YV.cur.title : '') }));
    const playing = YV.cur && YV.cur.id === id && YV.cur.mode !== 'music';
    if (!playing) {
      YV.clock = { id: id, t0: Date.now(), how: '' };
      const fail = (m) => { if (t === token && !(YV.cur && YV.cur.id === id)) stage.replaceChildren(h('div', { class: 'stage-ph' }, errBox('No se pudo reproducir: ' + m, () => render()))); };
      const say = () => { if (YV.clock && YV.clock.id === id) YV.clock.ack = Date.now(); const x = stage.querySelector('.loading div:last-child'); if (x) x.textContent = 'El móvil está preparando el vídeo…'; };
      YV.rpc('play', c, 90000, say).then((r) => { if (r && r.how && YV.clock && YV.clock.id === id) { YV.clock.how = r.how; YV.clock.links = Date.now(); } setTimeout(() => fail('los enlaces no han llegado.'), 12000); }).catch((e) => fail(e.message));
    }
    YV.rpc('video', c, 60000).then((d) => {
      if (t !== token) return;
      info.replaceChildren(h('h1', { class: 'wt', text: c.t || (YV.cur && YV.cur.title) || '' }));
      const meta = [d.views != null ? views(d.views) : (c.v != null ? views(c.v) : null), d.date, d.likes != null ? d.likes.toLocaleString('es-ES') + ' me gusta' : null].filter(Boolean).join(' · ');
      info.append(h('div', { class: 'wm', text: meta }),
        h('div', { class: 'wch' },
          d.av ? h('img', { class: 'av', src: d.av, alt: '' }) : h('div', { class: 'av ph' }),
          h('div', { class: 'wcn' }, h('b', { text: d.ch || c.c }), h('span', { text: subs(d.fol) })),
          h('button', { icon: 'download', 'aria-label': 'Descargar', title: 'Descargar el vídeo o su sonido', 'data-f': true, onclick: () => dlOpen(Object.assign({}, c, { t: c.t || (YV.cur && YV.cur.title) || 'Vídeo de YouTube' }), 'v') }, h('span', { class: 'wide', text: 'Descargar' })),
          d.curl ? h('a', { class: 'btn', href: '#/channel/' + esc(d.curl), text: 'Canal', 'data-f': true }) : null));
      if (d.desc) { const dd = h('div', { class: 'wd', text: d.desc, tabindex: '0', onclick: () => dd.classList.toggle('open') }); info.append(dd); }
      if (d.com && d.com.length) {
        info.append(h('h3', { text: (d.nc ? d.nc.toLocaleString('es-ES') + ' comentarios' : 'Comentarios') }));
        d.com.forEach((k) => info.append(h('div', { class: 'cmt' }, h('b', { text: k.a }), h('span', { class: 'cm', text: ' ' + (k.tm || '') }), h('div', { text: k.x }), k.l ? h('div', { class: 'cm lk', icon: 'up' }, String(k.l)) : null)));
      }
      related = remember(d.rel);
      rel.replaceChildren(h('h3', { text: 'Relacionados' })); related.forEach((r) => rel.append(card(r, { row: true })));
    }).catch(() => { if (t === token) rel.append(h('div', { class: 'cm', text: 'No se pudo cargar la ficha.' })); });
  }

  // El siguiente al acabar
  YV.on.ended = (c) => {
    if (c.mode === 'music') return;
    if (pref('autonext', '1') !== '1' || route.name !== 'watch' || !related.length) return;
    let n = 6; const nx = related[0];
    $('next-t').textContent = 'Siguiente: ' + nx.t + ' · ' + n + ' s'; $('next').classList.remove('hidden');
    clearInterval(nextTimer);
    nextTimer = setInterval(() => {
      n--; if (n <= 0) { clearInterval(nextTimer); $('next').classList.add('hidden'); location.hash = '#/watch/' + nx.id; }
      else $('next-t').textContent = 'Siguiente: ' + nx.t + ' · ' + n + ' s';
    }, 1000);
  };
  $('next-x').onclick = () => { clearInterval(nextTimer); $('next').classList.add('hidden'); };

  // ---------- Canal
  function vChannel(url, t) {
    const box = h('div', { class: 'page' }, spinner()); view.append(box);
    YV.rpc('channel', { url: url }, 60000).then((d) => {
      if (t !== token) return;
      fill(box,
        d.ban ? h('img', { class: 'ban', src: d.ban, alt: '' }) : null,
        h('div', { class: 'chead' }, d.av ? h('img', { class: 'av big', src: d.av, alt: '' }) : null,
          h('div', null, h('h1', { text: d.name }), h('div', { class: 'cm', text: subs(d.fol) }), d.desc ? h('div', { class: 'cd', text: d.desc }) : null)));
      const g = grid(d.items), more = h('div', { class: 'more' }); let n = d.items.length, busy = false;
      const load = () => { if (busy) return; busy = true; YV.rpc('channel', { url: url, start: n + 1 }, 60000).then((m) => {
        busy = false; if (t !== token) return; const f = remember(m.items).filter((c) => !g.querySelector('[href="#/watch/' + c.id + '"]'));
        f.forEach((c) => g.append(card(c))); n += m.items.length; if (!m.items.length || m.items.length < 10) more.replaceChildren();
      }).catch(() => { busy = false; }); };
      box.append(g, more); if (n >= 30) more.append(h('button', { text: 'Más vídeos', onclick: load, 'data-f': true }));
    }).catch((e) => { if (t === token) box.replaceChildren(errBox(e.message, () => render())); });
  }

  // ---------- Historial
  function vHistory(_, t) {
    const box = h('div', { class: 'page' }, h('h2', { text: 'Historial' }), spinner()); view.append(box);
    YV.rpc('history', {}, 30000).then((d) => { if (t !== token) return; box.replaceChildren(h('h2', { text: 'Historial' }), d.items.length ? grid(d.items) : h('div', { class: 'cm', text: 'Aún no has visto nada.' })); })
      .catch((e) => { if (t === token) box.replaceChildren(errBox(e.message, () => render())); });
  }

  // ---------- Ajustes
  // Prueba de velocidad: la hace el móvil paso a paso; aquí se añade lo que se ha medido en esta pantalla
  let report = '';
  function speed() {
    const box = h('div', { class: 'diag' });
    const copy = (pre) => {
      const ok = () => toast('Resultado copiado');
      const old = () => { const r = document.createRange(); r.selectNodeContents(pre); const s = getSelection(); s.removeAllRanges(); s.addRange(r); try { if (document.execCommand('copy')) { ok(); return; } } catch (e) {} toast('Selecciónalo y cópialo a mano'); };
      if (navigator.clipboard && navigator.clipboard.writeText) navigator.clipboard.writeText(report).then(ok, old); else old();
    };
    const show = () => {
      const pre = h('pre', { text: report });
      box.replaceChildren(h('div', { class: 'dbtn' }, h('button', { class: 'big', text: 'Copiar resultado', 'data-f': true, onclick: () => copy(pre) }), h('button', { text: 'Repetir', 'data-f': true, onclick: run })), pre);
    };
    const run = () => {
      box.replaceChildren(spinner('Midiendo… tarda alrededor de medio minuto'));
      const t0 = Date.now(); let ping = 0;
      YV.rpc('ping', {}, 15000).then(() => { ping = Date.now() - t0; }).catch(() => {}).then(() => YV.rpc('diag', {}, 170000)).then((d) => d.x)
        .catch((e) => /desconocido/.test(e.message) ? 'Actualiza yotuve en el móvil para medir también allí.' : 'El móvil no completó la prueba: ' + e.message)
        .then((x) => {
          report = x + '\n\nPantalla web (' + YV.kind + ', ' + navigator.userAgent.replace(/^.*?(Chrome|Firefox|Version)\//, '$1/').slice(0, 40) + ')\nida y vuelta al móvil: ' + (ping ? ping + ' ms' : 'sin respuesta') +
            '\n' + (YV.loads.join('\n') || '(ningún vídeo abierto en esta visita)');
          if (box.isConnected) show();
        });
    };
    if (report) show(); else box.append(h('button', { text: 'Medir velocidad', 'data-f': true, onclick: run }));
    return box;
  }

  function vConfig() {
    const tog = (k, text, def) => {
      const b = h('button', { class: 'tg', role: 'switch', 'data-f': true }, h('span', { text: text }), h('i', { class: 'sw' }));
      const upd = () => b.setAttribute('aria-checked', pref(k, def) === '1' ? 'true' : 'false');
      b.onclick = () => { setPref(k, pref(k, def) === '1' ? '0' : '1'); upd(); }; upd(); return b;
    };
    const quality = () => {
      const o = ['0', '720', '480', '360'], name = (v) => v === '0' ? 'Automática' : 'Hasta ' + v + 'p';
      const val = h('span', { class: 'cm', text: name(pref('maxq', '0')) });
      return h('button', { class: 'tg', 'data-f': true, onclick: () => { const v = o[(o.indexOf(pref('maxq', '0')) + 1) % o.length]; setPref('maxq', v); val.textContent = name(v); YV.requality(); } }, h('span', { text: 'Calidad de vídeo' }), val);
    };
    view.append(h('div', { class: 'page cfg' }, h('h2', { text: 'Ajustes' }),
      h('p', { text: 'Pantalla vinculada con ' + (YV.phone || 'tu móvil') + ' (' + ({ tv: 'tele', desktop: 'ordenador', tablet: 'tablet', phone: 'móvil' }[YV.kind]) + ').' }),
      h('p', { class: 'cm', text: 'Todo lo que ves viene del móvil: debe estar encendido y con conexión; puede estar bloqueado. El historial y la lista de música se quedan en el móvil.' }),
      tog('autonext', 'Reproducir el siguiente al acabar', '1'), quality(),
      YV.last ? h('p', { class: 'cm', text: 'Último vídeo: ' + YV.last }) : null, speed(),
      h('div', null, h('button', { class: 'danger', text: 'Desvincular esta pantalla', 'data-f': true, onclick: () => { if (confirm('¿Desvincular esta pantalla?')) YV.unlink(); } }))));
  }

  // ---------- Música
  let M = { q: [], i: -1, on: false, sh: false, rp: 0, vibe: '', r: {} };
  const mAct = (m, a) => YV.rpc(m, a || {}, 30000).then((s) => { setMusic(s); return s; }).catch((e) => { toast(e.message); });
  function setMusic(s) { if (s && s.q) { M = s; YV.dj.on = !!(s.dj && s.dj.on); paintMusic(); paintBar(); } }
  let mT = 0;   // el móvil avisa de que la lista ha cambiado (añadió una canción sola, la tocaste allí…)
  YV.on.music = () => { clearTimeout(mT); mT = setTimeout(() => YV.rpc('music', {}, 15000).then(setMusic).catch(() => {}), 200); };
  const mcur = () => M.q[M.i];
  function toast(t) { const e = h('div', { class: 'toast', text: t }); document.body.append(e); setTimeout(() => e.remove(), 3500); }

  function vMusic(_, t) {
    const left = h('div', { class: 'mleft', id: 'mleft' }), right = h('div', { class: 'mright', id: 'mright' });
    view.append(h('div', { class: 'music' }, left, right));
    const sin = h('input', { type: 'search', placeholder: 'Añadir canciones: busca o dícelo', id: 'msearch', 'data-f': true });
    const list = h('div', { class: 'mresl' }), head = h('b', {}); let sn = 0;
    const sres = h('div', { id: 'mres', class: 'mres hidden', role: 'dialog', 'aria-label': 'Resultados de la búsqueda' },
      h('div', { class: 'mresh' }, head, h('button', { icon: 'x', 'aria-label': 'Cerrar resultados', title: 'Cerrar (Esc)', 'data-f': true, onclick: () => closeRes() })), list);
    const doS = () => {
      const q = sin.value.trim(); if (!q) { closeRes(); return; }
      const n = ++sn, mine = () => n === sn && t === token;
      head.textContent = 'Resultados de «' + q + '»'; list.replaceChildren(spinner('Buscando…')); list.scrollTop = 0; openRes();
      YV.rpc('music.search', { q: q }, 45000).then((d) => { if (!mine()) return; list.replaceChildren(); remember(d.items).forEach((c) => list.append(songRow(c))); if (!d.items.length) list.append(h('div', { class: 'loading', text: 'Sin resultados' })); })
        .catch((e) => { if (mine()) list.replaceChildren(errBox(e.message, doS)); });
    };
    sin.addEventListener('input', () => { if (!sin.value.trim()) closeRes(); });
    sin.addEventListener('keydown', (e) => { if (e.key === 'Enter') { e.preventDefault(); doS(); } });
    const hands = () => { L.hands = Date.now(); };
    right.append(h('div', { id: 'mtabs', class: 'mtabs' }, h('button', { text: 'Tu lista', 'data-f': true, onclick: () => setTab(false) }), h('button', { text: 'Letra', 'data-f': true, onclick: () => setTab(true) })),
      h('div', { id: 'mlyr' }, h('div', { id: 'lyr', class: 'lyr', onwheel: hands, ontouchmove: hands }), h('div', { class: 'lyrf' }, h('div', { id: 'lyrt', class: 'lyrt' }), h('span', { class: 'cm', text: 'Letras: LRCLIB' }))),
      h('div', { id: 'mlist' }, h('div', { class: 'msb' }, sin, SR ? h('button', { icon: 'mic', 'aria-label': 'Buscar por voz', 'data-f': true, onclick: () => voice((x) => { sin.value = x; doS(); }) }) : null,
      h('button', { icon: 'search', 'aria-label': 'Buscar', 'data-f': true, onclick: doS })), sres, h('div', { id: 'mqh', class: 'mqh' }), h('div', { id: 'mq', class: 'mq' })));
    L.err = null; asking = false; paintMusic(); paintLyr();
    YV.rpc('music', {}, 20000).then((s) => { if (t === token) setMusic(s); }).catch((e) => { if (t === token) left.replaceChildren(errBox(e.message, () => render())); });
  }
  // ---------- Descargas: el móvil prepara el fichero y lo guarda él o lo envía a este ordenador
  const HERE = { desktop: 'Este ordenador', tablet: 'Esta tablet', phone: 'Este dispositivo' }[YV.kind];   // en la tele no hay dónde guardar
  let pipe = null;      // ¿admite el puente pasar ficheros? (los anteriores a esta función, no)
  const canPipe = () => pipe || (pipe = fetch(YV.srv + '/f').then((r) => r.ok, () => { pipe = null; return false; }));
  const mine = {};      // descargas pedidas para este ordenador: clave de la descarga -> clave del envío
  let dlg = null;
  function dlClose() { if (!dlg) return; const back = dlg.back; dlg.el.remove(); dlg = null; if (back && back.isConnected) back.focus({ preventScroll: true }); }
  function dlOpen(c, kind) {   // kind: 'v' vídeo (o su sonido), 'a' canción, 'l' la lista entera
    dlClose();
    const body = h('div', { class: 'dlb' }, spinner('Mirando qué calidades hay…')), dest = h('div', { class: 'mtabs' }), note = h('div', { class: 'cm' });
    const panel = h('div', { class: 'dlp', role: 'dialog', 'aria-modal': 'true', 'aria-label': 'Descargar' },
      h('div', { class: 'mresh' }, h('b', { text: kind === 'l' ? 'Descargar la lista (' + c.t + ')' : c.t || 'Descargar' }), h('button', { icon: 'x', 'aria-label': 'Cerrar', 'data-f': true, onclick: dlClose })),
      HERE && kind !== 'l' ? h('div', { class: 'dld' }, dest, note) : h('div', { class: 'dld cm', text: 'Se guarda en el móvil, en ' + (kind === 'v' ? 'Descargas/yotuve o Música/yotuve.' : 'Música/yotuve.') }), body);
    const el = h('div', { class: 'dlg', onpointerdown: (e) => { if (e.target === el) dlClose(); } }, panel);
    const me = dlg = { el: el, back: document.activeElement }; document.body.append(el);
    let here = false;
    if (HERE && kind !== 'l') {
      const mk = (v, icon, t) => h('button', { icon: icon, 'data-f': true, onclick: () => pick(v) }, h('span', { text: t }));
      const bs = [mk(true, 'ordenador', HERE), mk(false, 'movil', 'El móvil')]; dest.append(...bs);
      const pick = (v, auto) => {
        here = v; if (!auto) setPref('dldest', v ? '1' : '0'); note.textContent = '';
        bs.forEach((b, i) => { b.classList.toggle('on', (i === 0) === v); b.setAttribute('aria-pressed', String((i === 0) === v)); });
        if (v) canPipe().then((ok) => { if (ok || dlg !== me) return; pick(false, true); bs[0].disabled = true; note.textContent = 'Para guardar aquí hay que actualizar el puente de tu Debian (yotuve-puente). Mientras, se guarda en el móvil.'; });
      };
      pick(pref('dldest', '1') === '1', true);
    }
    const start = (q) => {
      const ask = Object.assign({}, c, { q: q, k: kind === 'v' ? 'v' : 'a' });
      if (kind === 'l') { YV.rpc('dl.all', { q: q }, 20000).then((d) => { toast(d.n ? 'El móvil las va descargando' : 'Ya las tienes todas en esa calidad'); dlPoll(true); }).catch((e) => toast(e.message)); dlClose(); return; }
      if (here) ask.w = Array.from(crypto.getRandomValues(new Uint8Array(20)), (x) => x.toString(16).padStart(2, '0')).join('');
      YV.rpc('dl.start', ask, 20000).then((d) => { if (ask.w) mine[d.k] = ask.w; dlPoll(true); }).catch((e) => toast(e.message));
      dlClose();
    };
    const row = (o, last) => h('button', { class: 'dlo' + (o.q === last ? ' last' : ''), 'data-f': true, onclick: () => start(o.q) },
      h('span', { class: 'si' }, h('span', { text: o.l }), o.n || o.h ? h('span', { class: 'cm', text: [o.n, o.h ? 'ya está en el móvil' : ''].filter(Boolean).join(' · ') }) : null), h('span', { class: 'cm', text: o.s }));
    const load = () => YV.rpc('dl.options', Object.assign({}, c, { k: kind === 'v' ? 'v' : 'a', all: kind === 'l' }), 45000).then((d) => {
      if (dlg !== me) return;
      fill(body, d.v && d.v.length ? h('h3', { text: 'Vídeo' }) : null);
      (d.v || []).forEach((o) => body.append(row(o, d.last)));
      if (d.v) body.append(h('h3', { text: 'Solo sonido' }));
      d.a.forEach((o) => body.append(row(o, d.last)));
      if (d.m) body.append(h('div', { class: 'cm warn', text: 'El móvil está con datos móviles.' }));
      const f = body.querySelector('.last') || body.querySelector('button'); if (f) f.focus({ preventScroll: true });
    }).catch((e) => { if (dlg === me) body.replaceChildren(errBox(/desconocido/.test(e.message) ? 'Actualiza yotuve en el móvil para poder descargar.' : e.message, () => { body.replaceChildren(spinner()); load(); })); });
    load();
  }

  // Avance, abajo a la derecha. Solo se pregunta al móvil mientras quede algo en marcha
  let dlT = 0, dlSeen = {}, dlFails = 0; const dlBox = h('div', { id: 'dls', class: 'dls hidden', role: 'status' }); document.body.append(dlBox);
  function dlPoll(now) { clearTimeout(dlT); dlT = setTimeout(() => YV.rpc('dl.state', {}, 12000).then(dlPaint).catch(() => { if (++dlFails < 8 && YV.linked()) dlPoll(); }), now === true ? 250 : 1500); }
  function dlPaint(d) {
    dlFails = 0;
    d.l.forEach((x) => {
      if (x.s === 'SEND' && mine[x.k]) {   // ya lo está subiendo: que el navegador lo vaya recibiendo
        const f = h('iframe', { class: 'hidden', src: YV.srv + '/f/' + mine[x.k], title: 'Descarga' }); delete mine[x.k]; document.body.append(f); setTimeout(() => f.remove(), 36e5);
      }
      if (/WAIT|LINKS|DOWN|MAKE|SEND/.test(x.s)) dlSeen[x.k] = 0; else if (dlSeen[x.k] === 0) dlSeen[x.k] = Date.now();
    });
    const now = Date.now(), show = d.l.filter((x) => x.k in dlSeen && dlSeen[x.k] !== -1 && !(x.s === 'DONE' && dlSeen[x.k] && now - dlSeen[x.k] > 6000));
    const act = show.filter((x) => dlSeen[x.k] === 0), rest = d.left - Math.min(act.length, 3);
    fill(dlBox, ...act.slice(0, 3).concat(show.filter((x) => dlSeen[x.k] !== 0).slice(-3)).map((x) => h('div', { class: 'dlr' + (x.s === 'ERROR' ? ' bad' : '') },
      h('div', { class: 'si' }, h('div', { class: 'ct', text: x.t }), h('div', { class: 'cm', text: x.n }),
        /DOWN|SEND/.test(x.s) ? h('div', { class: 'dlbar' }, h('i', { style: 'width:' + x.p + '%' })) : /LINKS|MAKE/.test(x.s) ? h('div', { class: 'dlbar go' }, h('i')) : null),
      x.s === 'DONE' ? h('span', { class: 'dlok', icon: 'hecho' }) : h('button', { icon: 'x', 'aria-label': x.s === 'ERROR' ? 'Quitar aviso' : 'Cancelar', title: x.s === 'ERROR' ? 'Quitar' : 'Cancelar', 'data-f': true,
        onclick: () => { if (x.s === 'ERROR') { dlSeen[x.k] = -1; } YV.rpc('dl.cancel', { k: x.k }, 10000).then(() => dlPoll(true)).catch((e) => toast(e.message)); } }))),
      rest > 0 && act.length ? h('div', { class: 'dlr' }, h('span', { class: 'cm si', text: 'y ' + rest + ' más en cola' }), h('button', { class: 'ghost', text: 'Cancelar todas', 'data-f': true, onclick: () => YV.rpc('dl.cancel', {}, 10000).then(() => dlPoll(true)).catch((e) => toast(e.message)) })) : null);
    dlBox.classList.toggle('hidden', !dlBox.children.length);
    if (d.left || show.some((x) => x.s === 'DONE')) dlPoll();
  }

  // ---------- Volumen: el mismo mando en Música, en la barra y en el reproductor de vídeo
  function volCtl(box) {
    if (!YV.canVol) return box;
    const r = h('input', { type: 'range', min: '0', max: '100', step: '5', 'aria-label': 'Volumen', oninput: (e) => YV.setVol(e.target.value / 100) });
    box.append(h('button', { 'data-f': true, onclick: () => YV.mute() }), r); paintVol(box); return box;
  }
  function paintVol(box) {
    const v = Math.round(YV.vol() * 100), b = box.querySelector('button'), r = box.querySelector('input'); if (!b) return;
    YVicon.set(b, v === 0 ? 'vol0' : v < 50 ? 'vol1' : 'vol2'); b.setAttribute('aria-label', v ? 'Silenciar' : 'Activar el sonido'); b.title = 'Volumen: ' + v + ' %';
    r.value = v; r.style.setProperty('--v', v + '%');
  }
  YV.on.vol = () => document.querySelectorAll('.vol').forEach(paintVol);
  document.querySelectorAll('[data-vol]').forEach(volCtl);

  // ---------- Letra de la canción
  const L = { id: null, d: null, err: null, cur: -1, off: 0, hands: 0 };   // off: ajuste a mano si va adelantada o atrasada
  const lyrOn = () => pref('letra', '0') === '1';
  function loadLyr(c) {
    if (!c || (L.id === c.id && !L.err)) return;
    L.id = c.id; L.d = L.err = null; L.cur = -1; L.off = 0; paintLyr();
    const mp = YV.cur && YV.cur.mode === 'music' && YV.cur.id === c.id;
    YV.rpc('lyrics', Object.assign({}, c, { d: Math.round(c.d || (mp && YV.dur) || 0) }), 40000)
      .then((d) => { if (L.id === c.id) { L.d = d; paintLyr(); } })
      .catch((e) => { if (L.id === c.id) { L.err = /desconocido/.test(e.message) ? 'Actualiza yotuve en el móvil para ver la letra.' : 'No se pudo buscar la letra: ' + e.message; paintLyr(); } });
  }
  function paintLyr() {
    const box = $('lyr'); if (!box) return; const c = mcur(), d = L.d; L.cur = -1; box.scrollTop = 0;
    const tools = $('lyrt'); tools.replaceChildren();
    if (!c) return box.replaceChildren(h('div', { class: 'cm', text: 'Pon una canción para ver su letra.' }));
    if (L.err) return box.replaceChildren(errBox(L.err, () => loadLyr(c)));
    if (!d) return box.replaceChildren(spinner('Buscando la letra…'));
    if (d.sy) {
      box.replaceChildren(...d.sy.map((l) => h('p', { class: 'ly', text: l[1] || '♪', onclick: () => { if (YV.cur && YV.cur.id === L.id) { YV.seekTo(l[0] - L.off); L.hands = 0; } } })));
      const move = (s) => () => { L.off += s; val.textContent = offText(); };
      const offText = () => L.off ? (L.off > 0 ? '+' : '−') + Math.abs(L.off).toFixed(1).replace('.', ',') + ' s' : 'En su sitio';
      const val = h('span', { class: 'cm', text: offText() });
      tools.append(h('span', { class: 'cm', text: 'Ajustar' }), h('button', { text: '−', 'aria-label': 'Retrasar la letra medio segundo', title: 'La letra va adelantada', 'data-f': true, onclick: move(-0.5) }), val,
        h('button', { text: '+', 'aria-label': 'Adelantar la letra medio segundo', title: 'La letra va atrasada', 'data-f': true, onclick: move(0.5) }));
    } else if (d.tx) box.replaceChildren(h('div', { class: 'lytx', text: d.tx }));
    else box.replaceChildren(h('div', { class: 'cm', text: d.in ? 'Esta canción es instrumental.' : 'No hay letra de esta canción en LRCLIB.' }));
  }
  setInterval(() => {   // resalta el verso que suena y lo mantiene a la vista
    const box = $('lyr'); if (!box || !L.d || !L.d.sy || !YV.cur || YV.cur.id !== L.id) return;
    const t = (YV.master().currentTime || 0) + L.off + 0.15, sy = L.d.sy; let i = -1;
    while (i + 1 < sy.length && sy[i + 1][0] <= t) i++;
    if (i === L.cur) return;
    const ps = box.children; if (ps[L.cur]) ps[L.cur].classList.remove('on'); L.cur = i;
    if (!ps[i]) return; ps[i].classList.add('on');
    if (Date.now() - L.hands > 4000) box.scrollTo({ top: ps[i].offsetTop - box.clientHeight * 0.38, behavior: 'smooth' });
  }, 150);
  // Cabecera de la lista: cuántas hay y vaciarla (pregunta antes, aquí mismo: en la tele no hay ventanas de aviso)
  let asking = false;
  function paintHead(focus) {
    const b = $('mqh'); if (!b) return; const n = M.q.length;
    if (!n) { asking = false; b.replaceChildren(h('span', { class: 'cm', text: 'La lista está vacía. Busca una canción para empezar.' })); return; }
    const many = n === 1 ? '1 canción' : n + ' canciones';
    if (asking) b.replaceChildren(h('span', { text: '¿Quitar ' + (n === 1 ? 'la canción' : 'las ' + many) + '? Se vacía también en el móvil.' }),
      h('button', { text: 'Cancelar', 'data-f': true, onclick: () => { asking = false; paintHead(true); } }),
      h('button', { class: 'danger', text: 'Vaciar', 'data-f': true, onclick: () => { asking = false; mAct('music.clear').then((s) => { if (s) toast('Lista vaciada'); }); } }));
    else b.replaceChildren(h('span', { class: 'cm', text: many }), h('button', { class: 'ghost', icon: 'download', 'data-f': true, onclick: () => dlOpen({ t: many }, 'l') }, h('span', { text: 'Descargar lista' })), h('button', { class: 'ghost', icon: 'trash', 'data-f': true, onclick: () => { asking = true; paintHead(true); } }, h('span', { text: 'Vaciar lista' })));
    if (focus) b.querySelector('button').focus();
  }
  function showTab() {
    const on = lyrOn(); if (!$('mtabs')) return;
    $('mtabs').querySelectorAll('button').forEach((b, i) => { b.classList.toggle('on', (i === 1) === on); b.setAttribute('aria-pressed', String((i === 1) === on)); });
    $('mlist').classList.toggle('hidden', on); $('mlyr').classList.toggle('hidden', !on);
    const b = $('mletra'); if (b) b.classList.toggle('on', on);
    if (on) { loadLyr(mcur()); if (!mcur()) paintLyr(); }
  }
  function setTab(on) { setPref('letra', on ? '1' : '0'); showTab(); if (on && window.innerWidth <= 900) $('mtabs').scrollIntoView({ block: 'start', behavior: 'smooth' }); }

  // Ventana flotante con los resultados: por delante de la lista, desde el buscador hasta el fondo de la pantalla
  const resOpen = () => { const r = $('mres'); return !!r && !r.classList.contains('hidden'); };
  function placeRes() {
    if (!resOpen()) return;
    const b = document.querySelector('.msb').getBoundingClientRect(), r = $('mres').style;
    r.left = b.left + 'px'; r.width = b.width + 'px'; r.top = Math.max($('view').getBoundingClientRect().top, b.bottom + 8) + 'px';
  }
  function openRes() {
    const m = document.querySelector('.msb'); $('mres').classList.remove('hidden');
    if (window.innerHeight - m.getBoundingClientRect().bottom < window.innerHeight * 0.6) m.scrollIntoView({ block: 'start' });   // en pantallas estrechas el buscador queda abajo
    placeRes();
  }
  function closeRes(focus) { if (!resOpen()) return; $('mres').classList.add('hidden'); if (focus) $('msearch').focus({ preventScroll: true }); }
  window.addEventListener('resize', placeRes); view.addEventListener('scroll', placeRes, { passive: true });
  document.addEventListener('pointerdown', (e) => { if (resOpen() && !e.target.closest('#mres,.msb')) closeRes(); });

  function songRow(c) {
    return h('div', { class: 'song' }, h('img', { src: thumb(c.id), alt: '', loading: 'lazy' }),
      h('div', { class: 'si' }, h('div', { class: 'ct', text: c.t }), h('div', { class: 'cm', text: [c.c, c.d ? YV.fmt(c.d) : ''].filter(Boolean).join(' · ') })),
      h('button', { icon: 'play', 'aria-label': 'Reproducir al final de la lista', 'data-f': true, onclick: () => mAct('music.playNow', c) }),
      h('button', { icon: 'plus', 'aria-label': 'Añadir al final', title: 'Añadir al final', 'data-f': true, onclick: () => mAct('music.add', c).then(() => toast('Añadida al final')) }),
      h('button', { icon: 'download', 'aria-label': 'Descargar', title: 'Descargar', 'data-f': true, onclick: () => dlOpen(c, 'a') }));
  }
  // ---------- DJ Opus: el botón y lo que está diciendo
  let djSay = '';
  const djText = () => djSay || (!M.dj || !M.dj.on ? 'Mezcla las canciones y te las presenta' : ['Solo mezcla', 'Habla poco', 'Presenta algunas', 'Habla en cada canción'][M.dj.lv]);
  function djCtl() {
    if (!M.dj) return null;   // versión de la app anterior a DJ Opus
    const on = M.dj.on;
    return h('div', { class: 'dj' + (on ? ' on' : '') },
      h('button', { class: 'djb', icon: 'dj', 'aria-pressed': String(on), 'data-f': true, onclick: () => mAct('dj', { on: !on }) }, h('span', { text: 'DJ Opus' })),
      on ? h('button', { class: 'djl', icon: 'mandos', 'aria-label': 'Cuánto habla DJ Opus', title: 'Cuánto habla: ' + ['nada', 'poco', 'normal', 'mucho'][M.dj.lv], 'data-f': true, onclick: () => mAct('dj', { lv: (M.dj.lv + 1) % 4 }) }) : null,
      h('div', { class: 'djs' + (djSay ? ' talk' : ''), id: 'djsay', role: 'status', text: djText() }));
  }
  YV.on.say = (t) => { djSay = t; const e = $('djsay'); if (e) { e.textContent = djText(); e.classList.toggle('talk', !!t); } };

  function paintMusic() {
    const left = $('mleft'), mq = $('mq'); if (!left || !mq) return;
    const c = mcur(), r = c ? (M.r[c.id] || 0) : 0, mp = YV.cur && YV.cur.mode === 'music';
    fill(left,
      h('div', { class: 'mcover' }, c ? h('img', { src: 'https://i.ytimg.com/vi/' + c.id + '/hqdefault.jpg', alt: '' }) : null),
      h('div', { class: 'mtitle', text: c ? c.t : 'No hay música sonando' }), h('div', { class: 'cm', text: c ? c.c : 'Elige una canción de tu lista o añade otras.' }),
      h('div', { class: 'mprow' }, h('span', { id: 'mcurt', text: '0:00' }),
        h('div', { class: 'mseek', onclick: (e) => { if (!YV.cur || YV.cur.mode !== 'music' || !YV.dur) return; const b = e.currentTarget.getBoundingClientRect(); YV.seekTo((e.clientX - b.left) / b.width * YV.dur); L.hands = 0; } }, h('div', { id: 'mseekf' })),
        h('span', { id: 'mdurt', text: c && c.d ? YV.fmt(c.d) : '0:00' })),
      h('div', { class: 'mctl' },
        h('button', { icon: 'shuffle', class: M.sh ? 'on' : '', 'aria-label': 'Aleatorio', title: 'Aleatorio: ' + (M.sh ? 'sí' : 'no'), 'data-f': true, onclick: () => mAct('music.shuffle') }),
        h('button', { icon: 'prev', 'aria-label': 'Anterior', 'data-f': true, onclick: () => mAct('music.prev') }),
        h('button', { class: 'big', id: 'mbig', icon: (mp && !YV.paused) ? 'pause' : 'play', 'aria-label': 'Reproducir o pausar', 'data-f': true, onclick: () => (mp ? mAct('music.toggle') : (M.i >= 0 ? mAct('music.play', { i: M.i }) : toast('La lista está vacía'))) }),
        h('button', { icon: 'next', 'aria-label': 'Siguiente', 'data-f': true, onclick: () => mAct('music.next') }),
        h('button', { icon: M.rp === 2 ? 'repeat1' : 'repeat', class: M.rp ? 'on' : '', 'aria-label': 'Repetir', title: 'Repetir: ' + ['no', 'la lista', 'esta canción'][M.rp || 0], 'data-f': true, onclick: () => mAct('music.repeat') })),
      h('div', { class: 'mctl' },
        h('button', { icon: 'up', class: r === 1 ? 'on' : '', 'aria-label': 'Me gusta', 'data-f': true, onclick: () => mAct('music.like') }),
        h('button', { icon: 'down', class: r === -1 ? 'on' : '', 'aria-label': 'No me gusta', 'data-f': true, onclick: () => mAct('music.dislike') }),
        h('button', { id: 'mletra', icon: 'letra', class: lyrOn() ? 'on' : '', 'aria-label': 'Ver la letra', title: 'Letra', 'data-f': true, onclick: () => setTab(!lyrOn()) }),
        c ? h('button', { icon: 'download', 'aria-label': 'Descargar esta canción', title: 'Descargar', 'data-f': true, onclick: () => dlOpen(Object.assign({ i: M.i }, c), 'a') }) : null),
      volCtl(h('div', { class: 'vol' })), djCtl(),
      h('label', { class: 'vibe' }, 'Ambiente (canciones automáticas' + (M.dj ? ' y DJ Opus)' : ')'),
        h('input', { type: 'text', value: M.vibe || '', placeholder: 'p. ej. años 80, alegre', 'data-f': true, onchange: (e) => mAct('music.vibe', { v: e.target.value }) })),
      M.st ? h('div', { class: 'cm', text: M.st }) : null);
    paintHead(); mq.replaceChildren();
    M.q.forEach((s, i) => mq.append(h('div', { class: 'song' + (i === M.i ? ' now' : '') },
      h('div', { class: 'qn', icon: i === M.i ? 'eq' : null, text: i === M.i ? null : String(i + 1) }),
      h('img', { src: thumb(s.id), alt: '', loading: 'lazy' }),
      h('a', { class: 'si', href: '#/music', tabindex: '0', onclick: (e) => { e.preventDefault(); mAct('music.play', { i: i }); } },
        h('div', { class: 'ct', text: s.t }), h('div', { class: 'cm', text: (s.x ? 'automática · ' : '') + s.c })),
      h('button', { icon: 'download', 'aria-label': 'Descargar', title: 'Descargar', 'data-f': true, onclick: () => dlOpen(Object.assign({ i: i }, s), 'a') }),
      h('button', { icon: 'x', 'aria-label': 'Quitar', title: 'Quitar de la lista', 'data-f': true, onclick: () => mAct('music.remove', { i: i }) }))));
    // Qué pasará al acabar la lista: con «repetir» puesto no se añaden canciones, y no se ve por qué
    if (M.q.length) mq.append(h('div', { class: 'mend' }, h('span', { class: 'cm', text: M.rp === 2 ? 'Se repite esta canción, así que no se añaden otras.' : M.rp ? 'Al acabar, la lista vuelve a empezar: con «repetir» no se añaden otras.' : 'Al acabar la lista se añaden solas canciones parecidas.' }),
      M.rp ? h('button', { text: 'Dejar de repetir', 'data-f': true, onclick: () => mAct('music.repeat', { v: 0 }) }) : null));
    showTab();
    const now = mq.querySelector('.now'); if (now && !mq.dataset.seen) { mq.dataset.seen = '1'; if (window.innerWidth > 900) now.scrollIntoView({ block: 'center' }); }
  }

  // Barra de música (abajo en todas las pantallas)
  function paintBar() {
    const bar = $('mbar'), c = mcur(), mp = YV.cur && YV.cur.mode === 'music';
    const video = YV.cur && !mp;   // con un vídeo puesto, o en la propia página de Música, la barra sobra
    const show = !!(c && !video && (mp || M.on) && route.name !== 'music'); bar.classList.toggle('hidden', !show); document.body.classList.toggle('has-mbar', show);
    if (!show) return;
    $('mart').src = 'https://i.ytimg.com/vi/' + c.id + '/default.jpg'; $('mttl').textContent = c.t; $('msub').textContent = c.c;
    YVicon.set($('m-play'), (mp && !YV.paused) ? 'pause' : 'play'); $('m-like').classList.toggle('on', (M.r[c.id] || 0) === 1);
    updateMode();
  }
  $('m-prev').onclick = () => mAct('music.prev'); $('m-next').onclick = () => mAct('music.next');
  $('m-play').onclick = () => (YV.cur && YV.cur.mode === 'music' ? mAct('music.toggle') : (M.i >= 0 && mAct('music.play', { i: M.i })));
  $('m-like').onclick = () => mAct('music.like');
  $('mbar').addEventListener('click', (e) => { if (!e.target.closest('button,.vol')) location.hash = '#/music'; });

  YV.on.tick = (s) => {
    const f = s.dur ? Math.min(100, s.pos / s.dur * 100) + '%' : '0%';
    if (YV.cur && YV.cur.mode === 'music') { const a = $('mfill'), b = $('mseekf'); if (a) a.style.width = f; if (b) { b.style.width = f; $('mcurt').textContent = YV.fmt(s.pos); $('mdurt').textContent = YV.fmt(s.dur); } const big = $('mbig'); if (big) YVicon.set(big, s.paused ? 'play' : 'pause'); YVicon.set($('m-play'), s.paused ? 'play' : 'pause'); }
  };

  // ---------- Reproductor: pantalla completa, junto a la ficha o en miniatura
  let mode = null, wantFull = false, lastCss = '';
  function setMode(m) {
    if (mode === m) return; mode = m;
    player.classList.remove('mode-full', 'mode-stage', 'mode-mini'); player.classList.add('mode-' + m);
    if (m !== 'stage') player.style.cssText = '';
    $('b-x').classList.toggle('hidden', m !== 'full' && m !== 'mini' && false);
  }
  function updateMode() {
    if (!YV.cur || YV.cur.mode === 'music') return;
    if (wantFull) return setMode('full');
    if (route.name === 'watch' && watchId === YV.cur.id) setMode('stage'); else setMode('mini');
  }
  YV.on.fs = () => { wantFull = !wantFull; if (!wantFull && document.fullscreenElement) document.exitFullscreen(); if (wantFull) YV.fullscreen(); updateMode(); };
  YV.on.openplayer = () => { if (YV.cur) location.hash = '#/watch/' + YV.cur.id; };
  setInterval(() => {   // el reproductor «sigue» al hueco de la ficha
    if (mode !== 'stage' || player.classList.contains('hidden')) return;
    const st = $('stage'); if (!st) { setMode('mini'); return; }
    const r = st.getBoundingClientRect();
    const css = 'left:' + r.left + 'px;top:' + r.top + 'px;width:' + r.width + 'px;height:' + r.height + 'px';
    if (css !== lastCss || !player.style.width) { lastCss = css; player.style.cssText = css; }   // solo si se ha movido
  }, 100);

  YV.on.play = (d) => {
    paintBar();
    if (d.mode === 'music') { YV.rpc('music', {}, 15000).then(setMusic).catch(() => {}); return; }
    // Pedido desde el móvil: se abre su ficha para ver el vídeo; en la tele, a pantalla completa
    wantFull = TV;
    if (!(route.name === 'watch' && watchId === d.id)) { cache[d.id] = cache[d.id] || { id: d.id, t: d.title, c: d.ch }; location.hash = '#/watch/' + d.id; }
    else { const ph = document.querySelector('#stage .stage-ph'); if (ph) ph.replaceChildren(); }
    updateMode();
  };
  YV.on.stop = () => { wantFull = false; paintBar(); const ph = document.querySelector('#stage .stage-ph'); if (ph && !ph.children.length) ph.append(h('div', { class: 'cm', text: 'Reproducción parada' })); };
  YV.on.error = () => {};

  // ---------- Móvil sin respuesta
  let first = true;
  YV.on.quality = (q) => toast('Conexión justa: bajo la calidad a ' + q + 'p');
  YV.on.online = (v) => {
    const b = $('offline');
    if (v) { b.classList.add('hidden'); if (!first && !$('view').querySelector('.card,.music,.cfg,.stage')) render(); first = false; return; }
    first = false;
    b.replaceChildren(h('span', { text: 'El móvil no contesta. Seguimos intentándolo; si no vuelve en unos segundos, abre yotuve en el móvil. ' }),
      h('button', { text: 'Reintentar', 'data-f': true, onclick: () => { YV.rpc('ping', {}, 12000).catch(() => {}); } }));
    b.classList.remove('hidden');
  };
  YV.on.conn = (ok) => { if (ok && YV.linked()) YV.rpc('ping', {}, 12000).then((d) => { YV.phone = d.name; if (d.music) setMusic(d.music); dlPoll(); }).catch(() => {}); };

  // ---------- Teclado y mando a distancia
  function visible(e) { const r = e.getBoundingClientRect(); return r.width > 0 && r.height > 0 && getComputedStyle(e).visibility !== 'hidden'; }
  function focusables() {
    if (dlg) return Array.from(dlg.el.querySelectorAll('button')).filter((e) => !e.disabled && visible(e));
    const inRes = resOpen();   // con los resultados abiertos, el mando no se va a lo de detrás
    return Array.from(document.querySelectorAll('#shell a[href], #shell button:not(.arr), #shell input, #shell [tabindex="0"], #player.mode-full button, #dls button')).filter((e) => !e.disabled && visible(e) && (!inRes || e.closest('#mres,.msb')));
  }
  function focusFirst() { const f = focusables().find((e) => e.closest('#view')) || focusables()[0]; if (f) f.focus({ preventScroll: true }); }
  function spatial(dir) {
    const cur = document.activeElement, all = focusables();
    if (!cur || cur === document.body || !all.includes(cur)) { focusFirst(); return; }
    const a = cur.getBoundingClientRect(), ax = a.left + a.width / 2, ay = a.top + a.height / 2;
    let best = null, bs = Infinity;
    all.forEach((e) => {
      if (e === cur) return; const r = e.getBoundingClientRect(), x = r.left + r.width / 2, y = r.top + r.height / 2;
      const dx = x - ax, dy = y - ay;
      const ok = dir === 'right' ? dx > 4 : dir === 'left' ? dx < -4 : dir === 'down' ? dy > 4 : dy < -4;
      if (!ok) return;
      const along = (dir === 'left' || dir === 'right') ? Math.abs(dx) : Math.abs(dy), perp = (dir === 'left' || dir === 'right') ? Math.abs(dy) : Math.abs(dx);
      const s = along + perp * 2.5; if (s < bs) { bs = s; best = e; }
    });
    if (best) { best.focus({ preventScroll: true }); best.scrollIntoView({ block: 'nearest', inline: 'nearest' }); }
  }
  const BACK = (e) => e.key === 'Escape' || e.key === 'Backspace' || e.key === 'XF86Back' || e.keyCode === 461 || e.keyCode === 10009;
  document.addEventListener('keydown', (e) => {
    if (!YV.linked() || document.body.classList.contains('in-app') === false) return;
    const t = e.target, typing = t && (t.tagName === 'INPUT' || t.tagName === 'TEXTAREA');
    const full = mode === 'full' && YV.cur && !player.classList.contains('hidden');
    if (dlg && BACK(e)) { e.preventDefault(); dlClose(); return; }
    if (dlg && !TV && e.key === 'Tab') { const f = focusables(), i = f.indexOf(t); e.preventDefault(); if (f.length) f[(i + (e.shiftKey ? f.length - 1 : 1)) % f.length].focus(); return; }
    if (resOpen() && !full && BACK(e) && !(e.key === 'Backspace' && (typing || !TV))) { e.preventDefault(); closeRes(true); return; }
    if (full) {
      YV.poke(); const k = e.key;
      if (k === ' ' || k === 'Enter' || k === 'MediaPlayPause' || k === 'k') { if (t && t.tagName === 'BUTTON' && k === 'Enter') return; e.preventDefault(); YV.toggle(); }
      else if (k === 'ArrowRight' || k === 'MediaTrackNext' || k === 'l') YV.seekBy(10);
      else if (k === 'ArrowLeft' || k === 'MediaTrackPrevious' || k === 'j') YV.seekBy(-10);
      else if (k === 'ArrowUp') YV.setVol(YV.vol() + 0.05);
      else if (k === 'ArrowDown') YV.setVol(YV.vol() - 0.05);
      else if (k === 'm') YV.mute();
      else if (k === 'f') YV.on.fs();
      else if (k === 'MediaStop') YV.stop();
      else if (BACK(e)) { e.preventDefault(); wantFull = false; if (document.fullscreenElement) document.exitFullscreen(); updateMode(); }
      return;
    }
    // Mando del volumen: izquierda/derecha lo mueven; en la tele, arriba/abajo pasan a otro control
    if (t && t.type === 'range') { if (TV && /^Arrow(Up|Down)$/.test(e.key)) { e.preventDefault(); spatial(e.key.slice(5).toLowerCase()); return; } if (!BACK(e)) return; }
    else if (typing) { if (e.key === 'Escape') t.blur(); return; }
    if (YV.cur && route.name === 'watch' && (e.key === ' ' || e.key === 'MediaPlayPause') && !(t && (t.tagName === 'BUTTON' || t.tagName === 'A'))) { e.preventDefault(); YV.toggle(); return; }
    if (e.key === 'MediaStop') { YV.stop(); return; }
    if (e.key === 'm' && !e.ctrlKey && !e.metaKey && !e.altKey) { YV.mute(); return; }
    if (TV && /^Arrow(Left|Right|Up|Down)$/.test(e.key)) { e.preventDefault(); spatial(e.key.slice(5).toLowerCase()); return; }
    if (BACK(e) && !(e.key === 'Backspace' && !TV)) { e.preventDefault(); if (route.name !== 'home') history.back(); }
  });

  if (YV.linked()) render();
})();
