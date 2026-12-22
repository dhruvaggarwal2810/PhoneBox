// Desktop Chromium renderer. Tablet sees JPEG frames in Desktop Mode, or runs natively in Tablet Mode.
(function () {
  const $ = id => document.getElementById(id);
  const key = localStorage.getItem('pbl-key') || '';
  const views = ['home', 'clock', 'photos', 'music', 'robot', 'apps', 'focus', 'notes', 'settings'];
  const faceClasses = {
    0: 'face-digital', 1: 'face-green', 2: 'face-orange', 3: 'face-calendar',
    4: 'face-liquid', 5: 'face-blush', 6: 'face-sky', 7: 'face-playful',
    8: 'face-hub', 9: 'face-world', 10: 'face-modular', 11: 'face-night',
    12: 'face-nightglass', 13: 'face-nightcurve'
  };
  const faceCycle = [2, 8, 1, 3, 4, 5, 6, 9, 10, 11, 12, 13, 7, 0];
  const themes = ['', 'midnight', 'orange', 'cream', 'sage', 'mint', 'ocean', 'silver', 'blush', 'champagne', 'arctic', 'slate', 'glass', 'warm'];
  const WORLD_ZONES = [
    { city: 'New Delhi', tz: 'Asia/Kolkata' },
    { city: 'London', tz: 'Europe/London' },
    { city: 'Tokyo', tz: 'Asia/Tokyo' },
    { city: 'New York', tz: 'America/New_York' }
  ];

  let view = localStorage.getItem('desk-view') || 'clock';
  let theme = localStorage.getItem('desk-theme') || '';
  if (!themes.includes(theme)) theme = '';
  let layoutMode = localStorage.getItem('desk-layout') || 'desk';
  let nightMode = localStorage.getItem('desk-night') || 'no';
  let hideDelay = Number(localStorage.getItem('desk-hide-delay') || 5);
  let timeFormat = localStorage.getItem('desk-time-format') || '12';
  const rawFace = localStorage.getItem('desk-face');
  let face = rawFace === null ? 2 : Number(rawFace);
  if (!faceClasses[face]) face = 2;
  if (localStorage.getItem('desk-design') !== 'orange-v2') {
    face = 2; view = 'clock';
    localStorage.setItem('desk-design', 'orange-v2');
    localStorage.setItem('desk-face', '2'); localStorage.setItem('desk-view', 'clock');
  }

  let settings = {
    theme, layout: layoutMode,
    clock: { face: 'orange', style: 'sf', weight: 'bold', size: 'large', position: 'center', showDate: true, showSeconds: false, showAmPm: false, dynamicDayPhase: false, worldCities: ['New Delhi', 'London', 'Tokyo', 'New York'] },
    music: { layout: 'split', autoLyrics: true, lyricSize: 'large', lyricOffset: 2.75, visualizer: 'bars', autoMusicMode: false },
    routines: { morning: { enabled: false, start: '06:30', view: 'clock', face: 'sky', theme: 'cream' }, work: { enabled: false, start: '09:30', view: 'home', face: 'hub', theme: '' }, music: { enabled: false, view: 'music' }, evening: { enabled: false, start: '18:30', view: 'photos', theme: 'warm' }, night: { enabled: false, start: '22:30', view: 'clock', face: 'night', theme: 'midnight' } },
    performance: { tier: 'balanced', hideDelay: 5, reducedMotion: false, highContrast: false, largeText: false, dimLevel: 0 },
    widgets: [], favorites: []
  };

  let focus;
  try { focus = JSON.parse(localStorage.getItem('desk-focus')); } catch (_) {}
  if (!focus || !Number.isFinite(focus.duration) || !Number.isFinite(focus.left) || !Number.isFinite(focus.end) ||
      focus.duration <= 0 || focus.duration > 86400 || focus.left < 0 || focus.left > focus.duration || focus.end < 0) {
    focus = { duration: 1500, left: 1500, end: 0 };
  }
  focus.updated = Number.isFinite(focus.updated) ? focus.updated : 0;

  let history = [], lastSample = 0, lastState = {}, media = {}, mediaAt = 0, controlling = false, controlsHidden = true;
  let photoRevision = '', foregroundRevision = '', artwork = '', lastDigits = {}, lastMonthKey = '';
  let lyricsOpen = localStorage.getItem('desk-lyrics') === 'yes', lyricsFull = false;
  let lyricsKey = '', lyricsData = { synced: [], plain: '' }, activeLyric = -1;
  let lyricOffset = Number(localStorage.getItem('desk-lyric-offset-v3') || 2.75);
  if (!Number.isFinite(lyricOffset)) lyricOffset = 2.75;
  let lyricSize = localStorage.getItem('desk-lyric-size') || 'large';
  let albumItems = [], albumIdx = 0, lastAlbumRotate = 0, noteSaveTimer = null, weatherData = {};
  let wallpaperCatalog = [], activeWpCategory = 'All', selectedWpUrl = localStorage.getItem('desk-wp-url') || '';
  let viewBusy = false, viewChanged = 0, viewQueue = Promise.resolve();
  let notePending = localStorage.getItem('desk-note-pending') === 'yes', noteSending = false;
  let focusPending = localStorage.getItem('desk-focus-pending') === 'yes', focusSending = false;
  let lyricsFollow = true, lyricsRetry = 0, lyricsGeneration = 0, manualOverrideAt = 0;
  let lyricWordSpans = [], lastWordKey = '';
  let prodData = { todos: [], reminders: [] }, swStart = 0, swElapsed = 0, swRunning = false;
  function escHtml(s) {
    return String(s ?? '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;').replace(/'/g, '&#39;');
  }

  const SVG_NS = 'http://www.w3.org/2000/svg';
  const GLYPHS = {
    '0': { w: 66, d: '<rect x="13" y="14" width="40" height="104" rx="20"/>' },
    '1': { w: 50, d: '<path d="M 14 28 L 32 14 L 32 118"/>' },
    '2': { w: 66, d: '<path d="M 14 36 C 14 14, 52 14, 52 38 C 52 60, 14 84, 14 118 L 54 118"/>' },
    '3': { w: 66, d: '<path d="M 15 26 C 20 13, 51 13, 51 37 C 51 54, 39 62, 27 62 C 43 62, 53 74, 53 96 C 53 118, 19 121, 13 105"/>' },
    '4': { w: 68, d: '<path d="M 46 118 L 46 14 L 12 88 L 58 88"/>' },
    '5': { w: 66, d: '<path d="M 52 14 L 17 14 L 15 58 C 23 49, 53 51, 53 84 C 53 115, 19 121, 13 105"/>' },
    '6': { w: 66, d: '<path d="M 49 24 C 42 12, 14 14, 14 58 L 14 90 C 14 117, 53 117, 53 89 C 53 64, 16 64, 14 84"/>' },
    '7': { w: 66, d: '<path d="M 13 14 L 53 14 L 25 118"/>' },
    '8': { w: 66, d: '<path d="M 33 62 C 15 62, 15 14, 33 14 C 51 14, 51 62, 33 62 C 13 62, 13 118, 33 118 C 53 118, 53 62, 33 62"/>' },
    '9': { w: 66, d: '<path d="M 17 106 C 23 120, 52 117, 52 74 L 52 42 C 52 15, 13 15, 13 43 C 13 68, 50 68, 52 48"/>' },
    ':': { w: 28, d: '<circle cx="12" cy="48" r="9.5" fill="currentColor" stroke="none"/><circle cx="12" cy="86" r="9.5" fill="currentColor" stroke="none"/>' }
  };

  function renderDigits(id, value, strokeWidth) {
    if (lastDigits[id] === value) return;
    lastDigits[id] = value;
    const node = $(id);
    if (!node) return;
    let x = 0, body = '';
    for (let i = 0; i < value.length; i++) {
      const ch = value[i], glyph = GLYPHS[ch];
      if (!glyph) continue;
      if (i > 0) x += (value[i - 1] === ':' || ch === ':' ? 8 : 11);
      body += `<g transform="translate(${x},0)">${glyph.d}</g>`;
      x += glyph.w;
    }
    node.innerHTML = `<span class="sr-only">${value}</span><svg viewBox="0 0 ${x} 132" aria-hidden="true" fill="none" stroke="currentColor" stroke-width="${strokeWidth}" stroke-linecap="round" stroke-linejoin="round">${body}</svg>`;
  }

  let tickLines = [];
  function buildTickRing() {
    const svg = $('tick-ring');
    if (!svg || tickLines.length) return;
    const cx = 120, cy = 120, R = 110;
    for (let i = 0; i < 60; i++) {
      const a = (i * 6 - 90) * Math.PI / 180;
      const cos = Math.cos(a), sin = Math.sin(a);
      const r = 1 / Math.pow(Math.pow(Math.abs(cos), 5.2) + Math.pow(Math.abs(sin), 5.2), 1 / 5.2);
      const len = i % 5 === 0 ? 11 : 7.5;
      const line = document.createElementNS(SVG_NS, 'line');
      line.setAttribute('x1', (cx + R * r * cos).toFixed(1));
      line.setAttribute('y1', (cy + R * r * sin).toFixed(1));
      line.setAttribute('x2', (cx + (R - len) * r * cos).toFixed(1));
      line.setAttribute('y2', (cy + (R - len) * r * sin).toFixed(1));
      line.setAttribute('stroke', 'currentColor');
      line.setAttribute('stroke-width', i % 5 === 0 ? '2.5' : '1.6');
      line.setAttribute('stroke-linecap', 'round');
      svg.appendChild(line);
      tickLines.push(line);
    }
  }

  function buildBlushRing() {
    const ring = $('blush-ring');
    if (!ring || ring.children.length) return;
    for (let n = 1; n <= 12; n++) {
      const a = (n * 30 - 90) * Math.PI / 180;
      const el = document.createElement('span');
      el.className = 'blush-num';
      el.textContent = String(n);
      el.style.left = (50 + 44 * Math.cos(a)).toFixed(2) + '%';
      el.style.top = (50 + 44 * Math.sin(a)).toFixed(2) + '%';
      ring.appendChild(el);
    }
  }

  function buildHubDial() {
    const svg = $('hub-dial-svg');
    if (!svg || svg.children.length) return;
    const cx = 110, cy = 110, rOut = 104;
    for (let i = 0; i < 60; i++) {
      const a = (i * 6 - 90) * Math.PI / 180;
      const major = i % 5 === 0, rIn = major ? 93 : 98;
      const line = document.createElementNS(SVG_NS, 'line');
      line.setAttribute('x1', (cx + rOut * Math.cos(a)).toFixed(1));
      line.setAttribute('y1', (cy + rOut * Math.sin(a)).toFixed(1));
      line.setAttribute('x2', (cx + rIn * Math.cos(a)).toFixed(1));
      line.setAttribute('y2', (cy + rIn * Math.sin(a)).toFixed(1));
      line.setAttribute('stroke', 'currentColor');
      line.setAttribute('stroke-width', major ? '2.4' : '1.1');
      line.setAttribute('opacity', major ? '0.95' : '0.6');
      svg.appendChild(line);
    }
    for (let n = 1; n <= 12; n++) {
      const a = (n * 30 - 90) * Math.PI / 180;
      const txt = document.createElementNS(SVG_NS, 'text');
      txt.setAttribute('x', (cx + 76 * Math.cos(a)).toFixed(1));
      txt.setAttribute('y', (cy + 76 * Math.sin(a) + 5.5).toFixed(1));
      txt.setAttribute('text-anchor', 'middle');
      txt.setAttribute('fill', 'currentColor');
      txt.setAttribute('font-size', '16');
      txt.setAttribute('font-weight', '600');
      txt.textContent = String(n);
      svg.appendChild(txt);
    }
  }

  function buildCalendar(date) {
    const monthKey = date.getFullYear() + '-' + date.getMonth() + '-' + date.getDate();
    if (monthKey === lastMonthKey) return;
    lastMonthKey = monthKey;
    $('cal-month').textContent = date.toLocaleDateString('en-US', { month: 'long', year: 'numeric' });
    const grid = $('cal-grid');
    grid.replaceChildren();
    ['S', 'M', 'T', 'W', 'T', 'F', 'S'].forEach(d => {
      const cell = document.createElement('div');
      cell.className = 'cal-dow'; cell.textContent = d; grid.appendChild(cell);
    });
    const firstDow = new Date(date.getFullYear(), date.getMonth(), 1).getDay();
    const daysInMonth = new Date(date.getFullYear(), date.getMonth() + 1, 0).getDate();
    const prevDays = new Date(date.getFullYear(), date.getMonth(), 0).getDate();
    for (let i = 0; i < 42; i++) {
      const cell = document.createElement('div'), dayNum = i - firstDow + 1;
      if (dayNum <= 0) { cell.className = 'cal-day muted'; cell.textContent = String(prevDays + dayNum); }
      else if (dayNum > daysInMonth) { cell.className = 'cal-day muted'; cell.textContent = String(dayNum - daysInMonth); }
      else { cell.className = dayNum === date.getDate() ? 'cal-day today' : 'cal-day'; cell.textContent = String(dayNum); }
      grid.appendChild(cell);
    }
  }

  function toast(message) {
    $('toast').textContent = message; $('toast').style.display = 'block';
    clearTimeout(toast.timeout); toast.timeout = setTimeout(() => $('toast').style.display = 'none', 3200);
  }
  async function api(path, body) {
    const hdrs = {
      'X-PhoneBox-Key': key,
      ...(path === '/api/state' ? { 'X-PhoneBox-Screen': view } : {}),
      ...(body ? { 'Content-Type': 'application/json' } : {})
    };
    const response = await fetch(path, { method: body ? 'POST' : 'GET', headers: hdrs, ...(body ? { body: JSON.stringify(body) } : {}), signal: AbortSignal.timeout(6000) });
    if (response.status === 409) {
      const conflict = await response.json().catch(() => null);
      const err = new Error('Sync conflict');
      err.status = 409;
      err.conflict = conflict;
      throw err;
    }
    if (!response.ok) throw new Error('The desktop companion is unavailable.');
    return response.json();
  }
  function isNightActive() {
    if (nightMode === 'yes') return true;
    if (nightMode === 'auto') { const h = new Date().getHours(); return h >= 22 || h < 7; }
    return false;
  }

  function applyStyle() {
    const perf = settings.performance || {};
    document.body.className = [
      theme, isNightActive() ? 'night' : '', 'view-' + view,
      faceClasses[face] || 'face-orange', controlsHidden ? 'controls-hidden' : '',
      'perf-' + (perf.tier || 'balanced'), perf.largeText ? 'large-text' : '',
      perf.highContrast ? 'high-contrast' : ''
    ].filter(Boolean).join(' ');
    $('dim-veil').style.opacity = String(Math.max(0, Math.min(0.75, (perf.dimLevel || 0) / 100)));
    $('analog-clock').style.display = face === 1 ? 'block' : 'none';
    $('big-clock').style.display = face === 0 ? 'flex' : 'none';
    $('page-music').classList.toggle('lyrics-open', lyricsOpen && !lyricsFull);
    $('page-music').classList.toggle('lyrics-full', lyricsFull);
    $('page-music').setAttribute('data-lyric-size', lyricSize);
    $('lyrics-toggle').classList.toggle('active', lyricsOpen || lyricsFull);
    $('lyric-offset-val').textContent = (lyricOffset >= 0 ? '+' : '') + lyricOffset.toFixed(2) + 's';
    $('music-viz').setAttribute('data-mode', (settings.music && settings.music.visualizer) || 'bars');
    window.__fastFrames = (view === 'music' && (lyricsOpen || lyricsFull) && media.status === 'Playing');
    window.__idleStatic = controlsHidden && (view === 'photos' || view === 'notes' ||
      (view === 'clock' && ![1, 5, 8, 9, 10].includes(face)) ||
      (view === 'music' && media.status !== 'Playing'));
    document.querySelectorAll('.face-picker [data-face]').forEach(btn => {
      btn.classList.toggle('selected', Number(btn.dataset.face) === face);
    });
    renderHomeLayout();
  }

  function renderHomeLayout() {
    const home = $('page-home'), surface = $('home-custom-surface');
    if (layoutMode === 'desk') {
      home.classList.remove('layout-alt');
      surface.hidden = true;
      return;
    }
    home.classList.add('layout-alt');
    surface.hidden = false;
    const now = new Date();
    const h = now.getHours(), m = now.getMinutes();
    const timeStr = timeFormat === '24' ? `${String(h).padStart(2,'0')}:${String(m).padStart(2,'0')}` : `${h % 12 || 12}:${String(m).padStart(2,'0')}`;
    const dateStr = now.toLocaleDateString('en-US', { weekday: 'long', month: 'long', day: 'numeric' });
    const wStr = weatherData.available ? `${weatherData.temp ?? '--'}° · ${weatherData.condition || ''}` : 'Weather loading';
    const src = selectedWpUrl || (photoRevision ? '/wallpaper/background?v=' + photoRevision : '/wallpapers/preset-city-night.jpg');
    if (layoutMode === 'minimal' || layoutMode === 'photo') {
      surface.innerHTML = `<div class="hc-minimal" style="height:100%"><img src="${escHtml(src)}" alt=""><div class="hc-overlay"><div class="hc-time">${escHtml(timeStr)}</div><div class="hc-sub">${escHtml(dateStr)}${layoutMode === 'minimal' && weatherData.available ? ' · ' + escHtml(wStr) : ''}</div></div></div>`;
      return;
    }
    const defs = {
      clock: { title: 'Time', val: timeStr, sub: dateStr, size: 'medium' },
      weather: { title: weatherData.city || 'Weather', val: weatherData.available ? `${weatherData.temp ?? '--'}°` : '--°', sub: weatherData.condition || 'Tap setup for city', size: 'small' },
      calendar: { title: 'Calendar', val: String(now.getDate()), sub: now.toLocaleDateString('en-US', { weekday: 'long', month: 'short' }), size: 'small' },
      music: { title: 'Now Playing', val: media.available ? (media.title || 'Track') : 'Idle', sub: media.available ? (media.artist || '') : 'Open a desktop player', size: 'medium' },
      photos: { title: 'Photos', val: 'Curated', sub: 'Depth & Albums', size: 'medium' },
      cpu: { title: 'CPU', val: Number.isFinite(lastState.cpu) ? `${Math.round(lastState.cpu)}%` : '--%', sub: lastState.host || 'Desktop', size: 'small' },
      memory: { title: 'Memory', val: lastState.memory ? `${lastState.memory.percent}%` : '--%', sub: lastState.memory ? `${(lastState.memory.used/1073741824).toFixed(1)} GB used` : '', size: 'small' },
      storage: { title: 'Storage', val: lastState.disk ? `${Math.round(lastState.disk.free/1073741824)} GB` : '--', sub: 'Free on drive', size: 'small' },
      network: { title: 'Network', val: speed(lastState.network?.down).join(' '), sub: 'Download', size: 'small' },
      focus: { title: 'Focus', val: $('focus-time').textContent, sub: focus.end ? 'Running' : 'Ready', size: 'small' },
      battery: { title: 'PC Battery', val: lastState.battery ? `${lastState.battery.percent}%` : 'AC Power', sub: lastState.battery ? (lastState.battery.charging ? 'Charging' : 'On battery') : 'Desktop power', size: 'small' },
      checklist: { title: 'Tasks', val: String((prodData.todos || []).filter(t => !t.done).length), sub: 'Open tasks', size: 'small' },
      notes: { title: 'Notes', val: 'Quick Note', sub: ($('desk-note').value || 'Empty note').slice(0, 40), size: 'medium' }
    };
    const list = layoutMode === 'modular'
      ? [{ id: 'clock', size: 'medium', visible: true }, { id: 'weather', size: 'small', visible: true }, { id: 'calendar', size: 'small', visible: true }, { id: 'music', size: 'medium', visible: true }, { id: 'photos', size: 'medium', visible: true }]
      : (settings.widgets && settings.widgets.length ? settings.widgets : Object.keys(defs).slice(0, 6).map(id => ({ id, size: defs[id].size, visible: true })));
    surface.innerHTML = `<div class="hc-grid">${list.filter(w => w.visible && defs[w.id]).map(w => {
      const d = defs[w.id];
      return `<div class="w-card w-${escHtml(w.size || d.size)}"><div class="w-title">${escHtml(d.title)}</div><div class="w-val">${escHtml(d.val)}</div><div class="w-sub">${escHtml(d.sub)}</div></div>`;
    }).join('')}</div>`;
  }

  function show(next, publish = false) {
    view = views.includes(next) ? next : 'home'; localStorage.setItem('desk-view', view);
    $('display-options').hidden = true; $('control-center').hidden = true; $('wallpaper-modal').hidden = true;
    views.forEach(id => $('page-' + id).classList.toggle('active', id === view));
    document.querySelectorAll('nav [data-view]').forEach(button => button.classList.toggle('selected', button.dataset.view === view));
    if (view === 'notes' && publish) $('desk-note').focus();
    if (view === 'settings') renderSettings();
    if (view === 'robot') startDeskRobot(); else stopDeskRobot();
    applyStyle();
    if (!controlsHidden) wakeControls();
    if (view === 'music' && (lyricsOpen || lyricsFull) && media.available && lyricsKey !== (media.title || '') + '|' + (media.artist || '')) loadLyrics(true);
    if (publish) {
      manualOverrideAt = Date.now();
      const requested = view; viewChanged = Date.now(); viewBusy = true;
      viewQueue = viewQueue.then(() => api('/api/view', {view: requested})).catch(()=>{}).finally(()=>{if(view===requested)viewBusy=false;});
    }
  }
  function hideControls() {
    clearTimeout(wakeControls.timeout);
    $('display-options').hidden = true; $('control-center').hidden = true; $('wallpaper-modal').hidden = true;
    controlsHidden = true; applyStyle();
  }
  function wakeControls() {
    controlsHidden = false; applyStyle(); clearTimeout(wakeControls.timeout);
    if (hideDelay > 0) wakeControls.timeout = setTimeout(() => {
      if (!$('display-options').hidden || !$('control-center').hidden || !$('wallpaper-modal').hidden) return;
      controlsHidden = true; applyStyle();
    }, hideDelay * 1000);
  }
  document.addEventListener('pointerdown', e => {
    if (!controlsHidden && e.target.closest('nav, header, .shortcuts, .face-picker, .face-label button, .lyrics-offset, .music-topbar, #display-options, #control-center, #wallpaper-modal')) wakeControls();
  }, true);
  document.addEventListener('click', e => {
    if (!controlsHidden && e.target.closest('nav, header, .shortcuts, .face-picker, .face-label button, .lyrics-offset, .music-topbar')) wakeControls();
  }, true);
  let swipePt = null;
  function startSwipe(x, y, target) { swipePt = { x, y, target }; }
  function endSwipe(x, y) {
    if (!swipePt) return;
    const dx = x - swipePt.x, dy = y - swipePt.y, tgt = swipePt.target;
    const sc = $('lyrics-scroll');
    const inLyrics = view === 'music' && (lyricsOpen || lyricsFull) && tgt && tgt.closest('#lyrics-scroll');
    const atBottom = sc ? (sc.scrollTop + sc.clientHeight >= sc.scrollHeight - 16) : true;
    const fromBottom = swipePt.y >= window.innerHeight * 0.55;
    swipePt = null;
    if (Math.abs(dy) > 36 && Math.abs(dy) > Math.abs(dx)) {
      if (dy < 0 && (!inLyrics || fromBottom || atBottom)) wakeControls();
      else if (dy > 0 && !controlsHidden && (!inLyrics || fromBottom)) hideControls();
      return;
    }
    if (Math.abs(dx) < 12 && Math.abs(dy) < 12 && controlsHidden) {
      if (!tgt || !tgt.closest('button, input, textarea, select, a, #wallpaper-modal, #control-center, #display-options')) wakeControls();
    }
  }
  document.addEventListener('dragstart', e => e.preventDefault());
  document.addEventListener('touchstart', e => { if (e.touches.length === 1) startSwipe(e.touches[0].clientX, e.touches[0].clientY, e.target); }, { passive: true });
  document.addEventListener('touchend', e => { if (e.changedTouches.length) endSwipe(e.changedTouches[0].clientX, e.changedTouches[0].clientY); }, { passive: true });
  document.addEventListener('pointerdown', e => { if (e.pointerType !== 'touch') startSwipe(e.clientX, e.clientY, e.target); }, true);
  document.addEventListener('pointerup', e => { if (e.pointerType !== 'touch') endSwipe(e.clientX, e.clientY); }, true);
  window.dashboardSwipe = direction => {
    if (direction === 'up') { wakeControls(); return; }
    if (direction === 'down') { hideControls(); return; }
    show(views[(views.indexOf(view) + (direction === 'left' ? 1 : views.length - 1)) % views.length], true);
  };
  document.querySelectorAll('[data-view]').forEach(button => button.onclick = () => show(button.dataset.view, true));
  $('theme').onclick = () => { $('display-options').hidden = !$('display-options').hidden; wakeControls(); };
  $('display-theme').value = theme; $('display-layout').value = layoutMode; $('display-time').value = timeFormat; $('display-hide').value = String(hideDelay);
  $('display-theme').onchange = () => { theme = $('display-theme').value; localStorage.setItem('desk-theme', theme); applyStyle(); api('/api/settings', { theme }).catch(()=>{}); };
  $('display-layout').onchange = () => { layoutMode = $('display-layout').value; localStorage.setItem('desk-layout', layoutMode); applyStyle(); api('/api/settings', { layout: layoutMode }).catch(()=>{}); };
  $('display-time').onchange = () => { timeFormat = $('display-time').value; localStorage.setItem('desk-time-format', timeFormat); tick(); };
  $('display-hide').onchange = () => { hideDelay = Number($('display-hide').value); localStorage.setItem('desk-hide-delay', String(hideDelay)); wakeControls(); };
  $('display-close').onclick = () => { $('display-options').hidden = true; wakeControls(); };
  $('night').onclick = () => {
    nightMode = nightMode === 'no' ? 'yes' : nightMode === 'yes' ? 'auto' : 'no';
    localStorage.setItem('desk-night', nightMode); applyStyle();
    toast(nightMode === 'auto' ? 'Night mode: Auto (22:00–07:00)' : nightMode === 'yes' ? 'Night mode: On' : 'Night mode: Off');
  };
  $('clock-style').onclick = () => {
    manualOverrideAt = Date.now();
    const idx = faceCycle.indexOf(face); face = faceCycle[(idx + 1) % faceCycle.length];
    localStorage.setItem('desk-face', String(face)); applyStyle(); tick();
  };
  document.querySelectorAll('.face-picker [data-face]').forEach(btn => {
    btn.onclick = () => { manualOverrideAt = Date.now(); face = Number(btn.dataset.face); localStorage.setItem('desk-face', String(face)); applyStyle(); tick(); };
  });

  function value(id, number, unit) {
    const node = $(id); node.replaceChildren(document.createTextNode(String(number)));
    const small = document.createElement('small'); small.textContent = unit; node.append(small);
  }
  function speed(bytes) {
    if (!Number.isFinite(bytes)) return ['--', 'KB/s'];
    return bytes >= 1048576 ? [(bytes / 1048576).toFixed(1), 'MB/s'] : [(bytes / 1024).toFixed(bytes < 10240 ? 1 : 0), 'KB/s'];
  }
  function graph() {
    const context = $('cpu-chart').getContext('2d'); context.clearRect(0, 0, 160, 28);
    context.strokeStyle = '#e59b10'; context.lineWidth = 2; context.beginPath();
    history.forEach((n, i) => { const x = i * 160 / 39, y = 26 - n * .24; i ? context.lineTo(x,y) : context.moveTo(x,y); }); context.stroke();
  }
  function mediaPos() {
    if (!Number.isFinite(media.position)) return NaN;
    if (media.status !== 'Playing' || !mediaAt) return media.position;
    const elapsed = media.position + (Date.now() - mediaAt) / 1000;
    return media.duration > 0 ? Math.min(media.duration, elapsed) : elapsed;
  }

  function updateDeskLiveBtn() {
    const btn = $('lyric-live'); if (!btn) return;
    btn.classList.toggle('hot', !lyricsFollow && Boolean(lyricsData.synced?.length));
    btn.textContent = lyricsFollow ? 'Live' : 'Return to Live';
  }
  function renderLyricsList() {
    const list = $('lyrics-list'); activeLyric = -1; lyricsFollow = true; lyricWordSpans = []; lastWordKey = '';
    updateDeskLiveBtn();
    $('lyrics-scroll').scrollTop = 0;
    $('music-lyrics').classList.toggle('plain', !lyricsData.synced?.length);
    if (!media.available) { list.innerHTML = '<div class="lyric-empty">Play a song on your desktop to see lyrics.</div>'; return; }
    if (lyricsData.synced && lyricsData.synced.length) {
      const frag = document.createDocumentFragment();
      let prevTime = 0;
      lyricsData.synced.forEach((item, idx) => {
        if (item.time - prevTime >= 12.0) {
          const gap = document.createElement('div'); gap.className = 'lyric-gap'; gap.textContent = '• • •';
          frag.appendChild(gap);
        }
        prevTime = item.time;
        const d = document.createElement('div'); d.className = 'lyric-line'; d.dataset.lyrIdx = String(idx);
        const spans = [];
        if (item.words && item.words.length) {
          item.words.forEach(w => { const s = document.createElement('span'); s.textContent = w.text; d.appendChild(s); spans.push(s); });
        } else {
          item.text.split(/(\s+)/).forEach(part => {
            if (!part) return;
            if (/^\s+$/.test(part)) d.appendChild(document.createTextNode(part));
            else { const s = document.createElement('span'); s.textContent = part; d.appendChild(s); spans.push(s); }
          });
        }
        lyricWordSpans[idx] = spans;
        d.onclick = () => {
          lyricsFollow = true; updateDeskLiveBtn(); activeLyric = -1;
          if (media.available && media.canSeek) {
            media.position = item.time; mediaAt = Date.now();
            syncLyrics(); control({ kind: 'media', action: 'seek', position: Math.max(0, Math.floor(item.time)) });
          } else { syncLyrics(); }
        };
        frag.appendChild(d);
      });
      list.replaceChildren(frag);
    } else if (lyricsData.plain) {
      list.replaceChildren(...lyricsData.plain.split(/\r?\n/).filter(Boolean).map(line => { const d = document.createElement('div'); d.className = 'lyric-line'; d.textContent = line; return d; }));
    } else {
      list.innerHTML = '<div class="lyric-empty">Instrumental or no synced lyrics available.</div>';
    }
    syncLyrics();
  }
  function syncLyricWords(idx, pos) {
    const synced = lyricsData.synced || [], spans = lyricWordSpans[idx];
    if (!spans || !spans.length || !synced[idx]) return;
    const item = synced[idx];
    const nextTime = idx + 1 < synced.length ? synced[idx + 1].time : (media.duration > item.time ? media.duration : item.time + 4);
    const dur = Math.max(0.8, Math.min(9, nextTime - item.time));
    let sung = 0;
    if (item.words && item.words.length === spans.length) {
      for (let i = 0; i < item.words.length; i++) { if (item.words[i].time <= pos) sung = i + 1; else break; }
    } else {
      sung = Math.max(1, Math.ceil(Math.max(0, Math.min(1, (pos - item.time) / dur)) * spans.length));
    }
    const wk = idx + ':' + sung;
    if (wk === lastWordKey) return;
    lastWordKey = wk;
    spans.forEach((s, i) => { s.className = i < sung ? 'lyric-word sung' : 'lyric-word'; });
  }
  function syncLyrics() {
    if ((!lyricsOpen && !lyricsFull) || view !== 'music') return;
    const synced = lyricsData.synced || [], list = $('lyrics-list');
    if (!synced.length || !list.children.length) return;
    const rawPos = mediaPos(); if (!Number.isFinite(rawPos)) return;
    const pos = rawPos + (media.status === 'Playing' ? lyricOffset : 0);
    let idx = -1;
    for (let i = 0; i < synced.length; i++) { if (synced[i].time <= pos) idx = i; else break; }
    if (idx !== activeLyric) {
      activeLyric = idx; lastWordKey = '';
      let activeEl = null;
      Array.from(list.children).forEach(el => {
        if (el.dataset.lyrIdx === undefined) return;
        const i = Number(el.dataset.lyrIdx);
        el.classList.toggle('past', i < idx);
        el.classList.toggle('active', i === idx);
        el.classList.toggle('next', i === idx + 1);
        if (i === idx) activeEl = el;
        else if (lyricWordSpans[i]) lyricWordSpans[i].forEach(s => { s.className = ''; });
      });
      if (lyricsFollow && idx >= 0 && activeEl) {
        const box = $('lyrics-scroll');
        box.scrollTo({ top: Math.max(0, activeEl.offsetTop - box.clientHeight * 0.34), behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'instant' : 'smooth' });
      }
    }
    if (idx >= 0) syncLyricWords(idx, pos);
  }
  async function loadLyrics(forceKey) {
    if (!media.available) { lyricsKey = ''; lyricsData = { synced: [], plain: '' }; renderLyricsList(); return; }
    const trackKey = (media.title || '') + '|' + (media.artist || '');
    if (!forceKey && trackKey === lyricsKey) return;
    lyricsKey = trackKey; const generation = ++lyricsGeneration;
    lyricsData = { synced: [], plain: '' }; activeLyric = -1;
    $('lyrics-list').innerHTML = '<div class="lyric-empty">Loading lyrics...</div>';
    try {
      const res = await api('/api/lyrics');
      if (generation === lyricsGeneration && trackKey === ((media.title || '') + '|' + (media.artist || '')) && (!res.key || res.key === trackKey)) {
        lyricsData = res || { synced: [], plain: '' };
        lyricsRetry = lyricsData.synced?.length || lyricsData.plain ? 0 : Date.now() + 30000;
        renderLyricsList();
      }
    } catch (_) {
      if (generation !== lyricsGeneration) return;
      lyricsData = { synced: [], plain: '' }; lyricsRetry = Date.now() + 8000;
      $('lyrics-list').innerHTML = '<div class="lyric-empty">Lyrics unavailable. Retrying…</div>';
    }
  }
  $('lyrics-scroll').addEventListener('wheel', () => { lyricsFollow = false; updateDeskLiveBtn(); }, { passive: true });
  $('lyrics-scroll').addEventListener('touchstart', () => { lyricsFollow = false; updateDeskLiveBtn(); }, { passive: true });
  window.dashboardScroll = delta => {
    if (view === 'music' && (lyricsOpen || lyricsFull)) { lyricsFollow = false; updateDeskLiveBtn(); $('lyrics-scroll').scrollTop += delta; return; }
    if (delta > 0) wakeControls();
    else if (delta < 0 && !controlsHidden) hideControls();
  };
  $('lyric-live').onclick = () => { lyricsFollow = true; updateDeskLiveBtn(); activeLyric = -1; syncLyrics(); };
  $('lyrics-toggle').onclick = () => { lyricsFull = false; lyricsOpen = !lyricsOpen; localStorage.setItem('desk-lyrics', lyricsOpen ? 'yes' : 'no'); applyStyle(); if (lyricsOpen) loadLyrics(true); };
  $('music-full-lyrics').onclick = $('music-expand-btn').onclick = () => { lyricsFull = !lyricsFull; if (lyricsFull) lyricsOpen = true; applyStyle(); if (lyricsFull) loadLyrics(true); };
  $('music-full-back').onclick = () => { lyricsFull = false; lyricsOpen = true; applyStyle(); };
  $('music-nav-pill').onclick = $('music-full-nav').onclick = $('lyric-nav-btn').onclick = () => wakeControls();
  $('music-close-btn').onclick = () => { if (lyricsFull) { lyricsFull = false; applyStyle(); } else wakeControls(); };
  $('lyric-size-btn').onclick = () => {
    const order = ['small', 'large', 'xlarge'];
    lyricSize = order[(order.indexOf(lyricSize) + 1) % order.length];
    localStorage.setItem('desk-lyric-size', lyricSize); applyStyle();
  };
  $('lyric-slower').onclick = () => { lyricOffset = Math.max(-4, Math.round((lyricOffset - 0.25) * 100) / 100); localStorage.setItem('desk-lyric-offset-v3', String(lyricOffset)); applyStyle(); syncLyrics(); };
  $('lyric-faster').onclick = () => { lyricOffset = Math.min(6, Math.round((lyricOffset + 0.25) * 100) / 100); localStorage.setItem('desk-lyric-offset-v3', String(lyricOffset)); applyStyle(); syncLyrics(); };
  $('music-progress-hit').onclick = e => {
    if (!media.available || !media.canSeek || !media.duration) return;
    const rect = $('music-progress-hit').getBoundingClientRect();
    const frac = Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width));
    control({ kind: 'media', action: 'seek', position: Math.round(frac * media.duration) });
  };

  function updateViz() {
    const viz = $('music-viz');
    if (!viz.children.length) {
      for (let i = 0; i < 16; i++) viz.appendChild(document.createElement('span'));
    }
    const mode = (settings.music && settings.music.visualizer) || 'bars';
    if (mode === 'off' || media.status !== 'Playing') {
      for (let i = 0; i < viz.children.length; i++) viz.children[i].style.height = '4px';
      return;
    }
    const t = Date.now() / 220;
    for (let i = 0; i < viz.children.length; i++) {
      const h = 6 + Math.round(Math.abs(Math.sin(t + i * 0.65) * 15));
      viz.children[i].style.height = h + 'px';
    }
  }
  function renderMediaClock() {
    const pos = mediaPos();
    const format = v => Number.isFinite(v) ? Math.floor(v / 60) + ':' + String(Math.floor(v % 60)).padStart(2, '0') : '--:--';
    $('music-elapsed').textContent = format(pos);
    $('music-duration').textContent = Number.isFinite(media.duration) && Number.isFinite(pos) && media.duration > pos
      ? '-' + format(media.duration - pos) : format(media.duration);
    $('music-progress-fill').style.width = media.duration > 0 && Number.isFinite(pos) ? Math.max(0, Math.min(100, pos / media.duration * 100)) + '%' : '0%';
    syncLyrics(); updateViz();
  }
  function updateMedia(data) {
    const prevAvailable = media.available, prevKey = (media.title || '') + '|' + (media.artist || ''), prevPos = mediaPos(), wasPlaying = media.status === 'Playing';
    media = data || {}; mediaAt = Date.now();
    const nextKey = (media.title || '') + '|' + (media.artist || '');
    if (prevKey === nextKey && wasPlaying && media.status === 'Playing' && Number.isFinite(media.position) && Number.isFinite(prevPos)) {
      const drift = media.position - prevPos;
      if (drift > -1.35 && drift < 0.25) media.position = prevPos;
    }
    $('track').textContent = $('music-title').textContent = media.available ? media.title || 'Untitled track' : 'Nothing playing yet';
    const subArtist = media.available ? ((media.artist || 'Your Windows media player') + (media.album ? ' — ' + media.album : '')) : 'Play something in Spotify, Apple Music, or Chrome.';
    $('artist').textContent = media.available ? media.artist || 'Your Windows media player' : 'Open a music player on your desktop';
    $('music-artist').textContent = subArtist;
    $('music-full-meta').textContent = media.available ? ((media.title || 'Now Playing') + (media.artist ? ' • ' + media.artist : '')) : 'Now Playing';
    $('music-album-label').textContent = media.album ? media.album.toUpperCase() : 'NOW PLAYING';
    $('music-status').textContent = media.available ? (media.status || 'Ready') + ' · Audio plays on your desktop.' : 'Audio plays on your desktop.';
    if (Number.isFinite(media.volume)) $('vol-label').textContent = media.muted ? 'Muted' : media.volume + '%';
    const nextArtwork = media.artwork || '';
    if (nextArtwork !== artwork) {
      artwork = nextArtwork;
      for (const id of ['album-thumb', 'album-full']) {
        $(id).style.display = artwork ? 'block' : 'none';
        if (artwork) $(id).src = artwork; else $(id).removeAttribute('src');
      }
      const homeIcon = document.querySelector('.now-card .album svg'); if (homeIcon) homeIcon.style.display = artwork ? 'none' : 'block';
      const fullIcon = document.querySelector('#page-music .art-placeholder'); if (fullIcon) fullIcon.style.display = artwork ? 'none' : 'block';
      $('music-backdrop').style.backgroundImage = artwork ? `url("${artwork}")` : '';
    }
    if (settings.routines?.music?.enabled && !prevAvailable && media.available && media.status === 'Playing' && Date.now() - manualOverrideAt > 15000 && view !== 'music') {
      show('music');
    }
    const trackKey = (media.title || '') + '|' + (media.artist || '');
    if ((lyricsOpen || lyricsFull) && view === 'music' && (trackKey !== lyricsKey || (lyricsRetry && Date.now() >= lyricsRetry))) { lyricsRetry = 0; loadLyrics(true); }
    window.__fastFrames = (view === 'music' && (lyricsOpen || lyricsFull) && media.status === 'Playing');
    renderMediaClock();
    const iconId = media.status === 'Playing' ? '#i-pause' : '#i-play';
    document.querySelectorAll('.media-toggle').forEach(button => {
      const use = button.querySelector('use'); if (use) use.setAttribute('href', iconId);
      button.disabled = !media.available || media.canToggle === false;
    });
    $('media-shuffle').hidden = !media.canShuffle; $('media-shuffle').classList.toggle('active', Boolean(media.shuffle));
    $('media-repeat').hidden = !media.canRepeat; $('media-repeat').classList.toggle('active', media.repeat && media.repeat !== 'None');
    document.querySelectorAll('[data-media]').forEach(button => {
      const a = button.dataset.media;
      if (a === 'next') button.disabled = !media.available || media.canNext === false;
      else if (a === 'previous') button.disabled = !media.available || media.canPrevious === false;
    });
  }

  async function control(body) {
    if (controlling) return; controlling = true;
    try { const result = await api('/api/control', body); if (!result.ok) toast(result.error || 'This control is unavailable.'); }
    catch (error) { toast(error.message); }
    finally { controlling = false; }
  }
  document.querySelectorAll('.media-toggle').forEach(button => button.onclick = () => control({ kind: 'media', action: 'toggle' }));
  document.querySelectorAll('[data-media]').forEach(button => button.onclick = () => control({ kind: 'media', action: button.dataset.media }));
  document.querySelectorAll('[data-volume]').forEach(button => button.onclick = () => control({ kind: 'volume', action: button.dataset.volume }));
  document.querySelectorAll('[data-shortcut]').forEach(button => button.onclick = () => {
    toast('Opening ' + button.textContent.trim() + '...');
    control({ kind: 'shortcut', id: button.dataset.shortcut });
  });
  document.querySelectorAll('[data-hub-shortcut]').forEach(button => button.onclick = () => control({ kind: 'shortcut', id: button.dataset.hubShortcut }));

  let photoOptions = { mode: 'auto', interval: 30, x: 50, y: 50, clock: 'top', shade: 15 };
  function applyPhotoOptions() {
    ['photo-background', 'photo-foreground', 'home-photo'].forEach(id => { $(id).style.objectPosition = photoOptions.x + '% ' + photoOptions.y + '%'; });
    $('photo-background').style.filter = 'brightness(' + (1 - photoOptions.shade / 100) + ')';
    $('photo-time').style.display = photoOptions.clock === 'off' ? 'none' : 'flex';
    $('photo-time').style.top = photoOptions.clock === 'center' ? '40%' : photoOptions.clock === 'bottom' ? '68%' : '3%';
    $('photo-foreground').style.display = foregroundRevision && photoOptions.mode !== 'slideshow' && !selectedWpUrl ? 'block' : 'none';
  }
  const builtinPhotos = ['/wallpapers/unsplash-starry-alp.jpg', '/wallpapers/unsplash-yosemite.jpg', '/wallpapers/unsplash-lake-dusk.jpg', '/wallpapers/unsplash-ocean-silk.jpg'];
  function applyPhotoSource(forceSlide) {
    if (selectedWpUrl) {
      $('photo-background').src = $('home-photo').src = selectedWpUrl;
      $('apps-backdrop').style.backgroundImage = `url("${selectedWpUrl}")`;
      $('photo-hint').textContent = 'Wallpaper Library';
      return;
    }
    if (photoRevision && photoOptions.mode !== 'slideshow') {
      const source = '/wallpaper/background?v=' + photoRevision;
      $('photo-background').src = $('home-photo').src = source;
      $('apps-backdrop').style.backgroundImage = `url("${source}")`;
      $('photo-hint').textContent = '';
      return;
    }
    const pool = albumItems.length ? albumItems : builtinPhotos;
    if (forceSlide) albumIdx = (albumIdx + 1) % pool.length;
    const source = pool[albumIdx % pool.length];
    $('photo-background').src = $('home-photo').src = source;
    $('apps-backdrop').style.backgroundImage = `url("${source}")`;
    $('photo-hint').textContent = pool.length > 1 ? `Photo ${(albumIdx % pool.length) + 1} of ${pool.length}` : 'Curated & local photos';
  }
  $('page-photos').onclick = e => {
    if (e.target.closest('button')) return;
    if (controlsHidden) wakeControls(); else hideControls();
  };
  $('photo-next-btn').onclick = () => {
    selectedWpUrl = ''; localStorage.removeItem('desk-wp-url');
    if (!photoRevision || photoOptions.mode === 'slideshow') { lastAlbumRotate = Date.now(); applyPhotoSource(true); }
  };
  $('photo-nav-btn').onclick = () => wakeControls();

  /* Control Center & Wallpaper Library */
  $('open-cc').onclick = () => { renderControlCenter(); $('control-center').hidden = false; wakeControls(); };
  $('cc-close').onclick = () => { $('control-center').hidden = true; };
  function renderControlCenter() {
    $('cc-body').innerHTML = `
      <div class="cc-tile"><div class="w-title">Media &amp; Volume</div><div class="cc-btns"><button data-cc-vol="down">Vol −</button><button data-cc-vol="mute">Mute</button><button data-cc-vol="up">Vol +</button><button data-cc-media="toggle">Play/Pause</button></div></div>
      <div class="cc-tile"><div class="w-title">Display &amp; Night</div><div class="cc-btns"><button id="cc-night">Night: ${nightMode}</button><button id="cc-dim">Dim: ${settings.performance?.dimLevel || 0}%</button><button id="cc-wall">Wallpapers</button></div></div>
      <div class="cc-tile"><div class="w-title">Quick Clock Faces</div><div class="cc-btns"><button data-cc-f="2">Orange</button><button data-cc-f="8">Hub</button><button data-cc-f="1">Green</button><button data-cc-f="9">World</button><button data-cc-f="11">Night</button></div></div>
      <div class="cc-tile"><div class="w-title">Workspace</div><div class="cc-btns"><button id="cc-notes">Notes</button><button id="cc-settings">Settings</button><button id="cc-apps">Apps</button></div></div>`;
    $('cc-body').querySelectorAll('[data-cc-vol]').forEach(b => b.onclick = () => control({ kind: 'volume', action: b.dataset.ccVol }));
    $('cc-body').querySelectorAll('[data-cc-media]').forEach(b => b.onclick = () => control({ kind: 'media', action: b.dataset.ccMedia }));
    $('cc-body').querySelectorAll('[data-cc-f]').forEach(b => b.onclick = () => { face = Number(b.dataset.ccF); localStorage.setItem('desk-face', String(face)); show('clock', true); });
    $('cc-night').onclick = () => { $('night').click(); renderControlCenter(); };
    $('cc-dim').onclick = () => { settings.performance.dimLevel = ((settings.performance.dimLevel || 0) + 25) % 100; applyStyle(); renderControlCenter(); };
    $('cc-wall').onclick = () => { $('control-center').hidden = true; openWallpaperLib(); };
    $('cc-notes').onclick = () => show('notes', true);
    $('cc-settings').onclick = () => show('settings', true);
    $('cc-apps').onclick = () => show('apps', true);
  }

  $('open-wallpaper-lib').onclick = openWallpaperLib;
  $('wp-close').onclick = () => { $('wallpaper-modal').hidden = true; };
  $('wp-menu').onclick = () => { $('wallpaper-modal').hidden = true; wakeControls(); };
  async function openWallpaperLib() {
    $('wallpaper-modal').hidden = false;
    if (!wallpaperCatalog.length) {
      try { const res = await api('/api/wallpapers'); wallpaperCatalog = res.items || []; } catch (_) {}
    }
    const cats = ['All', 'Favorites', ...Array.from(new Set(wallpaperCatalog.map(i => i.category)))];
    $('wp-cats').innerHTML = cats.map(c => `<button class="${c === activeWpCategory ? 'selected' : ''}" data-cat="${escHtml(c)}">${escHtml(c)}</button>`).join('');
    $('wp-cats').querySelectorAll('button').forEach(b => b.onclick = () => { activeWpCategory = b.dataset.cat; openWallpaperLib(); });
    const favs = settings.favorites || [];
    const items = wallpaperCatalog.filter(i => activeWpCategory === 'All' || (activeWpCategory === 'Favorites' ? favs.includes(i.id) : i.category === activeWpCategory));
    $('wp-grid').innerHTML = items.map(i => `<button class="wp-item ${selectedWpUrl === i.url ? 'selected' : ''}" data-url="${escHtml(i.url)}"><img src="${escHtml(i.url)}" alt="${escHtml(i.name)}"><span>${escHtml(i.name)}</span></button>`).join('');
    $('wp-grid').querySelectorAll('button').forEach(b => b.onclick = () => {
      selectedWpUrl = b.dataset.url; localStorage.setItem('desk-wp-url', selectedWpUrl);
      applyPhotoSource(false); $('wallpaper-modal').hidden = true; toast('Wallpaper updated');
    });
  }

  /* Settings Screen */
  function renderSettings() {
    const perf = settings.performance || {}, mus = settings.music || {};
    $('settings-body').innerHTML = `
      <div class="set-card"><h2>Appearance &amp; Theme</h2>
        <div class="set-row"><span>Theme</span><select id="s-theme">${themes.map(t => `<option value="${t}" ${t===theme?'selected':''}>${t||'Graphite'}</option>`).join('')}</select></div>
        <div class="set-row"><span>Home Layout</span><select id="s-layout"><option value="desk">Desk Dashboard</option><option value="modular">Modular Widgets</option><option value="minimal">Minimal</option><option value="photo">Photo Display</option><option value="custom">Custom Widgets</option></select></div>
        <div class="set-row"><span>Large Text</span><input id="s-largetext" type="checkbox" ${perf.largeText?'checked':''}></div>
        <div class="set-row"><span>High Contrast</span><input id="s-contrast" type="checkbox" ${perf.highContrast?'checked':''}></div>
      </div>
      <div class="set-card"><h2>Clock &amp; Day Phases</h2>
        <div class="set-row"><span>Time Format</span><select id="s-tf"><option value="auto">Face default</option><option value="12">12-hour</option><option value="24">24-hour</option></select></div>
        <div class="set-row"><span>Dynamic Day Phase</span><input id="s-dayphase" type="checkbox" ${settings.clock?.dynamicDayPhase?'checked':''}></div>
        <div class="set-row"><span>Auto-hide Controls</span><select id="s-hide"><option value="5">5s</option><option value="10">10s</option><option value="20">20s</option><option value="0">Keep visible</option></select></div>
      </div>
      <div class="set-card"><h2>Music &amp; Lyrics</h2>
        <div class="set-row"><span>Visualizer</span><select id="s-viz"><option value="bars">Equalizer Bars</option><option value="off">Off</option></select></div>
        <div class="set-row"><span>Lyric Size</span><select id="s-lsize"><option value="small">Small</option><option value="large">Large</option><option value="xlarge">Extra Large</option></select></div>
        <div class="set-row"><span>Auto Music Screen</span><input id="s-automus" type="checkbox" ${settings.routines?.music?.enabled?'checked':''}></div>
      </div>
      <div class="set-card"><h2>Performance &amp; Connection</h2>
        <div class="set-row"><span>Render Tier</span><select id="s-tier"><option value="performance">Performance (Static)</option><option value="balanced">Balanced</option><option value="visual">Visual</option></select></div>
        <div class="set-row"><span>Host</span><span>${escHtml(lastState.host || 'Desktop')}</span></div>
      </div>`;
    $('s-layout').value = layoutMode; $('s-tf').value = timeFormat; $('s-hide').value = String(hideDelay);
    $('s-viz').value = mus.visualizer || 'bars'; $('s-lsize').value = lyricSize; $('s-tier').value = perf.tier || 'balanced';
  }
  $('settings-apply').onclick = async () => {
    theme = $('s-theme').value; layoutMode = $('s-layout').value; timeFormat = $('s-tf').value; hideDelay = Number($('s-hide').value); lyricSize = $('s-lsize').value;
    settings.theme = theme; settings.layout = layoutMode;
    settings.performance = { ...settings.performance, tier: $('s-tier').value, largeText: $('s-largetext').checked, highContrast: $('s-contrast').checked, hideDelay };
    settings.clock = { ...settings.clock, dynamicDayPhase: $('s-dayphase').checked, timeFormat };
    settings.music = { ...settings.music, visualizer: $('s-viz').value, lyricSize };
    settings.routines = { ...settings.routines, music: { ...(settings.routines?.music || {}), enabled: $('s-automus').checked } };
    localStorage.setItem('desk-theme', theme); localStorage.setItem('desk-layout', layoutMode);
    localStorage.setItem('desk-time-format', timeFormat); localStorage.setItem('desk-hide-delay', String(hideDelay)); localStorage.setItem('desk-lyric-size', lyricSize);
    applyStyle();
    try { await api('/api/settings', settings); toast('Settings applied'); } catch (_) { toast('Saved locally'); }
  };
  $('settings-reset').onclick = async () => {
    try {
      const res = await api('/api/settings/reset', {});
      settings = res; theme = res.theme || ''; layoutMode = res.layout || 'desk'; hideDelay = 5; timeFormat = (res.clock && res.clock.timeFormat) || '12';
      localStorage.setItem('desk-theme', theme); localStorage.setItem('desk-layout', layoutMode);
      localStorage.setItem('desk-time-format', timeFormat); localStorage.setItem('desk-hide-delay', String(hideDelay));
      renderSettings(); applyStyle(); toast('Defaults restored (notes & photos kept)');
    } catch (_) { toast('Could not reset defaults'); }
  };

  /* Poll desktop state */
  async function poll() {
    try {
      const data = await api('/api/state');
      lastState = data;
      $('computer-name').textContent = data.host || 'Your desktop';
      const stale = data.ageMs > 10000;
      const statusText = stale ? 'Reading is stale' : 'Desktop connected';
      $('live-status').textContent = $('clock-status').textContent = $('sky-status').textContent = statusText;
      $('live-status').classList.toggle('offline', stale);
      if (Number.isFinite(data.cpu)) {
        const cpuRounded = Math.round(data.cpu); value('cpu', cpuRounded, '%');
        if (lastSample !== data.at) { history.push(data.cpu); if (history.length > 40) history.shift(); graph(); }
      }
      lastSample = data.at;
      if (data.memory) { value('ram', data.memory.percent, '%'); $('ram-detail').textContent = (data.memory.used / 1073741824).toFixed(1) + ' of ' + (data.memory.total / 1073741824).toFixed(1) + ' GB'; }
      if (data.disk) { const freeGb = Math.round(data.disk.free / 1073741824); value('disk', freeGb, 'GB'); $('disk-detail').textContent = 'free on ' + data.disk.name + ' drive'; }
      const down = speed(data.network?.down), up = speed(data.network?.up);
      value('network', down[0], down[1]); $('upload').textContent = 'Up ' + up.join(' ');
      weatherData = data.weather || {};
      if (weatherData.available) {
        $('sky-temp').textContent = (weatherData.temp ?? '--') + '°';
        $('sky-host').textContent = weatherData.condition || 'Clear';
        $('sky-city').textContent = (weatherData.city || 'LOCAL WEATHER').toUpperCase();
        $('sky-hl').textContent = weatherData.high !== undefined ? `H:${weatherData.high}° L:${weatherData.low}°` : '';
        $('sky-vis').textContent = (weatherData.visibilityKm ?? '--') + ' km';
        $('sky-wind').textContent = (weatherData.wind ?? '--') + ' km/h';
        $('sky-hum').textContent = (weatherData.humidity ?? '--') + '%';
        $('sky-sun').textContent = weatherData.sunset || '--:--';
        $('home-weather').textContent = `· ${weatherData.temp ?? '--'}° ${weatherData.condition || ''}`;
        $('hub-city').textContent = weatherData.city || 'Local Weather';
        $('hub-temp').textContent = (weatherData.temp ?? '--') + '°';
        $('hub-cond').textContent = weatherData.condition || 'Clear';
        $('sky-forecast').innerHTML = (weatherData.forecast || []).slice(0, 3).map(f => `<div class="sky-fday"><strong>${escHtml(f.date.slice(5))}</strong><div>${escHtml(f.high ?? '--')}° / ${escHtml(f.low ?? '--')}°</div><div>${escHtml(f.condition)}</div></div>`).join('');
      } else {
        $('sky-host').textContent = data.host || 'Local';
        $('sky-city').textContent = 'SET CITY IN SETUP';
        $('hub-city').textContent = data.host || 'Local Weather';
        $('hub-temp').textContent = '--°'; $('hub-cond').textContent = 'Set city in setup';
      }
      if (data.settings) settings = { ...settings, ...data.settings };
      if (data.productivity) { prodData = data.productivity; renderTodos(); }
      updateMedia(data.media);
      if (data.displayView && views.includes(data.displayView) && data.displayView !== view && !viewBusy && Date.now() - viewChanged > 2200) show(data.displayView);
      if (data.focus && !focusPending && !focusSending && data.focus.updated >= focus.updated) {
        focus = data.focus; localStorage.setItem('desk-focus', JSON.stringify(focus)); renderFocus();
      } else if (data.focus === null && !focusPending && (focus.end || focus.left !== 1500 || focus.duration !== 1500)) saveFocus();
      if (focusPending) syncFocus();
      if (notePending) syncNote();
      else if (!noteSending && typeof data.note === 'string' && document.activeElement !== $('desk-note')) {
        $('desk-note').value = data.note; localStorage.setItem('desk-note', data.note);
      }
      const previousOptions = JSON.stringify(photoOptions);
      if (data.photoOptions) photoOptions = { ...photoOptions, ...data.photoOptions };
      const optionsChanged = previousOptions !== JSON.stringify(photoOptions);
      const nextAlbum = Array.isArray(data.album) ? data.album : [];
      const albumChanged = JSON.stringify(nextAlbum) !== JSON.stringify(albumItems);
      albumItems = nextAlbum;
      const photo = data.photo || {};
      if ((photo.background || '') !== photoRevision || albumChanged || optionsChanged) {
        photoRevision = photo.background || ''; lastAlbumRotate = Date.now(); applyPhotoSource(false);
      } else if ((!photoRevision || photoOptions.mode === 'slideshow') && photoOptions.mode !== 'single' && !selectedWpUrl && Date.now() - lastAlbumRotate > photoOptions.interval * 1000) {
        lastAlbumRotate = Date.now(); applyPhotoSource(true);
      }
      if ((photo.foreground || '') !== foregroundRevision) {
        foregroundRevision = photo.foreground || '';
        $('photo-foreground').style.display = foregroundRevision ? 'block' : 'none';
        if (foregroundRevision) $('photo-foreground').src = '/wallpaper/foreground?v=' + foregroundRevision;
      }
      applyPhotoOptions();
      if (layoutMode !== 'desk') renderHomeLayout();
    } catch (_) {
      $('live-status').textContent = $('clock-status').textContent = $('sky-status').textContent = 'Reconnecting to desktop';
      $('live-status').classList.add('offline');
      if (media.status === 'Playing') { media.position = mediaPos(); media.status = 'Offline'; }
      $('music-status').textContent = 'Desktop offline · last update';
      document.querySelectorAll('.media-toggle,[data-media]').forEach(button => button.disabled = true);
    }
    setTimeout(poll, view === 'music' ? 600 : 2000);
  }

  /* Focus, Stopwatch, Notes & Tasks */
  function left() { return focus.end ? Math.max(0, Math.ceil((focus.end - Date.now()) / 1000)) : focus.left; }
  function saveFocus() { focus.updated = Date.now(); focusPending = true; localStorage.setItem('desk-focus', JSON.stringify(focus)); localStorage.setItem('desk-focus-pending', 'yes'); syncFocus(); }
  async function syncFocus() {
    if (!focusPending || focusSending) return; focusSending = true; const version = focus.updated;
    try { const res = await api('/api/focus', focus); if (focus.updated === version) { if (res.focus) focus = res.focus; focusPending = false; localStorage.setItem('desk-focus-pending', 'no'); localStorage.setItem('desk-focus', JSON.stringify(focus)); } }
    catch (_) {} finally { focusSending = false; }
  }
  function playChime() {
    try {
      const Ctx = window.AudioContext || window.webkitAudioContext; if (!Ctx) return;
      const ctx = new Ctx(), now = ctx.currentTime;
      [523.25, 659.25, 783.99].forEach((freq, i) => {
        const osc = ctx.createOscillator(), gain = ctx.createGain();
        osc.type = 'sine'; osc.frequency.value = freq;
        gain.gain.setValueAtTime(0.0001, now + i * 0.16); gain.gain.exponentialRampToValueAtTime(0.18, now + i * 0.16 + 0.03); gain.gain.exponentialRampToValueAtTime(0.0001, now + i * 0.16 + 0.7);
        osc.connect(gain); gain.connect(ctx.destination); osc.start(now + i * 0.16); osc.stop(now + i * 0.16 + 0.75);
      });
    } catch (_) {}
  }
  function renderFocus() {
    const seconds = left();
    if (focus.end && seconds === 0) { focus.end = 0; focus.left = 0; saveFocus(); playChime(); toast('Focus session complete.'); }
    const formatted = String(Math.floor(seconds / 60)).padStart(2, '0') + ':' + String(seconds % 60).padStart(2, '0');
    $('focus-time').textContent = formatted;
    const ring = $('focus-ring-fg');
    if (ring) { const pct = focus.duration > 0 ? Math.max(0, Math.min(1, seconds / focus.duration)) : 0; ring.style.strokeDashoffset = String(741.4 * (1 - pct)); }
    $('orange-sub').textContent = focus.end ? formatted : (weatherData.sunset || formatted);
    $('focus-toggle').textContent = focus.end ? 'Pause' : seconds === 0 ? 'Start again' : focus.duration === 300 ? 'Start break' : 'Start focus';
    $('focus-label').textContent = seconds === 0 ? 'Well done. Take a breath.' : focus.duration === 300 ? 'A moment to recharge.' : 'A little focus goes a long way.';
    $('home-focus').textContent = focus.end ? 'Focus · ' + formatted : 'Focus ready';
    document.querySelectorAll('[data-duration]').forEach(b => b.classList.toggle('selected', Number(b.dataset.duration) * 60 === focus.duration));
  }
  $('focus-toggle').onclick = () => {
    if (focus.end) { focus.left = left(); focus.end = 0; }
    else { if (!focus.left) focus.left = focus.duration; focus.end = Date.now() + focus.left * 1000; }
    saveFocus(); renderFocus();
  };
  $('focus-reset').onclick = () => { focus.left = focus.duration; focus.end = 0; saveFocus(); renderFocus(); };
  document.querySelectorAll('[data-duration]').forEach(b => b.onclick = () => { focus.duration = focus.left = Number(b.dataset.duration) * 60; focus.end = 0; saveFocus(); renderFocus(); });
  $('focus-custom-btn').onclick = () => { const mins = Number(prompt('Focus minutes (1-180):', '35')); if (Number.isFinite(mins) && mins >= 1 && mins <= 180) { focus.duration = focus.left = Math.round(mins) * 60; focus.end = 0; saveFocus(); renderFocus(); } };
  document.querySelectorAll('[data-ftab]').forEach(b => b.onclick = () => {
    document.querySelectorAll('[data-ftab]').forEach(x => x.classList.toggle('selected', x === b));
    $('focus-timer-pane').hidden = b.dataset.ftab !== 'timer';
    $('focus-sw-pane').hidden = b.dataset.ftab !== 'stopwatch';
  });
  $('sw-toggle').onclick = () => {
    if (swRunning) { swElapsed += Date.now() - swStart; swRunning = false; $('sw-toggle').textContent = 'Resume'; }
    else { swStart = Date.now(); swRunning = true; $('sw-toggle').textContent = 'Pause'; }
  };
  $('sw-reset').onclick = () => { swRunning = false; swElapsed = 0; $('sw-toggle').textContent = 'Start'; $('sw-time').textContent = '00:00.0'; };

  $('desk-note').value = (localStorage.getItem('desk-note') || '').slice(0, 2000);
  if (notePending) $('note-saved').textContent = 'Draft on desktop · waiting to sync';
  const oldLocalNote = $('desk-note').value;
  api('/api/notes').then(res => {
    if (res && typeof res.text === 'string' && !notePending && document.activeElement !== $('desk-note')) {
      if (!res.text && oldLocalNote && !localStorage.getItem('desk-note-migrated')) { notePending = true; localStorage.setItem('desk-note-pending', 'yes'); syncNote(); }
      else { $('desk-note').value = res.text; localStorage.setItem('desk-note', res.text); }
      localStorage.setItem('desk-note-migrated', 'yes');
    }
  }).catch(() => {});
  $('desk-note').oninput = () => {
    const val = $('desk-note').value.slice(0, 2000);
    localStorage.setItem('desk-note', val); notePending = true; localStorage.setItem('desk-note-pending', 'yes');
    $('note-saved').textContent = 'Saving…'; clearTimeout(noteSaveTimer); noteSaveTimer = setTimeout(syncNote, 350);
  };
  async function syncNote() {
    if (!notePending || noteSending) return; noteSending = true; const val = localStorage.getItem('desk-note') || '';
    try { await api('/api/notes', { text: val }); if (val === localStorage.getItem('desk-note')) { notePending = false; localStorage.setItem('desk-note-pending', 'no'); $('note-saved').textContent = 'Saved on your desktop'; } }
    catch (_) { $('note-saved').textContent = 'Draft on desktop · waiting to sync'; } finally { noteSending = false; }
  }
  document.querySelectorAll('[data-ntab]').forEach(b => b.onclick = () => {
    document.querySelectorAll('[data-ntab]').forEach(x => x.classList.toggle('selected', x === b));
    $('note-pane').hidden = b.dataset.ntab !== 'note';
    $('tasks-pane').hidden = b.dataset.ntab !== 'tasks';
  });
  function renderTodos() {
    $('todo-list').innerHTML = (prodData.todos || []).map((t, i) => `<div class="todo-row ${t.done?'done':''}"><button class="todo-check" data-ti="${i}">${t.done?'✓':''}</button><span>${escHtml(t.text)}</span><button data-tdel="${i}">×</button></div>`).join('');
    $('todo-list').querySelectorAll('[data-ti]').forEach(b => b.onclick = async () => { prodData.todos[Number(b.dataset.ti)].done = !prodData.todos[Number(b.dataset.ti)].done; renderTodos(); try { await api('/api/productivity', prodData); } catch (_) {} });
    $('todo-list').querySelectorAll('[data-tdel]').forEach(b => b.onclick = async () => { prodData.todos.splice(Number(b.dataset.tdel), 1); renderTodos(); try { await api('/api/productivity', prodData); } catch (_) {} });
  }
  $('todo-add').onclick = async () => {
    const val = $('todo-input').value.trim(); if (!val) return;
    prodData.todos.unshift({ id: String(Date.now()), text: val, done: false }); $('todo-input').value = '';
    renderTodos(); try { await api('/api/productivity', prodData); } catch (_) {}
  };

  function renderWorldAndModular(date, selectedClock) {
    if (face === 9) {
      $('world-clock').innerHTML = WORLD_ZONES.map(z => {
        const s = date.toLocaleTimeString('en-US', { timeZone: z.tz, hour: '2-digit', minute: '2-digit', hour12: timeFormat !== '24' });
        const hr = Number(date.toLocaleTimeString('en-US', { timeZone: z.tz, hour: '2-digit', hour12: false }));
        const isNight = hr >= 20 || hr < 6;
        return `<div class="wc-card"><div><div class="wc-city">${escHtml(z.city)}</div><div class="wc-sub">${escHtml(z.tz)}</div></div><div class="wc-time">${escHtml(s)}</div><span class="wc-badge ${isNight?'night':''}">${isNight?'Night':'Day'}</span></div>`;
      }).join('');
    } else if (face === 10) {
      const dateStr = date.toLocaleDateString('en-US', { weekday: 'long', month: 'short', day: 'numeric' });
      $('modular-clock').innerHTML = `
        <div class="mc-hero"><div class="mc-time">${escHtml(selectedClock)}</div><div class="mc-date"><div>${escHtml(dateStr)}</div><div>${weatherData.available ? escHtml(weatherData.temp + '° ' + weatherData.condition) : ''}</div></div></div>
        <div class="mc-box"><div class="w-title">Focus</div><div class="w-val">${escHtml($('focus-time').textContent)}</div><div class="w-sub">${escHtml($('focus-label').textContent)}</div></div>
        <div class="mc-box"><div class="w-title">Music</div><div class="w-val" style="font-size:20px">${escHtml(media.available ? media.title : 'Idle')}</div><div class="w-sub">${escHtml(media.available ? media.artist : 'No player active')}</div></div>
        <div class="mc-box"><div class="w-title">System</div><div class="w-val">${Number.isFinite(lastState.cpu)?Math.round(lastState.cpu)+'%':'--%'}</div><div class="w-sub">RAM ${lastState.memory?escHtml(lastState.memory.percent+'%'):'--'}</div></div>`;
    }
  }

  function tick() {
    document.body.classList.toggle('night', isNightActive());
    const date = new Date(), h = date.getHours(), m = date.getMinutes(), s = date.getSeconds();
    const time12 = (h % 12 || 12) + ':' + String(m).padStart(2, '0');
    const time24 = String(h).padStart(2, '0') + ':' + String(m).padStart(2, '0');
    const hh = String(timeFormat !== '24' ? (h % 12 || 12) : h).padStart(2, '0'), mm = String(m).padStart(2, '0');
    const selectedHome = timeFormat === '24' ? time24 : time12, selectedClock = timeFormat === '24' ? time24 : time12;
    $('big-clock-time').textContent = selectedHome;
    $('big-clock-meta').textContent = date.toLocaleDateString('en-US', { weekday: 'long', month: 'long', day: 'numeric' }) + (weatherData.available ? ` · ${weatherData.temp}° ${weatherData.condition}` : '');
    $('night-time').textContent = selectedClock;
    $('night-date').textContent = date.toLocaleDateString('en-US', { weekday: 'long', month: 'long', day: 'numeric' });
    const hCompact = (timeFormat === '24' ? String(h).padStart(2, '0') : String(h % 12 || 12)) + ':' + mm, apLabel = timeFormat === '24' ? '24H' : (h >= 12 ? 'PM' : 'AM');
    $('ng-time').textContent = hCompact;
    $('ng-ap').textContent = apLabel;
    $('ng-date').textContent = date.toLocaleDateString('en-US', { weekday: 'long', month: 'long', day: 'numeric' });
    $('nc-arc-time').textContent = hCompact;
    $('nc-arc-top').textContent = date.toLocaleDateString('en-US', { weekday: 'long', month: 'short', day: 'numeric' }).toUpperCase();
    $('nc-ap').textContent = 'NIGHT · ' + apLabel;
    $('cal-time').textContent = $('sky-time').textContent = $('playful-time').textContent = selectedClock;
    renderDigits('home-time', selectedHome, 15);
    $('home-day').textContent = date.toLocaleDateString('en-US', { weekday: 'long', month: 'long', day: 'numeric' });
    const shortDow = ['SUN', 'MON', 'TUE', 'WED', 'THU', 'FRI', 'SAT'][date.getDay()];
    $('clock-date').textContent = $('green-date').textContent = shortDow + ' ' + date.getDate();
    $('playful-day').textContent = date.toLocaleDateString('en-US', { weekday: 'long' }).toUpperCase();
    $('playful-date').textContent = String(date.getDate());
    $('hub-dow').textContent = date.toLocaleDateString('en-US', { weekday: 'short' });
    $('hub-mon').textContent = date.toLocaleDateString('en-US', { month: 'short' });
    $('hub-day').textContent = String(date.getDate());
    renderDigits('stacked-hours', hh, 17); renderDigits('stacked-minutes', ':' + mm, 17);
    renderDigits('liquid-hours', hh, 24); renderDigits('liquid-minutes', mm, 24);
    renderDigits('photo-time', selectedClock, 19);
    $('photo-date').textContent = date.toLocaleDateString('en-US', { weekday: 'long', month: 'long', day: 'numeric' });
    const hDeg = (h % 12) * 30 + m / 2, mDeg = m * 6, sDeg = s * 6;
    $('hour-hand').style.transform = $('blush-hour').style.transform = $('hub-hour').style.transform = `rotate(${hDeg}deg)`;
    $('minute-hand').style.transform = $('blush-minute').style.transform = $('hub-minute').style.transform = `rotate(${mDeg}deg)`;
    $('second-hand').style.transform = $('blush-second').style.transform = $('hub-second').style.transform = `rotate(${sDeg}deg)`;
    for (let i = 0; i < tickLines.length; i++) tickLines[i].setAttribute('opacity', i === s ? '1' : i < s ? '0.78' : '0.26');
    buildCalendar(date); renderFocus(); renderMediaClock(); renderWorldAndModular(date, selectedClock);
    if (swRunning) {
      const ms = swElapsed + (Date.now() - swStart), secs = Math.floor(ms / 1000);
      $('sw-time').textContent = String(Math.floor(secs / 60)).padStart(2, '0') + ':' + String(secs % 60).padStart(2, '0') + '.' + Math.floor((ms % 1000) / 100);
    }
  }

  /* Cute Live Robot Cartoon Companion (EMO & Eilik) */
  let deskRobotTimer = null, deskRobotMode = 'auto', deskRobotMood = 'happy', deskRobotUntil = 0, deskRobotPetUntil = 0;
  let deskRobotStyle = localStorage.getItem('desk-robot-style') || 'emo';
  const deskParticles = [];
  function drawDeskRoundRect(ctx, x, y, w, h, r) {
    r = Math.min(r, w / 2, h / 2); ctx.beginPath(); ctx.moveTo(x + r, y); ctx.lineTo(x + w - r, y);
    ctx.quadraticCurveTo(x + w, y, x + w, y + r); ctx.lineTo(x + w, y + h - r); ctx.quadraticCurveTo(x + w, y + h, x + w - r, y + h);
    ctx.lineTo(x + r, y + h); ctx.quadraticCurveTo(x, y + h, x, y + h - r); ctx.lineTo(x, y + r); ctx.quadraticCurveTo(x, y, x + r, y); ctx.closePath();
  }
  function spawnDeskParticles(kind, count) {
    for (let i = 0; i < count; i++) deskParticles.push({ kind, x: 0.25 + Math.random() * 0.5, y: 0.38 + Math.random() * 0.2, vx: (Math.random() - 0.5) * 0.008, vy: -0.005 - Math.random() * 0.008, life: 1 });
    if (deskParticles.length > 26) deskParticles.splice(0, deskParticles.length - 26);
  }
  function drawDeskRobotFrame() {
    const cv = $('desk-robot-canvas'); if (!cv || view !== 'robot') return;
    const pw = cv.parentElement.clientWidth || 720, ph = cv.parentElement.clientHeight || 380, dpr = Math.min(2, window.devicePixelRatio || 1);
    if (cv.width !== Math.round(pw * dpr) || cv.height !== Math.round(ph * dpr)) { cv.width = Math.round(pw * dpr); cv.height = Math.round(ph * dpr); }
    const ctx = cv.getContext('2d'); if (!ctx) return;
    ctx.save(); ctx.scale(dpr, dpr); ctx.clearRect(0, 0, pw, ph);
    const now = Date.now(), t = now / 1000, playing = media.available && media.status === 'Playing';
    let mood = deskRobotMood;
    if (deskRobotMode === 'auto') {
      if (now < deskRobotPetUntil) mood = 'love';
      else if (playing) { mood = 'dance'; $('desk-robot-speech').textContent = 'Vibing to ' + (media.title || 'music') + ' ♪'; }
      else if (focus.end) { mood = 'sparkle'; $('desk-robot-speech').textContent = 'Stay focused! You got this ★'; }
      else if (now > deskRobotUntil) {
        const pool = ['happy', 'wave', 'wink', 'sparkle', 'love'];
        mood = pool[Math.floor(t / 7) % pool.length]; deskRobotMood = mood; deskRobotUntil = now + 6800;
        $('desk-robot-speech').textContent = mood === 'wave' ? '*wave* Hello friend!' : mood === 'love' ? 'Happy to keep you company ♥' : mood === 'wink' ? 'Hehe! Tap me anytime' : mood === 'sparkle' ? 'Ready for ideas ★' : 'Hi! Tap me for cute gestures ♪';
      }
    } else if (now > deskRobotUntil && deskRobotMode !== 'sleepy' && deskRobotMode !== 'dance') deskRobotMode = 'auto';
    const sc = Math.min(pw / 520, ph / 350), isEilik = deskRobotStyle === 'eilik';
    const beat = mood === 'dance' ? Math.abs(Math.sin(t * 7.5)) : playing ? Math.abs(Math.sin(t * 5.2)) : 0;
    const hop = now < deskRobotPetUntil ? -Math.abs(Math.sin(t * 10)) * 12 * sc : 0;
    const bobY = (mood === 'dance' ? Math.sin(t * 7.5) * 8 * sc : Math.sin(t * 2.2) * 4.5 * sc) + hop;
    const cx = pw / 2, cy = ph * (isEilik ? 0.44 : 0.43) + bobY;
    const accent = mood === 'love' ? '#ff5e8a' : mood === 'sparkle' ? '#ffd60a' : mood === 'sleepy' ? '#9f9bff' : '#3bf0ff';

    for (let si = 0; si < 12; si++) {
      const sx = (Math.sin(si * 12.7 + t * 0.28) * 0.42 + 0.5) * pw, sy = (Math.cos(si * 9.3 + t * 0.22) * 0.36 + 0.45) * ph;
      ctx.fillStyle = `rgba(130,235,255,${(0.14 + 0.22 * Math.abs(Math.sin(t * 1.8 + si))).toFixed(2)})`;
      ctx.beginPath(); ctx.arc(sx, sy, (1.6 + (si % 3) * 0.9) * sc, 0, Math.PI * 2); ctx.fill();
    }
    const aura = ctx.createRadialGradient(cx, cy + 12 * sc, 24 * sc, cx, cy + 12 * sc, 195 * sc);
    aura.addColorStop(0, mood === 'love' ? 'rgba(255,94,138,0.24)' : mood === 'sparkle' ? 'rgba(255,214,10,0.2)' : `rgba(59,240,255,${(0.16 + beat * 0.14).toFixed(2)})`);
    aura.addColorStop(1, 'rgba(0,0,0,0)');
    ctx.fillStyle = aura; ctx.beginPath(); ctx.arc(cx, cy + 12 * sc, 195 * sc, 0, Math.PI * 2); ctx.fill();
    if (now < deskRobotPetUntil) {
      const rf = 1 - (deskRobotPetUntil - now) / 3600, rr = (80 + ((rf * 4) % 1) * 140) * sc;
      ctx.strokeStyle = `rgba(255,94,138,${(0.65 * (1 - ((rf * 4) % 1))).toFixed(2)})`;
      ctx.lineWidth = 3 * sc; ctx.beginPath(); ctx.arc(cx, cy + 12 * sc, rr, 0, Math.PI * 2); ctx.stroke();
    }
    if (mood === 'dance' || playing || mood === 'sparkle') {
      ctx.strokeStyle = `rgba(59,240,255,${(0.2 + beat * 0.35).toFixed(2)})`; ctx.lineWidth = 2.5 * sc;
      ctx.beginPath(); ctx.arc(cx, cy + 10 * sc, (132 + beat * 16) * sc, t * 1.4, t * 1.4 + Math.PI * 0.72); ctx.stroke();
      ctx.beginPath(); ctx.arc(cx, cy + 10 * sc, (132 + beat * 16) * sc, t * 1.4 + Math.PI, t * 1.4 + Math.PI * 1.72); ctx.stroke();
    }

    function drawEyes(eyeLX, eyeRX, eyeY, squareEyes, headCx, headCy) {
      ctx.fillStyle = 'rgba(255,110,148,' + ((mood === 'love' || now < deskRobotPetUntil) ? 0.65 : 0.28) + ')';
      ctx.beginPath(); ctx.ellipse(headCx - 48 * sc, headCy + 24 * sc, 13 * sc, 7 * sc, 0, 0, Math.PI * 2); ctx.fill();
      ctx.beginPath(); ctx.ellipse(headCx + 48 * sc, headCy + 24 * sc, 13 * sc, 7 * sc, 0, 0, Math.PI * 2); ctx.fill();
      const blink = (t % 4.2 > 4.05) ? 0.12 : 1, lx = Math.sin(t * 0.95) * 5 * sc, ly = Math.cos(t * 0.75) * 2.5 * sc;
      ctx.fillStyle = accent; ctx.strokeStyle = accent; ctx.lineWidth = 5.5 * sc; ctx.lineCap = 'round';
      const drawSq = (ex, ey) => {
        const ew = 30 * sc, eh = 30 * sc * blink;
        drawDeskRoundRect(ctx, ex - ew / 2, ey - eh / 2, ew, eh, Math.min(9 * sc, eh / 2)); ctx.fill();
        if (blink > 0.4) { ctx.fillStyle = 'rgba(255,255,255,0.45)'; drawDeskRoundRect(ctx, ex - ew * 0.28, ey - eh * 0.3, ew * 0.32, eh * 0.22, 3 * sc); ctx.fill(); ctx.fillStyle = accent; }
      };
      if (mood === 'love') {
        const p = 1 + Math.sin(t * 6.5) * 0.12; ctx.fillStyle = '#ff5e8a';
        [eyeLX, eyeRX].forEach(hx => { const sz = 20 * sc * p; ctx.beginPath(); ctx.moveTo(hx, eyeY + 7 * sc + sz * 0.35); ctx.bezierCurveTo(hx - sz, eyeY + 7 * sc - sz * 0.4, hx - sz * 0.5, eyeY + 7 * sc - sz * 1.1, hx, eyeY + 7 * sc - sz * 0.4); ctx.bezierCurveTo(hx + sz * 0.5, eyeY + 7 * sc - sz * 1.1, hx + sz, eyeY + 7 * sc - sz * 0.4, hx, eyeY + 7 * sc + sz * 0.35); ctx.fill(); });
      } else if (mood === 'sparkle') {
        [eyeLX, eyeRX].forEach(sx => { ctx.beginPath(); for (let p = 0; p < 8; p++) { const a = p * Math.PI / 4 + t * 1.5, r = p % 2 === 0 ? 20 * sc : 8.5 * sc; p === 0 ? ctx.moveTo(sx + Math.cos(a) * r, eyeY + Math.sin(a) * r) : ctx.lineTo(sx + Math.cos(a) * r, eyeY + Math.sin(a) * r); } ctx.closePath(); ctx.fill(); });
      } else if (mood === 'sleepy') {
        ctx.beginPath(); ctx.arc(eyeLX, eyeY - 2 * sc, 16 * sc, 0.15, Math.PI - 0.15); ctx.stroke();
        ctx.beginPath(); ctx.arc(eyeRX, eyeY - 2 * sc, 16 * sc, 0.15, Math.PI - 0.15); ctx.stroke();
      } else if (mood === 'wink') {
        ctx.beginPath(); ctx.arc(eyeLX, eyeY + 6 * sc, 17 * sc, Math.PI * 1.15, Math.PI * 1.85); ctx.stroke();
        if (squareEyes) drawSq(eyeRX + lx * 0.4, eyeY);
        else { ctx.beginPath(); ctx.ellipse(eyeRX + lx * 0.4, eyeY, 15 * sc, 18 * sc * blink, 0, 0, Math.PI * 2); ctx.fill(); }
      } else if (mood === 'wave' || now < deskRobotPetUntil) {
        ctx.beginPath(); ctx.ellipse(eyeLX, eyeY + sc, 17 * sc, 12 * sc, -0.2, 0, Math.PI * 2); ctx.fill();
        ctx.beginPath(); ctx.ellipse(eyeRX, eyeY + sc, 17 * sc, 12 * sc, 0.2, 0, Math.PI * 2); ctx.fill();
      } else if (mood === 'dance') {
        if (squareEyes) {
          const eb = Math.sin(t * 10.5) * 3.5 * sc;
          drawSq(eyeLX + lx * 0.6, eyeY - 6 * sc + eb); drawSq(eyeRX + lx * 0.6, eyeY - 6 * sc + eb);
        } else {
          ctx.beginPath(); ctx.arc(eyeLX, eyeY - 6 * sc, 16 * sc, Math.PI * 1.15, Math.PI * 1.85); ctx.stroke();
          ctx.beginPath(); ctx.arc(eyeRX, eyeY - 6 * sc, 16 * sc, Math.PI * 1.15, Math.PI * 1.85); ctx.stroke();
        }
        for (let b = 0; b < 5; b++) { const bh = (5 + Math.abs(Math.sin(t * 9.5 + b * 0.9)) * 12) * sc; drawDeskRoundRect(ctx, headCx - 28 * sc + b * 12.5 * sc, eyeY + 25 * sc - bh / 2, 6.5 * sc, bh, 3 * sc); ctx.fill(); }
      } else if (squareEyes) {
        drawSq(eyeLX + lx, eyeY + ly); drawSq(eyeRX + lx, eyeY + ly);
      } else {
        ctx.beginPath(); ctx.ellipse(eyeLX + lx, eyeY + ly, 16 * sc, 19 * sc * blink, 0, 0, Math.PI * 2); ctx.fill();
        ctx.beginPath(); ctx.ellipse(eyeRX + lx, eyeY + ly, 16 * sc, 19 * sc * blink, 0, 0, Math.PI * 2); ctx.fill();
        if (blink > 0.4) { ctx.fillStyle = '#fff'; ctx.beginPath(); ctx.arc(eyeLX + lx - 4 * sc, eyeY + ly - 6 * sc, 4.5 * sc, 0, Math.PI * 2); ctx.fill(); ctx.beginPath(); ctx.arc(eyeRX + lx - 4 * sc, eyeY + ly - 6 * sc, 4.5 * sc, 0, Math.PI * 2); ctx.fill(); }
      }
    }

    if (isEilik) {
      const bodyY = cy + 88 * sc, baseY = bodyY + 58 * sc;
      ctx.fillStyle = 'rgba(0,0,0,0.45)'; ctx.beginPath(); ctx.ellipse(cx, baseY + 8 * sc, 114 * sc, 16 * sc, 0, 0, Math.PI * 2); ctx.fill();
      const ped = ctx.createLinearGradient(cx, baseY - 12 * sc, cx, baseY + 12 * sc); ped.addColorStop(0, '#f5f8fc'); ped.addColorStop(1, '#bcc6d4');
      ctx.fillStyle = ped; ctx.beginPath(); ctx.ellipse(cx, baseY, 102 * sc, 15 * sc, 0, 0, Math.PI * 2); ctx.fill();
      ctx.save(); ctx.translate(cx - 56 * sc, bodyY - 14 * sc);
      ctx.rotate(mood === 'wave' ? 2.34 + Math.sin(t * 9) * 0.28 : mood === 'dance' ? 2.15 + Math.sin(t * 7.5) * 0.36 : 2.32 + Math.sin(t * 2.2) * 0.14);
      ctx.fillStyle = '#edf2f7'; drawDeskRoundRect(ctx, -12 * sc, -4 * sc, 26 * sc, 68 * sc, 13 * sc); ctx.fill();
      ctx.fillStyle = '#6fd8cc'; drawDeskRoundRect(ctx, 5 * sc, 4 * sc, 9 * sc, 54 * sc, 4.5 * sc); ctx.fill(); ctx.restore();
      ctx.save(); ctx.translate(cx + 58 * sc, bodyY - 16 * sc);
      ctx.rotate(mood === 'dance' ? -0.28 - Math.sin(t * 7.5) * 0.32 : -0.2 + Math.sin(t * 2.1) * 0.08);
      ctx.fillStyle = '#edf2f7'; drawDeskRoundRect(ctx, -12 * sc, -4 * sc, 26 * sc, 66 * sc, 13 * sc); ctx.fill();
      ctx.fillStyle = '#6fd8cc'; drawDeskRoundRect(ctx, 4 * sc, 4 * sc, 9 * sc, 52 * sc, 4.5 * sc); ctx.fill(); ctx.restore();
      const bodyG = ctx.createLinearGradient(cx - 60 * sc, bodyY - 40 * sc, cx + 60 * sc, bodyY + 56 * sc); bodyG.addColorStop(0, '#fff'); bodyG.addColorStop(0.65, '#e6ecf4'); bodyG.addColorStop(1, '#c3cedc');
      ctx.fillStyle = bodyG; ctx.beginPath(); ctx.ellipse(cx, bodyY + 4 * sc, 60 * sc, 56 * sc, 0, 0, Math.PI * 2); ctx.fill();
      ctx.fillStyle = '#202632'; drawDeskRoundRect(ctx, cx - 24 * sc, bodyY - 46 * sc, 48 * sc, 12 * sc, 6 * sc); ctx.fill();
      ctx.fillStyle = '#6fd8cc'; drawDeskRoundRect(ctx, cx - 32 * sc, bodyY - 38 * sc, 64 * sc, 18 * sc, 9 * sc); ctx.fill();
      drawDeskRoundRect(ctx, cx - 10 * sc, bodyY - 32 * sc, 20 * sc, 36 * sc, 10 * sc); ctx.fill();
      ctx.fillStyle = '#47686c'; ctx.beginPath(); ctx.arc(cx, bodyY + 12 * sc, 2.2 * sc, 0, Math.PI * 2); ctx.fill();
      ctx.fillStyle = 'rgba(22,38,44,0.52)'; ctx.font = 'bold ' + Math.round(12 * sc) + 'px sans-serif'; ctx.fillText('Eilik', cx + 16 * sc, bodyY - 6 * sc);
      const hW = 180 * sc, hH = 144 * sc, headG = ctx.createLinearGradient(cx, cy - hH / 2, cx, cy + hH / 2);
      headG.addColorStop(0, '#fff'); headG.addColorStop(0.7, '#e7edf5'); headG.addColorStop(1, '#c3cedc');
      ctx.fillStyle = headG; drawDeskRoundRect(ctx, cx - hW / 2, cy - hH / 2, hW, hH, 64 * sc); ctx.fill();
      ctx.fillStyle = '#6fd8cc'; drawDeskRoundRect(ctx, cx - 44 * sc, cy - hH / 2 - 2 * sc, 88 * sc, 11 * sc, 5 * sc); ctx.fill();
      ctx.fillStyle = '#2c3340'; ctx.beginPath(); ctx.ellipse(cx - hW / 2 + 2 * sc, cy + 4 * sc, 7 * sc, 22 * sc, 0, 0, Math.PI * 2); ctx.fill();
      ctx.beginPath(); ctx.ellipse(cx + hW / 2 - 2 * sc, cy + 4 * sc, 7 * sc, 22 * sc, 0, 0, Math.PI * 2); ctx.fill();
      ctx.fillStyle = '#11151d'; drawDeskRoundRect(ctx, cx - 68 * sc, cy - 38 * sc, 136 * sc, 92 * sc, 44 * sc); ctx.fill();
      ctx.fillStyle = 'rgba(255,255,255,0.08)'; drawDeskRoundRect(ctx, cx - 54 * sc, cy - 32 * sc, 108 * sc, 20 * sc, 10 * sc); ctx.fill();
      drawEyes(cx - 28 * sc, cx + 28 * sc, cy + 4 * sc, false, cx, cy + 8 * sc);
    } else {
      const boardY = ph * 0.84, tilt = mood === 'dance' ? Math.sin(t * 7.5) * 0.04 : mood === 'wave' ? -0.03 : Math.sin(t * 1.8) * 0.015;
      ctx.fillStyle = `rgba(59,240,255,${(0.12 + beat * 0.14).toFixed(2)})`; ctx.beginPath(); ctx.ellipse(cx, boardY + 19 * sc, 145 * sc, 12 * sc, 0, 0, Math.PI * 2); ctx.fill();
      ctx.fillStyle = 'rgba(0,0,0,0.48)'; ctx.beginPath(); ctx.ellipse(cx, boardY + 18 * sc, 128 * sc, 11 * sc, 0, 0, Math.PI * 2); ctx.fill();
      ctx.save(); ctx.translate(cx, boardY); ctx.rotate(tilt);
      ctx.fillStyle = '#1a1b24'; drawDeskRoundRect(ctx, -102 * sc, 7 * sc, 204 * sc, 10 * sc, 5 * sc); ctx.fill();
      const deckG = ctx.createLinearGradient(-136 * sc, -14 * sc, 136 * sc, 8 * sc); deckG.addColorStop(0, '#cfd4df'); deckG.addColorStop(0.5, '#64697a'); deckG.addColorStop(1, '#bcc2d0');
      ctx.strokeStyle = deckG; ctx.lineWidth = 10 * sc; ctx.lineCap = 'round'; ctx.lineJoin = 'round';
      ctx.beginPath(); ctx.moveTo(-136 * sc, -14 * sc); ctx.quadraticCurveTo(-116 * sc, 2 * sc, -88 * sc, 2 * sc); ctx.lineTo(88 * sc, 2 * sc); ctx.quadraticCurveTo(116 * sc, 2 * sc, 136 * sc, -14 * sc); ctx.stroke();
      ctx.strokeStyle = '#323542'; ctx.lineWidth = 5 * sc;
      ctx.beginPath(); ctx.moveTo(-132 * sc, -16 * sc); ctx.quadraticCurveTo(-114 * sc, -1 * sc, -86 * sc, -1 * sc); ctx.lineTo(86 * sc, -1 * sc); ctx.quadraticCurveTo(114 * sc, -1 * sc, 132 * sc, -16 * sc); ctx.stroke();
      const legY = cy + 62 * sc - boardY, legB = mood === 'dance' ? Math.sin(t * 15) * 3 * sc : 0;
      ctx.fillStyle = '#282738'; drawDeskRoundRect(ctx, -48 * sc, legY, 26 * sc, -legY - 12 * sc + legB, 8 * sc); ctx.fill();
      drawDeskRoundRect(ctx, 22 * sc, legY, 26 * sc, -legY - 12 * sc - legB, 8 * sc); ctx.fill();
      ctx.fillStyle = '#323144'; drawDeskRoundRect(ctx, -64 * sc, -30 * sc, 54 * sc, 27 * sc, 9 * sc); ctx.fill();
      drawDeskRoundRect(ctx, 10 * sc, -30 * sc, 54 * sc, 27 * sc, 9 * sc); ctx.fill();
      ctx.fillStyle = '#5e45e6'; drawDeskRoundRect(ctx, -62 * sc, -8 * sc, 50 * sc, 5 * sc, 2.5 * sc); ctx.fill();
      drawDeskRoundRect(ctx, 12 * sc, -8 * sc, 50 * sc, 5 * sc, 2.5 * sc); ctx.fill();
      ctx.fillStyle = '#7c64ff'; drawDeskRoundRect(ctx, -39 * sc, -21 * sc, 4 * sc, 9 * sc, 2 * sc); ctx.fill();
      drawDeskRoundRect(ctx, 35 * sc, -21 * sc, 4 * sc, 9 * sc, 2 * sc); ctx.fill(); ctx.restore();
      ctx.save(); ctx.translate(cx, cy); ctx.rotate(mood === 'dance' ? Math.sin(t * 7.5) * 0.05 : mood === 'wave' ? 0.05 : Math.sin(t * 1.4) * 0.025);
      const cW = 166 * sc, cH = 148 * sc;
      ctx.strokeStyle = '#4e3dd8'; ctx.lineWidth = 10 * sc; ctx.beginPath(); ctx.arc(0, -6 * sc, cW * 0.62, Math.PI * 1.02, Math.PI * 1.98); ctx.stroke();
      ctx.strokeStyle = accent; ctx.lineWidth = 3.5 * sc;
      ctx.beginPath(); ctx.arc(0, -6 * sc, cW * 0.625, Math.PI * 1.24, Math.PI * 1.32); ctx.stroke();
      ctx.beginPath(); ctx.arc(0, -6 * sc, cW * 0.625, Math.PI * 1.68, Math.PI * 1.76); ctx.stroke();
      ctx.fillStyle = '#4e3dd8'; drawDeskRoundRect(ctx, -cW / 2 - 22 * sc, -36 * sc, 28 * sc, 72 * sc, 13 * sc); ctx.fill();
      drawDeskRoundRect(ctx, cW / 2 - 6 * sc, -36 * sc, 28 * sc, 72 * sc, 13 * sc); ctx.fill();
      ctx.strokeStyle = accent; ctx.lineWidth = (2.4 + beat * 1.8) * sc;
      drawDeskRoundRect(ctx, -cW / 2 - 17 * sc, -26 * sc, 13 * sc, 52 * sc, 6 * sc); ctx.stroke();
      drawDeskRoundRect(ctx, cW / 2 + 4 * sc, -26 * sc, 13 * sc, 52 * sc, 6 * sc); ctx.stroke();
      const cubeG = ctx.createLinearGradient(0, -cH / 2, 0, cH / 2); cubeG.addColorStop(0, '#363448'); cubeG.addColorStop(1, '#1e1d2a');
      ctx.fillStyle = cubeG; drawDeskRoundRect(ctx, -cW / 2, -cH / 2, cW, cH, 40 * sc); ctx.fill();
      const bezelG = ctx.createLinearGradient(-cW * 0.4, -cH * 0.4, cW * 0.4, cH * 0.4); bezelG.addColorStop(0, '#d2d7e0'); bezelG.addColorStop(0.5, '#8c92a0'); bezelG.addColorStop(1, '#c0c5d0');
      ctx.fillStyle = bezelG; drawDeskRoundRect(ctx, -cW * 0.41, -cH * 0.39, cW * 0.82, cH * 0.78, 30 * sc); ctx.fill();
      ctx.fillStyle = '#12141c'; drawDeskRoundRect(ctx, -cW * 0.37, -cH * 0.34, cW * 0.74, cH * 0.68, 25 * sc); ctx.fill();
      ctx.fillStyle = 'rgba(255,255,255,0.06)'; drawDeskRoundRect(ctx, -cW * 0.31, -cH * 0.3, cW * 0.62, 18 * sc, 9 * sc); ctx.fill();
      ctx.fillStyle = '#090b10'; ctx.beginPath(); ctx.arc(0, -cH * 0.35, 5.5 * sc, 0, Math.PI * 2); ctx.fill();
      drawEyes(-28 * sc, 28 * sc, -2 * sc, true, 0, 0);
      ctx.restore();
    }

    if (mood === 'dance' && Math.random() < 0.08) spawnDeskParticles('note', 1);
    else if (mood === 'love' && Math.random() < 0.07) spawnDeskParticles('heart', 1);
    else if (mood === 'sparkle' && Math.random() < 0.08) spawnDeskParticles('star', 1);
    else if (mood === 'sleepy' && Math.random() < 0.05) spawnDeskParticles('z', 1);
    ctx.font = 'bold ' + Math.round(20 * sc) + 'px sans-serif';
    for (let pi = deskParticles.length - 1; pi >= 0; pi--) {
      const pt = deskParticles[pi]; pt.x += pt.vx; pt.y += pt.vy; pt.life -= 0.024;
      if (pt.life <= 0) { deskParticles.splice(pi, 1); continue; }
      ctx.fillStyle = pt.kind === 'heart' ? `rgba(255,94,138,${pt.life})` : pt.kind === 'star' ? `rgba(255,214,10,${pt.life})` : pt.kind === 'z' ? `rgba(170,175,255,${pt.life})` : `rgba(59,240,255,${pt.life})`;
      ctx.fillText(pt.kind === 'heart' ? '♥' : pt.kind === 'star' ? '★' : pt.kind === 'z' ? 'Z' : '♪', pt.x * pw, pt.y * ph);
    }
    ctx.restore();
  }
  function startDeskRobot() { stopDeskRobot(); deskRobotTimer = setInterval(drawDeskRobotFrame, 45); drawDeskRobotFrame(); }
  function stopDeskRobot() { clearInterval(deskRobotTimer); deskRobotTimer = null; }
  $('desk-robot-style').textContent = 'Bot: ' + (deskRobotStyle === 'eilik' ? 'Eilik' : 'EMO');
  $('desk-robot-style').onclick = () => {
    deskRobotStyle = deskRobotStyle === 'emo' ? 'eilik' : 'emo';
    localStorage.setItem('desk-robot-style', deskRobotStyle);
    $('desk-robot-style').textContent = 'Bot: ' + (deskRobotStyle === 'eilik' ? 'Eilik' : 'EMO');
    spawnDeskParticles('star', 6);
    $('desk-robot-speech').textContent = deskRobotStyle === 'eilik' ? 'Hi! I\'m Eilik ♥' : 'Yo! EMO on skateboard ♪';
    drawDeskRobotFrame();
  };
  $('desk-robot-bar').querySelectorAll('[data-drg]').forEach(b => b.onclick = () => {
    deskRobotMode = b.dataset.drg; deskRobotMood = deskRobotMode; deskRobotUntil = Date.now() + 9000;
    $('desk-robot-bar').querySelectorAll('[data-drg]').forEach(x => x.classList.toggle('selected', x === b));
    if (deskRobotMode === 'love') spawnDeskParticles('heart', 6);
    else if (deskRobotMode === 'sparkle') spawnDeskParticles('star', 6);
    $('desk-robot-speech').textContent = deskRobotMode === 'wave' ? '*wave* Hello!' : deskRobotMode === 'love' ? 'Aww thank you ♥' : deskRobotMode === 'dance' ? 'Dance party ♪' : deskRobotMode === 'wink' ? 'Wink!' : deskRobotMode === 'sparkle' ? 'Shiny ideas ★' : deskRobotMode === 'sleepy' ? 'Nap mode zZz' : 'Auto mood active ♪';
    drawDeskRobotFrame();
  });
  $('desk-robot-nav').onclick = () => wakeControls();
  $('desk-robot-canvas').onclick = () => { deskRobotPetUntil = Date.now() + 3600; spawnDeskParticles('heart', 6); $('desk-robot-speech').textContent = 'Hehe! That tickles ♥'; drawDeskRobotFrame(); };

  buildTickRing(); buildBlushRing(); buildHubDial();
  applyStyle(); show(view); tick(); poll(); setInterval(tick, 1000);
  setInterval(() => { if (view === 'music' && media.status === 'Playing') renderMediaClock(); }, 150);
  window.dashboardReady = true;
}());
