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
    return a;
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
      const fail = (m) => { if (t === token && !(YV.cur && YV.cur.id === id)) stage.replaceChildren(h('div', { class: 'stage-ph' }, errBox('No se pudo reproducir: ' + m, () => render()))); };
      const say = () => { const x = stage.querySelector('.loading div:last-child'); if (x) x.textContent = 'El móvil está preparando el vídeo…'; };
      YV.rpc('play', c, 90000, say).then(() => setTimeout(() => fail('los enlaces no han llegado.'), 12000)).catch((e) => fail(e.message));
    }
    YV.rpc('video', c, 60000).then((d) => {
      if (t !== token) return;
      info.replaceChildren(h('h1', { class: 'wt', text: c.t || (YV.cur && YV.cur.title) || '' }));
      const meta = [d.views != null ? views(d.views) : (c.v != null ? views(c.v) : null), d.date, d.likes != null ? d.likes.toLocaleString('es-ES') + ' me gusta' : null].filter(Boolean).join(' · ');
      info.append(h('div', { class: 'wm', text: meta }),
        h('div', { class: 'wch' },
          d.av ? h('img', { class: 'av', src: d.av, alt: '' }) : h('div', { class: 'av ph' }),
          h('div', { class: 'wcn' }, h('b', { text: d.ch || c.c }), h('span', { text: subs(d.fol) })),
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
      h('div', null, h('button', { class: 'danger', text: 'Desvincular esta pantalla', 'data-f': true, onclick: () => { if (confirm('¿Desvincular esta pantalla?')) YV.unlink(); } }))));
  }

  // ---------- Música
  let M = { q: [], i: -1, on: false, sh: false, rp: 0, vibe: '', r: {} };
  const mAct = (m, a) => YV.rpc(m, a || {}, 30000).then((s) => { setMusic(s); return s; }).catch((e) => { toast(e.message); });
  function setMusic(s) { if (s && s.q) { M = s; paintMusic(); paintBar(); } }
  const mcur = () => M.q[M.i];
  function toast(t) { const e = h('div', { class: 'toast', text: t }); document.body.append(e); setTimeout(() => e.remove(), 3500); }

  function vMusic(_, t) {
    const left = h('div', { class: 'mleft', id: 'mleft' }), right = h('div', { class: 'mright', id: 'mright' });
    view.append(h('div', { class: 'music' }, left, right));
    const sin = h('input', { type: 'search', placeholder: 'Añadir canciones: busca o dícelo', id: 'msearch', 'data-f': true });
    const sres = h('div', { id: 'mres', class: 'mres' });
    const doS = () => { const q = sin.value.trim(); if (!q) return; sres.replaceChildren(spinner());
      YV.rpc('music.search', { q: q }, 45000).then((d) => { sres.replaceChildren(); remember(d.items).forEach((c) => sres.append(songRow(c))); if (!d.items.length) sres.append(h('div', { class: 'cm', text: 'Sin resultados' })); })
        .catch((e) => sres.replaceChildren(errBox(e.message))); };
    sin.addEventListener('keydown', (e) => { if (e.key === 'Enter') { e.preventDefault(); doS(); } });
    right.append(h('div', { class: 'msb' }, sin, SR ? h('button', { icon: 'mic', 'aria-label': 'Buscar por voz', 'data-f': true, onclick: () => voice((x) => { sin.value = x; doS(); }) }) : null,
      h('button', { icon: 'search', 'aria-label': 'Buscar', 'data-f': true, onclick: doS })), sres, h('h3', { text: 'Tu lista' }), h('div', { id: 'mq', class: 'mq' }));
    paintMusic();
    YV.rpc('music', {}, 20000).then((s) => { if (t === token) setMusic(s); }).catch((e) => { if (t === token) left.replaceChildren(errBox(e.message, () => render())); });
  }
  function songRow(c) {
    return h('div', { class: 'song' }, h('img', { src: thumb(c.id), alt: '', loading: 'lazy' }),
      h('div', { class: 'si' }, h('div', { class: 'ct', text: c.t }), h('div', { class: 'cm', text: [c.c, c.d ? YV.fmt(c.d) : ''].filter(Boolean).join(' · ') })),
      h('button', { icon: 'play', 'aria-label': 'Reproducir al final de la lista', 'data-f': true, onclick: () => mAct('music.playNow', c) }),
      h('button', { icon: 'plus', 'aria-label': 'Añadir al final', 'data-f': true, onclick: () => mAct('music.add', c).then(() => toast('Añadida al final')) }));
  }
  function paintMusic() {
    const left = $('mleft'), mq = $('mq'); if (!left || !mq) return;
    const c = mcur(), r = c ? (M.r[c.id] || 0) : 0, mp = YV.cur && YV.cur.mode === 'music';
    fill(left,
      h('img', { class: 'mcover', src: c ? 'https://i.ytimg.com/vi/' + c.id + '/hqdefault.jpg' : '', alt: '' }),
      h('div', { class: 'mtitle', text: c ? c.t : 'No hay música sonando' }), h('div', { class: 'cm', text: c ? c.c : 'Elige una canción de tu lista o añade otras.' }),
      h('div', { class: 'mseek' }, h('div', { id: 'mseekf' })),
      h('div', { class: 'mctl' },
        h('button', { icon: 'shuffle', class: M.sh ? 'on' : '', 'aria-label': 'Aleatorio', 'data-f': true, onclick: () => mAct('music.shuffle') }),
        h('button', { icon: 'prev', 'aria-label': 'Anterior', 'data-f': true, onclick: () => mAct('music.prev') }),
        h('button', { class: 'big', id: 'mbig', icon: (mp && !YV.paused) ? 'pause' : 'play', 'aria-label': 'Reproducir o pausar', 'data-f': true, onclick: () => (mp ? mAct('music.toggle') : (M.i >= 0 ? mAct('music.play', { i: M.i }) : toast('La lista está vacía'))) }),
        h('button', { icon: 'next', 'aria-label': 'Siguiente', 'data-f': true, onclick: () => mAct('music.next') }),
        h('button', { icon: M.rp === 2 ? 'repeat1' : 'repeat', class: M.rp ? 'on' : '', 'aria-label': 'Repetir', 'data-f': true, onclick: () => mAct('music.repeat') })),
      h('div', { class: 'mctl' },
        h('button', { icon: 'up', class: r === 1 ? 'on' : '', 'aria-label': 'Me gusta', 'data-f': true, onclick: () => mAct('music.like') }),
        h('button', { icon: 'down', class: r === -1 ? 'on' : '', 'aria-label': 'No me gusta', 'data-f': true, onclick: () => mAct('music.dislike') })),
      h('label', { class: 'vibe' }, 'Ambiente (para las canciones automáticas)',
        h('input', { type: 'text', value: M.vibe || '', placeholder: 'p. ej. años 80, alegre', 'data-f': true, onchange: (e) => mAct('music.vibe', { v: e.target.value }) })),
      M.st ? h('div', { class: 'cm', text: M.st }) : null);
    mq.replaceChildren();
    M.q.forEach((s, i) => mq.append(h('div', { class: 'song' + (i === M.i ? ' now' : '') },
      h('div', { class: 'qn', icon: i === M.i ? 'eq' : null, text: i === M.i ? null : String(i + 1) }),
      h('img', { src: thumb(s.id), alt: '', loading: 'lazy' }),
      h('a', { class: 'si', href: '#/music', tabindex: '0', onclick: (e) => { e.preventDefault(); mAct('music.play', { i: i }); } },
        h('div', { class: 'ct', text: s.t }), h('div', { class: 'cm', text: (s.x ? 'automática · ' : '') + s.c })),
      h('button', { icon: 'x', 'aria-label': 'Quitar', 'data-f': true, onclick: () => mAct('music.remove', { i: i }) }))));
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
  $('mbar').addEventListener('click', (e) => { if (!e.target.closest('button')) location.hash = '#/music'; });

  YV.on.tick = (s) => {
    const f = s.dur ? Math.min(100, s.pos / s.dur * 100) + '%' : '0%';
    if (YV.cur && YV.cur.mode === 'music') { const a = $('mfill'), b = $('mseekf'); if (a) a.style.width = f; if (b) b.style.width = f; const big = $('mbig'); if (big) YVicon.set(big, s.paused ? 'play' : 'pause'); YVicon.set($('m-play'), s.paused ? 'play' : 'pause'); }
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
  YV.on.conn = (ok) => { if (ok && YV.linked()) YV.rpc('ping', {}, 12000).then((d) => { YV.phone = d.name; if (d.music) setMusic(d.music); }).catch(() => {}); };

  // ---------- Teclado y mando a distancia
  function visible(e) { const r = e.getBoundingClientRect(); return r.width > 0 && r.height > 0 && getComputedStyle(e).visibility !== 'hidden'; }
  function focusables() {
    return Array.from(document.querySelectorAll('#shell a[href], #shell button:not(.arr), #shell input, #shell [tabindex="0"], #player.mode-full button')).filter((e) => !e.disabled && visible(e));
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
    if (full) {
      YV.poke(); const k = e.key;
      if (k === ' ' || k === 'Enter' || k === 'MediaPlayPause' || k === 'k') { if (t && t.tagName === 'BUTTON' && k === 'Enter') return; e.preventDefault(); YV.toggle(); }
      else if (k === 'ArrowRight' || k === 'MediaTrackNext' || k === 'l') YV.seekBy(10);
      else if (k === 'ArrowLeft' || k === 'MediaTrackPrevious' || k === 'j') YV.seekBy(-10);
      else if (k === 'ArrowUp') { vid.volume = $('aud').volume = Math.min(1, YV.master().volume + 0.1); }
      else if (k === 'ArrowDown') { vid.volume = $('aud').volume = Math.max(0, YV.master().volume - 0.1); }
      else if (k === 'f') YV.on.fs();
      else if (k === 'MediaStop') YV.stop();
      else if (BACK(e)) { e.preventDefault(); wantFull = false; if (document.fullscreenElement) document.exitFullscreen(); updateMode(); }
      return;
    }
    if (typing) { if (e.key === 'Escape') t.blur(); return; }
    if (YV.cur && route.name === 'watch' && (e.key === ' ' || e.key === 'MediaPlayPause') && !(t && (t.tagName === 'BUTTON' || t.tagName === 'A'))) { e.preventDefault(); YV.toggle(); return; }
    if (e.key === 'MediaStop') { YV.stop(); return; }
    if (TV && /^Arrow(Left|Right|Up|Down)$/.test(e.key)) { e.preventDefault(); spatial(e.key.slice(5).toLowerCase()); return; }
    if (BACK(e) && !(e.key === 'Backspace' && !TV)) { e.preventDefault(); if (route.name !== 'home') history.back(); }
  });

  if (YV.linked()) render();
})();
