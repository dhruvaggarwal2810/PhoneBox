/* Android 4.2.2 ES5 Tablet-First Engine + Desktop JPEG Fallback Viewer */
(function () {
    'use strict';
    var key = '', image = document.getElementById('screen'), timer = null, loading = false;
    var started = null, mouseStart = null, failures = 0, stopped = false, lastTouch = 0, dirty = false;
    var resizeTimer = null, frameWidth = 1024, frameHeight = 600, sentW = 0, sentH = 0;
    var canLocal = (typeof JSON !== 'undefined' && typeof XMLHttpRequest !== 'undefined' && typeof document.getElementById === 'function');
    var savedMode = readStore('pbl-mode', '');
    var tabletMode = savedMode ? (savedMode === 'tablet') : canLocal;
    var deskBooting = false;
    var ntTimer = null, ntTickTimer = null, ntPage = 'orange', ntFace = 'orange';
    var ntMedia = {}, ntMediaAt = 0, ntLyrics = [], ntLyricsKey = '', ntAlbum = [], ntAlbumIdx = 0;
    var ntFocus = { dur: 1500, left: 1500, end: 0, updated: 0 }, wakeAudio = null, awakeOn = false;
    var ntNoteDirty = false, ntNoteTimer, ntNoteSending = false, ntDraft = '', ntFocusDirty = false, ntFocusSending = false;
    var ntConnected = false, ntPollGeneration = 0, ntLastSlide = 0, ntPhoto = '', ntLastLyric = -2;
    var ntPlain = '', ntFollow = true, ntOffset = 0, ntLyricsRetry = 0, ntLyricsRequest = 0, ntFullLyrics = false;
    var ntHoroSign = 'scorpio', ntHoroData = null, ntSlideOutTimer = null, ntFocusOrbitTimer = null, ntMotionTimer = null;
    var ntLyricSize = readStore('pbl-nt-lsize', '27'), ntTheme = readStore('pbl-nt-theme', ''), ntLayout = readStore('pbl-nt-layout', 'desk');
    var ntDim = Number(readStore('pbl-nt-dim', '0')) || 0, ntWpUrl = readStore('pbl-nt-wp', ''), ntWpItems = [], ntWpCat = 'All';
    var ntPhotoOptions = { mode: 'auto', interval: 30, x: 50, y: 50, clock: 'top', shade: 15 };
    var ntViewChanged = 0, ntViewBusy = false, ntHideDelay = Number(readStore('pbl-nt-hide', '5')), ntTimeFormat = readStore('pbl-nt-time', '12');
    var ntControlTimer, tbTimer = null, ntSwipePt = null, ntCalKey = '', ntLastOkAt = 0;
    var ntTodos = [], ntReminders = [], ntWeather = {}, ntStats = {}, ntRoutines = {}, ntManualAt = 0, ntVizOn = readStore('pbl-nt-viz', 'on') !== 'off';
    var ntFailedArtUrl = '';
    var wantFullscreen = readStore('pbl-want-fs', 'no') === 'yes', fsTriedAuto = false;
    var ntLastPaneCls = '', ntLastDim = -1, ntLastClockKey = '', ntLastTodosKey = '', ntLastHomeKey = '', ntLastPhotoFitKey = '';
    var ntLyrTimer = null, ntLastWordKey = '', ntWordElems = [];
    var ntRobotTimer = null, ntRobotMode = 'auto', ntRobotMood = 'happy', ntRobotMoodUntil = 0, ntRobotPetAt = 0, ntRobotParticles = [], ntRobotStyle = readStore('pbl-nt-robot-style', 'emo');

    try {
        var savedFocus = JSON.parse(readStore('pbl-nt-focus', 'null'));
        if (savedFocus && savedFocus.dur > 0 && savedFocus.left >= 0 && savedFocus.left <= savedFocus.dur && savedFocus.end >= 0) { ntFocus = savedFocus; }
        ntFocusDirty = readStore('pbl-nt-focus-dirty', '') === 'yes';
        ntDraft = readStore('pbl-nt-note-draft', '');
        ntNoteDirty = readStore('pbl-nt-note-pending', '') === 'yes';
        ntOffset = Number(readStore('pbl-nt-offset-v3', '2.75'));
        if (!isFinite(ntOffset)) { ntOffset = 2.75; }
    } catch (ignore) {}

    function el(id) { return document.getElementById(id); }
    function escHtml(s) {
        return String(s === undefined || s === null ? '' : s)
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;')
            .replace(/'/g, '&#39;');
    }
    function text(id, value) {
        var node = el(id), str = String(value === undefined || value === null ? '' : value);
        if (!node || node._pblTxt === str) { return; }
        node._pblTxt = str;
        if ('textContent' in node) { node.textContent = str; } else { node.innerText = str; }
    }
    function readStore(name, fallback) { try { return window.localStorage.getItem(name) || fallback; } catch (ignore) { return fallback; } }
    function saveStore(name, value) { try { window.localStorage.setItem(name, value); return true; } catch (ignore) { return false; } }
    function pad2(n) { return (n < 10 ? '0' : '') + n; }
    function fmtTime(sec) { if (typeof sec !== 'number' || isNaN(sec)) { return '0:00'; } sec = Math.max(0, Math.floor(sec)); return Math.floor(sec / 60) + ':' + pad2(sec % 60); }

    function request(path, data, done) {
        var xhr = new XMLHttpRequest(), finished = false, timeout;
        function finish(status, body) { if (finished) { return; } finished = true; window.clearTimeout(timeout); done(status, body); }
        try {
            xhr.open(data === null ? 'GET' : 'POST', path, true);
            if (data !== null) { xhr.setRequestHeader('Content-Type', 'application/json'); }
            if (key) { xhr.setRequestHeader('X-PhoneBox-Key', key); }
            if (path === '/api/lite') {
                xhr.setRequestHeader('X-PhoneBox-Screen', isClockPage(ntPage) ? 'clock' : ntPage);
                xhr.setRequestHeader('X-PhoneBox-Perf', readStore('pbl-nt-perf', 'balanced') === 'eco' ? 'eco' : 'balanced');
            }
            xhr.onreadystatechange = function () {
                var body = null;
                if (xhr.readyState === 4) { try { body = JSON.parse(xhr.responseText); } catch (ignore) {} finish(xhr.status, body); }
            };
            xhr.onerror = function () { finish(0, null); };
            timeout = window.setTimeout(function () { finish(0, null); xhr.abort(); }, 6000);
            xhr.send(data === null ? null : JSON.stringify(data));
        } catch (ignore) { finish(0, null); }
    }

    function viewportSize() {
        var width = window.innerWidth || document.documentElement.clientWidth || 1024;
        var height = window.innerHeight || document.documentElement.clientHeight || 600;
        var keyboard = el('keyboard').style.display === 'block' ? 56 : 0;
        return { width: Math.floor(width), height: Math.max(160, Math.floor(height - keyboard)) };
    }
    function fitNtNightClocks() {
        var box = viewportSize(), w = box.width || 1024, h = box.height || 600;
        var nf = el('nt-nf-time'), ng = el('nt-ng-time');
        if (nf) { nf.style.fontSize = Math.max(96, Math.round(Math.min(h * 0.56, w * 0.30))) + 'px'; }
        if (ng) { ng.style.fontSize = Math.max(84, Math.round(Math.min(h * 0.45, w * 0.27))) + 'px'; }
    }
    function size(immediate) {
        var box = viewportSize(), wrap = el('screen-wrap');
        wrap.style.width = box.width + 'px'; wrap.style.height = box.height + 'px';
        wrap.style.bottom = 'auto'; wrap.style.right = 'auto';
        fitNtNightClocks();
        if (tabletMode) { fitNtPhotos(); return; }
        var targetW = Math.max(240, Math.min(2048, Math.round(box.width)));
        var targetH = Math.max(160, Math.min(1200, Math.round(box.height)));
        window.clearTimeout(resizeTimer);
        resizeTimer = window.setTimeout(function () {
            sentW = targetW; sentH = targetH;
            send({ type: 'viewport', width: targetW, height: targetH }, true);
        }, immediate ? 0 : 140);
    }

    function pair() {
        stopped = true; ++ntPollGeneration; window.clearTimeout(timer); window.clearTimeout(ntTimer); window.clearInterval(ntTickTimer); loading = false;
        el('pair').style.display = 'block'; text('pair-error', '');
    }
    function next(delay) { window.clearTimeout(timer); if (!stopped && !tabletMode) { timer = window.setTimeout(loadFrame, delay); } }
    function loadFrame() {
        if (loading || stopped || tabletMode) { return; }
        loading = true;
        image.src = '/screen/frame.jpg?t=' + new Date().getTime();
        window.clearTimeout(timer);
        timer = window.setTimeout(function () { loading = false; failedFrame(); }, 10000);
    }
    function failedFrame() {
        if (stopped || tabletMode) { return; }
        window.clearTimeout(timer); loading = false; failures += 1;
        if (deskBooting && failures <= 8) {
            text('status', 'STARTING DESKTOP'); el('status').className = '';
            text('waiting', 'Starting desktop display...'); el('waiting').style.display = 'block';
            next(750);
            return;
        }
        deskBooting = false;
        text('status', 'RECONNECTING'); el('status').className = 'offline';
        text('waiting', 'Desktop display disconnected. Reconnecting...'); el('waiting').style.display = 'block';
        if (failures >= 4 && failures % 4 === 0) { session(); } else { next(Math.min(8000, failures * 1200)); }
    }
    image.onload = function () {
        if (stopped || tabletMode) { return; }
        window.clearTimeout(timer); loading = false; failures = 0; deskBooting = false;
        frameWidth = image.naturalWidth || frameWidth; frameHeight = image.naturalHeight || frameHeight;
        el('waiting').style.display = 'none'; text('status', 'DESKTOP CONNECTED'); el('status').className = '';
        var box = viewportSize(), targetW = Math.max(240, Math.min(2048, Math.round(box.width))), targetH = Math.max(160, Math.min(1200, Math.round(box.height)));
        if (Math.abs(frameWidth - targetW) > 12 || Math.abs(frameHeight - targetH) > 12) { if (sentW !== targetW || sentH !== targetH) { size(true); } }
        if (dirty) { dirty = false; next(0); } else { next(420); }
    };
    image.onerror = failedFrame;

    function session() {
        request('/screen/session', { mode: tabletMode ? 'tablet' : 'desktop' }, function (status) {
            if (status === 200) {
                stopped = false; el('pair').style.display = 'none';
                if (tabletMode) { startTabletMode(); }
                else {
                    request('/screen/mode', { mode: 'desktop' }, function () { size(true); next(200); });
                }
            } else if (status === 401) { pair(); text('pair-error', 'Enter the current code shown on your computer.'); }
            else { stopped = false; if (tabletMode) { el('pair').style.display = 'none'; startTabletMode(); } else { next(3000); } }
        });
    }
    function send(data, refresh) {
        if (!key || stopped) { return; }
        request('/screen/input', data, function (status) {
            if (status === 401) { pair(); }
            else if (status !== 200) { text('status', 'INPUT NOT SENT'); }
            else if (refresh && !stopped && !tabletMode) { if (loading) { dirty = true; } else { next(0); } }
        });
    }
    function position(point) {
        var rect = image.getBoundingClientRect();
        return { x: Math.max(0, Math.min(frameWidth - 1, (point.clientX - rect.left) * frameWidth / (rect.right - rect.left))),
                 y: Math.max(0, Math.min(frameHeight - 1, (point.clientY - rect.top) * frameHeight / (rect.bottom - rect.top))) };
    }
    function handleDesktopVerticalSwipe(dy, startY) {
        var boxH = viewportSize().height || 600;
        var fromBottom = startY >= boxH * 0.62;
        if (dy < 0) {
            if (fromBottom) { wakeToolbar(); send({ type: 'swipe', direction: 'up' }, true); }
            else { send({ type: 'scroll', delta: Math.max(-1800, Math.min(1800, Math.round(-dy * 2))) }, true); }
        } else {
            if (document.body.className.indexOf('tb-hidden') === -1 || el('toolbar').className === 'expanded' || startY <= boxH * 0.42) {
                hideToolbar(); send({ type: 'swipe', direction: 'down' }, true);
            } else {
                send({ type: 'scroll', delta: Math.max(-1800, Math.min(1800, Math.round(-dy * 2))) }, true);
            }
        }
    }
    image.onclick = function (event) {
        if (new Date().getTime() - lastTouch < 700) { return; }
        maybeAutoFs();
        var p = position(event || window.event); send({ type: 'tap', x: p.x, y: p.y }, true);
    };
    image.onmousedown = function (event) {
        var ev = event || window.event;
        if (ev.button && ev.button !== 0) { return; }
        mouseStart = { x: ev.clientX, y: ev.clientY };
    };
    image.onmouseup = function (event) {
        if (!mouseStart) { return; }
        var ev = event || window.event, dx = ev.clientX - mouseStart.x, dy = ev.clientY - mouseStart.y, sy = mouseStart.y;
        mouseStart = null;
        if (Math.abs(dy) > 36 && Math.abs(dy) > Math.abs(dx)) { lastTouch = new Date().getTime(); handleDesktopVerticalSwipe(dy, sy); }
        else if (Math.abs(dx) > 60 && Math.abs(dx) > Math.abs(dy)) { lastTouch = new Date().getTime(); send({ type: 'swipe', direction: dx < 0 ? 'left' : 'right' }, true); }
    };
    image.ontouchstart = function (event) {
        if (event.touches.length !== 1) { started = null; return; }
        var p = event.touches[0]; started = { x: p.clientX, y: p.clientY };
        if (event.preventDefault) { event.preventDefault(); }
    };
    image.ontouchend = function (event) {
        if (!started || !event.changedTouches.length) { return; }
        var p = event.changedTouches[0], dx = p.clientX - started.x, dy = p.clientY - started.y, sy = started.y;
        lastTouch = new Date().getTime();
        if (Math.abs(dx) > 60 && Math.abs(dx) > Math.abs(dy)) { send({ type: 'swipe', direction: dx < 0 ? 'left' : 'right' }, true); }
        else if (Math.abs(dy) > 36 && Math.abs(dy) > Math.abs(dx)) { handleDesktopVerticalSwipe(dy, sy); }
        else if (Math.abs(dx) < 25 && Math.abs(dy) < 25) { maybeAutoFs(); var at = position(p); send({ type: 'tap', x: at.x, y: at.y }, true); }
        started = null; if (event.preventDefault) { event.preventDefault(); }
    };
    image.ontouchcancel = function () { started = null; };

    /* --- Native Tablet Mode (ES5 Local Engine) --- */
    var CLOCK_FACES = ['orange', 'green', 'hub', 'minimal', 'cal', 'liquid', 'sky', 'world', 'blush', 'modular', 'playful', 'nightface', 'nightglass', 'nightcurve', 'kinetic', 'matrix'];
    var ALL_PAGES = ['orange', 'green', 'hub', 'minimal', 'cal', 'liquid', 'sky', 'world', 'blush', 'modular', 'playful', 'nightface', 'nightglass', 'nightcurve', 'kinetic', 'matrix', 'apps', 'home', 'photos', 'music', 'horoscope', 'robot', 'focus', 'notes', 'settings'];
    var NAV_ORDER = ['home', 'clock', 'photos', 'music', 'horoscope', 'robot', 'apps', 'focus', 'notes', 'settings'];
    var ZODIAC_LIST = [
        { id: 'aries', name: 'Aries', sym: '\u2648', dates: 'Mar 21 - Apr 19' },
        { id: 'taurus', name: 'Taurus', sym: '\u2649', dates: 'Apr 20 - May 20' },
        { id: 'gemini', name: 'Gemini', sym: '\u264A', dates: 'May 21 - Jun 20' },
        { id: 'cancer', name: 'Cancer', sym: '\u264B', dates: 'Jun 21 - Jul 22' },
        { id: 'leo', name: 'Leo', sym: '\u264C', dates: 'Jul 23 - Aug 22' },
        { id: 'virgo', name: 'Virgo', sym: '\u264D', dates: 'Aug 23 - Sep 22' },
        { id: 'libra', name: 'Libra', sym: '\u264E', dates: 'Sep 23 - Oct 22' },
        { id: 'scorpio', name: 'Scorpio', sym: '\u264F', dates: 'Oct 23 - Nov 21' },
        { id: 'sagittarius', name: 'Sagittarius', sym: '\u2650', dates: 'Nov 22 - Dec 21' },
        { id: 'capricorn', name: 'Capricorn', sym: '\u2651', dates: 'Dec 22 - Jan 19' },
        { id: 'aquarius', name: 'Aquarius', sym: '\u2652', dates: 'Jan 20 - Feb 18' },
        { id: 'pisces', name: 'Pisces', sym: '\u2653', dates: 'Feb 19 - Mar 20' }
    ];
    function is24Hour() { return ntTimeFormat === '24'; }

    function isClockPage(p) { return CLOCK_FACES.indexOf(p) !== -1; }
    function applyPaneClasses() {
        var d = new Date(), h = d.getHours(), night = readStore('pbl-nt-night', 'off');
        var isNight = night === 'on' || (night === 'auto' && (h >= 22 || h < 7));
        var quiet = el('native-pane').className.indexOf('nt-quiet') !== -1;
        var cls = [];
        if (ntTheme) { cls.push('nt-th-' + ntTheme); }
        if (readStore('pbl-nt-large', '') === 'yes') { cls.push('nt-large'); }
        if (isNight) { cls.push('nt-night'); }
        if (quiet) { cls.push('nt-quiet'); }
        var nextCls = cls.join(' ');
        if (nextCls !== ntLastPaneCls) { ntLastPaneCls = nextCls; el('native-pane').className = nextCls; }
        var nextDim = Math.max(0, Math.min(0.75, ntDim / 100));
        if (nextDim !== ntLastDim) { ntLastDim = nextDim; el('nt-dim').style.opacity = String(nextDim); }
    }
    function setMusicFull(full) {
        ntFullLyrics = !!full;
        var playing = ntMedia.status === 'Playing' ? ' nt-m-playing' : '';
        el('nt-music').className = (ntPage === 'music' ? 'nt-page active' : 'nt-page') + (ntFullLyrics ? ' nt-m-full' : '') + playing;
        el('nt-m-expand').innerHTML = ntFullLyrics ? '&#8601;' : '&#8599;';
    }
    function updateMusicLiveTimer() {
        window.clearInterval(ntLyrTimer); ntLyrTimer = null;
        if (ntPage === 'music') {
            el('nt-music').className = 'nt-page active' + (ntFullLyrics ? ' nt-m-full' : '') + (ntMedia.status === 'Playing' ? ' nt-m-playing' : '');
        }
        if (tabletMode && ntPage === 'music' && ntMedia.status === 'Playing' && ntLyrics.length) {
            ntLyrTimer = window.setInterval(function () {
                if (ntPage !== 'music' || !tabletMode || ntMedia.status !== 'Playing') { return; }
                ntSyncLyrics();
            }, 120);
        }
    }
    function stopNtRobot() { window.clearInterval(ntRobotTimer); ntRobotTimer = null; }
    function rOval(ctx, x, y, rx, ry, rot) {
        ctx.save();
        ctx.translate(x, y);
        if (rot) { ctx.rotate(rot); }
        ctx.scale(rx || 1, ry || 1);
        ctx.beginPath();
        ctx.arc(0, 0, 1, 0, Math.PI * 2, false);
        ctx.restore();
    }
    function rRoundRect(ctx, x, y, w, h, r) {
        r = Math.min(r, w / 2, h / 2);
        ctx.beginPath();
        ctx.moveTo(x + r, y); ctx.lineTo(x + w - r, y); ctx.quadraticCurveTo(x + w, y, x + w, y + r);
        ctx.lineTo(x + w, y + h - r); ctx.quadraticCurveTo(x + w, y + h, x + w - r, y + h);
        ctx.lineTo(x + r, y + h); ctx.quadraticCurveTo(x, y + h, x, y + h - r);
        ctx.lineTo(x, y + r); ctx.quadraticCurveTo(x, y, x + r, y);
        ctx.closePath();
    }
    function spawnRobotParticles(kind, count) {
        var i;
        for (i = 0; i < count; i++) {
            ntRobotParticles.push({
                kind: kind, x: 0.25 + Math.random() * 0.5, y: 0.38 + Math.random() * 0.2,
                vx: (Math.random() - 0.5) * 0.008, vy: -0.005 - Math.random() * 0.008, life: 1.0
            });
        }
        if (ntRobotParticles.length > 26) { ntRobotParticles.splice(0, ntRobotParticles.length - 26); }
    }
    function triggerRobotGesture(mode, speech) {
        ntRobotMode = mode;
        var btns = el('nt-r-bar').getElementsByTagName('button');
        for (var i = 0; i < btns.length; i++) {
            var g = btns[i].getAttribute('data-rg');
            if (g) { btns[i].className = g === mode ? 'sel' : ''; }
        }
        if (mode !== 'auto') {
            ntRobotMood = mode;
            ntRobotMoodUntil = new Date().getTime() + 9000;
            if (mode === 'love') { spawnRobotParticles('heart', 6); }
            else if (mode === 'sparkle') { spawnRobotParticles('star', 6); }
            else if (mode === 'dance') { spawnRobotParticles('note', 5); }
            else if (mode === 'sleepy') { spawnRobotParticles('z', 3); }
        }
        if (speech) { text('nt-r-speech', speech); }
        drawNtRobotFrame();
    }
    function drawNtRobotFrame() {
        var cv = el('nt-robot-canvas'); if (!cv || ntPage !== 'robot') { return; }
        var parent = cv.parentNode, box = viewportSize();
        var pw = parent.clientWidth || box.width || 720, ph = parent.clientHeight || Math.max(240, (box.height || 600) - 160);
        var dpr = Math.min(2, window.devicePixelRatio || 1);
        if (cv.width !== Math.round(pw * dpr) || cv.height !== Math.round(ph * dpr)) {
            cv.width = Math.round(pw * dpr); cv.height = Math.round(ph * dpr);
        }
        var ctx = cv.getContext('2d'); if (!ctx) { return; }
        ctx.save(); ctx.scale(dpr, dpr); ctx.clearRect(0, 0, pw, ph);
        var now = new Date().getTime(), t = now / 1000;
        var playing = ntMedia.available && ntMedia.status === 'Playing' && ntConnected;
        var hr = new Date().getHours();
        var mood = ntRobotMood;
        if (ntRobotMode === 'auto') {
            if (now < ntRobotPetAt) { mood = 'love'; }
            else if (playing) { mood = 'dance'; text('nt-r-speech', 'Vibing to ' + (ntMedia.title || 'music') + ' \u266A'); }
            else if (ntFocus.end) { mood = 'sparkle'; text('nt-r-speech', 'Stay focused! You got this \u2605'); }
            else if (now > ntRobotMoodUntil) {
                var pool = (hr >= 22 || hr < 7) ? ['sleepy', 'happy', 'wink', 'love'] : ['happy', 'wave', 'wink', 'sparkle', 'love'];
                mood = pool[Math.floor(t / 7) % pool.length];
                ntRobotMood = mood; ntRobotMoodUntil = now + 6800;
                var msg = mood === 'wave' ? '*wave* Hello friend!' : mood === 'love' ? 'Happy to keep you company \u2665' : mood === 'wink' ? 'Hehe! Tap me anytime' : mood === 'sparkle' ? 'Ready for ideas \u2605' : mood === 'sleepy' ? 'Cozy night desk mode... zZz' : 'Hi! Tap me for cute gestures \u266A';
                text('nt-r-speech', msg);
            }
        } else if (now > ntRobotMoodUntil && ntRobotMode !== 'sleepy' && ntRobotMode !== 'dance') {
            ntRobotMode = 'auto';
        }
        var sc = Math.min(pw / 520, ph / 350);
        var isEilik = ntRobotStyle === 'eilik';
        var beat = mood === 'dance' ? Math.abs(Math.sin(t * 7.5)) : playing ? Math.abs(Math.sin(t * 5.2)) : 0;
        var hop = (now < ntRobotPetAt) ? -Math.abs(Math.sin(t * 10)) * 12 * sc : 0;
        var bobY = (mood === 'dance' ? Math.sin(t * 7.5) * 8 * sc : Math.sin(t * 2.2) * 4.5 * sc) + hop;
        var cx = pw / 2, cy = ph * (isEilik ? 0.44 : 0.43) + bobY;
        var accent = mood === 'love' ? '#ff5e8a' : mood === 'sparkle' ? '#ffd60a' : mood === 'sleepy' ? '#9f9bff' : '#3bf0ff';

        // Ambient starfield dust & aura halo rings
        for (var si = 0; si < 12; si++) {
            var sx = (Math.sin(si * 12.7 + t * 0.28) * 0.42 + 0.5) * pw;
            var sy = (Math.cos(si * 9.3 + t * 0.22) * 0.36 + 0.45) * ph;
            ctx.fillStyle = 'rgba(130,235,255,' + (0.14 + 0.22 * Math.abs(Math.sin(t * 1.8 + si))).toFixed(2) + ')';
            ctx.beginPath(); ctx.arc(sx, sy, (1.6 + (si % 3) * 0.9) * sc, 0, Math.PI * 2); ctx.fill();
        }
        var auraGrad = ctx.createRadialGradient(cx, cy + 12 * sc, 24 * sc, cx, cy + 12 * sc, 195 * sc);
        auraGrad.addColorStop(0, mood === 'love' ? 'rgba(255,94,138,0.24)' : mood === 'sparkle' ? 'rgba(255,214,10,0.20)' : 'rgba(59,240,255,' + (0.16 + beat * 0.14).toFixed(2) + ')');
        auraGrad.addColorStop(1, 'rgba(0,0,0,0)');
        ctx.fillStyle = auraGrad; ctx.beginPath(); ctx.arc(cx, cy + 12 * sc, 195 * sc, 0, Math.PI * 2); ctx.fill();

        // Tap shockwave ripple ring
        if (now < ntRobotPetAt) {
            var ringFrac = (1 - (ntRobotPetAt - now) / 3600);
            var ringR = (80 + (ringFrac * 4 % 1) * 140) * sc;
            ctx.strokeStyle = 'rgba(255,94,138,' + (0.65 * (1 - (ringFrac * 4 % 1))).toFixed(2) + ')';
            ctx.lineWidth = 3 * sc;
            ctx.beginPath(); ctx.arc(cx, cy + 12 * sc, ringR, 0, Math.PI * 2); ctx.stroke();
        }
        // Holographic beat ring when dancing / playing music
        if (mood === 'dance' || playing || mood === 'sparkle') {
            ctx.save(); ctx.strokeStyle = 'rgba(59,240,255,' + (0.2 + beat * 0.35).toFixed(2) + ')';
            ctx.lineWidth = 2.5 * sc;
            ctx.beginPath(); ctx.arc(cx, cy + 10 * sc, (132 + beat * 16) * sc, t * 1.4, t * 1.4 + Math.PI * 0.72); ctx.stroke();
            ctx.beginPath(); ctx.arc(cx, cy + 10 * sc, (132 + beat * 16) * sc, t * 1.4 + Math.PI, t * 1.4 + Math.PI * 1.72); ctx.stroke();
            ctx.restore();
        }

        var drawHappyArc = function (ex, ey, r) { ctx.beginPath(); ctx.arc(ex, ey + 6 * sc, r, Math.PI * 1.15, Math.PI * 1.85); ctx.stroke(); };
        var drawHeart = function (hx, hy, sz) {
            ctx.beginPath(); ctx.moveTo(hx, hy + sz * 0.35);
            ctx.bezierCurveTo(hx - sz, hy - sz * 0.4, hx - sz * 0.5, hy - sz * 1.1, hx, hy - sz * 0.4);
            ctx.bezierCurveTo(hx + sz * 0.5, hy - sz * 1.1, hx + sz, hy - sz * 0.4, hx, hy + sz * 0.35); ctx.fill();
        };
        var drawStar = function (sx, sy, r) {
            ctx.beginPath();
            for (var p = 0; p < 8; p++) {
                var ang = p * Math.PI / 4 + t * 1.5, rad = p % 2 === 0 ? r : r * 0.42;
                if (p === 0) { ctx.moveTo(sx + Math.cos(ang) * rad, sy + Math.sin(ang) * rad); }
                else { ctx.lineTo(sx + Math.cos(ang) * rad, sy + Math.sin(ang) * rad); }
            }
            ctx.closePath(); ctx.fill();
        };
        var drawEyesAndCheeks = function (eyeLX, eyeRX, eyeY, squareEyes, headCx, headCy) {
            var blushAlpha = (mood === 'love' || now < ntRobotPetAt) ? 0.65 : 0.28;
            ctx.fillStyle = 'rgba(255,110,148,' + blushAlpha + ')';
            rOval(ctx, headCx - 48 * sc, headCy + 24 * sc, 13 * sc, 7 * sc, 0); ctx.fill();
            rOval(ctx, headCx + 48 * sc, headCy + 24 * sc, 13 * sc, 7 * sc, 0); ctx.fill();

            var blink = (t % 4.2 > 4.05) ? 0.12 : 1.0;
            var lookX = Math.sin(t * 0.95) * 5 * sc, lookY = Math.cos(t * 0.75) * 2.5 * sc;
            ctx.fillStyle = accent; ctx.strokeStyle = accent; ctx.lineWidth = 5.5 * sc; ctx.lineCap = 'round';
            var drawSingleSquareEye = function (ex, ey) {
                var ew = 30 * sc, eh = 30 * sc * blink;
                rRoundRect(ctx, ex - ew / 2, ey - eh / 2, ew, eh, Math.min(9 * sc, eh / 2)); ctx.fill();
                if (blink > 0.4) {
                    ctx.fillStyle = 'rgba(255,255,255,0.45)';
                    rRoundRect(ctx, ex - ew * 0.28, ey - eh * 0.3, ew * 0.32, eh * 0.22, 3 * sc); ctx.fill();
                    ctx.fillStyle = accent;
                }
            };
            if (mood === 'love') {
                var pulse = 1 + Math.sin(t * 6.5) * 0.12;
                ctx.fillStyle = '#ff5e8a';
                drawHeart(eyeLX, eyeY + 7 * sc, 20 * sc * pulse);
                drawHeart(eyeRX, eyeY + 7 * sc, 20 * sc * pulse);
            } else if (mood === 'sparkle') {
                drawStar(eyeLX, eyeY, 20 * sc); drawStar(eyeRX, eyeY, 20 * sc);
            } else if (mood === 'sleepy') {
                ctx.beginPath(); ctx.arc(eyeLX, eyeY - 2 * sc, 16 * sc, 0.15, Math.PI - 0.15); ctx.stroke();
                ctx.beginPath(); ctx.arc(eyeRX, eyeY - 2 * sc, 16 * sc, 0.15, Math.PI - 0.15); ctx.stroke();
            } else if (mood === 'wink') {
                drawHappyArc(eyeLX, eyeY, 17 * sc);
                if (squareEyes) { drawSingleSquareEye(eyeRX + lookX * 0.4, eyeY); }
                else { rOval(ctx, eyeRX + lookX * 0.4, eyeY, 15 * sc, 18 * sc * blink, 0); ctx.fill(); }
            } else if (mood === 'wave' || now < ntRobotPetAt) {
                ctx.fillStyle = accent;
                rOval(ctx, eyeLX, eyeY + 1 * sc, 17 * sc, 12 * sc, -0.2); ctx.fill();
                rOval(ctx, eyeRX, eyeY + 1 * sc, 17 * sc, 12 * sc, 0.2); ctx.fill();
            } else if (mood === 'dance') {
                if (squareEyes) {
                    var eyBob = Math.sin(t * 10.5) * 3.5 * sc;
                    drawSingleSquareEye(eyeLX + lookX * 0.6, eyeY - 6 * sc + eyBob);
                    drawSingleSquareEye(eyeRX + lookX * 0.6, eyeY - 6 * sc + eyBob);
                } else {
                    drawHappyArc(eyeLX, eyeY - 6 * sc, 16 * sc);
                    drawHappyArc(eyeRX, eyeY - 6 * sc, 16 * sc);
                }
                for (var b = 0; b < 5; b++) {
                    var bh = (5 + Math.abs(Math.sin(t * 9.5 + b * 0.9)) * 12) * sc;
                    rRoundRect(ctx, headCx - 28 * sc + b * 12.5 * sc, eyeY + 25 * sc - bh / 2, 6.5 * sc, bh, 3 * sc); ctx.fill();
                }
            } else if (squareEyes) {
                drawSingleSquareEye(eyeLX + lookX, eyeY + lookY);
                drawSingleSquareEye(eyeRX + lookX, eyeY + lookY);
            } else {
                rOval(ctx, eyeLX + lookX, eyeY + lookY, 16 * sc, 19 * sc * blink, 0); ctx.fill();
                rOval(ctx, eyeRX + lookX, eyeY + lookY, 16 * sc, 19 * sc * blink, 0); ctx.fill();
                if (blink > 0.4) {
                    ctx.fillStyle = '#ffffff';
                    ctx.beginPath(); ctx.arc(eyeLX + lookX - 4 * sc, eyeY + lookY - 6 * sc, 4.5 * sc, 0, Math.PI * 2); ctx.fill();
                    ctx.beginPath(); ctx.arc(eyeRX + lookX - 4 * sc, eyeY + lookY - 6 * sc, 4.5 * sc, 0, Math.PI * 2); ctx.fill();
                }
            }
        };

        if (isEilik) {
            // --- EILIK DESK ROBOT (Pearly white + mint collar, waving curved left arm, seated pedestal) ---
            var bodyY = cy + 88 * sc;
            var baseY = bodyY + 58 * sc;
            ctx.fillStyle = 'rgba(0,0,0,0.45)';
            rOval(ctx, cx, baseY + 8 * sc, 114 * sc, 16 * sc, 0); ctx.fill();
            // White circular pedestal stand touching torso smoothly
            var pedGrad = ctx.createLinearGradient(cx, baseY - 12 * sc, cx, baseY + 12 * sc);
            pedGrad.addColorStop(0, '#f5f8fc'); pedGrad.addColorStop(1, '#bcc6d4');
            ctx.fillStyle = pedGrad;
            rOval(ctx, cx, baseY, 102 * sc, 15 * sc, 0); ctx.fill();

            // Articulated left arm (waving UP-OUTWARD like Eilik photo!) & right arm (resting down along side)
            ctx.save();
            ctx.translate(cx - 56 * sc, bodyY - 14 * sc);
            var waveLeft = mood === 'wave' ? (2.34 + Math.sin(t * 9) * 0.28) : mood === 'dance' ? (2.15 + Math.sin(t * 7.5) * 0.36) : (mood === 'love' || now < ntRobotPetAt) ? (2.3 + Math.sin(t * 6) * 0.2) : (2.32 + Math.sin(t * 2.2) * 0.14);
            ctx.rotate(waveLeft);
            ctx.fillStyle = '#edf2f7';
            rRoundRect(ctx, -12 * sc, -4 * sc, 26 * sc, 68 * sc, 13 * sc); ctx.fill();
            ctx.fillStyle = '#6fd8cc';
            rRoundRect(ctx, 5 * sc, 4 * sc, 9 * sc, 54 * sc, 4.5 * sc); ctx.fill();
            ctx.restore();

            ctx.save();
            ctx.translate(cx + 58 * sc, bodyY - 16 * sc);
            ctx.rotate(mood === 'dance' ? (-0.28 - Math.sin(t * 7.5) * 0.32) : (-0.2 + Math.sin(t * 2.1) * 0.08));
            ctx.fillStyle = '#edf2f7';
            rRoundRect(ctx, -12 * sc, -4 * sc, 26 * sc, 66 * sc, 13 * sc); ctx.fill();
            ctx.fillStyle = '#6fd8cc';
            rRoundRect(ctx, 4 * sc, 4 * sc, 9 * sc, 52 * sc, 4.5 * sc); ctx.fill();
            ctx.restore();

            // Pearlescent white egg torso + dark neck collar
            var bodyGrad = ctx.createLinearGradient(cx - 60 * sc, bodyY - 40 * sc, cx + 60 * sc, bodyY + 56 * sc);
            bodyGrad.addColorStop(0, '#ffffff'); bodyGrad.addColorStop(0.65, '#e6ecf4'); bodyGrad.addColorStop(1, '#c3cedc');
            ctx.fillStyle = bodyGrad;
            rOval(ctx, cx, bodyY + 4 * sc, 60 * sc, 56 * sc, 0); ctx.fill();
            ctx.fillStyle = '#202632';
            rRoundRect(ctx, cx - 24 * sc, bodyY - 46 * sc, 48 * sc, 12 * sc, 6 * sc); ctx.fill();
            // Signature mint-teal collar/bib + pinhole dot + emblem
            ctx.fillStyle = '#6fd8cc';
            rRoundRect(ctx, cx - 32 * sc, bodyY - 38 * sc, 64 * sc, 18 * sc, 9 * sc); ctx.fill();
            rRoundRect(ctx, cx - 10 * sc, bodyY - 32 * sc, 20 * sc, 36 * sc, 10 * sc); ctx.fill();
            ctx.fillStyle = '#47686c';
            ctx.beginPath(); ctx.arc(cx, bodyY + 12 * sc, 2.2 * sc, 0, Math.PI * 2); ctx.fill();
            ctx.fillStyle = 'rgba(22,38,44,0.52)';
            ctx.font = 'bold ' + Math.round(12 * sc) + 'px sans-serif';
            ctx.fillText('Eilik', cx + 16 * sc, bodyY - 6 * sc);

            // White ceramic dome head + mint crown
            var hW = 180 * sc, hH = 144 * sc;
            var headGrad = ctx.createLinearGradient(cx, cy - hH / 2, cx, cy + hH / 2);
            headGrad.addColorStop(0, '#ffffff'); headGrad.addColorStop(0.7, '#e7edf5'); headGrad.addColorStop(1, '#c3cedc');
            ctx.fillStyle = headGrad;
            rRoundRect(ctx, cx - hW / 2, cy - hH / 2, hW, hH, 64 * sc); ctx.fill();
            ctx.fillStyle = '#6fd8cc';
            rRoundRect(ctx, cx - 44 * sc, cy - hH / 2 - 2 * sc, 88 * sc, 11 * sc, 5 * sc); ctx.fill();
            // Dark side ear pods
            ctx.fillStyle = '#2c3340';
            rOval(ctx, cx - hW / 2 + 2 * sc, cy + 4 * sc, 7 * sc, 22 * sc, 0); ctx.fill();
            rOval(ctx, cx + hW / 2 - 2 * sc, cy + 4 * sc, 7 * sc, 22 * sc, 0); ctx.fill();
            // Black glossy visor + specular shine
            ctx.fillStyle = '#11151d';
            rRoundRect(ctx, cx - 68 * sc, cy - 38 * sc, 136 * sc, 92 * sc, 44 * sc); ctx.fill();
            ctx.fillStyle = 'rgba(255,255,255,0.08)';
            rRoundRect(ctx, cx - 54 * sc, cy - 32 * sc, 108 * sc, 20 * sc, 10 * sc); ctx.fill();

            drawEyesAndCheeks(cx - 28 * sc, cx + 28 * sc, cy + 4 * sc, false, cx, cy + 8 * sc);
        } else {
            // --- EMO DESK ROBOT (Raised purple headphones, dark cube + silver bezel, cyan square eyes, curved skateboard!) ---
            var boardY = ph * 0.84;
            var tilt = mood === 'dance' ? Math.sin(t * 7.5) * 0.04 : mood === 'wave' ? -0.03 : Math.sin(t * 1.8) * 0.015;
            ctx.fillStyle = 'rgba(59,240,255,' + (0.12 + beat * 0.14).toFixed(2) + ')';
            rOval(ctx, cx, boardY + 19 * sc, 145 * sc, 12 * sc, 0); ctx.fill();
            ctx.fillStyle = 'rgba(0,0,0,0.48)';
            rOval(ctx, cx, boardY + 18 * sc, 128 * sc, 11 * sc, 0); ctx.fill();

            // Sculpted curved skateboard deck with upturned kicktails
            ctx.save(); ctx.translate(cx, boardY); ctx.rotate(tilt);
            ctx.fillStyle = '#1a1b24';
            rRoundRect(ctx, -102 * sc, 7 * sc, 204 * sc, 10 * sc, 5 * sc); ctx.fill();
            var deckGrad = ctx.createLinearGradient(-136 * sc, -14 * sc, 136 * sc, 8 * sc);
            deckGrad.addColorStop(0, '#cfd4df'); deckGrad.addColorStop(0.5, '#64697a'); deckGrad.addColorStop(1, '#bcc2d0');
            ctx.strokeStyle = deckGrad; ctx.lineWidth = 10 * sc; ctx.lineCap = 'round'; ctx.lineJoin = 'round';
            ctx.beginPath();
            ctx.moveTo(-136 * sc, -14 * sc);
            ctx.quadraticCurveTo(-116 * sc, 2 * sc, -88 * sc, 2 * sc);
            ctx.lineTo(88 * sc, 2 * sc);
            ctx.quadraticCurveTo(116 * sc, 2 * sc, 136 * sc, -14 * sc);
            ctx.stroke();
            ctx.strokeStyle = '#323542'; ctx.lineWidth = 5 * sc;
            ctx.beginPath();
            ctx.moveTo(-132 * sc, -16 * sc);
            ctx.quadraticCurveTo(-114 * sc, -1 * sc, -86 * sc, -1 * sc);
            ctx.lineTo(86 * sc, -1 * sc);
            ctx.quadraticCurveTo(114 * sc, -1 * sc, 132 * sc, -16 * sc);
            ctx.stroke();

            // Chunky robot legs & wide square sneaker feet + vertical LED pill accents
            var legY = cy + 62 * sc - boardY;
            var legBounce = mood === 'dance' ? Math.sin(t * 15) * 3 * sc : 0;
            ctx.fillStyle = '#282738';
            rRoundRect(ctx, -48 * sc, legY, 26 * sc, -legY - 12 * sc + legBounce, 8 * sc); ctx.fill();
            rRoundRect(ctx, 22 * sc, legY, 26 * sc, -legY - 12 * sc - legBounce, 8 * sc); ctx.fill();
            // Feet + purple sole glow + vertical LED pills
            ctx.fillStyle = '#323144';
            rRoundRect(ctx, -64 * sc, -30 * sc, 54 * sc, 27 * sc, 9 * sc); ctx.fill();
            rRoundRect(ctx, 10 * sc, -30 * sc, 54 * sc, 27 * sc, 9 * sc); ctx.fill();
            ctx.fillStyle = '#5e45e6';
            rRoundRect(ctx, -62 * sc, -8 * sc, 50 * sc, 5 * sc, 2.5 * sc); ctx.fill();
            rRoundRect(ctx, 12 * sc, -8 * sc, 50 * sc, 5 * sc, 2.5 * sc); ctx.fill();
            ctx.fillStyle = '#7c64ff';
            rRoundRect(ctx, -39 * sc, -21 * sc, 4 * sc, 9 * sc, 2 * sc); ctx.fill();
            rRoundRect(ctx, 35 * sc, -21 * sc, 4 * sc, 9 * sc, 2 * sc); ctx.fill();
            ctx.restore();

            // Head tilt
            ctx.save(); ctx.translate(cx, cy);
            ctx.rotate(mood === 'dance' ? Math.sin(t * 7.5) * 0.05 : mood === 'wave' ? 0.05 : Math.sin(t * 1.4) * 0.025);

            var cW = 166 * sc, cH = 148 * sc;
            // Raised purple over-ear headphones arch + cyan top accent strips
            ctx.strokeStyle = '#4e3dd8'; ctx.lineWidth = 10 * sc;
            ctx.beginPath(); ctx.arc(0, -6 * sc, cW * 0.62, Math.PI * 1.02, Math.PI * 1.98); ctx.stroke();
            ctx.strokeStyle = accent; ctx.lineWidth = 3.5 * sc;
            ctx.beginPath(); ctx.arc(0, -6 * sc, cW * 0.625, Math.PI * 1.24, Math.PI * 1.32); ctx.stroke();
            ctx.beginPath(); ctx.arc(0, -6 * sc, cW * 0.625, Math.PI * 1.68, Math.PI * 1.76); ctx.stroke();
            // Headphone earcups (left & right)
            ctx.fillStyle = '#4e3dd8';
            rRoundRect(ctx, -cW / 2 - 22 * sc, -36 * sc, 28 * sc, 72 * sc, 13 * sc); ctx.fill();
            rRoundRect(ctx, cW / 2 - 6 * sc, -36 * sc, 28 * sc, 72 * sc, 13 * sc); ctx.fill();
            ctx.strokeStyle = accent; ctx.lineWidth = (2.4 + beat * 1.8) * sc;
            rRoundRect(ctx, -cW / 2 - 17 * sc, -26 * sc, 13 * sc, 52 * sc, 6 * sc); ctx.stroke();
            rRoundRect(ctx, cW / 2 + 4 * sc, -26 * sc, 13 * sc, 52 * sc, 6 * sc); ctx.stroke();

            // Charcoal-indigo rounded cube head
            var cubeGrad = ctx.createLinearGradient(0, -cH / 2, 0, cH / 2);
            cubeGrad.addColorStop(0, '#363448'); cubeGrad.addColorStop(1, '#1e1d2a');
            ctx.fillStyle = cubeGrad;
            rRoundRect(ctx, -cW / 2, -cH / 2, cW, cH, 40 * sc); ctx.fill();

            // Brushed silver metallic inner visor bezel
            var bezelGrad = ctx.createLinearGradient(-cW * 0.4, -cH * 0.4, cW * 0.4, cH * 0.4);
            bezelGrad.addColorStop(0, '#d2d7e0'); bezelGrad.addColorStop(0.5, '#8c92a0'); bezelGrad.addColorStop(1, '#c0c5d0');
            ctx.fillStyle = bezelGrad;
            rRoundRect(ctx, -cW * 0.41, -cH * 0.39, cW * 0.82, cH * 0.78, 30 * sc); ctx.fill();

            // Dark matte screen face + subtle glass reflection
            ctx.fillStyle = '#12141c';
            rRoundRect(ctx, -cW * 0.37, -cH * 0.34, cW * 0.74, cH * 0.68, 25 * sc); ctx.fill();
            ctx.fillStyle = 'rgba(255,255,255,0.06)';
            rRoundRect(ctx, -cW * 0.31, -cH * 0.3, cW * 0.62, 18 * sc, 9 * sc); ctx.fill();

            // Forehead camera sensor dot
            ctx.fillStyle = '#090b10';
            ctx.beginPath(); ctx.arc(0, -cH * 0.35, 5.5 * sc, 0, Math.PI * 2); ctx.fill();
            ctx.fillStyle = 'rgba(130,220,255,0.5)';
            ctx.beginPath(); ctx.arc(-1.5 * sc, -cH * 0.35 - 1.5 * sc, 1.8 * sc, 0, Math.PI * 2); ctx.fill();

            drawEyesAndCheeks(-28 * sc, 28 * sc, -2 * sc, true, 0, 0);
            ctx.restore();
        }

        // Autonomous ambient particle bursts + interactive floating particles
        if (mood === 'dance' && Math.random() < 0.08) { spawnRobotParticles('note', 1); }
        else if (mood === 'love' && Math.random() < 0.07) { spawnRobotParticles('heart', 1); }
        else if (mood === 'sparkle' && Math.random() < 0.08) { spawnRobotParticles('star', 1); }
        else if (mood === 'sleepy' && Math.random() < 0.05) { spawnRobotParticles('z', 1); }

        ctx.font = 'bold ' + Math.round(20 * sc) + 'px sans-serif';
        for (var pi = ntRobotParticles.length - 1; pi >= 0; pi--) {
            var pt = ntRobotParticles[pi];
            pt.x += pt.vx; pt.y += pt.vy; pt.life -= 0.024;
            if (pt.life <= 0) { ntRobotParticles.splice(pi, 1); continue; }
            ctx.fillStyle = pt.kind === 'heart' ? 'rgba(255,94,138,' + pt.life + ')' : pt.kind === 'star' ? 'rgba(255,214,10,' + pt.life + ')' : pt.kind === 'z' ? 'rgba(170,175,255,' + pt.life + ')' : 'rgba(59,240,255,' + pt.life + ')';
            var glyph = pt.kind === 'heart' ? '\u2665' : pt.kind === 'star' ? '\u2605' : pt.kind === 'z' ? 'Z' : '\u266A';
            ctx.fillText(glyph, pt.x * pw, pt.y * ph);
        }
        ctx.restore();
    }
    function startNtRobot() {
        stopNtRobot();
        ntRobotTimer = window.setInterval(drawNtRobotFrame, 45);
        drawNtRobotFrame();
    }
    function drawNtFocusOrbit() {
        var c = el('nt-focus-orbit');
        if (!c || ntPage !== 'focus') { return; }
        var pw = c.clientWidth || 1024, ph = c.clientHeight || 600;
        if (c.width !== pw || c.height !== ph) { c.width = pw; c.height = ph; }
        var ctx = c.getContext('2d');
        if (!ctx) { return; }
        ctx.clearRect(0, 0, pw, ph);
        var t = new Date().getTime() * (ntFocus.end ? 0.0021 : 0.0011);
        var cx = pw * 0.5, cy = ph * 0.45, baseR = Math.min(pw, ph) * 0.31;
        var cols = ['#5ef7c5', '#52d8dd', '#4cf19e', '#45dfb5', '#6bffcd'];
        var i;
        for (i = 0; i < 10; i++) {
            var ang = t + i * (Math.PI * 2 / 10);
            var wv = 0.5 + 0.5 * Math.sin(t * 1.6 + i * 0.85);
            var orbitR = baseR * (0.86 + 0.14 * Math.sin(t * 0.9 + i));
            var bx = cx + Math.cos(ang) * orbitR;
            var by = cy + Math.sin(ang) * orbitR * 0.88;
            var rx = (12 + 16 * wv) * (pw / 1024);
            var ry = rx * (0.82 + 0.28 * Math.cos(ang * 2));
            ctx.save();
            ctx.globalAlpha = 0.18 + 0.48 * wv;
            ctx.fillStyle = cols[i % cols.length];
            rOval(ctx, bx, by, rx, ry, ang + 0.45);
            ctx.fill();
            ctx.restore();
        }
        for (i = 0; i < 6; i++) {
            var da = -t * 0.65 + i * (Math.PI * 2 / 6);
            var sp = ((t * 0.32 + i * 0.19) % 1 + 1) % 1;
            var dr = baseR * (1.1 + 0.6 * sp);
            ctx.save();
            ctx.globalAlpha = 0.48 * (1 - sp);
            ctx.fillStyle = i % 2 === 0 ? '#5ef7c5' : '#52d8dd';
            ctx.beginPath();
            ctx.arc(cx + Math.cos(da) * dr, cy + Math.sin(da) * dr * 0.85, Math.max(4, (19 - 13 * sp) * (pw / 1024)), 0, Math.PI * 2, false);
            ctx.fill();
            ctx.restore();
        }
    }
    function stopNtFocusOrbit() { window.clearInterval(ntFocusOrbitTimer); ntFocusOrbitTimer = null; }
    function startNtFocusOrbit() {
        stopNtFocusOrbit();
        ntFocusOrbitTimer = window.setInterval(drawNtFocusOrbit, 55);
        drawNtFocusOrbit();
    }
    function stopNtMotion() { window.clearInterval(ntMotionTimer); ntMotionTimer = null; }
    function drawNtMotionFrame() {
        var map = {
            minimal: 'nt-minimal-bg', liquid: 'nt-liquid-bg', kinetic: 'nt-kinetic-bg',
            matrix: 'nt-matrix-bg', home: 'nt-home-bg', music: 'nt-music-bg',
            apps: 'nt-apps-bg', horoscope: 'nt-horo-bg'
        };
        var cid = map[ntPage]; if (!cid) { return; }
        var c = el(cid); if (!c) { return; }
        var pw = c.clientWidth || 1024, ph = c.clientHeight || 600;
        if (c.width !== pw || c.height !== ph) { c.width = pw; c.height = ph; }
        var ctx = c.getContext('2d'); if (!ctx) { return; }
        ctx.clearRect(0, 0, pw, ph);
        var t = new Date().getTime() * 0.0014;
        var i, r, col;
        if (ntPage === 'liquid' || ntPage === 'home') {
            var cols = 8, cw = pw / cols, wx = (0.5 + 0.45 * Math.sin(t * 0.65)) * pw;
            var pal = ['#0c1966', '#1d39ba', '#3556de', '#576bf0', '#8874ff', '#b593ff', '#d4b8ff', '#9b86f5'];
            for (i = 0; i < cols; i++) {
                var x0 = i * cw, lum = Math.max(0, 1 - Math.abs((x0 + cw * 0.5) - wx) / (pw * 0.55));
                ctx.fillStyle = pal[i % pal.length];
                ctx.globalAlpha = ntPage === 'home' ? (0.04 + 0.08 * lum) : (0.48 + 0.25 * lum);
                ctx.fillRect(x0, 0, cw - 1, ph);
                ctx.fillStyle = '#ffffff';
                ctx.globalAlpha = ntPage === 'home' ? (0.05 + 0.06 * lum) : (0.14 + 0.18 * lum);
                ctx.fillRect(x0, 0, 1.5, ph);
            }
            ctx.globalAlpha = 1;
        } else if (ntPage === 'kinetic') {
            var kCols = 5, kw = pw / kCols;
            var kPal = [['#1d84df', '#6ac0ff'], ['#0b2a4f', '#3596ee'], ['#d6eaff', '#3b9bf4'], ['#1b7dd8', '#07162a'], ['#54aff8', '#dff1ff']];
            for (i = 0; i < kCols; i++) {
                var sh = ph * 0.22 * Math.sin(t * 0.95 + i * 1.15);
                var g = ctx.createLinearGradient(0, sh - ph * 0.25, 0, ph + sh + ph * 0.25);
                g.addColorStop(0, kPal[i][0]); g.addColorStop(1, kPal[i][1]);
                ctx.fillStyle = g;
                ctx.fillRect(i * kw, 0, kw + 1, ph);
            }
        } else if (ntPage === 'minimal') {
            var pt = ((new Date().getTime() * 0.00055) % 1 + 1) % 1, maxR = Math.max(pw, ph) * 0.56;
            for (r = 0; r < 4; r++) {
                var phs = (pt + r * 0.25) % 1;
                ctx.strokeStyle = '#7ae0ff';
                ctx.globalAlpha = Math.max(0, 0.3 * (1 - phs));
                ctx.lineWidth = Math.max(2, 9 * phs);
                ctx.beginPath(); ctx.arc(pw * 0.5, ph * 0.5, maxR * (0.18 + 0.82 * phs), 0, Math.PI * 2, false); ctx.stroke();
            }
            ctx.globalAlpha = 1;
        } else if (ntPage === 'music') {
            var gx = 16, gy = 9, sx = pw / (gx + 1), sy = ph / (gy + 1);
            var spd = ntMedia.status === 'Playing' ? 1.8 : 0.6;
            for (r = 1; r <= gy; r++) {
                for (col = 1; col <= gx; col++) {
                    var wv = 0.5 + 0.5 * Math.sin(t * spd + col * 0.45 - r * 0.55);
                    ctx.fillStyle = wv > 0.62 ? '#c4b5fd' : '#5ef7c5';
                    ctx.globalAlpha = 0.07 + 0.18 * wv;
                    ctx.beginPath(); ctx.arc(col * sx, r * sy, 1.5 + 3.4 * wv, 0, Math.PI * 2, false); ctx.fill();
                }
            }
            ctx.globalAlpha = 1;
        } else if (ntPage === 'matrix' || ntPage === 'apps') {
            var mx = 6, my = 4, dx = pw / (mx + 1), dy = ph / (my + 1);
            for (r = 1; r <= my; r++) {
                for (col = 1; col <= mx; col++) {
                    var px = col * dx, py = r * dy, pls = 0.5 + 0.5 * Math.sin(t + col * 0.7 + r * 0.9);
                    var sz = (ntPage === 'matrix' ? 4 : 2.8) + 2 * pls;
                    ctx.save(); ctx.translate(px, py); ctx.rotate(Math.PI / 4);
                    ctx.fillStyle = ntPage === 'matrix' ? '#ffffff' : '#5ce1e6';
                    ctx.globalAlpha = (ntPage === 'matrix' ? 0.25 : 0.12) + 0.42 * pls;
                    ctx.fillRect(-sz, -sz, sz * 2, sz * 2);
                    ctx.restore();
                }
            }
            ctx.globalAlpha = 1;
        } else if (ntPage === 'horoscope') {
            var scS = [
                [0.16, 0.22], [0.21, 0.34], [0.24, 0.48],
                [0.34, 0.38], [0.46, 0.44], [0.58, 0.56],
                [0.65, 0.70], [0.74, 0.77], [0.83, 0.73], [0.86, 0.62]
            ];
            var hr = Math.min(pw, ph) * 0.42;
            var hg = ctx.createRadialGradient(pw * 0.72, ph * 0.32, 0, pw * 0.72, ph * 0.32, hr);
            hg.addColorStop(0, 'rgba(255, 118, 88, 0.16)');
            hg.addColorStop(0.55, 'rgba(138, 92, 246, 0.08)');
            hg.addColorStop(1, 'rgba(8, 11, 22, 0)');
            ctx.fillStyle = hg; ctx.globalAlpha = 1;
            ctx.beginPath(); ctx.arc(pw * 0.72, ph * 0.32, hr, 0, Math.PI * 2, false); ctx.fill();
            ctx.strokeStyle = '#ffd584'; ctx.lineWidth = 1.4; ctx.globalAlpha = 0.24;
            ctx.beginPath();
            ctx.moveTo(scS[0][0] * pw, scS[0][1] * ph); ctx.lineTo(scS[3][0] * pw, scS[3][1] * ph);
            ctx.moveTo(scS[1][0] * pw, scS[1][1] * ph); ctx.lineTo(scS[3][0] * pw, scS[3][1] * ph);
            ctx.moveTo(scS[2][0] * pw, scS[2][1] * ph); ctx.lineTo(scS[3][0] * pw, scS[3][1] * ph);
            for (i = 3; i < scS.length - 1; i++) { ctx.lineTo(scS[i + 1][0] * pw, scS[i + 1][1] * ph); }
            ctx.stroke();
            for (i = 0; i < scS.length; i++) {
                var sp = 0.5 + 0.5 * Math.sin(t * 1.9 + i * 0.9);
                ctx.fillStyle = i === 4 ? '#ff9266' : '#ffe0a5';
                ctx.globalAlpha = i === 4 ? (0.65 + 0.32 * sp) : (0.45 + 0.38 * sp);
                ctx.beginPath(); ctx.arc(scS[i][0] * pw, scS[i][1] * ph, i === 4 ? (4.2 + 1.4 * sp) : (2 + 0.8 * sp), 0, Math.PI * 2, false); ctx.fill();
            }
            for (i = 0; i < 16; i++) {
                var hx = ((i * 197 + 43) % 100) / 100 * pw, hy = ((i * 131 + 19) % 100) / 100 * ph;
                ctx.fillStyle = i % 3 === 0 ? '#ffd584' : '#c7a4ff';
                ctx.globalAlpha = 0.16 + 0.45 * (0.5 + 0.5 * Math.sin(t * 1.6 + i * 1.2));
                ctx.beginPath(); ctx.arc(hx, hy, i % 4 === 0 ? 2.4 : 1.4, 0, Math.PI * 2, false); ctx.fill();
            }
            ctx.globalAlpha = 1;
        }
    }
    function startNtMotion() {
        stopNtMotion();
        var map = { minimal: 1, liquid: 1, kinetic: 1, matrix: 1, home: 1, music: 1, apps: 1, horoscope: 1 };
        if (!map[ntPage]) { return; }
        drawNtMotionFrame();
        ntMotionTimer = window.setInterval(drawNtMotionFrame, 75);
    }
    function showNt(name, publish, slideDir) {
        if (name === 'clock') { name = ntFace; }
        if (isClockPage(name)) { ntFace = name; saveStore('pbl-nt-face', name); }
        if (ALL_PAGES.indexOf(name) === -1) { name = ntFace || 'orange'; }
        var prevPage = ntPage;
        ntPage = name; saveStore('pbl-nt-page', name);
        window.clearTimeout(ntSlideOutTimer);
        var animOut = (slideDir && prevPage && prevPage !== name) ? (slideDir > 0 ? 'nt-out-left' : 'nt-out-right') : '';
        var animIn = slideDir ? (slideDir > 0 ? ' nt-slide-left' : ' nt-slide-right') : '';
        for (var i = 0; i < ALL_PAGES.length; i++) {
            var p = ALL_PAGES[i], cls = 'nt-page';
            if (p === name) {
                cls = 'nt-page active' + animIn;
                if (p === 'music' && ntFullLyrics) { cls += ' nt-m-full'; }
                if (p === 'music' && ntMedia.status === 'Playing') { cls += ' nt-m-playing'; }
            } else if (animOut && p === prevPage) {
                cls = 'nt-page ' + animOut;
            }
            el('nt-' + p).className = cls;
        }
        if (animOut) {
            ntSlideOutTimer = window.setTimeout(function () {
                var outEl = el('nt-' + prevPage);
                if (outEl && prevPage !== ntPage) { outEl.className = 'nt-page'; }
            }, 260);
        }
        var btns = el('nt-nav').getElementsByTagName('button');
        var clockActive = isClockPage(name);
        for (var j = 0; j < btns.length; j++) {
            var navKey = btns[j].getAttribute('data-nt');
            if (navKey) { btns[j].className = navKey === (clockActive ? 'clock' : name) ? 'sel' : ''; }
        }
        var faces = el('nt-face-picker').getElementsByTagName('button');
        for (var k = 0; k < faces.length; k++) { faces[k].className = faces[k].getAttribute('data-nt-face') === name ? 'sel' : ''; }
        el('nt-face-picker').style.display = clockActive ? 'block' : 'none';
        el('nt-modal').style.display = 'none';
        ntLastLyric = -2;
        if (ntLastPaneCls.indexOf('nt-quiet') === -1) { wakeNtControls(); }
        if (name === 'world') { renderNtWorld(new Date()); }
        if (name === 'cal') { buildNtCal(new Date()); }
        if (name === 'photos') { ntLastPhotoFitKey = ''; fitNtPhotos(); }
        if (name === 'music' && ntMedia.available && ntLyricsKey !== (ntMedia.title || '') + '|' + (ntMedia.artist || '')) { ntLoadLyrics((ntMedia.title || '') + '|' + (ntMedia.artist || '')); }
        if (name === 'horoscope') { renderNtHoroscope(); ntLoadHoroscope('', false, false); }
        if (name === 'settings') { renderNtSettings(); }
        if (name === 'home') { ntLastHomeKey = ''; renderNtHomeLayout(); fitNtPhotos(); }
        if (name === 'robot') { startNtRobot(); } else { stopNtRobot(); }
        if (name === 'focus') { startNtFocusOrbit(); } else { stopNtFocusOrbit(); }
        startNtMotion();
        updateMusicLiveTimer();
        if (publish) {
            ntManualAt = new Date().getTime();
            ntViewChanged = ntManualAt; ntViewBusy = true;
            var destination = clockActive ? 'clock' : name;
            request('/api/view', { view: destination }, function () { ntViewBusy = false; });
        }
    }
    function hideNtControls() {
        window.clearTimeout(ntControlTimer);
        if (el('native-pane').className.indexOf('nt-quiet') === -1) {
            el('native-pane').className += ' nt-quiet';
            ntLastPaneCls = el('native-pane').className;
        }
    }
    function wakeNtControls() {
        el('native-pane').className = el('native-pane').className.replace(/ nt-quiet|nt-quiet/g, '');
        ntLastPaneCls = el('native-pane').className;
        window.clearTimeout(ntControlTimer);
        if (ntHideDelay > 0) { ntControlTimer = window.setTimeout(hideNtControls, ntHideDelay * 1000); }
    }
    function hideToolbar() {
        window.clearTimeout(tbTimer);
        if (el('toolbar').className === 'expanded') { return; }
        if (document.body.className.indexOf('tb-hidden') === -1) {
            document.body.className = (document.body.className ? document.body.className + ' ' : '') + 'tb-hidden';
        }
    }
    function wakeToolbar() {
        document.body.className = document.body.className.replace(/ tb-hidden|tb-hidden/g, '');
        window.clearTimeout(tbTimer);
        var delay = (tabletMode && ntHideDelay > 0) ? ntHideDelay : 5;
        if (!tabletMode || ntHideDelay !== 0) { tbTimer = window.setTimeout(hideToolbar, delay * 1000); }
    }
    function ntToast(message) {
        text('nt-toast', message); el('nt-toast').style.display = 'block';
        window.clearTimeout(ntToast.timer); ntToast.timer = window.setTimeout(function () { el('nt-toast').style.display = 'none'; }, 2800);
    }
    function fitNtPhotos() {
        if (ntPage !== 'photos' && ntPage !== 'home') { return; }
        var vp = viewportSize(), fitKey = ntPage + '|' + vp.width + 'x' + vp.height + '|' + ntPhotoOptions.x + ',' + ntPhotoOptions.y + '|' + ntPhoto;
        if (fitKey === ntLastPhotoFitKey) { return; }
        ntLastPhotoFitKey = fitKey;
        var photos = [el('nt-p-img'), el('nt-p-foreground'), el('nt-h-photo')];
        for (var i = 0; i < photos.length; i++) {
            var img = photos[i], parent = img.parentNode;
            if (!img.naturalWidth || !img.naturalHeight || !parent.clientWidth || !parent.clientHeight) { continue; }
            var width = parent.clientWidth, height = parent.clientHeight;
            var scale = Math.max(width / img.naturalWidth, height / img.naturalHeight);
            var w = img.naturalWidth * scale, h = img.naturalHeight * scale;
            img.style.width = w + 'px'; img.style.height = h + 'px';
            img.style.left = (width - w) * ntPhotoOptions.x / 100 + 'px';
            img.style.top = (height - h) * ntPhotoOptions.y / 100 + 'px';
        }
    }
    function tintMusicFromArt() {
        var box = el('nt-music'), img = el('nt-m-art');
        if (!box) { return; }
        var c1 = '#162721', c2 = '#0d1110';
        try {
            if (img && img.naturalWidth && img.style.display !== 'none') {
                var cv = document.createElement('canvas'); cv.width = 4; cv.height = 4;
                var ctx = cv.getContext('2d');
                if (ctx) {
                    ctx.drawImage(img, 0, 0, 4, 4);
                    var px = ctx.getImageData(0, 0, 4, 4).data, r = 0, g = 0, b = 0, n = 0;
                    for (var i = 0; i < px.length; i += 4) { r += px[i]; g += px[i + 1]; b += px[i + 2]; n++; }
                    if (n) {
                        r = Math.max(18, Math.min(82, Math.round(r / n * 0.42)));
                        g = Math.max(20, Math.min(88, Math.round(g / n * 0.44)));
                        b = Math.max(20, Math.min(92, Math.round(b / n * 0.44)));
                        c1 = 'rgb(' + r + ',' + g + ',' + b + ')';
                        c2 = 'rgb(' + Math.max(10, Math.round(r * 0.4)) + ',' + Math.max(12, Math.round(g * 0.4)) + ',' + Math.max(12, Math.round(b * 0.4)) + ')';
                    }
                }
            }
        } catch (ignore) {}
        box.style.background = 'linear-gradient(125deg, ' + c2 + ' 0%, ' + c1 + ' 62%, ' + c2 + ' 100%)';
    }
    function ntControl(data) {
        request('/api/control', data, function (st, result) {
            if (st !== 200 || !result || !result.ok) { ntToast(result && result.error ? result.error : 'Control unavailable · try again'); }
            else if (data.kind === 'shortcut') { ntToast('Triggered on desktop'); }
        });
    }
    function ntMediaPos() {
        if (typeof ntMedia.position !== 'number') { return 0; }
        if (!ntConnected || ntMedia.status !== 'Playing' || !ntMediaAt) { return ntMedia.position; }
        var p = ntMedia.position + (new Date().getTime() - ntMediaAt) / 1000;
        return ntMedia.duration > 0 ? Math.min(ntMedia.duration, p) : p;
    }
    function updateLiveBtn() {
        var btn = el('nt-lyr-live'); if (!btn) { return; }
        btn.className = (!ntFollow && ntLyrics.length) ? 'hot' : '';
        text('nt-lyr-live', ntFollow ? 'Live' : 'Return to Live');
    }
    function ntSyncWords(idx, pos) {
        if (idx < 0 || idx >= ntLyrics.length || !ntWordElems[idx] || !ntWordElems[idx].length) { return; }
        var spans = ntWordElems[idx], line = ntLyrics[idx];
        var nextTime = (idx + 1 < ntLyrics.length) ? ntLyrics[idx + 1].time : (ntMedia.duration > line.time ? ntMedia.duration : line.time + 4.0);
        var spanDur = Math.max(0.8, Math.min(9.0, nextTime - line.time));
        var prog = Math.max(0, Math.min(1, (pos - line.time) / spanDur));
        var sungCount = 0;
        if (line.words && line.words.length === spans.length) {
            for (var w = 0; w < line.words.length; w++) { if (line.words[w].time <= pos) { sungCount = w + 1; } else { break; } }
        } else {
            sungCount = Math.max(1, Math.ceil(prog * spans.length));
        }
        var wKey = idx + ':' + sungCount;
        if (wKey === ntLastWordKey) { return; }
        ntLastWordKey = wKey;
        for (var j = 0; j < spans.length; j++) {
            spans[j].className = j < sungCount ? 'nt-lyr-word sung' : 'nt-lyr-word';
        }
    }
    function ntMediaBucket() {
        var src = String(ntMedia.source || '').toLowerCase();
        if (src.indexOf('apple') !== -1) { return 'applemusic'; }
        if (src.indexOf('spotify') !== -1) { return 'spotify'; }
        if (src.indexOf('chrome') !== -1 || src.indexOf('edge') !== -1 || src.indexOf('firefox') !== -1 || src.indexOf('brave') !== -1 || src.indexOf('opera') !== -1 || src.indexOf('arc') !== -1 || src.indexOf('youtube') !== -1) { return 'browser'; }
        return 'other';
    }
    function ntSourceTag() {
        var b = ntMediaBucket();
        if (b === 'applemusic') { return 'AM '; }
        if (b === 'browser') { return 'YT '; }
        if (b === 'spotify') { return 'SP '; }
        return '';
    }
    function getNtOffset() {
        var b = ntMediaBucket(), raw = readStore('pbl-nt-off-' + b, '');
        if (!raw && b === 'applemusic') { raw = readStore('pbl-nt-offset-v3', '2.75'); }
        if (!raw) { return b === 'applemusic' ? 2.75 : 0; }
        var n = Number(raw);
        return isFinite(n) ? n : (b === 'applemusic' ? 2.75 : 0);
    }
    function refreshOffsetLabel() {
        ntOffset = getNtOffset();
        text('nt-lyr-offset', ntSourceTag() + (ntOffset >= 0 ? '+' : '') + ntOffset.toFixed(2) + 's');
    }
    function ntSyncLyrics() {
        var box = el('nt-lyr-list'), children = box.children;
        if (ntPage !== 'music' || !ntLyrics.length || !children.length) { return; }
        ntOffset = getNtOffset();
        var pos = ntMediaPos() + (ntMedia.status === 'Playing' ? ntOffset : 0), idx = -1;
        for (var i = 0; i < ntLyrics.length; i++) { if (ntLyrics[i].time <= pos) { idx = i; } else { break; } }
        if (idx !== ntLastLyric) {
            ntLastLyric = idx; ntLastWordKey = '';
            for (var j = 0; j < children.length; j++) {
                var row = children[j], li = row._lyrIdx;
                if (typeof li !== 'number') { continue; }
                var cls = 'nt-lyr-line';
                if (li < idx) { cls += ' past'; }
                else if (li === idx) { cls += ' active'; }
                else if (li === idx + 1) { cls += ' next'; }
                row.className = cls;
                row.style.fontSize = li === idx ? (Number(ntLyricSize) + 4) + 'px' : ntLyricSize + 'px';
                if (li !== idx && ntWordElems[li]) {
                    for (var s = 0; s < ntWordElems[li].length; s++) { ntWordElems[li][s].className = ''; }
                }
            }
            if (ntFollow) {
                var target = null;
                for (var k = 0; k < children.length; k++) { if (children[k]._lyrIdx === idx) { target = children[k]; break; } }
                if (target) {
                    var sc = el('nt-lyr-box');
                    sc.scrollTop = Math.max(0, target.offsetTop - Math.round((sc.clientHeight || 420) * 0.34));
                }
            }
        }
        if (idx >= 0) { ntSyncWords(idx, pos); }
    }
    function ntRenderLyrics() {
        var box = el('nt-lyr-list'); box.innerHTML = ''; ntLastLyric = -2; ntLastWordKey = ''; ntWordElems = [];
        updateLiveBtn();
        if (!ntLyrics.length) {
            if (!ntPlain) {
                var empty = document.createElement('div'); empty.className = 'nt-lyr-plain';
                empty.appendChild(document.createTextNode('Instrumental or no synced lyrics available.'));
                box.appendChild(empty); return;
            }
            var plainLines = ntPlain.split(/\r?\n/);
            for (var p = 0; p < plainLines.length; p++) {
                var txt = plainLines[p];
                var pd = document.createElement('div'); pd.className = 'nt-lyr-plain';
                pd.style.fontSize = Math.max(20, Number(ntLyricSize) - 4) + 'px';
                pd.appendChild(document.createTextNode(txt || ' '));
                box.appendChild(pd);
            }
            return;
        }
        var prevTime = 0;
        for (var i = 0; i < ntLyrics.length; i++) {
            var item = ntLyrics[i];
            if (item.time - prevTime >= 12.0) {
                var gap = document.createElement('div'); gap.className = 'nt-lyr-gap';
                gap.appendChild(document.createTextNode('\u2022 \u2022 \u2022'));
                box.appendChild(gap);
            }
            prevTime = item.time;
            var d = document.createElement('div'); d.className = 'nt-lyr-line'; d.style.fontSize = ntLyricSize + 'px';
            d._lyrIdx = i; d.setAttribute('data-time', String(item.time));
            var spans = [];
            if (item.words && item.words.length) {
                for (var w = 0; w < item.words.length; w++) {
                    var ws = document.createElement('span');
                    ws.appendChild(document.createTextNode(item.words[w].text));
                    d.appendChild(ws); spans.push(ws);
                    if (w + 1 < item.words.length && !/\s$/.test(item.words[w].text)) {
                        d.appendChild(document.createTextNode(' '));
                    }
                }
            } else {
                var parts = item.text.split(/(\s+)/);
                for (var k = 0; k < parts.length; k++) {
                    if (!parts[k]) { continue; }
                    if (/^\s+$/.test(parts[k])) { d.appendChild(document.createTextNode(parts[k])); }
                    else {
                        var sp = document.createElement('span'); sp.appendChild(document.createTextNode(parts[k]));
                        d.appendChild(sp); spans.push(sp);
                    }
                }
            }
            ntWordElems[i] = spans;
            (function (seekSec) {
                d.onclick = function () {
                    ntFollow = true; updateLiveBtn(); ntLastLyric = -2;
                    if (ntMedia.available && ntMedia.canSeek) {
                        ntMedia.position = seekSec; ntMediaAt = new Date().getTime();
                        ntSyncLyrics();
                        ntControl({ kind: 'media', action: 'seek', position: Math.max(0, Math.floor(seekSec - getNtOffset())) });
                    } else { ntSyncLyrics(); }
                };
            }(item.time));
            box.appendChild(d);
        }
        ntSyncLyrics();
        updateMusicLiveTimer();
    }
    function ntLoadLyrics(tKey) {
        ntLyricsKey = tKey; ntLyrics = []; ntPlain = ''; ntFollow = true;
        var generation = ++ntLyricsRequest;
        text('nt-lyr-list', 'Loading lyrics…'); el('nt-lyr-box').scrollTop = 0;
        try {
            var cached = JSON.parse(readStore('pbl-lyr-' + tKey, 'null'));
            if (cached && Object.prototype.toString.call(cached) === '[object Array]') { cached = { synced: cached, plain: '' }; }
            if (cached && ((cached.synced && cached.synced.length) || cached.plain)) {
                ntLyrics = cached.synced || []; ntPlain = cached.plain || ''; ntRenderLyrics(); return;
            }
        } catch (ignore) {}
        request('/api/lyrics', null, function (st, res) {
            if (generation !== ntLyricsRequest || tKey !== ntLyricsKey) { return; }
            if (st === 200 && res && (!res.key || res.key === tKey)) {
                ntLyrics = res.synced || []; ntPlain = res.plain || '';
                if (ntLyrics.length || ntPlain) {
                    try {
                        var index = JSON.parse(readStore('pbl-lyr-index', '[]'));
                        var cacheKey = 'pbl-lyr-' + tKey, payload = JSON.stringify({ synced: ntLyrics, plain: ntPlain });
                        if (payload.length <= 24000) {
                            index = index.filter(function (k) { return k !== cacheKey; }); index.push(cacheKey);
                            while (index.length > 12) { window.localStorage.removeItem(index.shift()); }
                            saveStore(cacheKey, payload); saveStore('pbl-lyr-index', JSON.stringify(index));
                        }
                    } catch (ignore) {}
                }
                ntLyricsRetry = ntLyrics.length || ntPlain ? 0 : new Date().getTime() + 30000;
                ntRenderLyrics();
            } else {
                text('nt-lyr-list', 'Lyrics unavailable. Retrying…');
                ntLyricsRetry = new Date().getTime() + 8000;
            }
        });
    }

    function buildNtCal(d) {
        var keyStr = d.getFullYear() + '-' + d.getMonth() + '-' + d.getDate();
        if (keyStr === ntCalKey) { return; }
        ntCalKey = keyStr;
        var mons = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December'];
        text('nt-cal-mon', mons[d.getMonth()] + ' ' + d.getFullYear());
        var first = new Date(d.getFullYear(), d.getMonth(), 1).getDay();
        var daysIn = new Date(d.getFullYear(), d.getMonth() + 1, 0).getDate();
        var prevDays = new Date(d.getFullYear(), d.getMonth(), 0).getDate();
        var html = '<tr><th>S</th><th>M</th><th>T</th><th>W</th><th>T</th><th>F</th><th>S</th></tr>';
        for (var r = 0; r < 6; r++) {
            html += '<tr>';
            for (var c = 0; c < 7; c++) {
                var num = r * 7 + c - first + 1;
                if (num <= 0) { html += '<td class="muted">' + (prevDays + num) + '</td>'; }
                else if (num > daysIn) { html += '<td class="muted">' + (num - daysIn) + '</td>'; }
                else if (num === d.getDate()) { html += '<td class="today">' + num + '</td>'; }
                else { html += '<td>' + num + '</td>'; }
            }
            html += '</tr>';
        }
        el('nt-cal-table').innerHTML = html;
    }

    function renderNtWorld(now) {
        if (ntPage !== 'world') { return; }
        var utc = now.getTime() + now.getTimezoneOffset() * 60000;
        var zones = [
            { name: 'New Delhi', off: 330 },
            { name: 'London', off: 0 },
            { name: 'Tokyo', off: 540 },
            { name: 'New York', off: -300 }
        ];
        var html = '<tr>';
        for (var i = 0; i < zones.length; i++) {
            if (i === 2) { html += '</tr><tr>'; }
            var z = zones[i], zd = new Date(utc + z.off * 60000), h = zd.getHours(), m = zd.getMinutes();
            var str = is24Hour() ? (pad2(h) + ':' + pad2(m)) : ((h % 12 || 12) + ':' + pad2(m) + (h >= 12 ? ' PM' : ' AM'));
            var period = (h >= 20 || h < 6) ? 'Night' : 'Day';
            html += '<td><div class="nt-wc-city">' + z.name + '</div><div class="nt-wc-time">' + str + '</div><div class="nt-wc-sub">' + period + '</div></td>';
        }
        el('nt-world-grid').innerHTML = html + '</tr>';
    }

    function renderNtHomeLayout() {
        var desk = el('nt-home-desk'), alt = el('nt-home-alt');
        if (ntLayout === 'desk') { desk.style.display = 'table'; alt.style.display = 'none'; return; }
        desk.style.display = 'none'; alt.style.display = 'block';
        var d = new Date(), h = d.getHours(), m = d.getMinutes();
        var tStr = is24Hour() ? (pad2(h) + ':' + pad2(m)) : ((h % 12 || 12) + ':' + pad2(m) + (h >= 12 ? ' PM' : ' AM'));
        var src = ntWpUrl || ntPhoto || '/wallpapers/unsplash-starry-alp.jpg';
        var homeKey = ntLayout + '|' + tStr + '|' + src + '|' + (ntWeather.temp || '') + '|' + (ntMedia.title || '') + '|' + textOf('nt-f-time') + '|' + ntTodos.length + '|' + (ntStats.cpu || '');
        if (homeKey === ntLastHomeKey) { return; }
        ntLastHomeKey = homeKey;
        if (ntLayout === 'minimal' || ntLayout === 'photo') {
            alt.innerHTML = '<div style="position:relative;width:100%;height:100%;border-radius:22px;overflow:hidden;background:#000"><img draggable="false" src="' + escHtml(src) + '" style="position:absolute;left:0;top:0;width:100%;height:100%;object-fit:cover;opacity:.75"><div style="position:relative;z-index:2;text-align:center;top:46%;-webkit-transform:translateY(-50%);transform:translateY(-50%);color:#fff"><div style="font-size:110px;font-size:18vw;font-weight:700;line-height:.95">' + escHtml(tStr) + '</div><div style="font-size:18px;margin-top:8px">' + (ntLayout === 'minimal' && ntWeather.available ? escHtml(ntWeather.temp + '° ' + (ntWeather.condition || '')) : '') + '</div></div></div>';
            return;
        }
        var cpuStr = typeof ntStats.cpu === 'number' ? Math.round(ntStats.cpu) + '%' : '--%';
        var wStr = ntWeather.available ? (ntWeather.temp + '° ' + (ntWeather.condition || '')) : '--';
        alt.innerHTML = '<table class="nt-grid"><tr><td class="nt-cell nt-clock-cell"><div class="nt-h-time">' + escHtml(tStr) + '</div><div class="nt-h-sub">' + escHtml(wStr) + '</div></td><td class="nt-cell"><div class="nt-stat-row">Focus <b>' + escHtml(textOf('nt-f-time')) + '</b><br>CPU <b>' + escHtml(cpuStr) + '</b><br>Tasks <b>' + ntTodos.length + '</b></div></td></tr><tr><td class="nt-cell" colspan="2"><div class="nt-m-title">' + escHtml(ntMedia.available ? ntMedia.title : 'Nothing playing') + '</div><div style="opacity:.75">' + escHtml(ntMedia.available ? ntMedia.artist : 'Open music on PC') + '</div></td></tr></table>';
    }
    function textOf(id) { var n = el(id); return n ? (n.textContent || n.innerText || '') : ''; }

    function ntPlayChime() {
        try {
            var Ctx = window.AudioContext || window.webkitAudioContext; if (!Ctx) { return; }
            var ctx = new Ctx(), now = ctx.currentTime, notes = [523.25, 659.25, 783.99];
            for (var i = 0; i < notes.length; i++) {
                var osc = ctx.createOscillator(), g = ctx.createGain();
                osc.frequency.value = notes[i]; g.gain.value = 0.14;
                osc.connect(g); g.connect(ctx.destination);
                osc.start(now + i * 0.16); osc.stop(now + i * 0.16 + 0.5);
            }
        } catch (ignore) {}
    }

    function updateNtViz() {
        if (ntPage !== 'music') { return; }
        var viz = el('nt-viz'); if (!viz) { return; }
        if (!ntVizOn) { viz.style.display = 'none'; return; }
        viz.style.display = 'block';
        if (!viz.children.length) {
            var html = '';
            for (var i = 0; i < 12; i++) { html += '<span></span>'; }
            viz.innerHTML = html;
        }
        var t = new Date().getTime() / 220, playing = ntMedia.status === 'Playing' && ntConnected;
        for (var j = 0; j < viz.children.length; j++) {
            viz.children[j].style.height = playing ? (3 + Math.round(Math.abs(Math.sin(t + j * 0.7) * 9))) + 'px' : '3px';
        }
    }

    function ntTick() {
        if (!tabletMode) { return; }
        applyPaneClasses();
        var d = new Date(), h = d.getHours(), m = d.getMinutes(), s = d.getSeconds();
        var clockKey = ntTimeFormat + '|' + d.getFullYear() + '-' + d.getMonth() + '-' + d.getDate() + ' ' + h + ':' + m;
        if (clockKey !== ntLastClockKey) {
            ntLastClockKey = clockKey;
            var days = ['SUN', 'MON', 'TUE', 'WED', 'THU', 'FRI', 'SAT'];
            var daysShort = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'];
            var mons = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
            var t12 = (h % 12 || 12) + ':' + pad2(m) + (h >= 12 ? ' PM' : ' AM'), t24 = pad2(h) + ':' + pad2(m);
            var h12num = h % 12 || 12, apStr = h >= 12 ? 'PM' : 'AM';
            var selClk = is24Hour() ? t24 : t12;
            text('nt-o-date', days[d.getDay()] + ' ' + d.getDate());
            text('nt-hub-dow', daysShort[d.getDay()]); text('nt-hub-mon', mons[d.getMonth()]); text('nt-hub-day', String(d.getDate()));
            text('nt-o-h', is24Hour() ? pad2(h) : String(h12num)); text('nt-o-m', ':' + pad2(m)); text('nt-o-ampm', is24Hour() ? '' : apStr);
            text('nt-liq-h', is24Hour() ? pad2(h) : String(h12num)); text('nt-liq-m', pad2(m)); text('nt-liq-ap', is24Hour() ? '' : apStr);
            text('nt-kin-h', is24Hour() ? pad2(h) : String(h12num)); text('nt-kin-m', pad2(m));
            var clkCompact = (is24Hour() ? pad2(h) : String(h12num)) + ':' + pad2(m);
            text('nt-h-time', selClk);
            text('nt-p-time', selClk); text('nt-min-time', selClk); text('nt-cal-time', selClk); text('nt-sky-time', selClk); text('nt-nf-time', clkCompact);
            text('nt-ng-time', clkCompact); text('nt-ng-ap', is24Hour() ? '24H' : apStr);
            text('nt-nc-arc-time', clkCompact); text('nt-nc-ap', is24Hour() ? 'NIGHT · 24H' : ('NIGHT · ' + apStr));
            text('nt-mat-time', selClk);
            var daysLong = ['SUNDAY', 'MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY'];
            var dateFull = daysShort[d.getDay()] + ', ' + mons[d.getMonth()] + ' ' + d.getDate();
            text('nt-min-sub', dateFull); text('nt-kin-sub', (is24Hour() ? '24H' : apStr) + ' \u00B7 ' + dateFull);
            text('nt-h-date', dateFull.toUpperCase());
            text('nt-mat-sub', dateFull + ' \u00B7 \u00A9 2026 Dhruv Aggarwal');
            text('nt-nf-date', (is24Hour() ? '24H' : apStr) + ' \u00B7 ' + dateFull); text('nt-ng-date', dateFull);
            text('nt-nc-arc-top', dateFull.toUpperCase());
            text('nt-mod-time', selClk); text('nt-mod-date', dateFull);
            text('nt-pf-day', daysLong[d.getDay()]); text('nt-pf-date', String(d.getDate())); text('nt-pf-time', selClk);
            var hdeg = (h % 12) * 30 + m / 2, mdeg = m * 6;
            el('nt-gh').style.webkitTransform = el('nt-gh').style.transform = el('nt-hub-hh').style.webkitTransform = el('nt-hub-hh').style.transform = el('nt-bh').style.webkitTransform = el('nt-bh').style.transform = 'rotate(' + hdeg + 'deg)';
            el('nt-gm').style.webkitTransform = el('nt-gm').style.transform = el('nt-hub-hm').style.webkitTransform = el('nt-hub-hm').style.transform = el('nt-bm').style.webkitTransform = el('nt-bm').style.transform = 'rotate(' + mdeg + 'deg)';
            buildNtCal(d); renderNtWorld(d);
        }
        if (ntPage === 'green' || ntPage === 'hub' || ntPage === 'blush') {
            var sdeg = s * 6;
            el('nt-gs').style.webkitTransform = el('nt-gs').style.transform = el('nt-hub-hs').style.webkitTransform = el('nt-hub-hs').style.transform = el('nt-bs').style.webkitTransform = el('nt-bs').style.transform = 'rotate(' + sdeg + 'deg)';
        }
        var fleft = ntFocus.end ? Math.max(0, Math.ceil((ntFocus.end - new Date().getTime()) / 1000)) : ntFocus.left;
        if (ntFocus.end && fleft === 0) { ntFocus.end = 0; ntFocus.left = 0; saveNtFocus(); ntPlayChime(); ntToast('Focus session complete.'); }
        var fstr = pad2(Math.floor(fleft / 60)) + ':' + pad2(fleft % 60);
        text('nt-f-time', fstr); text('nt-o-sub', ntFocus.end ? fstr : (ntWeather.sunset || ''));
        text('nt-mod-focus', ntFocus.end ? ('Focus: ' + fstr) : 'Focus: Ready');
        if (ntPage === 'focus') {
            text('nt-f-go', ntFocus.end ? 'Pause' : fleft === 0 ? 'Start again' : fleft < ntFocus.dur ? 'Resume' : 'Start');
            text('nt-f-status', fleft === 0 ? 'Session complete' : ntFocus.end ? 'Focus in progress' : 'Ready when you are');
            el('nt-f-ring').style.width = (ntFocus.dur > 0 ? (100 * fleft / ntFocus.dur) : 0) + '%';
        }
        if (ntPage === 'music') {
            var mp = ntMediaPos(), dur = ntMedia.duration || 0;
            text('nt-m-time', fmtTime(mp));
            text('nt-m-rem', dur > 0 ? '-' + fmtTime(Math.max(0, dur - mp)) : fmtTime(dur));
            el('nt-m-pfill').style.width = (dur > 0 ? Math.max(0, Math.min(100, mp / dur * 100)) : 0) + '%';
            updateNtViz(); ntSyncLyrics();
        }
    }

    function checkNtRoutines() {
        var now = new Date().getTime();
        if (now - ntManualAt < 120000) { return; }
        if (ntRoutines.music && ntRoutines.music.enabled && ntMedia.available && ntMedia.status === 'Playing' && ntPage !== 'music') { showNt('music'); return; }
        var d = new Date(), hhmm = pad2(d.getHours()) + ':' + pad2(d.getMinutes());
        if (ntRoutines.night && ntRoutines.night.enabled && hhmm >= (ntRoutines.night.start || '22:30') && ntPage !== 'nightface') { showNt('nightface'); }
    }

    function ntPoll() {
        if (!tabletMode || stopped) { return; }
        var generation = ntPollGeneration;
        request('/api/lite', null, function (st, data) {
            if (generation !== ntPollGeneration || !tabletMode || stopped) { return; }
            if (st === 401) { pair(); return; }
            if (st === 200 && data) {
                if (data.uiVersion && window.__pblUiVer && window.__pblUiVer !== '__PBL_UI_' + 'VER__' && data.uiVersion !== window.__pblUiVer) {
                    try {
                        if (window.sessionStorage.getItem('pbl-reloaded-ver') !== data.uiVersion) {
                            window.sessionStorage.setItem('pbl-reloaded-ver', data.uiVersion);
                            window.location.replace('/?v=' + encodeURIComponent(data.uiVersion));
                            return;
                        }
                    } catch (ignore) {
                        window.location.replace('/?v=' + encodeURIComponent(data.uiVersion));
                        return;
                    }
                }
                ntConnected = true; ntLastOkAt = new Date().getTime();
                text('status', 'TABLET MODE'); el('status').className = '';
                ntStats = data;
                var currentView = isClockPage(ntPage) ? 'clock' : ntPage;
                if (data.displayView && data.displayView !== currentView && !ntViewBusy && new Date().getTime() - ntViewChanged > 2200) { showNt(data.displayView); }
                text('nt-o-cond', 'Desktop connected'); text('nt-h-sub', 'Desktop connected');
                if (data.focus && !ntFocusDirty && !ntFocusSending && data.focus.updated >= (ntFocus.updated || 0)) {
                    ntFocus = { dur: data.focus.duration, left: data.focus.left, end: data.focus.end, updated: data.focus.updated };
                    saveStore('pbl-nt-focus', JSON.stringify(ntFocus));
                } else if (data.focus === null && !ntFocusDirty && (ntFocus.end || ntFocus.left !== 1500 || ntFocus.dur !== 1500)) { saveNtFocus(); }
                if (ntFocusDirty) { syncNtFocus(); }
                if (ntNoteDirty) { syncNtNote(); }
                if (typeof data.cpu === 'number') { text('nt-cpu', Math.round(data.cpu) + '%'); }
                if (data.memory) { text('nt-ram', data.memory.percent + '%'); }
                if (data.disk) { text('nt-disk', Math.round(data.disk.free / 1073741824) + ' GB'); }
                if (data.network && typeof data.network.down === 'number') { text('nt-net', Math.round(data.network.down / 1024) + ' KB/s'); }
                text('nt-bat', data.battery ? ('· Bat ' + data.battery.percent + '%') : '');
                if (data.weather) {
                    ntWeather = data.weather;
                    if (data.weather.available) {
                        text('nt-weather', data.weather.temp + '° ' + (data.weather.condition || ''));
                        text('nt-hub-city', data.weather.city || 'Local Weather');
                        text('nt-hub-temp', data.weather.temp + '\u00B0');
                        text('nt-hub-cond', data.weather.condition || '');
                        text('nt-sky-cond', data.weather.condition || 'Clear');
                        text('nt-sky-temp', (data.weather.temp !== undefined ? data.weather.temp : '--') + '\u00B0');
                        text('nt-sky-city', data.weather.city || 'Local Weather');
                        text('nt-sky-hl', (data.weather.high !== undefined ? data.weather.high + '\u00B0 / ' + data.weather.low + '\u00B0' : '--'));
                        text('nt-sky-wind', (data.weather.wind !== undefined ? data.weather.wind + ' km/h' : '--'));
                        text('nt-sky-hum', (data.weather.humidity !== undefined ? data.weather.humidity + '%' : '--'));
                        text('nt-sky-sun', data.weather.sunset || '--:--');
                        text('nt-mod-temp', (data.weather.temp !== undefined ? data.weather.temp : '--') + '\u00B0');
                        text('nt-mod-cond', data.weather.condition || 'Clear');
                    }
                }
                if (data.settings && data.settings.routines) { ntRoutines = data.settings.routines; }
                if (data.productivity && Object.prototype.toString.call(data.productivity.todos) === '[object Array]') {
                    ntTodos = data.productivity.todos;
                    ntReminders = Object.prototype.toString.call(data.productivity.reminders) === '[object Array]' ? data.productivity.reminders : [];
                    renderNtTodos();
                }
                if (data.media) {
                    var prevKey = (ntMedia.title || '') + '|' + (ntMedia.artist || '');
                    var nextKey = (data.media.title || '') + '|' + (data.media.artist || '');
                    var prevPos = ntMediaPos(), wasPlaying = ntMedia.status === 'Playing' && ntConnected;
                    ntMedia = data.media; ntMediaAt = new Date().getTime();
                    if (prevKey === nextKey && wasPlaying && ntMedia.status === 'Playing' && typeof ntMedia.position === 'number') {
                        var drift = ntMedia.position - prevPos;
                        if (drift > -0.35 && drift < 0.15) { ntMedia.position = prevPos; }
                    }
                    refreshOffsetLabel();
                    var mSub = (ntMedia.artist || '-') + (ntMedia.album ? ' \u2014 ' + ntMedia.album : '');
                    text('nt-h-title', ntMedia.title || 'Nothing playing'); text('nt-m-title', ntMedia.title || 'Nothing playing');
                    text('nt-mod-media', ntMedia.available ? ('\u266A ' + (ntMedia.title || 'Playing')) : 'Music ready');
                    text('nt-h-artist', ntMedia.artist || '-'); text('nt-m-artist', mSub);
                    text('nt-mf-meta', (ntMedia.title || 'Now Playing') + (ntMedia.artist ? ' \u2022 ' + ntMedia.artist : ''));
                    var playGlyph = ntMedia.status === 'Playing' ? '\u275A\u275A' : '\u25B6';
                    text('nt-h-play', playGlyph); text('nt-m-play', playGlyph); text('nt-mf-play', playGlyph);
                    var artUrl = ntMedia.artId ? '/api/media/art?id=' + ntMedia.artId : '';
                    var showArt = Boolean(artUrl && artUrl !== ntFailedArtUrl);
                    el('nt-h-art').style.display = el('nt-m-art').style.display = showArt ? 'block' : 'none';
                    if (showArt && el('nt-h-art').getAttribute('data-art') !== artUrl) {
                        el('nt-h-art').setAttribute('data-art', artUrl);
                        el('nt-h-art').src = el('nt-m-art').src = artUrl;
                    } else if (!artUrl) {
                        ntFailedArtUrl = '';
                        el('nt-h-art').removeAttribute('data-art');
                    }
                    el('nt-art-placeholder').style.display = showArt ? 'none' : 'block';
                    el('nt-h-play').disabled = el('nt-m-play').disabled = el('nt-mf-play').disabled = !ntMedia.available || ntMedia.canToggle === false;
                    if (el('nt-h-prev')) { el('nt-h-prev').disabled = !ntMedia.available || ntMedia.canPrevious === false; }
                    if (el('nt-h-next')) { el('nt-h-next').disabled = !ntMedia.available || ntMedia.canNext === false; }
                    el('nt-m-prev').disabled = !ntMedia.available || ntMedia.canPrevious === false;
                    el('nt-m-next').disabled = !ntMedia.available || ntMedia.canNext === false;
                    var tKey = (ntMedia.title || '') + '|' + (ntMedia.artist || '');
                    if (!ntMedia.available) { ntLyricsKey = ''; ntLyrics = []; ++ntLyricsRequest; text('nt-lyr-list', ntMedia.error || 'Play music on your desktop.'); }
                    else if (ntPage === 'music' && (tKey !== ntLyricsKey || (ntLyricsRetry && new Date().getTime() >= ntLyricsRetry))) { ntLyricsRetry = 0; ntLoadLyrics(tKey); }
                    if (ntPage === 'music') { ntSyncLyrics(); updateMusicLiveTimer(); }
                }
                if (data.horoscope && (!ntHoroData || (ntHoroData.source !== 'live' && data.horoscope.source === 'live')) && (!data.horoscope.sign || data.horoscope.sign === 'scorpio')) {
                    ntHoroData = data.horoscope;
                    ntHoroSign = 'scorpio'; saveStore('pbl-nt-horo-sign', 'scorpio');
                    if (ntPage === 'horoscope') { renderNtHoroscope(); }
                }
                ntAlbum = data.album && data.album.length ? data.album : [
                    '/wallpapers/unsplash-starry-alp.jpg', '/wallpapers/unsplash-yosemite.jpg',
                    '/wallpapers/unsplash-lake-dusk.jpg', '/wallpapers/unsplash-ocean-silk.jpg',
                    '/wallpapers/unsplash-mist-ridge.jpg', '/wallpapers/unsplash-alpine-peak.jpg'
                ];
                if (data.photoOptions) { ntPhotoOptions = data.photoOptions; }
                var now = new Date().getTime();
                if (!ntLastSlide) { ntLastSlide = now; }
                if (!ntWpUrl && ntPhotoOptions.mode !== 'single' && now - ntLastSlide >= ntPhotoOptions.interval * 1000) { ntAlbumIdx++; ntLastSlide = now; }
                var pUrl = ntWpUrl ? ntWpUrl : (data.photo && data.photo.background && ntPhotoOptions.mode !== 'slideshow' ? '/wallpaper/background?v=' + data.photo.background : ntAlbum[ntAlbumIdx % ntAlbum.length]);
                if (pUrl !== ntPhoto) { ntPhoto = pUrl; el('nt-p-img').src = el('nt-h-photo').src = pUrl; }
                var foreground = !ntWpUrl && data.photo && data.photo.foreground && ntPhotoOptions.mode !== 'slideshow' ? '/wallpaper/foreground?v=' + data.photo.foreground : '';
                el('nt-p-foreground').style.display = foreground ? 'block' : 'none';
                if (foreground && el('nt-p-foreground').getAttribute('src') !== foreground) { el('nt-p-foreground').src = foreground; }
                el('nt-p-img').style.objectPosition = el('nt-p-foreground').style.objectPosition = ntPhotoOptions.x + '% ' + ntPhotoOptions.y + '%';
                el('nt-p-img').style.opacity = 1 - ntPhotoOptions.shade / 100;
                el('nt-p-time').style.display = ntPhotoOptions.clock === 'off' ? 'none' : 'block';
                el('nt-p-time').style.top = ntPhotoOptions.clock === 'center' ? '40%' : ntPhotoOptions.clock === 'bottom' ? '68%' : '0';
                fitNtPhotos(); checkNtRoutines();
                if (!ntNoteDirty && !ntNoteSending && typeof data.note === 'string' && document.activeElement !== el('nt-note-box')) { el('nt-note-box').value = data.note; }
                if (ntPage === 'home' && ntLayout !== 'desk') { renderNtHomeLayout(); }
            } else {
                if (ntConnected) { ntMedia.position = ntMediaPos(); }
                ntConnected = false; text('status', 'RECONNECTING'); el('status').className = 'offline';
                var minsAgo = ntLastOkAt ? Math.max(1, Math.round((new Date().getTime() - ntLastOkAt) / 60000)) + 'm ago' : 'offline';
                text('nt-o-cond', 'Desktop offline (' + minsAgo + ')'); text('nt-h-sub', 'Offline · ' + minsAgo);
                text('nt-hub-cond', 'Last weather · ' + minsAgo);
            }
            ntTimer = window.setTimeout(ntPoll, ntPage === 'music' ? 450 : 2000);
        });
    }

    /* Modals: Control Center & Wallpaper Library & Settings & Storage Inspector */
    function openNtControlCenter() {
        var m = el('nt-modal');
        m.innerHTML = '<div class="nt-m-head"><strong>Control Center</strong><div class="nt-m-acts"><button id="nt-m-nav">Menu</button><button id="nt-m-close">Close</button></div></div><div class="nt-m-body">' +
            '<div class="nt-scard"><h3>Playback &amp; Volume</h3><button class="nt-sbtn" id="cc-prev">Prev</button><button class="nt-sbtn" id="cc-play">Play/Pause</button><button class="nt-sbtn" id="cc-next">Next</button><button class="nt-sbtn" id="cc-vd">Vol -</button><button class="nt-sbtn" id="cc-vm">Mute</button><button class="nt-sbtn" id="cc-vu">Vol +</button></div>' +
            '<div class="nt-scard"><h3>Display &amp; Mode</h3><button class="nt-sbtn" id="cc-dim">Dim: ' + ntDim + '%</button><button class="nt-sbtn" id="cc-fs">Full screen</button><button class="nt-sbtn" id="cc-desk">Switch to Desktop Mode</button><button class="nt-sbtn" id="cc-wp">Wallpaper Library</button></div>' +
            '<div class="nt-scard"><h3>Quick Clock Faces</h3>' + CLOCK_FACES.map(function (f) { return '<button class="nt-sbtn ' + (ntFace === f ? 'sel' : '') + '" data-cc-f="' + f + '">' + f + '</button>'; }).join('') + '</div></div>';
        m.style.display = 'block';
        el('nt-m-close').onclick = function () { m.style.display = 'none'; };
        el('nt-m-nav').onclick = function () { m.style.display = 'none'; wakeNtControls(); };
        el('cc-prev').onclick = function () { ntControl({ kind: 'media', action: 'previous' }); };
        el('cc-play').onclick = function () { ntControl({ kind: 'media', action: 'toggle' }); };
        el('cc-next').onclick = function () { ntControl({ kind: 'media', action: 'next' }); };
        el('cc-vd').onclick = function () { ntControl({ kind: 'volume', action: 'down' }); };
        el('cc-vm').onclick = function () { ntControl({ kind: 'volume', action: 'mute' }); };
        el('cc-vu').onclick = function () { ntControl({ kind: 'volume', action: 'up' }); };
        el('cc-dim').onclick = function () { ntDim = (ntDim + 25) % 100; saveStore('pbl-nt-dim', String(ntDim)); applyPaneClasses(); openNtControlCenter(); };
        el('cc-fs').onclick = function () { m.style.display = 'none'; el('fullscreen').click(); };
        el('cc-desk').onclick = function () { m.style.display = 'none'; stopTabletMode(); };
        el('cc-wp').onclick = function () { openNtWallpapers(); };
        var fb = m.querySelectorAll('[data-cc-f]');
        for (var i = 0; i < fb.length; i++) { fb[i].onclick = function () { m.style.display = 'none'; showNt(this.getAttribute('data-cc-f'), true); }; }
    }

    function openNtWallpapers() {
        var m = el('nt-modal');
        if (!ntWpItems.length) {
            m.innerHTML = '<div class="nt-m-head"><strong>Wallpaper Library</strong><div class="nt-m-acts"><button id="nt-w-menu">Menu</button><button id="nt-w-close">Close</button></div></div><div class="nt-m-body"><strong>Loading Wallpaper Library...</strong></div>';
            m.style.display = 'block';
            el('nt-w-close').onclick = function () { m.style.display = 'none'; };
            el('nt-w-menu').onclick = function () { m.style.display = 'none'; wakeNtControls(); };
            request('/api/wallpapers', null, function (st, res) {
                ntWpItems = (st === 200 && res && res.items) ? res.items : [{ id: 'p1', name: 'City Skyline', category: 'City at night', url: '/wallpapers/preset-city-night.jpg' }];
                openNtWallpapers();
            });
            return;
        }
        var cats = ['All'], seenCat = {};
        for (var i = 0; i < ntWpItems.length; i++) { if (!seenCat[ntWpItems[i].category]) { seenCat[ntWpItems[i].category] = true; cats.push(ntWpItems[i].category); } }
        var html = '<div class="nt-m-head"><strong>Wallpaper Library (' + ntWpItems.length + ')</strong><div class="nt-m-acts"><button id="nt-w-menu">Menu</button><button id="nt-w-close">Close</button></div></div><div class="nt-m-body"><div style="margin-bottom:10px">';
        for (var c = 0; c < cats.length; c++) { html += '<button class="nt-sbtn ' + (ntWpCat === cats[c] ? 'sel' : '') + '" data-wc="' + escHtml(cats[c]) + '">' + escHtml(cats[c]) + '</button>'; }
        html += '<button class="nt-sbtn" id="nt-w-auto">Use PC/Album Auto</button></div><div>';
        for (var j = 0; j < ntWpItems.length; j++) {
            var it = ntWpItems[j];
            if (ntWpCat === 'All' || ntWpCat === it.category) {
                html += '<button class="nt-wp-thumb ' + (ntWpUrl === it.url ? 'sel' : '') + '" data-wurl="' + escHtml(it.url) + '"><img draggable="false" src="' + escHtml(it.url) + '" alt=""><span>' + escHtml(it.name) + '</span></button>';
            }
        }
        m.innerHTML = html + '</div></div>'; m.style.display = 'block';
        el('nt-w-close').onclick = function () { m.style.display = 'none'; };
        el('nt-w-menu').onclick = function () { m.style.display = 'none'; wakeNtControls(); };
        el('nt-w-auto').onclick = function () { ntWpUrl = ''; saveStore('pbl-nt-wp', ''); ntPhoto = ''; m.style.display = 'none'; wakeNtControls(); ntToast('Using desktop/album wallpaper'); };
        var cb = m.querySelectorAll('[data-wc]');
        for (var ci = 0; ci < cb.length; ci++) { cb[ci].onclick = function () { ntWpCat = this.getAttribute('data-wc'); openNtWallpapers(); }; }
        var wb = m.querySelectorAll('[data-wurl]');
        for (var wi = 0; wi < wb.length; wi++) { wb[wi].onclick = function () { ntWpUrl = this.getAttribute('data-wurl'); saveStore('pbl-nt-wp', ntWpUrl); el('nt-p-img').src = el('nt-h-photo').src = ntWpUrl; ntPhoto = ntWpUrl; m.style.display = 'none'; ntToast('Wallpaper applied'); }; }
    }

    function measureStorageKb() {
        var bytes = 0, lyrCount = 0;
        try {
            for (var i = 0; i < window.localStorage.length; i++) {
                var k = window.localStorage.key(i), v = window.localStorage.getItem(k) || '';
                bytes += (k.length + v.length) * 2;
                if (k.indexOf('pbl-lyr-') === 0 && k !== 'pbl-lyr-index') { lyrCount++; }
            }
        } catch (ignore) {}
        return { kb: (bytes / 1024).toFixed(1), lyrCount: lyrCount };
    }

    function capWord(s) { return s ? s.charAt(0).toUpperCase() + s.slice(1) : 'Graphite'; }

    function renderNtSettings() {
        var thList = ['', 'midnight', 'orange', 'cream', 'sage', 'ocean', 'silver', 'blush', 'champagne', 'arctic', 'slate', 'glass'];
        var layouts = ['desk', 'modular', 'minimal', 'photo'];
        var store = measureStorageKb();
        var html = '<div class="nt-scard"><h3>Theme</h3>';
        for (var i = 0; i < thList.length; i++) { html += '<button class="nt-sbtn ' + (ntTheme === thList[i] ? 'sel' : '') + '" data-st="' + thList[i] + '">' + capWord(thList[i]) + '</button>'; }
        html += '</div><div class="nt-scard"><h3>Home Layout</h3>';
        for (var j = 0; j < layouts.length; j++) { html += '<button class="nt-sbtn ' + (ntLayout === layouts[j] ? 'sel' : '') + '" data-sl="' + layouts[j] + '">' + capWord(layouts[j]) + '</button>'; }
        html += '</div><div class="nt-scard"><h3>Display, Text &amp; Visualizer</h3>' +
            '<button class="nt-sbtn" id="st-large">Large Text: ' + (readStore('pbl-nt-large', '') === 'yes' ? 'On' : 'Off') + '</button>' +
            '<button class="nt-sbtn" id="st-viz">Ambient Visualizer: ' + (ntVizOn ? 'On' : 'Off') + '</button>' +
            '<button class="nt-sbtn" id="st-mode">Switch to Desktop Mode</button></div>' +
            '<div class="nt-scard"><h3>Tablet Browser Storage, APK &amp; Links</h3><p style="margin:0 0 8px;font-size:13px">Used in localStorage: <b>' + store.kb + ' KB</b> (' + store.lyrCount + ' cached lyric tracks). Personal notes, timers &amp; pairing stay safe.</p>' +
            '<a class="nt-sbtn" id="nt-dl-apk" href="/download/PhoneBox.apk" download="PhoneBox.apk" style="display:inline-block;line-height:36px;padding:0 14px;border-radius:16px;text-decoration:none;background:#ff9f0a;color:#0b0e14;font-weight:bold;vertical-align:middle;margin:2px 5px 2px 0">Download Android APK (v2.7.2)</a>' +
            '<button class="nt-sbtn" id="st-clearcache">Clear temporary lyrics cache</button> ' +
            '<button class="nt-sbtn" id="nt-open-gh" style="background:#0d1117;border:1px solid rgba(255,255,255,.22)">GitHub: @dhruvaggarwal2810</button></div>';
        el('nt-settings-body').innerHTML = html;
        var sb = el('nt-settings-body').querySelectorAll('[data-st]');
        for (var a = 0; a < sb.length; a++) { sb[a].onclick = function () { ntTheme = this.getAttribute('data-st'); saveStore('pbl-nt-theme', ntTheme); applyPaneClasses(); renderNtSettings(); }; }
        var lb = el('nt-settings-body').querySelectorAll('[data-sl]');
        for (var b = 0; b < lb.length; b++) { lb[b].onclick = function () { ntLayout = this.getAttribute('data-sl'); saveStore('pbl-nt-layout', ntLayout); renderNtSettings(); ntToast('Home layout updated'); }; }
        el('st-large').onclick = function () { saveStore('pbl-nt-large', readStore('pbl-nt-large', '') === 'yes' ? 'no' : 'yes'); applyPaneClasses(); renderNtSettings(); };
        el('st-viz').onclick = function () { ntVizOn = !ntVizOn; saveStore('pbl-nt-viz', ntVizOn ? 'on' : 'off'); updateNtViz(); renderNtSettings(); };
        el('st-mode').onclick = function () { stopTabletMode(); };
        el('st-clearcache').onclick = function () {
            try {
                var idx = JSON.parse(readStore('pbl-lyr-index', '[]'));
                for (var k = 0; k < idx.length; k++) { window.localStorage.removeItem(idx[k]); }
                saveStore('pbl-lyr-index', '[]');
            } catch (ignore) {}
            renderNtSettings(); ntToast('Temporary cache cleared');
        };
        if (el('nt-open-gh')) {
            el('nt-open-gh').onclick = function () {
                ntControl({ kind: 'shortcut', id: 'github' });
                try { window.open('https://github.com/dhruvaggarwal2810', '_blank'); } catch (ignore) {}
            };
        }
    }

    function renderNtTodos() {
        var box = el('nt-todo-list'); if (!box) { return; }
        var keyStr = JSON.stringify(ntTodos);
        if (keyStr === ntLastTodosKey) { return; }
        ntLastTodosKey = keyStr;
        var html = '';
        for (var i = 0; i < ntTodos.length; i++) {
            var t = ntTodos[i];
            html += '<div class="nt-trow"><button type="button" data-nti="' + i + '" style="min-height:36px;margin-right:8px">' + (t.done ? '✓' : '○') + '</button><span>' + escHtml(t.text) + '</span></div>';
        }
        box.innerHTML = html || '<p style="opacity:.6">No tasks yet.</p>';
        var bs = box.querySelectorAll('[data-nti]');
        for (var j = 0; j < bs.length; j++) {
            bs[j].onclick = function () {
                var idx = Number(this.getAttribute('data-nti'));
                ntTodos[idx].done = !ntTodos[idx].done; renderNtTodos();
                request('/api/productivity', { todos: ntTodos, reminders: ntReminders }, function () {});
            };
        }
    }

    function startTabletMode() {
        tabletMode = true; ++ntPollGeneration; window.clearTimeout(ntTimer); saveStore('pbl-mode', 'tablet');
        text('toggle-mode', 'Desktop Mode'); syncToolbarExtras();
        el('screen-wrap').style.display = 'none'; el('native-pane').style.display = 'block';
        request('/screen/mode', { mode: 'tablet' }, function () {});
        showNt(readStore('pbl-nt-page', 'orange'));
        if (ntNoteDirty) { el('nt-note-box').value = ntDraft; text('nt-note-stat', 'Draft waiting to sync'); }
        text('nt-o-cond', 'Connecting…'); text('nt-h-sub', 'Connecting…');
        ntTick(); ntPoll(); hideNtControls(); hideToolbar();
        window.clearInterval(ntTickTimer); ntTickTimer = window.setInterval(ntTick, 350);
    }
    function stopTabletMode() {
        tabletMode = false; ++ntPollGeneration; saveStore('pbl-mode', 'desktop');
        deskBooting = true; failures = 0; loading = false;
        text('toggle-mode', 'Tablet Mode'); syncToolbarExtras();
        text('status', 'STARTING DESKTOP'); el('status').className = '';
        text('waiting', 'Starting desktop display...'); el('waiting').style.display = 'block';
        window.clearTimeout(ntTimer); window.clearInterval(ntTickTimer); window.clearInterval(ntLyrTimer); ntLyrTimer = null; stopNtRobot();
        el('native-pane').style.display = 'none'; el('screen-wrap').style.display = 'block';
        request('/screen/mode', { mode: 'desktop' }, function () { size(true); next(300); });
    }

    el('toggle-mode').onclick = function () { if (tabletMode) { stopTabletMode(); } else { startTabletMode(); } };
    el('toggle-awake').onclick = function () {
        awakeOn = !awakeOn;
        if (awakeOn) {
            if (!wakeAudio) { wakeAudio = document.createElement('audio'); wakeAudio.loop = true; wakeAudio.src = 'data:audio/wav;base64,UklGRigAAABXQVZFZm10IBIAAAABAAEARKwAAIhYAQACABAAAABkYXRhAgAAAAEA'; }
            try { wakeAudio.play(); text('toggle-awake', 'Awake: On'); } catch (ignore) {}
        } else if (wakeAudio) { try { wakeAudio.pause(); text('toggle-awake', 'Awake'); } catch (ignore) {} }
    };

    var ntBtns = el('nt-nav').getElementsByTagName('button');
    for (var bi = 0; bi < ntBtns.length; bi++) {
        if (ntBtns[bi].getAttribute('data-nt')) { ntBtns[bi].onclick = function () { showNt(this.getAttribute('data-nt'), true); }; }
    }
    el('nt-open-cc').onclick = openNtControlCenter;
    el('nt-open-wp').onclick = openNtWallpapers;
    el('nt-p-nav').onclick = function () { wakeNtControls(); wakeToolbar(); };
    el('nt-p-next').onclick = function () { ntWpUrl = ''; saveStore('pbl-nt-wp', ''); if (ntAlbum.length > 1) { ntAlbumIdx = (ntAlbumIdx + 1) % ntAlbum.length; ntLastSlide = new Date().getTime(); ntPhoto = ntAlbum[ntAlbumIdx]; ntLastPhotoFitKey = ''; el('nt-p-img').src = el('nt-h-photo').src = ntPhoto; } };
    var faceButtons = el('nt-face-picker').getElementsByTagName('button');
    el('nt-p-img').onload = el('nt-p-foreground').onload = el('nt-h-photo').onload = function () { ntLastPhotoFitKey = ''; fitNtPhotos(); };
    el('nt-m-art').onload = tintMusicFromArt;
    el('nt-m-art').onerror = el('nt-h-art').onerror = function () {
        ntFailedArtUrl = el('nt-h-art').getAttribute('data-art') || '';
        el('nt-h-art').removeAttribute('data-art');
        el('nt-m-art').style.display = el('nt-h-art').style.display = 'none';
        el('nt-art-placeholder').style.display = 'block';
    };
    for (var fi = 0; fi < faceButtons.length; fi++) { faceButtons[fi].onclick = function () { showNt(this.getAttribute('data-nt-face'), true); }; }

    function isHorizontalStripTarget(tgt) {
        var cur = tgt;
        while (cur && cur.id !== 'native-pane') {
            if (cur.id === 'nt-m-prog' || cur.id === 'nt-modal' || cur.id === 'nt-horo-signs' || cur.id === 'nt-r-bar' || cur.id === 'nt-face-picker' || cur.id === 'nt-nav') { return true; }
            if (cur.scrollWidth && cur.clientWidth && cur.scrollWidth > cur.clientWidth + 8 && cur.id !== 'nt-lyr-box') { return true; }
            var tag = cur.tagName;
            if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') { return true; }
            cur = cur.parentNode;
        }
        return false;
    }

    function handleNtGesture(dx, dy, sy, tgt) {
        var chk = tgt;
        while (chk && chk.id !== 'native-pane') {
            if (chk.id === 'nt-modal' || chk.id === 'nt-settings') { return; }
            chk = chk.parentNode;
        }
        var boxH = viewportSize().height || 600;
        var inLyrics = ntPage === 'music' && tgt && (tgt.id === 'nt-lyr-box' || (tgt.parentNode && (tgt.parentNode.id === 'nt-lyr-box' || tgt.parentNode.id === 'nt-lyr-list' || (tgt.parentNode.parentNode && tgt.parentNode.parentNode.id === 'nt-lyr-list'))));
        var sc = el('nt-lyr-box'), atBottom = sc ? (sc.scrollTop + sc.clientHeight >= sc.scrollHeight - 16) : true;
        var fromBottom = sy >= boxH * 0.55;
        if (Math.abs(dy) > 36 && Math.abs(dy) > Math.abs(dx)) {
            if (dy < 0 && (!inLyrics || fromBottom || atBottom)) { wakeNtControls(); wakeToolbar(); }
            else if (dy > 0 && (!inLyrics || fromBottom)) { hideNtControls(); hideToolbar(); }
            return;
        }
        if (Math.abs(dx) > 54 && Math.abs(dx) > Math.abs(dy) * 1.35 && !isHorizontalStripTarget(tgt)) {
            var logical = isClockPage(ntPage) ? 'clock' : ntPage;
            var curIdx = NAV_ORDER.indexOf(logical);
            if (curIdx === -1) { curIdx = 1; }
            var dir = dx < 0 ? 1 : -1;
            var nextIdx = (curIdx + dir + NAV_ORDER.length) % NAV_ORDER.length;
            showNt(NAV_ORDER[nextIdx], true, dir);
            return;
        }
        if (Math.abs(dx) < 12 && Math.abs(dy) < 12) {
            maybeAutoFs();
            var cur = tgt, interactive = false;
            while (cur && cur.id !== 'native-pane') {
                var tag = cur.tagName;
                if (tag === 'BUTTON' || tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || cur.id === 'nt-m-prog' || cur.id === 'nt-modal' || cur.id === 'nt-robot-canvas') { interactive = true; break; }
                cur = cur.parentNode;
            }
            if (!interactive && ntLastPaneCls.indexOf('nt-quiet') !== -1) { wakeNtControls(); wakeToolbar(); }
        }
    }
    el('native-pane').addEventListener('dragstart', function (e) { if (e && e.preventDefault) { e.preventDefault(); } }, false);
    el('native-pane').addEventListener('touchstart', function (e) { if (e.touches.length === 1) { ntSwipePt = { x: e.touches[0].clientX, y: e.touches[0].clientY, t: e.target }; } }, false);
    el('native-pane').addEventListener('touchend', function (e) {
        if (!ntSwipePt || !e.changedTouches.length) { return; }
        var p = e.changedTouches[0], dx = p.clientX - ntSwipePt.x, dy = p.clientY - ntSwipePt.y, sy = ntSwipePt.y, tgt = ntSwipePt.t;
        ntSwipePt = null;
        handleNtGesture(dx, dy, sy, tgt);
    }, false);
    el('native-pane').addEventListener('mousedown', function (e) { ntSwipePt = { x: e.clientX, y: e.clientY, t: e.target }; }, false);
    el('native-pane').addEventListener('mouseup', function (e) {
        if (!ntSwipePt) { return; }
        var dx = e.clientX - ntSwipePt.x, dy = e.clientY - ntSwipePt.y, sy = ntSwipePt.y, tgt = ntSwipePt.t;
        ntSwipePt = null;
        handleNtGesture(dx, dy, sy, tgt);
    }, false);
    el('nt-nav').addEventListener('touchstart', wakeNtControls, false); el('nt-nav').addEventListener('mousedown', wakeNtControls, false);
    el('nt-face-picker').addEventListener('touchstart', wakeNtControls, false); el('nt-face-picker').addEventListener('mousedown', wakeNtControls, false);
    el('nt-lyr-tools').addEventListener('touchstart', wakeNtControls, false); el('nt-lyr-tools').addEventListener('mousedown', wakeNtControls, false);

    el('nt-lyr-box').addEventListener('scroll', function () {
        if (ntPage === 'music' && el('nt-lyr-list').children.length) { updateLiveBtn(); }
    }, false);
    el('nt-lyr-box').addEventListener('touchstart', function () { ntFollow = false; updateLiveBtn(); }, false);
    el('nt-lyr-box').addEventListener('wheel', function () { ntFollow = false; updateLiveBtn(); }, false);
    el('nt-lyr-live').onclick = function () { ntFollow = true; updateLiveBtn(); ntLastLyric = -2; ntSyncLyrics(); };
    function changeOffset(delta) {
        ntOffset = Math.max(-5, Math.min(6, getNtOffset() + delta));
        saveStore('pbl-nt-off-' + ntMediaBucket(), String(ntOffset));
        refreshOffsetLabel();
        ntLastLyric = -2; ntSyncLyrics();
    }
    el('nt-lyr-back').onclick = function () { changeOffset(-0.25); }; el('nt-lyr-forward').onclick = function () { changeOffset(0.25); };
    el('nt-lyr-size').onclick = function () { ntLyricSize = ntLyricSize === '27' ? '34' : ntLyricSize === '34' ? '22' : '27'; saveStore('pbl-nt-lsize', ntLyricSize); ntLastLyric = -2; ntRenderLyrics(); };
    refreshOffsetLabel();

    function renderNtHoroscope() {
        var d = ntHoroData;
        if (!d) { return; }
        text('nt-horo-date', (d.date || 'Today') + ' \u00B7 Personalized Scorpio Forecast');
        text('nt-horo-src', d.source === 'live' ? 'LIVE DAILY' : 'DAILY GUIDE');
        text('nt-horo-name', d.name || 'Scorpio');
        text('nt-horo-meta', (d.dates || 'Oct 23 - Nov 21') + (d.element ? ' \u00B7 ' + d.element : ' \u00B7 Water') + (d.planet ? ' \u00B7 ' + d.planet : ' \u00B7 Pluto'));
        text('nt-horo-text', d.horoscope || '');
        text('nt-horo-num', d.luckyNumber !== undefined ? String(d.luckyNumber) : '--');
        text('nt-horo-color', d.luckyColor || '--');
        text('nt-horo-mood', d.mood || '--');
        var lv = d.love || 84, cr = d.career || 86, wl = d.wellness || 83;
        text('nt-horo-lv', lv + '%'); text('nt-horo-cr', cr + '%'); text('nt-horo-wl', wl + '%');
        el('nt-horo-lb').style.width = lv + '%';
        el('nt-horo-cb').style.width = cr + '%';
        el('nt-horo-wb').style.width = wl + '%';
    }
    function ntLoadHoroscope(sign, force, savePref) {
        ntHoroSign = 'scorpio'; saveStore('pbl-nt-horo-sign', 'scorpio');
        renderNtHoroscope();
        request('/api/horoscope?sign=scorpio' + (force ? '&refresh=1' : ''), null, function (st, res) { if (st === 200 && res && res.available) { ntHoroData = res; renderNtHoroscope(); } });
    }
    el('nt-horo-refresh').onclick = function () { ntLoadHoroscope('', true, false); };
    el('nt-horo-menu').onclick = function () { wakeNtControls(); wakeToolbar(); };
    el('nt-m-fulllyr').onclick = el('nt-m-expand').onclick = function () { setMusicFull(!ntFullLyrics); ntLastLyric = -2; ntSyncLyrics(); };
    el('nt-m-menu').onclick = function () { if (ntFullLyrics) { setMusicFull(false); } wakeNtControls(); wakeToolbar(); };
    el('nt-lyr-nav').onclick = function () { wakeNtControls(); wakeToolbar(); };
    el('nt-m-more').onclick = function () { wakeNtControls(); };
    el('nt-m-vol').onclick = function () { ntControl({ kind: 'volume', action: 'mute' }); };
    el('nt-m-prog').onclick = function (e) {
        if (!ntMedia.available || !ntMedia.canSeek || !ntMedia.duration) { return; }
        var ev = e || window.event, rect = el('nt-m-prog').getBoundingClientRect();
        var frac = Math.max(0, Math.min(1, (ev.clientX - rect.left) / (rect.width || 1)));
        var targetSec = Math.round(frac * ntMedia.duration);
        ntMedia.position = targetSec; ntMediaAt = new Date().getTime();
        ntFollow = true; updateLiveBtn(); ntLastLyric = -2; ntSyncLyrics();
        ntControl({ kind: 'media', action: 'seek', position: targetSec });
    };

    el('nt-night-toggle').onclick = function () { var v = readStore('pbl-nt-night', 'off'); v = v === 'off' ? 'on' : v === 'on' ? 'auto' : 'off'; saveStore('pbl-nt-night', v); text('nt-night-toggle', 'Night: ' + v); ntTick(); };
    el('nt-hide-toggle').onclick = function () { ntHideDelay = ntHideDelay === 5 ? 10 : ntHideDelay === 10 ? 20 : ntHideDelay === 20 ? 0 : 5; saveStore('pbl-nt-hide', String(ntHideDelay)); text('nt-hide-toggle', ntHideDelay ? 'Hide: ' + ntHideDelay + 's' : 'Keep visible'); wakeNtControls(); };
    el('nt-time-toggle').onclick = function () { ntTimeFormat = is24Hour() ? '12' : '24'; saveStore('pbl-nt-time', ntTimeFormat); text('nt-time-toggle', 'Time: ' + (is24Hour() ? '24h' : '12h')); ntLastClockKey = ''; ntTick(); };
    text('nt-night-toggle', 'Night: ' + readStore('pbl-nt-night', 'off'));
    text('nt-hide-toggle', ntHideDelay ? 'Hide: ' + ntHideDelay + 's' : 'Keep visible'); text('nt-time-toggle', 'Time: ' + (is24Hour() ? '24h' : '12h'));

    text('nt-r-style', 'Bot: ' + (ntRobotStyle === 'eilik' ? 'Eilik' : 'EMO'));
    el('nt-r-style').onclick = function () {
        ntRobotStyle = ntRobotStyle === 'emo' ? 'eilik' : 'emo';
        saveStore('pbl-nt-robot-style', ntRobotStyle);
        text('nt-r-style', 'Bot: ' + (ntRobotStyle === 'eilik' ? 'Eilik' : 'EMO'));
        spawnRobotParticles('star', 6);
        text('nt-r-speech', ntRobotStyle === 'eilik' ? 'Hi! I\'m Eilik \u2665' : 'Yo! EMO on skateboard \u266A');
        drawNtRobotFrame();
    };
    var rBtns = el('nt-r-bar').getElementsByTagName('button');
    for (var ri = 0; ri < rBtns.length; ri++) {
        if (rBtns[ri].getAttribute('data-rg')) {
            rBtns[ri].onclick = function () {
                var g = this.getAttribute('data-rg');
                var label = g === 'wave' ? '*wave* Hi there!' : g === 'love' ? 'Aww thank you \u2665' : g === 'dance' ? 'Dance party! \u266A\u266B' : g === 'wink' ? 'Wink! Looking sharp' : g === 'sparkle' ? 'Shiny ideas \u2605' : g === 'sleepy' ? 'Nap mode... zZz' : 'Auto mood active \u266A';
                triggerRobotGesture(g, label);
            };
        }
    }
    el('nt-r-nav').onclick = function () { wakeNtControls(); wakeToolbar(); };
    el('nt-robot-canvas').onclick = function () {
        ntRobotPetAt = new Date().getTime() + 3600;
        spawnRobotParticles('heart', 6);
        text('nt-r-speech', 'Hehe! That tickles \u2665');
        drawNtRobotFrame();
    };

    var scCells = document.getElementsByTagName('td');
    for (var si = 0; si < scCells.length; si++) { if (scCells[si].getAttribute('data-nt-sc')) { scCells[si].onclick = function () { ntControl({ kind: 'shortcut', id: this.getAttribute('data-nt-sc') }); }; } }
    var mBtns = el('nt-apps').getElementsByTagName('button');
    for (var mi = 0; mi < mBtns.length; mi++) { if (mBtns[mi].getAttribute('data-nt-sc')) { mBtns[mi].onclick = function () { ntControl({ kind: 'shortcut', id: this.getAttribute('data-nt-sc') }); }; } }

    el('nt-h-play').onclick = el('nt-m-play').onclick = el('nt-mf-play').onclick = function () { ntControl({ kind: 'media', action: 'toggle' }); };
    if (el('nt-h-prev')) { el('nt-h-prev').onclick = function () { ntControl({ kind: 'media', action: 'previous' }); }; }
    if (el('nt-h-next')) { el('nt-h-next').onclick = function () { ntControl({ kind: 'media', action: 'next' }); }; }
    el('nt-m-prev').onclick = function () { ntControl({ kind: 'media', action: 'previous' }); };
    el('nt-m-next').onclick = function () { ntControl({ kind: 'media', action: 'next' }); };
    el('nt-h-vdown').onclick = function () { ntControl({ kind: 'volume', action: 'down' }); };
    el('nt-h-vup').onclick = function () { ntControl({ kind: 'volume', action: 'up' }); };

    el('nt-f-25').onclick = function () { ntFocus = { dur: 1500, left: 1500, end: 0 }; saveNtFocus(); ntTick(); };
    el('nt-f-50').onclick = function () { ntFocus = { dur: 3000, left: 3000, end: 0 }; saveNtFocus(); ntTick(); };
    el('nt-f-5').onclick = function () { ntFocus = { dur: 300, left: 300, end: 0 }; saveNtFocus(); ntTick(); };
    el('nt-f-15').onclick = function () { ntFocus = { dur: 900, left: 900, end: 0 }; saveNtFocus(); ntTick(); };
    el('nt-f-custom').onclick = function () { var m = Number(window.prompt('Minutes (1-180):', '35')); if (isFinite(m) && m >= 1 && m <= 180) { ntFocus = { dur: Math.round(m) * 60, left: Math.round(m) * 60, end: 0 }; saveNtFocus(); ntTick(); } };
    el('nt-f-go').onclick = function () {
        if (ntFocus.end) { ntFocus.left = Math.max(0, Math.ceil((ntFocus.end - new Date().getTime()) / 1000)); ntFocus.end = 0; }
        else { ntFocus.end = new Date().getTime() + (ntFocus.left || ntFocus.dur) * 1000; }
        saveNtFocus(); ntTick();
    };
    el('nt-f-rst').onclick = function () { ntFocus.left = ntFocus.dur; ntFocus.end = 0; saveNtFocus(); ntTick(); };
    function saveNtFocus() { ntFocus.updated = new Date().getTime(); ntFocusDirty = true; saveStore('pbl-nt-focus', JSON.stringify(ntFocus)); saveStore('pbl-nt-focus-dirty', 'yes'); syncNtFocus(); }
    function syncNtFocus() {
        if (!ntFocusDirty || ntFocusSending) { return; }
        ntFocusSending = true; var version = ntFocus.updated;
        request('/api/focus', { duration: ntFocus.dur, left: ntFocus.left, end: ntFocus.end, updated: version }, function (st, result) {
            ntFocusSending = false;
            if (st === 200 && ntFocus.updated === version) {
                ntFocusDirty = false; saveStore('pbl-nt-focus-dirty', 'no');
                if (result && result.focus) { ntFocus = { dur: result.focus.duration, left: result.focus.left, end: result.focus.end, updated: result.focus.updated }; saveStore('pbl-nt-focus', JSON.stringify(ntFocus)); }
            }
        });
    }

    function syncNtNote() {
        if (!ntNoteDirty || ntNoteSending) { return; }
        var val = ntDraft; ntNoteSending = true;
        request('/api/notes', { text: val }, function (st) {
            ntNoteSending = false;
            if (val !== ntDraft) { syncNtNote(); return; }
            if (st === 200) { ntNoteDirty = false; saveStore('pbl-nt-note-pending', 'no'); text('nt-note-stat', 'Saved on desktop'); }
            else { text('nt-note-stat', saveStore('pbl-nt-note-draft', val) ? 'Draft on tablet · waiting to sync' : 'Not saved · keep open'); }
        });
    }
    el('nt-note-box').oninput = function () {
        ntDraft = el('nt-note-box').value.slice(0, 2000); ntNoteDirty = true;
        saveStore('pbl-nt-note-draft', ntDraft); saveStore('pbl-nt-note-pending', 'yes');
        text('nt-note-stat', 'Saving…'); window.clearTimeout(ntNoteTimer); ntNoteTimer = window.setTimeout(syncNtNote, 350);
    };
    el('nt-tab-note').onclick = function () { el('nt-tab-note').className = 'sel'; el('nt-tab-tasks').className = ''; el('nt-note-box').style.display = 'block'; el('nt-tasks-box').style.display = 'none'; };
    el('nt-tab-tasks').onclick = function () { el('nt-tab-tasks').className = 'sel'; el('nt-tab-note').className = ''; el('nt-tasks-box').style.display = 'block'; el('nt-note-box').style.display = 'none'; };
    el('nt-todo-add').onclick = function () {
        var val = (el('nt-todo-in').value || '').replace(/^\s+|\s+$/g, '');
        if (!val) { return; }
        ntTodos.unshift({ id: String(new Date().getTime()), text: val, done: false }); el('nt-todo-in').value = '';
        renderNtTodos(); request('/api/productivity', { todos: ntTodos, reminders: ntReminders }, function () {});
    };

    /* --- Toolbar, Pairing & Fullscreen --- */
    function syncToolbarExtras() {
        var expanded = el('toolbar').className === 'expanded', extras = ['nt-night-toggle', 'nt-hide-toggle', 'nt-time-toggle'];
        for (var i = 0; i < extras.length; i++) { el(extras[i]).style.display = tabletMode && expanded ? 'inline-block' : 'none'; }
    }
    function closeToolbar() { el('toolbar').className = ''; syncToolbarExtras(); hideToolbar(); }
    el('pair-again').onclick = pair;
    el('viewer-menu').onclick = function () {
        el('toolbar').className = el('toolbar').className === 'expanded' ? '' : 'expanded';
        syncToolbarExtras(); wakeToolbar();
        if (el('toolbar').className === 'expanded') { window.clearTimeout(tbTimer); }
    };
    el('pair-form').onsubmit = function () {
        var code = el('code').value.replace(/\s/g, '');
        if (!/^\d{6}$/.test(code)) { text('pair-error', 'Enter the six-digit code from your desktop.'); return false; }
        el('connect').disabled = true; text('pair-error', 'Connecting your display...');
        saveStore('pbl-want-fs', 'yes'); wantFullscreen = true; tryEnterFs(true);
        request('/api/pair', { code: code }, function (status, data) {
            el('connect').disabled = false;
            if (status === 200 && data && typeof data.key === 'string' && data.key.length === 64) { key = data.key; saveStore('pbl-key', key); session(); }
            else { text('pair-error', data && data.error ? data.error : 'Cannot reach your desktop. Check Wi-Fi and try again.'); }
        });
        return false;
    };
    el('show-keyboard').onclick = function () { el('keyboard').style.display = el('keyboard').style.display === 'block' ? 'none' : 'block'; size(true); if (el('keyboard').style.display === 'block') { el('keyboard-input').focus(); } };
    function sendText() { var value = el('keyboard-input').value.slice(0, 2000); if (value) { send({ type: 'text', text: value }, true); el('keyboard-input').value = ''; } }
    el('send-text').onclick = sendText;
    el('keyboard-input').onkeydown = function (event) { if ((event || window.event).keyCode === 13) { sendText(); return false; } };
    el('backspace').onclick = function () { send({ type: 'key', key: 'Backspace' }, true); };

    function fsElement() { return document.fullscreenElement || document.webkitFullscreenElement || document.webkitCurrentFullScreenElement || document.mozFullScreenElement || document.msFullscreenElement || null; }
    function isFullscreen() { return Boolean(fsElement() || window.navigator.standalone); }
    function updateFsButton() { text('fullscreen', isFullscreen() ? 'Exit full screen' : 'Full screen'); }
    function requestFsOn(node) {
        if (!node) { return null; }
        var fn = node.requestFullscreen || node.webkitRequestFullscreen || node.webkitRequestFullScreen || node.mozRequestFullScreen || node.msRequestFullscreen;
        if (!fn) { return null; }
        try { return fn.call(node, { navigationUI: 'hide' }); } catch (ignore) { return fn.call(node); }
    }
    function exitFs() {
        var fn = document.exitFullscreen || document.webkitExitFullscreen || document.webkitCancelFullScreen || document.mozCancelFullScreen || document.msExitFullscreen;
        return fn ? fn.call(document) : null;
    }
    function showFsHint() {
        text('status', 'USE BROWSER FULL SCREEN');
        ntToast('To hide Chrome tabs: open Chrome menu -> Add to Home screen (or F11 on PC)');
        try { window.scrollTo(0, 1); } catch (ignore) {}
    }
    function tryEnterFs(silent) {
        var targets = [document.documentElement, document.body], tried = false, asyncPending = false;
        function tryTarget(idx) {
            if (idx >= targets.length) { if (!isFullscreen() && !silent) { showFsHint(); } return; }
            var node = targets[idx]; if (!node) { tryTarget(idx + 1); return; }
            try {
                var res = requestFsOn(node);
                if (res === null) { tryTarget(idx + 1); return; }
                tried = true;
                if (res && typeof res.then === 'function') { asyncPending = true; res.then(function () { onFsChange(); }, function () { tryTarget(idx + 1); }); }
            } catch (ignore) { tryTarget(idx + 1); }
        }
        tryTarget(0);
        if (!tried && !asyncPending && !silent) { showFsHint(); }
        window.setTimeout(function () {
            updateFsButton();
            if (isFullscreen()) { closeToolbar(); } else if (tried && !asyncPending && !silent) { showFsHint(); }
            size(true);
        }, 380);
    }
    function maybeAutoFs() { if (wantFullscreen && !fsTriedAuto && !isFullscreen() && el('pair').style.display === 'none') { fsTriedAuto = true; tryEnterFs(true); } }
    function onFsChange() { updateFsButton(); if (isFullscreen()) { closeToolbar(); } size(true); window.setTimeout(function () { size(true); }, 220); }
    if (document.addEventListener) {
        document.addEventListener('fullscreenchange', onFsChange, false);
        document.addEventListener('webkitfullscreenchange', onFsChange, false);
        document.addEventListener('mozfullscreenchange', onFsChange, false);
        document.addEventListener('MSFullscreenChange', onFsChange, false);
    }
    el('fullscreen').onclick = function () {
        if (fsElement()) {
            wantFullscreen = false; saveStore('pbl-want-fs', 'no');
            try { var er = exitFs(); if (er && typeof er.then === 'function') { er.then(function () { onFsChange(); }, function () { showFsHint(); }); } } catch (ignore) {}
            closeToolbar(); window.setTimeout(function () { updateFsButton(); size(true); }, 250); return;
        }
        wantFullscreen = true; fsTriedAuto = true; saveStore('pbl-want-fs', 'yes'); tryEnterFs(false);
    };
    updateFsButton(); hideToolbar();
    window.onresize = function () { size(false); };
    window.onorientationchange = function () { size(false); window.setTimeout(function () { size(true); }, 280); };

    function sendClientLog(msg) {
        if (!key) { return; }
        request('/api/client-log', { msg: String(msg || '').slice(0, 420), ver: window.__pblUiVer || '', page: ntPage, w: window.innerWidth || 0, h: window.innerHeight || 0 }, function () {});
    }
    window.onerror = function (m, u, l) { sendClientLog('JS_ERR: ' + m + ' @' + l); };

    key = readStore('pbl-key', '');
    if (tabletMode) { fitNtNightClocks(); }
    if (key) { sendClientLog('BOOT'); session(); } else { pair(); }
}());
