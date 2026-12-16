/*
 * Phim275 TV Navigation — điều hướng mọi trang web bằng phím mũi tên (spatial navigation).
 * GPLv3 — https://github.com/williamsvo2705/phim275
 *
 * App chỉ gửi phím mũi tên / Enter vào trang khi đang ở chế độ "chuyển khối";
 * ở chế độ con trỏ chuột, app tự xử lý phím nên script này không nhận được gì.
 *
 * - ◀ ▲ ▶ ▼: chọn phần tử bấm được gần nhất theo hướng (liên kết, nút, ô phim…), viền đỏ đánh dấu.
 *   Không còn phần tử theo hướng đó (hoặc quá xa) → cuộn trang.
 * - Enter (OK): app chạm thật vào giữa phần tử (bấm được cả iframe trình phát video).
 * - F10 (app gửi khi bấm OK trên thẻ "Tập tiếp theo"): mở tập kế tiếp của trang xem phim.
 * - F11 / F12 (app gửi sau khi tải lại trang bị đóng vì thiếu RAM): tự phát tiếp (F12: kèm toàn màn hình).
 *   Không có kênh tới app (vd. trang chủ nội bộ) → element.click().
 */
(function () {
    'use strict';
    if ( window.__phim275TvNav ) { return; }
    window.__phim275TvNav = true;

    const NAV_KEYS = new Set([ 'ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight', 'Enter', 'Escape', 'F8', 'F9', 'F10', 'F11', 'F12' ]);
    const FORWARD_TAG = 'phim275-tvnav-key';
    // Hộp thoại bên trong iframe trình phát ("Tiếp tục xem / Xem lại từ đầu"…): iframe báo trạng thái,
    // trang chính chuyển phím vào để chọn nút.
    const DIALOG_KEY_TAG = 'phim275-tvnav-dialog-key';
    const DIALOG_STATE_TAG = 'phim275-tvnav-dialog-state';
    const DIALOG_BUTTONS = 'button, [role=button], a[href], input[type=button], input[type=submit]';
    // Xem liền mạch: trang chính hỏi iframe trình phát "video đã chạy chưa?" trước khi tự bấm phát tập mới.
    const PLAY_ASK_TAG = 'phim275-tvnav-play-ask';
    const PLAY_STATE_TAG = 'phim275-tvnav-play-state';
    // Dữ liệu postMessage thuộc compartment của trang → `instanceof Object` trong content script luôn sai.
    const isObj = d => typeof d === 'object' && d !== null;

    // ── Xem tiếp đúng chỗ (mọi frame, kể cả iframe trình phát khác tên miền) ──
    // Video chính (≥ 2 phút: bỏ quảng cáo chèn đầu, đoạn xem trước) báo vị trí cho app mỗi 5 giây,
    // khi tạm dừng và khi rời trang. Lúc bắt đầu phát, hỏi app vị trí lần trước để tua tới.
    (function trackPlayback() {
        if ( typeof browser === 'undefined' || !browser.runtime ) { return; }
        const MIN_DURATION = 120;
        const REPORT_MS = 5000;
        const asked = new WeakSet();
        let lastReport = 0;
        const videoOf = ev => {
            const t = typeof ev.composedPath === 'function' ? ev.composedPath()[0] : ev.target;
            return t instanceof HTMLVideoElement ? t : null;
        };
        const isMain = v => Number.isFinite(v.duration) && v.duration >= MIN_DURATION;
        // Khung chính tự gửi URL của mình (lúc rời trang, trình duyệt có thể không còn cho biết tab).
        const top = window === window.top ? location.href : null;
        const send = (msg) => { browser.runtime.sendMessage(Object.assign({ top }, msg)).catch(( ) => {}); };
        function report(v, flush) {
            if ( !isMain(v) || v.currentTime <= 0 ) { return; }
            // Số khung hình đã hiện / bị bỏ (đo độ mượt trên box yếu; app ghi log mỗi 30 giây).
            let tf = -1, df = -1;
            try {
                const q = v.getVideoPlaybackQuality();
                tf = q.totalVideoFrames; df = q.droppedVideoFrames;
            } catch { }
            send({ type: 'mediaPos', t: v.currentTime, d: v.duration, flush, tf, df });
        }
        function maybeResume(v) {
            if ( asked.has(v) || !isMain(v) ) { return; }
            asked.add(v);
            // c: vị trí lúc bắt đầu — trang tự xem tiếp (bắt đầu giữa phim) thì app nhường trang.
            browser.runtime.sendMessage({ type: 'mediaResume', d: v.duration, c: v.currentTime, top }).then(t => {
                if ( typeof t === 'number' && t > 0 && v.currentTime < t - 5 ) { v.currentTime = t; }
            }, ( ) => {});
        }
        addEventListener('playing', ev => { const v = videoOf(ev); if ( v !== null ) { maybeResume(v); } }, true);
        addEventListener('timeupdate', ev => {
            const v = videoOf(ev);
            if ( v === null || v.paused ) { return; }
            maybeResume(v); // luồng HLS: độ dài chỉ biết sau khi đã phát
            const now = Date.now();
            if ( now - lastReport < REPORT_MS ) { return; }
            lastReport = now;
            report(v, false);
        }, true);
        addEventListener('pause', ev => { const v = videoOf(ev); if ( v !== null ) { report(v, true); } }, true);
        // Hết phim → app đếm ngược sang tập sau (nếu trang có).
        addEventListener('ended', ev => {
            const v = videoOf(ev);
            if ( v !== null && isMain(v) ) { send({ type: 'mediaPos', t: v.duration, d: v.duration, flush: true, ended: true }); }
        }, true);
        addEventListener('pagehide', ( ) => {
            for ( const v of document.querySelectorAll('video') ) { report(v, true); }
        });
    })();

    // ── Tùy chọn video (mọi frame): app hỏi / đổi tốc độ, chất lượng của trình phát chính ──
    // Chỉ frame có video chính trả lời. Chất lượng đổi qua API của trình phát trên trang (JW Player, hls.js),
    // đọc được nhờ wrappedJSObject (content script của Firefox nhìn thấy đối tượng JS của trang).
    (function playerControl() {
        if ( typeof browser === 'undefined' || !browser.runtime || !browser.runtime.onMessage ) { return; }
        function mainVideo() {
            let best = null, bestArea = 0;
            for ( const v of document.querySelectorAll('video') ) {
                if ( v.readyState === 0 && !v.currentSrc ) { continue; }
                const a = (v.clientWidth || 1) * (v.clientHeight || 1);
                if ( a > bestArea ) { best = v; bestArea = a; }
            }
            return best;
        }
        const page = ( ) => window.wrappedJSObject || window;
        function jw() {
            try {
                const w = page();
                if ( typeof w.jwplayer !== 'function' ) { return null; }
                const p = w.jwplayer();
                return p && typeof p.getQualityLevels === 'function' ? p : null;
            } catch { return null; }
        }
        function hls() {
            try {
                const w = page();
                const isHls = o => o && typeof o === 'object' && o.levels && typeof o.levels.length === 'number' && 'currentLevel' in o;
                if ( isHls(w.hls) ) { return w.hls; }
                for ( const k of Object.keys(w) ) {
                    let o = null;
                    try { o = w[k]; } catch { continue; }
                    if ( isHls(o) ) { return o; }
                    if ( o && typeof o === 'object' && isHls(o.hls) ) { return o.hls; } // vd. ArtPlayer: art.hls
                }
            } catch { }
            return null;
        }
        /** URL luồng trình phát đang phát (JW Player / hls.js / thẻ video) — cho trình phát mượt của app. */
        function mediaSrc(v) {
            const abs = u => { try { return new URL(u, location.href).href; } catch { return ''; } };
            const p = jw();
            if ( p !== null ) {
                try {
                    const it = p.getPlaylistItem() || {};
                    const f = it.file || (it.sources && it.sources[0] && it.sources[0].file);
                    if ( typeof f === 'string' && f !== '' && !f.startsWith('blob:') ) { return abs(f); }
                } catch { }
            }
            const h = hls();
            if ( h !== null && typeof h.url === 'string' && /^https?:/.test(h.url) ) { return h.url; }
            const s = v.currentSrc || '';
            return /^https?:/.test(s) ? s : '';
        }
        /** File phụ đề rời của video (JW Player tracks / thẻ <track>) để trình phát mượt hiện lại; on = đang bật. */
        function subtitleTracks(v) {
            const out = [];
            const abs = u => { try { return new URL(u, location.href).href; } catch { return ''; } };
            const p = jw();
            if ( p !== null ) {
                try {
                    const it = p.getPlaylistItem() || {};
                    const list = Array.from(p.getCaptionsList() || []); // [Off, …]
                    const cur = Number(p.getCurrentCaptions()) || 0;
                    const curLabel = cur > 0 && list[cur] ? String(list[cur].label || '') : '';
                    for ( const t of Array.from(it.tracks || []) ) {
                        if ( t.kind !== 'captions' && t.kind !== 'subtitles' ) { continue; }
                        const url = abs(String(t.file || ''));
                        if ( !/^https?:/.test(url) ) { continue; }
                        const label = String(t.label || '');
                        out.push({ url, label, lang: String(t.language || ''), on: curLabel !== '' ? label === curLabel : t.default === true });
                    }
                } catch { }
            }
            if ( out.length === 0 ) {
                for ( const t of v.querySelectorAll('track') ) {
                    const url = abs(t.src || '');
                    if ( !/^https?:/.test(url) || (t.kind && t.kind !== 'subtitles' && t.kind !== 'captions') ) { continue; }
                    out.push({ url, label: t.label || t.srclang || '', lang: t.srclang || '', on: t.track ? t.track.mode === 'showing' : t.default });
                }
            }
            return out.slice(0, 12);
        }
        /** Số phụ đề rời đang hiện (trình phát mượt không hiện được phụ đề của trang). */
        function subtitlesShown(v) {
            let n = 0;
            try { for ( const t of v.textTracks || [] ) { if ( t.mode === 'showing' ) { n++; } } } catch { }
            const p = jw();
            try { if ( p !== null && Number(p.getCurrentCaptions()) > 0 ) { n++; } } catch { }
            return n;
        }
        function info(v) {
            const out = { engine: 'html5', rate: v.playbackRate, levels: [], level: -1, height: v.videoHeight || 0,
                time: v.currentTime, duration: Number.isFinite(v.duration) ? v.duration : 0,
                paused: v.paused, frame: location.href.split('#')[0], src: mediaSrc(v), subs: subtitlesShown(v), subtitles: subtitleTracks(v) };
            const p = jw();
            if ( p !== null ) {
                try {
                    const q = p.getQualityLevels() || [];
                    for ( let i = 0; i < q.length; i++ ) {
                        const l = q[i] || {};
                        out.levels.push(String(l.label || (l.height ? `${l.height}p` : `Mức ${i + 1}`)));
                    }
                    out.level = Number(p.getCurrentQuality());
                    out.engine = 'jwplayer';
                    return out;
                } catch { }
            }
            const h = hls();
            if ( h !== null ) {
                try {
                    // Luồng chỉ có một mức thì không có "Tự động" để chọn (bảng ghi "chỉ có 1 mức").
                    const many = h.levels.length > 1;
                    if ( many ) { out.levels.push('Tự động'); }
                    for ( let i = 0; i < h.levels.length; i++ ) {
                        const l = h.levels[i] || {};
                        out.levels.push(l.height ? `${l.height}p` : `${Math.round((l.bitrate || 0) / 1000)} kbps`);
                    }
                    // Mức vừa chọn chỉ có hiệu lực từ đoạn video kế tiếp → báo mức đang tải (loadLevel).
                    const lv = Number.isInteger(h.loadLevel) && h.loadLevel >= 0 ? h.loadLevel : Number(h.currentLevel);
                    out.level = !many ? 0 : h.autoLevelEnabled ? 0 : lv + 1;
                    out.engine = 'hls.js';
                } catch { }
            }
            return out;
        }
        browser.runtime.onMessage.addListener(msg => {
            if ( !isObj(msg) || msg.phim275Video !== true ) { return; }
            if ( msg.cmd === 'sources' || msg.cmd === 'source' ) { return; } // trang chính trả lời
            const v = mainVideo();
            if ( v === null ) { return; } // frame khác (có video) trả lời
            const value = Number(msg.value);
            // Tua (giữ ◀▶ cộng dồn rồi tua một lần, phím số nhảy tới %): chỉ cần vị trí, không dò trình phát.
            if ( (msg.cmd === 'seekBy' || msg.cmd === 'seekTo') && Number.isFinite(value) ) {
                const d = Number.isFinite(v.duration) ? v.duration : 0;
                const target = msg.cmd === 'seekBy' ? v.currentTime + value : d * value;
                v.currentTime = Math.max(0, d > 0 ? Math.min(d - 1, target) : target);
                return Promise.resolve({ engine: 'html5', rate: v.playbackRate, time: v.currentTime, duration: d });
            }
            if ( msg.cmd === 'pause' ) {
                v.pause();
                return Promise.resolve(info(v));
            }
            if ( msg.cmd === 'play' ) {
                v.play().catch(( ) => {});
                return Promise.resolve(info(v));
            }
            if ( msg.cmd === 'rate' && value > 0 && value <= 4 ) {
                const p = jw();
                try { if ( p !== null && typeof p.setPlaybackRate === 'function' ) { p.setPlaybackRate(value); } } catch { }
                v.playbackRate = value;
            } else if ( msg.cmd === 'level' && Number.isInteger(value) && value >= 0 ) {
                const p = jw();
                if ( p !== null ) {
                    try { p.setCurrentQuality(value); } catch { }
                } else {
                    const h = hls();
                    if ( h !== null && h.levels.length > 1 ) { try { h.currentLevel = value === 0 ? -1 : value - 1; } catch { } }
                }
            }
            return new Promise(resolve => setTimeout(( ) => resolve(info(v)), msg.cmd === 'info' ? 0 : 300));
        });
    })();

    // ── Trong iframe (vd. trình phát video): không điều hướng, chỉ chuyển phím lên trang chính ──
    // Sau khi bấm vào trình phát, focus bàn phím nằm trong iframe nên phím không tới trang chính.
    if ( window !== window.top ) {
        addEventListener('keydown', ev => {
            if ( !NAV_KEYS.has(ev.key) || ev.altKey || ev.ctrlKey || ev.metaKey ) { return; }
            const ae = document.activeElement;
            const editing = ae !== null && (ae.isContentEditable || ae.tagName === 'TEXTAREA' ||
                (ae.tagName === 'INPUT' && !/^(button|submit|checkbox|radio|range|color|file|image|reset)$/i.test(ae.type)));
            if ( editing ) { return; }
            ev.preventDefault();
            ev.stopImmediatePropagation();
            try { window.top.postMessage({ [FORWARD_TAG]: ev.key }, '*'); } catch { }
        }, true);
        addEventListener('message', ev => {
            if ( !isObj(ev.data) || ev.data[PLAY_ASK_TAG] !== true || ev.source !== window.parent ) { return; }
            const videos = document.querySelectorAll('video');
            let playing = false;
            for ( const v of videos ) { if ( !v.paused && !v.ended ) { playing = true; } }
            const ready = document.readyState === 'complete';
            const age = ready ? Math.round(performance.now() - loadedAt) : 0;
            try { window.parent.postMessage({ [PLAY_STATE_TAG]: { playing, video: videos.length > 0, ready, age } }, '*'); } catch { }
        });
        let loadedAt = performance.now();
        if ( document.readyState !== 'complete' ) { addEventListener('load', ( ) => { loadedAt = performance.now(); }, { once: true }); }
        frameDialog();
        return;
    }

    /** Trong iframe: tìm hộp thoại (≥ 2 nút có chữ ở giữa khung), vẽ viền nút đang chọn, nhận phím từ trang chính. */
    function frameDialog() {
        let dlg = null;     // { buttons, index }
        let shown = false;  // trang chính đang chọn trình phát này → mới vẽ viền (tránh viền lạc ở iframe khác)
        let ring = null;
        let pending = null;
        function dialogButtons() {
            const vw = innerWidth, vh = innerHeight;
            const out = [];
            for ( const el of document.querySelectorAll(DIALOG_BUTTONS) ) {
                const r = el.getBoundingClientRect();
                if ( r.width < 6 || r.height < 6 ) { continue; }
                const cx = r.left + r.width / 2, cy = r.top + r.height / 2;
                if ( cx < vw * 0.15 || cx > vw * 0.85 || cy < vh * 0.15 || cy > vh * 0.8 ) { continue; }
                if ( (el.innerText || el.value || '').trim().length < 2 ) { continue; }
                const cs = getComputedStyle(el);
                if ( cs.visibility === 'hidden' || cs.opacity === '0' ) { continue; }
                const hit = document.elementFromPoint(cx, cy);
                if ( hit === null || (hit !== el && !el.contains(hit) && !hit.contains(el)) ) { continue; }
                out.push(el);
            }
            const pos = el => el.getBoundingClientRect();
            out.sort((a, b) => {
                const ra = pos(a), rb = pos(b);
                return Math.abs(ra.top - rb.top) > 8 ? ra.top - rb.top : ra.left - rb.left;
            });
            return out.length >= 2 ? out : [];
        }
        function drawRing() {
            if ( dlg === null || !shown ) {
                if ( ring !== null ) { ring.style.display = 'none'; }
                return;
            }
            if ( ring === null || !ring.isConnected ) {
                ring = document.createElement('div');
                ring.setAttribute('aria-hidden', 'true');
                ring.style.cssText = 'position:fixed;z-index:2147483647;pointer-events:none;box-sizing:border-box;' +
                    'border:4px solid #e50914;border-radius:10px;' +
                    'box-shadow:0 0 0 3px rgba(255,255,255,.85),0 0 22px 4px rgba(229,9,20,.75)';
                (document.body || document.documentElement).appendChild(ring);
            }
            const r = dlg.buttons[dlg.index].getBoundingClientRect();
            Object.assign(ring.style, {
                display: 'block', left: `${r.left - 4}px`, top: `${r.top - 4}px`,
                width: `${r.width + 8}px`, height: `${r.height + 8}px`,
            });
        }
        // Video đang chạy: thanh tiến độ đổi DOM liên tục, mà hộp thoại chỉ hiện khi chưa phát / tạm dừng
        // → không quét (mỗi lần quét buộc trình duyệt tính lại bố cục, tốn CPU trên box yếu).
        const playing = ( ) => {
            for ( const v of document.querySelectorAll('video') ) {
                if ( !v.paused && !v.ended ) { return true; }
            }
            return false;
        };
        function refresh() {
            pending = null;
            if ( dlg === null && playing() ) { return; }
            const buttons = dialogButtons();
            const had = dlg !== null;
            if ( buttons.length === 0 ) {
                dlg = null;
            } else {
                const prev = dlg !== null ? dlg.buttons[dlg.index] : null;
                let index = prev !== null ? buttons.indexOf(prev) : -1;
                if ( index < 0 ) {
                    const ae = document.activeElement;
                    index = Math.max(0, buttons.findIndex(b => ae !== null && (b === ae || b.contains(ae))));
                }
                dlg = { buttons, index };
            }
            drawRing();
            if ( had !== (dlg !== null) ) {
                try { window.parent.postMessage({ [DIALOG_STATE_TAG]: dlg !== null }, '*'); } catch { }
            }
        }
        const schedule = ( ) => { if ( pending === null ) { pending = setTimeout(refresh, 300); } };
        new MutationObserver(schedule).observe(document.documentElement, {
            childList: true, subtree: true, attributes: true, attributeFilter: [ 'class', 'style', 'hidden' ],
        });
        schedule();
        addEventListener('pause', schedule, true);
        addEventListener('ended', schedule, true);
        addEventListener('message', ev => {
            const data = ev.data;
            if ( !isObj(data) || typeof data[DIALOG_KEY_TAG] !== 'string' ) { return; }
            const key = data[DIALOG_KEY_TAG];
            if ( key === 'hide' ) { shown = false; drawRing(); return; }
            shown = true;
            if ( dlg === null ) { return; }
            const n = dlg.buttons.length;
            switch ( key ) {
            case 'show': drawRing(); break;
            case 'ArrowLeft': case 'ArrowUp': dlg.index = (dlg.index - 1 + n) % n; drawRing(); break;
            case 'ArrowRight': case 'ArrowDown': dlg.index = (dlg.index + 1) % n; drawRing(); break;
            case 'Enter': dlg.buttons[dlg.index].click(); schedule(); break;
            }
        });
    }

    const SELECTOR = [
        'a[href]', 'button', 'input:not([type=hidden])', 'select', 'textarea', 'summary', 'video', 'iframe',
        '[role=button]', '[role=link]', '[role=tab]', '[role=menuitem]', '[role=option]', '[role=checkbox]',
        '[onclick]', '[tabindex]:not([tabindex="-1"])', '[contenteditable=""]', '[contenteditable="true"]',
    ].join(',');
    // Phần tử "tự chế" nút bấm bằng CSS cursor:pointer (rất phổ biến ở trang phim).
    const POINTER_TAGS = 'div,span,li,img,i,svg,p,h1,h2,h3,h4,h5,label,figure,section,article,em,strong,b';
    const MAX_POINTER_SCAN = 4000;
    const DIRS = { ArrowUp: 'up', ArrowDown: 'down', ArrowLeft: 'left', ArrowRight: 'right' };
    const NON_TEXT_INPUT = /^(button|submit|checkbox|radio|range|color|file|image|reset)$/i;

    const DOUBLE_PRESS_MS = 420;
    const SETTLE_MS = 350;              // chờ DOM ngừng thay đổi sau khi trang SPA chuyển nội dung
    const PLAYER_MIN_AREA = 0.18;       // trình phát chiếm ≥ 18% màn hình mới tính là "trang xem phim"
    const MEDIA_HINT_HIDE_MS = 3000;

    // Danh sách khối bấm được của trang. Dựng lại tốn kém (quét cả trang, hỏi style hàng nghìn phần tử) nên giữ lại
    // giữa các lần bấm phím và chỉ dựng lại khi trang thật sự đổi nội dung (xem MutationObserver bên dưới).
    let cache = null;
    let cacheAt = 0;                // lúc dựng (performance.now)
    let cacheStale = false;         // trang đã thêm / gỡ phần tử từ lúc dựng
    let softDirty = false;          // trang chỉ đổi class / style từ lúc dựng
    const CACHE_MIN_MS = 350;       // trang đổi DOM liên tục (video đang chạy, băng chuyền): không dựng lại dày hơn mức này
    const CACHE_SOFT_MS = 1500;     // chỉ đổi class / style: danh sách gần như không đổi → dựng lại thưa
    // Phần tử nào tự đặt cursor:pointer — nhớ lại để lần dựng sau chỉ hỏi style của phần tử mới.
    let pointerMemo = new WeakMap();
    let pointerMemoAt = 0;
    let pointerSheets = -1;
    const POINTER_MEMO_MS = 5000;   // CSS nạp muộn không tạo thay đổi DOM → bỏ kết quả cũ sau ít giây
    let current = null;
    let lastRect = null;            // vị trí khối đang chọn gần nhất (để chọn lại khối gần đó khi nó bị gỡ)
    let overlay = null;
    let hint = null;
    let pendingActivate = null;     // chờ xem có bấm OK lần 2 (khối video) không
    let pseudoFull = null;          // { el, style } khi phóng to bằng CSS (trình phát chặn Fullscreen API)
    let fadeTimer = null;

    const isFullscreen = ( ) => document.fullscreenElement !== null || pseudoFull !== null;

    function isMediaBlock(el) {
        if ( el === null ) { return false; }
        if ( el.tagName === 'VIDEO' || el.tagName === 'IFRAME' ) { return true; }
        return el.querySelector('video, iframe') !== null;
    }

    // Trang SPA (Next.js, React…) đổi nội dung mà không tải lại: khối đang chọn có thể bị gỡ khỏi DOM.
    const dialogFrames = new WeakSet();    // cửa sổ iframe đang hiện hộp thoại
    let lastHref = location.href;
    let settleTimer = null;
    let lastDialogCheck = 0;
    const DIALOG_CHECK_MS = 1000;       // trình phát đổi DOM liên tục khi đang phát → kiểm tra thưa (box 1GB)
    /** Viền chọn / gợi ý do chính script này vẽ — không tính là trang đổi nội dung. */
    const isOwnNode = n => n === overlay || n === hint;
    new MutationObserver(records => {
        // Trước đây mọi thay đổi — kể cả việc dời viền chọn của chính script này — đều xóa danh sách khối, nên phím
        // nào cũng quét lại cả trang. Giờ bỏ qua thay đổi của viền và phân loại phần còn lại:
        //   - thêm / gỡ phần tử, đổi href / hidden → danh sách có thể đổi
        //   - chỉ đổi class / style (hiệu ứng, thanh tiến độ của trình phát) → hiếm khi đổi danh sách
        let structural = false, soft = false;
        for ( const r of records ) {
            if ( overlay !== null && isOwnNode(r.target) ) { continue; }
            if ( r.type === 'childList' ) {
                // Chỉ đổi chữ (đồng hồ của trình phát, bộ đếm…) hoặc gắn / gỡ viền của script → danh sách không đổi.
                let elements = false;
                for ( const n of r.addedNodes ) { if ( n.nodeType === 1 && n !== overlay ) { elements = true; break; } }
                if ( !elements ) {
                    for ( const n of r.removedNodes ) { if ( n.nodeType === 1 && n !== overlay ) { elements = true; break; } }
                }
                if ( !elements ) { continue; }
                structural = true;
                break;
            }
            if ( r.attributeName === 'href' || r.attributeName === 'hidden' ) { structural = true; break; }
            soft = true;
        }
        if ( structural ) { cacheStale = true; } else if ( soft ) { softDirty = true; } else { return; }
        if ( settleTimer === null ) { settleTimer = setTimeout(onDomSettled, SETTLE_MS); }
    }).observe(document.documentElement, {
        childList: true, subtree: true, attributes: true, attributeFilter: [ 'class', 'style', 'hidden', 'href' ],
    });

    /** Video trên trang này đang chạy (thanh tiến độ đổi DOM liên tục → bớt việc đo bố cục). */
    function videoPlaying() {
        for ( const v of document.querySelectorAll('video') ) {
            if ( !v.paused && !v.ended ) { return true; }
        }
        return false;
    }

    // Dựng sẵn danh sách khối lúc trình duyệt rảnh (trang vừa tải xong, hoặc trang vừa đổi nội dung trong lúc người
    // xem đang bấm phím) → phím kế tiếp phản hồi ngay, không phải chờ quét trang.
    let lastKeyAt = 0;
    let warmQueued = false;
    const WARM_AFTER_KEY_MS = 8000;
    function warmBlocks() {
        if ( warmQueued ) { return; }
        warmQueued = true;
        const run = ( ) => {
            warmQueued = false;
            if ( !isFullscreen() && !videoPlaying() ) { collect(); }
        };
        if ( typeof requestIdleCallback === 'function' ) { requestIdleCallback(run, { timeout: 1500 }); } else { setTimeout(run, 200); }
    }

    function onDomSettled() {
        settleTimer = null;
        const busy = videoPlaying();
        if ( !busy && (cacheStale || softDirty) && Date.now() - lastKeyAt < WARM_AFTER_KEY_MS ) { warmBlocks(); }
        if ( current !== null && (busy ? !current.isConnected : !isAlive(current)) ) {
            current = null;
            drawOverlay();
        }
        // Hộp thoại hiện lên giữa trình phát đang chọn (vd. "Tiếp tục xem / Xem lại từ đầu") → chọn nút của nó.
        const now = Date.now();
        if ( !busy && current !== null && isMediaBlock(current) && !isFullscreen() && now - lastDialogCheck >= DIALOG_CHECK_MS ) {
            lastDialogCheck = now;
            const btn = dialogOver(current);
            if ( btn !== null ) { select(btn); }
        }
        if ( location.href !== lastHref ) {
            lastHref = location.href;
            schedulePlayerPick();
            scheduleNextCheck();
            schedulePageMeta();
            scheduleAutoplay(); // trang SPA: tập mới hiện ra mà không tải lại
        }
    }

    // Trình phát thường nạp sau nội dung trang → thử lại vài lần (bỏ qua nếu người dùng đã chọn khối khác).
    const PLAYER_RETRY_MS = [ 0, 1200, 3000 ];
    function schedulePlayerPick() {
        for ( const ms of PLAYER_RETRY_MS ) { setTimeout(autoSelectPlayer, ms); }
    }

    /** Trang có trình phát lớn trên màn hình (trang xem phim) → chọn sẵn: OK là phát, OK × 2 toàn màn hình. */
    function autoSelectPlayer() {
        if ( isFullscreen() || (current !== null && isAlive(current)) ) { return; }
        const player = findPlayer();
        if ( player !== null ) { select(dialogOver(player) || player); }
    }

    /**
     * Nút của hộp thoại đè lên giữa trình phát (≥ 2 nút có chữ ở vùng giữa khung; thanh điều khiển ở mép
     * dưới không tính) → nút trang đã đặt focus sẵn, hoặc nút đầu tiên. Không có → null.
     */
    function dialogOver(player) {
        const pr = player.getBoundingClientRect();
        const x1 = pr.left + pr.width * 0.15, x2 = pr.right - pr.width * 0.15;
        const y1 = pr.top + pr.height * 0.15, y2 = pr.bottom - pr.height * 0.2;
        const buttons = [];
        // Chỉ xét nút thật (rẻ, không quét cursor:pointer toàn trang).
        for ( const el of document.querySelectorAll(DIALOG_BUTTONS) ) {
            if ( el === player || el.contains(player) || player.contains(el) ) { continue; }
            const r = el.getBoundingClientRect();
            const cx = r.left + r.width / 2, cy = r.top + r.height / 2;
            if ( cx < x1 || cx > x2 || cy < y1 || cy > y2 ) { continue; }
            if ( (el.innerText || '').trim().length < 2 || !isUsable(el, r) ) { continue; }
            buttons.push(el);
        }
        if ( buttons.length < 2 ) { return null; }
        const ae = document.activeElement;
        return buttons.find(b => ae !== null && (b === ae || b.contains(ae))) || firstVisible(buttons);
    }

    const area = r => r.width * r.height;

    function isUsable(el, r) {
        if ( r.width < 6 || r.height < 6 ) { return false; }
        const vw = innerWidth, vh = innerHeight;
        if ( r.right < -vw * 0.5 || r.left > vw * 1.5 ) { return false; }     // slide ẩn của carousel
        if ( el.tagName !== 'VIDEO' && el.tagName !== 'IFRAME' && area(r) > vw * vh * 0.6 ) { return false; } // khung bao trùm
        const cs = getComputedStyle(el);
        if ( cs.visibility === 'hidden' || cs.opacity === '0' ) { return false; }
        // Đang nằm trong màn hình: phải là phần tử trên cùng tại tâm của nó. Loại các slide ẩn
        // của carousel, lớp bị che, phần tử opacity 0 ở cha (thường kèm pointer-events:none).
        const cx = r.left + r.width / 2, cy = r.top + r.height / 2;
        if ( cx >= 0 && cx < vw && cy >= 0 && cy < vh ) {
            const hit = document.elementFromPoint(cx, cy);
            if ( hit === null ) { return false; }
            if ( hit !== el && !el.contains(hit) && !hit.contains(el) && !sameWidget(el, hit, r) ) { return false; }
        }
        return true;
    }

    /** Còn trên trang và còn kích thước (không kiểm tra bị che: dùng cho khối đang chọn). */
    function isAlive(el) {
        if ( !el.isConnected ) { return false; }
        const r = el.getBoundingClientRect();
        return r.width >= 6 && r.height >= 6;
    }

    /** Video/iframe bị lớp điều khiển của chính trình phát che (nút ▶ to giữa khung) vẫn chọn được. */
    function sameWidget(el, hit, r) {
        if ( el.tagName !== 'VIDEO' && el.tagName !== 'IFRAME' ) { return false; }
        for ( let p = el.parentElement; p !== null; p = p.parentElement ) {
            if ( area(p.getBoundingClientRect()) > area(r) * 1.6 ) { return false; }
            if ( p.contains(hit) ) { return true; }
        }
        return false;
    }

    /** Video/iframe lớn nhất đang nằm trong màn hình (đủ lớn để là trình phát chính). */
    function findPlayer() {
        const vw = innerWidth, vh = innerHeight;
        let best = null, bestArea = vw * vh * PLAYER_MIN_AREA;
        for ( const el of document.querySelectorAll('video, iframe') ) {
            const r = el.getBoundingClientRect();
            const w = Math.min(r.right, vw) - Math.max(r.left, 0);
            const h = Math.min(r.bottom, vh) - Math.max(r.top, 0);
            if ( w <= 0 || h <= 0 || w * h < bestArea ) { continue; }
            const cs = getComputedStyle(el);
            if ( cs.visibility === 'hidden' || cs.opacity === '0' ) { continue; }
            best = el;
            bestArea = w * h;
        }
        return best;
    }

    /** Phần tử tự đặt cursor:pointer (có nhớ kết quả). */
    function hasPointer(el) {
        let v = pointerMemo.get(el);
        if ( v === undefined ) {
            v = getComputedStyle(el).cursor === 'pointer';
            pointerMemo.set(el, v);
        }
        return v;
    }

    /** Buộc dựng lại danh sách khối ở lần bấm phím tới (vừa bấm vào trang: menu, hộp thoại có thể mở ra). */
    function invalidateBlocks() {
        cacheStale = true;
        cacheAt = 0;
    }

    function collect() {
        const now = performance.now();
        if ( cache !== null ) {
            const age = now - cacheAt;
            if ( !(cacheStale && age >= CACHE_MIN_MS) && !(softDirty && age >= CACHE_SOFT_MS) ) { return cache; }
        }
        // Đổi class / style có thể đổi cả con trỏ chuột; CSS nạp thêm cũng vậy → hỏi lại style.
        const sheets = document.styleSheets.length;
        if ( softDirty || sheets !== pointerSheets || now - pointerMemoAt > POINTER_MEMO_MS ) {
            pointerMemo = new WeakMap();
            pointerMemoAt = now;
            pointerSheets = sheets;
        }
        const set = new Set(document.querySelectorAll(SELECTOR));
        const extra = document.querySelectorAll(POINTER_TAGS);
        const n = Math.min(extra.length, MAX_POINTER_SCAN);
        for ( let i = 0; i < n; i++ ) {
            const el = extra[i];
            if ( set.has(el) || !hasPointer(el) ) { continue; }
            const p = el.parentElement;
            // cursor được kế thừa: chỉ lấy phần tử tự đặt pointer (gốc của vùng bấm được).
            if ( p !== null && hasPointer(p) ) { continue; }
            set.add(el);
        }
        // Bỏ phần tử con nằm trong một phần tử bấm được có kích thước tương đương (giữ lớp ngoài).
        const list = [];
        for ( const el of set ) {
            let covered = false;
            for ( let p = el.parentElement; p !== null; p = p.parentElement ) {
                if ( set.has(p) ) {
                    covered = area(p.getBoundingClientRect()) <= area(el.getBoundingClientRect()) * 3;
                    break;
                }
            }
            if ( !covered ) { list.push(el); }
        }
        cache = list;
        cacheAt = now;
        cacheStale = false;
        softDirty = false;
        return list;
    }

    function rangeGap(a1, a2, b1, b2) {
        if ( b2 < a1 ) { return a1 - b2; }
        if ( b1 > a2 ) { return b1 - a2; }
        return 0;
    }

    function score(a, b, dir) {
        const acx = (a.left + a.right) / 2, acy = (a.top + a.bottom) / 2;
        const bcx = (b.left + b.right) / 2, bcy = (b.top + b.bottom) / 2;
        let primary, secondary, offset;
        switch ( dir ) {
        case 'down':
            if ( bcy <= acy + 1 || b.bottom <= a.bottom ) { return Infinity; }
            primary = Math.max(0, b.top - a.bottom);
            secondary = rangeGap(a.left, a.right, b.left, b.right);
            offset = Math.abs(acx - bcx);
            break;
        case 'up':
            if ( bcy >= acy - 1 || b.top >= a.top ) { return Infinity; }
            primary = Math.max(0, a.top - b.bottom);
            secondary = rangeGap(a.left, a.right, b.left, b.right);
            offset = Math.abs(acx - bcx);
            break;
        case 'right':
            if ( bcx <= acx + 1 || b.right <= a.right ) { return Infinity; }
            primary = Math.max(0, b.left - a.right);
            secondary = rangeGap(a.top, a.bottom, b.top, b.bottom);
            offset = Math.abs(acy - bcy);
            break;
        default: // left
            if ( bcx >= acx - 1 || b.left >= a.left ) { return Infinity; }
            primary = Math.max(0, a.left - b.right);
            secondary = rangeGap(a.top, a.bottom, b.top, b.bottom);
            offset = Math.abs(acy - bcy);
        }
        const weight = dir === 'left' || dir === 'right' ? 3 : 2;
        return primary + weight * secondary + 0.05 * offset;
    }

    /** Khối bấm được trong màn hình gần [rect] nhất (tâm tới tâm). */
    function nearestTo(list, rect) {
        const tx = rect.left + rect.width / 2, ty = rect.top + rect.height / 2;
        let best = null, bestDist = Infinity;
        for ( const el of list ) {
            const r = el.getBoundingClientRect();
            if ( r.bottom < 0 || r.top > innerHeight || !isUsable(el, r) ) { continue; }
            const dx = r.left + r.width / 2 - tx, dy = r.top + r.height / 2 - ty;
            const dist = dx * dx + dy * dy;
            if ( dist < bestDist ) { bestDist = dist; best = el; }
        }
        return best;
    }

    /** Chọn lại khi chưa có / mất khối: trình phát → khối gần chỗ cũ → khối đầu tiên. */
    function startBlock(list) {
        return findPlayer() || (lastRect !== null ? nearestTo(list, lastRect) : null) || firstVisible(list);
    }

    function firstVisible(list) {
        let best = null, bestKey = Infinity;
        for ( const el of list ) {
            const r = el.getBoundingClientRect();
            if ( !isUsable(el, r) || r.bottom < 0 || r.top > innerHeight ) { continue; }
            const key = Math.max(0, r.top) * 4 + Math.max(0, r.left);
            if ( key < bestKey ) { bestKey = key; best = el; }
        }
        return best;
    }

    function scrollPage(dir) {
        const dy = dir === 'down' ? innerHeight * 0.6 : dir === 'up' ? -innerHeight * 0.6 : 0;
        const dx = dir === 'right' ? innerWidth * 0.6 : dir === 'left' ? -innerWidth * 0.6 : 0;
        window.scrollBy({ top: dy, left: dx, behavior: 'smooth' });
    }

    function move(dir) {
        const list = collect();
        if ( current !== null && !isAlive(current) ) { current = null; }
        if ( current === null ) {
            const first = startBlock(list);
            if ( first !== null ) { select(first); } else { scrollPage(dir); }
            return;
        }
        const cur = current.getBoundingClientRect();
        // Chấm điểm bằng vị trí trước (rẻ), rồi mới kiểm tra "có bấm được không" (hỏi style + dò phần tử trên cùng —
        // đắt) lần lượt từ ứng viên tốt nhất. Trước đây kiểm tra hết mọi khối của trang ở mỗi lần bấm phím.
        const cands = [];
        for ( const el of list ) {
            if ( el === current ) { continue; }
            const r = el.getBoundingClientRect();
            if ( r.width < 6 || r.height < 6 ) { continue; }
            const s = score(cur, r, dir);
            if ( s === Infinity ) { continue; }
            cands.push({ el, r, s });
        }
        cands.sort((a, b) => a.s - b.s);
        let best = null, bestRect = null;
        for ( const c of cands ) {
            if ( c.el.contains(current) || current.contains(c.el) || !isUsable(c.el, c.r) ) { continue; }
            best = c.el;
            bestRect = c.r;
            break;
        }
        if ( best === null ) { scrollPage(dir); return; }
        // Phần tử kế tiếp quá xa (vd. đoạn văn dài) → cuộn để đọc thay vì nhảy cóc.
        const vertical = dir === 'up' || dir === 'down';
        const gap = vertical
            ? (dir === 'down' ? bestRect.top - cur.bottom : cur.top - bestRect.bottom)
            : (dir === 'right' ? bestRect.left - cur.right : cur.left - bestRect.right);
        if ( vertical && gap > innerHeight * 0.85 ) { scrollPage(dir); return; }
        select(best);
    }

    function select(el) {
        if ( current !== el ) {
            tellFrame(current, 'hide');
            tellFrame(el, 'show');
        }
        current = el;
        const r = el.getBoundingClientRect();
        lastRect = r;
        if ( r.top < 70 || r.bottom > innerHeight - 70 || r.left < 0 || r.right > innerWidth ) {
            el.scrollIntoView({ block: 'center', inline: 'nearest', behavior: 'smooth' });
        }
        showOverlay();
    }

    /** Báo iframe trình phát (có hộp thoại) rằng nó đang / thôi được chọn. */
    function tellFrame(el, what) {
        if ( el === null || el.tagName !== 'IFRAME' || el.contentWindow === null ) { return; }
        if ( !dialogFrames.has(el.contentWindow) ) { return; }
        try { el.contentWindow.postMessage({ [DIALOG_KEY_TAG]: what }, '*'); } catch { }
    }

    const RING_TRANSITION = 'transform .11s ease-out,width .11s ease-out,height .11s ease-out,opacity .4s ease';
    function ensureOverlay() {
        if ( overlay !== null && overlay.isConnected ) { return overlay; }
        overlay = document.createElement('div');
        overlay.setAttribute('aria-hidden', 'true');
        // Dời viền bằng transform (GPU tự ghép, không bắt trang tính lại bố cục ở từng khung hình).
        overlay.style.cssText = [
            'position:fixed', 'left:0', 'top:0', 'z-index:2147483647', 'pointer-events:none', 'box-sizing:border-box',
            'border:3px solid #fff', 'border-radius:12px',
            'box-shadow:0 0 0 3px #e50914,0 0 0 5px rgba(0,0,0,.45),0 0 24px 6px rgba(229,9,20,.55)',
            'will-change:transform', `transition:${RING_TRANSITION}`,
            'display:none',
        ].join(';');
        hint = document.createElement('div');
        hint.textContent = 'OK: phát / dừng  ·  OK × 2: toàn màn hình  ·  Giữ OK: tốc độ, chất lượng';
        hint.style.cssText = [
            'position:absolute', 'right:8px', 'bottom:8px', 'padding:6px 12px', 'border-radius:8px',
            'background:rgba(0,0,0,.78)', 'color:#fff', 'font:600 16px/1.3 system-ui,Roboto,sans-serif',
            'display:none',
        ].join(';');
        overlay.appendChild(hint);
        (document.body || document.documentElement).appendChild(overlay);
        return overlay;
    }

    function drawOverlay() {
        if ( current === null || !current.isConnected || isFullscreen() ) {
            if ( overlay !== null ) { overlay.style.display = 'none'; }
            return;
        }
        const r = current.getBoundingClientRect();
        if ( r.width > 0 ) { lastRect = r; }
        const o = ensureOverlay();
        const pad = 5;
        const wasHidden = o.style.display === 'none';
        // Vừa hiện lại: đặt thẳng vào chỗ mới (không trượt từ vị trí cũ ở trang trước).
        if ( wasHidden ) { o.style.transition = 'none'; }
        o.style.transform = `translate3d(${Math.round(r.left - pad)}px,${Math.round(r.top - pad)}px,0)`;
        o.style.width = `${Math.round(r.width + pad * 2)}px`;
        o.style.height = `${Math.round(r.height + pad * 2)}px`;
        o.style.display = 'block';
        if ( wasHidden ) { requestAnimationFrame(( ) => { if ( overlay !== null ) { overlay.style.transition = RING_TRANSITION; } }); }
    }

    /** Hiện viền (và gợi ý nếu là khối video); khối video thì tự mờ đi sau vài giây để không che phim. */
    function showOverlay() {
        drawOverlay();
        if ( overlay === null ) { return; }
        overlay.style.opacity = '1';
        const media = isMediaBlock(current);
        hint.style.display = media ? 'block' : 'none';
        clearTimeout(fadeTimer);
        if ( media ) {
            fadeTimer = setTimeout(( ) => { if ( overlay !== null ) { overlay.style.opacity = '0'; } }, MEDIA_HINT_HIDE_MS);
        }
    }

    function notifyApp(msg) {
        if ( typeof browser === 'undefined' || !browser.runtime ) {
            // Trang chủ của app (resource://, nạp content.js như script thường, không có API extension):
            // giữ OK trên một ô → báo app qua lệnh phim275://context (app chặn điều hướng, hiện menu của ô).
            if ( location.protocol === 'resource:' && isObj(msg) && msg.type === 'context' ) {
                location.href = 'phim275://context?href=' + encodeURIComponent(msg.href || '') +
                    '&text=' + encodeURIComponent(msg.text || '') + '&media=' + (msg.media ? '1' : '0');
            }
            return;
        }
        browser.runtime.sendMessage(msg).catch(( ) => {});
    }

    // ── Toàn màn hình ───────────────────────────────────────────────────────
    function enterFullscreen(el) {
        const target = el.tagName === 'VIDEO' || el.tagName === 'IFRAME'
            ? el
            : (el.querySelector('iframe') || el.querySelector('video') || el);
        let result = null;
        try {
            result = target.requestFullscreen ? target.requestFullscreen() : null;
        } catch {
            result = null;
        }
        if ( result !== null && typeof result.then === 'function' ) {
            result.catch(( ) => setPseudoFullscreen(target, true));
        } else if ( !document.fullscreenElement ) {
            setPseudoFullscreen(target, true);
        }
    }

    /** Phóng to bằng CSS khi trình phát không cho dùng Fullscreen API. */
    function setPseudoFullscreen(el, on) {
        if ( on && pseudoFull === null ) {
            pseudoFull = { el, style: el.getAttribute('style') };
            el.style.cssText += ';position:fixed!important;left:0!important;top:0!important;' +
                'width:100vw!important;height:100vh!important;max-width:none!important;max-height:none!important;' +
                'margin:0!important;z-index:2147483646!important;background:#000!important;border:0!important;';
            notifyApp({ type: 'pseudoFullscreen', on: true });
        } else if ( !on && pseudoFull !== null ) {
            const { el: target, style } = pseudoFull;
            if ( style === null ) { target.removeAttribute('style'); } else { target.setAttribute('style', style); }
            pseudoFull = null;
            notifyApp({ type: 'pseudoFullscreen', on: false });
        }
        queueRedraw();
    }

    addEventListener('fullscreenchange', ( ) => {
        if ( document.fullscreenElement === null ) { showOverlay(); } else { drawOverlay(); }
    });

    let redrawQueued = false;
    function queueRedraw() {
        if ( redrawQueued ) { return; }
        redrawQueued = true;
        requestAnimationFrame(( ) => { redrawQueued = false; drawOverlay(); });
    }
    addEventListener('scroll', queueRedraw, { capture: true, passive: true });
    addEventListener('resize', queueRedraw, { passive: true });

    function activate() {
        const el = current;
        if ( el === null || !isAlive(el) ) { return; }
        invalidateBlocks();
        const r = el.getBoundingClientRect();
        const vv = window.visualViewport;
        const vx = vv ? vv.offsetLeft : 0, vy = vv ? vv.offsetTop : 0;
        const vw = vv ? vv.width : innerWidth, vh = vv ? vv.height : innerHeight;
        const fx = (r.left + r.width / 2 - vx) / vw;
        const fy = (r.top + r.height / 2 - vy) / vh;
        const canTap = typeof browser !== 'undefined' && browser.runtime && fx >= 0 && fx <= 1 && fy >= 0 && fy <= 1;
        if ( !canTap ) { el.click(); return; }
        browser.runtime.sendMessage({ type: 'tap', fx, fy }).then(ok => {
            if ( ok !== true ) { el.click(); }
        }, ( ) => el.click());
        // Chạm vào iframe (trình phát) làm focus chui vào trong iframe → lấy lại focus cho trang chính.
        if ( isMediaBlock(el) ) { setTimeout(reclaimFocus, 400); }
    }

    function reclaimFocus() {
        const ae = document.activeElement;
        if ( ae !== null && ae.tagName === 'IFRAME' ) {
            ae.blur();
            window.focus();
        }
    }

    function isEditing(el) {
        if ( el === null ) { return false; }
        if ( el.isContentEditable || el.tagName === 'TEXTAREA' || el.tagName === 'SELECT' ) { return true; }
        return el.tagName === 'INPUT' && !NON_TEXT_INPUT.test(el.type);
    }

    /** Giữ OK (app gửi phím F9): báo cho app liên kết của khối đang chọn để mở menu. */
    function requestBlockMenu() {
        if ( current === null || !current.isConnected ) { return false; }
        const link = current.closest('a[href]') || current.querySelector('a[href]');
        const img = current.querySelector('img[alt]');
        // Ưu tiên tên thật (title, aria-label, alt ảnh), rồi tới dòng chữ dài nhất (thường là tên phim, không phải nhãn "Song ngữ").
        const longestLine = (current.innerText || '').split('\n').map(s => s.trim())
            .reduce((a, b) => (b.length > a.length ? b : a), '');
        const text = (
            (link && link.title) || current.getAttribute('aria-label') || current.title ||
            (img && img.alt) || longestLine
        ).trim().slice(0, 80);
        notifyApp({ type: 'context', href: link ? link.href : null, text, media: isMediaBlock(current) });
        return true;
    }

    /** Xử lý một phím; trả về true nếu đã dùng phím (để chặn hành vi mặc định của trang). */
    function handleKey(key) {
        if ( key === 'F9' ) { return requestBlockMenu(); }
        if ( key === NEXT_KEY ) { goNextEpisode(false); return true; }
        // F8: app (trình phát mượt vừa hết tập) mở tập kế — tập mới tự phát + toàn màn hình để mở lại trình phát mượt.
        if ( key === 'F8' ) { goNextEpisode(true); return true; }
        if ( key === 'F11' || key === 'F12' ) { // trang vừa được tải lại sau khi bị đóng giữa phim
            autoplay = { t: Date.now(), fs: key === 'F12' };
            scheduleAutoplay();
            return true;
        }
        // App gửi Escape khi bấm Back lúc đang phóng to bằng CSS.
        if ( key === 'Escape' ) {
            if ( pseudoFull === null ) { return false; }
            setPseudoFullscreen(null, false);
            return true;
        }
        // Đang toàn màn hình: không di chuyển viền (app xử lý tua / dừng / thoát).
        if ( isFullscreen() ) { return false; }
        // Trình phát (iframe) đang chọn có hộp thoại bên trong → phím chọn nút của hộp thoại.
        if ( (DIRS[key] !== undefined || key === 'Enter') && current !== null && current.tagName === 'IFRAME' &&
             current.isConnected && current.contentWindow !== null && dialogFrames.has(current.contentWindow) ) {
            if ( pendingActivate !== null ) { clearTimeout(pendingActivate); pendingActivate = null; }
            current.contentWindow.postMessage({ [DIALOG_KEY_TAG]: key }, '*');
            return true;
        }
        const ae = document.activeElement;
        const editing = isEditing(ae);
        const dir = DIRS[key];
        if ( dir !== undefined ) {
            lastKeyAt = Date.now();
            // Đang gõ chữ: ◀ ▶ di chuyển con trỏ chữ; ▲ ▼ rời khỏi ô (trừ ô nhiều dòng).
            if ( editing && (dir === 'left' || dir === 'right' || ae.tagName === 'TEXTAREA' || ae.isContentEditable) ) { return false; }
            if ( editing ) { ae.blur(); }
            move(dir);
            return true;
        }
        if ( key !== 'Enter' || editing ) { return false; }
        if ( current !== null && !isAlive(current) ) { current = null; }
        if ( current === null ) {
            // Chưa chọn khối (hoặc khối cũ đã bị gỡ khi trang đổi nội dung): chọn khối trước, không bấm mù.
            const start = startBlock(collect());
            if ( start === null ) { return false; }
            select(start);
            return true;
        }
        if ( !isMediaBlock(current) ) { activate(); return true; }
        // Hộp thoại đang đè lên trình phát: chọn nút của hộp thoại trước (bấm OK lần nữa để chọn).
        const dialogBtn = isFullscreen() ? null : dialogOver(current);
        if ( dialogBtn !== null ) { select(dialogBtn); return true; }
        // Khối video: OK 1 lần = phát/dừng (chờ chút xem có lần 2), OK 2 lần = toàn màn hình.
        if ( pendingActivate !== null ) {
            clearTimeout(pendingActivate);
            pendingActivate = null;
            enterFullscreen(current);
        } else {
            showOverlay();
            pendingActivate = setTimeout(( ) => { pendingActivate = null; activate(); }, DOUBLE_PRESS_MS);
        }
        return true;
    }

    // ── Tập tiếp theo ───────────────────────────────────────────────────────
    // Trang xem phim: tìm liên kết / nút sang tập kế (danh sách tập hoặc nút "Tập tiếp") rồi báo app.
    // Cuối phim app hiện thẻ "Tập tiếp theo"; bấm OK (hoặc hết giờ đếm ngược) → app gửi F10 → mở tập đó.
    const NEXT_KEY = 'F10';
    const NEXT_CHECK_MS = [ 600, 2500, 6000 ];
    const fold = s => (s || '').normalize('NFD').replace(/[\u0300-\u036f]/g, '').replace(/[đĐ]/g, 'd')
        .toLowerCase().replace(/\s+/g, ' ').trim();
    // "Tập 5", "Tap 05 - END", "Ep 5", "E05", "5", "05 Vietsub"…
    const EP_LABEL = /^(?:tap|ep|episode|e)?\s*\.?\s*0*(\d{1,4})(?:\s*[-:|]?\s*(?:end|full|hd|fhd|vietsub|thuyet minh|long tieng|tm|lt|vs|raw|sd|cam))*$/;
    // "Tập tiếp theo", "Xem tập sau", "Next episode" ("Next" trơn thường là nút của băng chuyền ảnh).
    const NEXT_TEXT = /^(?:xem )?(?:tap (?:tiep(?: theo)?|sau|ke(?: tiep)?)|next (?:episode|ep))(?:\W|$)/;
    const NEXT_ATTR = /next[-_ ]?(?:ep|episode|tap)|(?:ep|episode)[-_ ]?next|tap[-_ ]?(?:tiep|sau)/i;
    const ACTIVE_MARK = /(?:^|[\s_-])(?:active|current|selected|playing|now|on-?air|watching)(?:$|[\s_-])/i;
    const URL_EP = /(?:tap|ep|episode)[-_=]?0*(\d{1,4})(?!\d)/gi;
    const CLICKABLE = 'a[href], button, [role=button]';
    let nextSent = '';
    let nextLabel = null;
    let leaving = false;
    addEventListener('beforeunload', ( ) => { leaving = true; });
    addEventListener('pageshow', ( ) => { leaving = false; });

    const pageKey = u => u.split('#')[0].replace(/\/+$/, '');
    const classOf = el => (typeof el.className === 'string' ? el.className : el.getAttribute('class') || '');
    const isDisabled = el => el.hasAttribute('disabled') || el.getAttribute('aria-disabled') === 'true' ||
        /(?:^|\s)disabled(?:\s|$)/.test(classOf(el));

    function sameSite(a) {
        try {
            const u = new URL(a.href, location.href);
            const base = h => h.split('.').slice(-2).join('.');
            return /^https?:$/.test(u.protocol) && base(u.hostname) === base(location.hostname);
        } catch {
            return false;
        }
    }

    /** Ô tập đang xem được trang đánh dấu (class active/current…, aria-current). */
    function isActiveEp(el) {
        const cur = el.getAttribute('aria-current');
        if ( (cur !== null && cur !== 'false') || el.getAttribute('aria-selected') === 'true' ) { return true; }
        if ( ACTIVE_MARK.test(classOf(el)) ) { return true; }
        const p = el.parentElement;
        return p !== null && p.children.length === 1 && ACTIVE_MARK.test(classOf(p));
    }

    /** Khung chứa danh sách tập (bỏ qua lớp bọc riêng từng ô, vd. ul > li > a → ul). */
    function groupOf(el) {
        let box = el.parentElement;
        if ( box !== null && box.children.length === 1 && box.parentElement !== null ) { box = box.parentElement; }
        return box;
    }

    function episodeItems() {
        const out = [];
        for ( const el of document.querySelectorAll(CLICKABLE) ) {
            const raw = el.textContent;
            if ( raw.length > 40 ) { continue; }
            const m = EP_LABEL.exec(fold(raw) || fold(el.title));
            if ( m === null || (el.tagName === 'A' && !sameSite(el)) ) { continue; }
            out.push({ el, n: parseInt(m[1], 10) });
        }
        return out;
    }

    /** Ô "tập n + 1" trong cùng danh sách với tập n. */
    function nextIn(items, n, group) {
        const list = group === null ? items : items.filter(e => groupOf(e.el) === group);
        if ( list.length < 2 ) { return null; }
        const hit = list.find(e => e.n === n + 1 && !isDisabled(e.el));
        return hit ? { el: hit.el, label: `Tập ${n + 1}` } : null;
    }

    /** Số tập trong địa chỉ (…/tap-5, ?ep=5), hoặc null. */
    function urlEpisode(href = location.href) {
        let path;
        try { const u = new URL(href, location.href); path = u.pathname + u.search; } catch { return null; }
        try { path = decodeURIComponent(path); } catch { }
        let n = null;
        for ( const m of path.matchAll(URL_EP) ) { n = parseInt(m[1], 10); }
        return n;
    }

    /** Ô của tập đang xem trong danh sách tập (ô trỏ tới đúng trang này, hoặc ô được trang đánh dấu). */
    function currentEpisodeItem(items, here) {
        return items.find(e => e.el.tagName === 'A' && pageKey(e.el.href) === here) || items.find(e => isActiveEp(e.el));
    }

    /** Số tập đang xem (0 = không rõ / phim lẻ): theo địa chỉ trang, rồi tới danh sách tập. */
    function currentEpisode() {
        const n = urlEpisode();
        if ( n !== null ) { return n; }
        if ( findPlayer() === null ) { return 0; } // không phải trang xem phim: ô "2" đang chọn có thể là số trang
        const cur = currentEpisodeItem(episodeItems(), pageKey(location.href));
        return cur !== undefined ? cur.n : 0;
    }

    // ── Thông tin trang cho trang chủ của app (ảnh bìa, tên phim, số tập) ──
    // App dùng để dựng hàng "Xem tiếp" / "Phim đã lưu" có ảnh như ứng dụng xem phim, không phải danh sách link.
    const META_CHECK_MS = [ 900, 4000 ];
    let metaSent = '';
    function reportPageMeta() {
        if ( !/^https?:$/.test(location.protocol) ) { return; }
        const attr = (sel, name) => {
            const el = document.querySelector(sel);
            return el !== null ? (el.getAttribute(name) || '').trim() : '';
        };
        const abs = u => {
            if ( u === '' ) { return ''; }
            try { const x = new URL(u, location.href); return /^https?:$/.test(x.protocol) ? x.href : ''; } catch { return ''; }
        };
        let image = abs(attr('meta[property="og:image"]', 'content') || attr('meta[name="og:image"]', 'content') ||
            attr('meta[name="twitter:image"]', 'content') || attr('meta[property="twitter:image"]', 'content') ||
            attr('link[rel="image_src"]', 'href'));
        if ( image === '' ) { image = abs(attr('video[poster]', 'poster')); }
        if ( image.length > 600 ) { image = ''; }
        const title = (attr('meta[property="og:title"]', 'content') || document.title || '').slice(0, 200);
        let ep = 0;
        try { ep = currentEpisode(); } catch { }
        const key = `${location.href}|${image}|${title}|${ep}`;
        if ( key === metaSent ) { return; }
        metaSent = key;
        notifyApp({ type: 'pageMeta', top: location.href, image, title, ep });
    }
    function schedulePageMeta() {
        for ( const ms of META_CHECK_MS ) { setTimeout(reportPageMeta, ms); }
    }

    /** { el, label } của tập kế tiếp, hoặc null. */
    function findNextEpisode() {
        const here = pageKey(location.href);
        const items = episodeItems();
        // 1) Danh sách tập, biết chắc tập đang xem (ô trỏ tới đúng trang này, hoặc ô được đánh dấu).
        const cur = currentEpisodeItem(items, here);
        if ( cur !== undefined ) {
            const next = nextIn(items, cur.n, groupOf(cur.el));
            if ( next !== null ) { return next; }
        }
        // 2) Nút "Tập tiếp / Tập sau / Next episode" do trang làm sẵn.
        for ( const el of document.querySelectorAll(CLICKABLE) ) {
            if ( isDisabled(el) ) { continue; }
            const raw = el.textContent;
            const text = fold(raw.length <= 60 ? raw : '') || fold(el.getAttribute('aria-label')) || fold(el.title);
            if ( !NEXT_TEXT.test(text) && !NEXT_ATTR.test(`${classOf(el)} ${el.id}`) ) { continue; }
            if ( el.tagName === 'A' && (!sameSite(el) || pageKey(el.href) === here) ) { continue; }
            const m = /\d{1,4}/.exec(text);
            const n = m !== null ? parseInt(m[0], 10) : (el.tagName === 'A' ? urlEpisode(el.href) : null);
            return { el, label: n !== null ? `Tập ${n}` : 'Tập tiếp theo' };
        }
        // 3) Số tập trong địa chỉ trang (…/tap-5, ?ep=5).
        const n = urlEpisode();
        if ( n !== null ) {
            const at = items.find(e => e.n === n);
            return nextIn(items, n, at !== undefined ? groupOf(at.el) : null);
        }
        return null;
    }

    function reportNextEpisode() {
        // Không cần chờ trình phát: thẻ chỉ hiện khi trang báo vị trí của một video dài (≥ 2 phút).
        const found = findNextEpisode();
        const label = found !== null ? found.label : null;
        const key = `${pageKey(location.href)}|${label}`;
        // Không có tập sau: chỉ báo khi trước đó đã báo có (app tự xóa khi đổi trang).
        if ( key === nextSent || (label === null && nextLabel === null) ) { return; }
        nextSent = key;
        nextLabel = label;
        // Link tập kế (nếu là thẻ <a>): app mở thẳng được kể cả khi đã giải phóng trang lúc xem bằng trình phát mượt.
        const href = found !== null && found.el.tagName === 'A' && /^https?:/.test(found.el.href) ? found.el.href : null;
        notifyApp({ type: 'nextEp', label, href, top: location.href });
    }

    function scheduleNextCheck() {
        nextLabel = null;
        for ( const ms of NEXT_CHECK_MS ) { setTimeout(reportNextEpisode, ms); }
    }
    // Trình phát nạp muộn (sau khi bấm "Xem phim") → kiểm tra lại khi video bắt đầu phát.
    addEventListener('playing', ( ) => { if ( nextLabel === null ) { reportNextEpisode(); } setTimeout(reportPageMeta, 300); }, true);

    function goNextEpisode(forceFullscreen) {
        const found = findNextEpisode();
        if ( found === null ) {
            nextSent = '';
            notifyApp({ type: 'nextEp', label: null, top: location.href });
            return;
        }
        // Tập mới tự phát; đang toàn màn hình thì tập mới cũng toàn màn hình.
        autoplay = { t: Date.now(), fs: forceFullscreen === true || isFullscreen() };
        try { sessionStorage.setItem(AUTOPLAY_KEY, JSON.stringify(autoplay)); } catch { }
        if ( pseudoFull !== null ) { setPseudoFullscreen(null, false); }
        const el = found.el;
        const before = location.href;
        el.click(); // trang SPA (Next.js…) tự chuyển tập không cần tải lại
        if ( el.tagName === 'A' && /^https?:/.test(el.href) ) {
            const href = el.href;
            // Trang chặn click giả lập (không đi đâu) → mở thẳng địa chỉ.
            setTimeout(( ) => { if ( !leaving && location.href === before ) { location.assign(href); } }, 1500);
        }
    }

    // ── Xem liền mạch ───────────────────────────────────────────────────────
    // Tập mở bằng "Tập tiếp theo": chờ trình phát xuất hiện; nếu trang chưa tự phát thì chạm thật vào trình phát
    // MỘT lần (chạm lần nữa có thể thành tạm dừng); khi phim chạy mà tập trước đang toàn màn hình → phóng to.
    const AUTOPLAY_KEY = 'phim275-autoplay';
    const AUTOPLAY_WINDOW_MS = 45000;   // box 1GB tải trang chậm
    const AUTOPLAY_TRY_MS = [ 1500, 3000, 4500, 6000, 8000, 10000, 13000, 16000, 20000, 25000, 31000, 38000 ];
    const AUTOPLAY_SETTLE_MS = 1500;    // trình phát trong iframe vừa tải xong: chờ nó dựng nút ▶ rồi mới chạm
    const AUTOPLAY_RETAP_MS = 4000;
    const AUTOPLAY_RECHECK_MS = [ 500, 1000 ];
    let autoplay = null;                // { t, fs, taps, lastTap }
    try {
        const raw = sessionStorage.getItem(AUTOPLAY_KEY);
        if ( raw !== null ) {
            sessionStorage.removeItem(AUTOPLAY_KEY);
            const a = JSON.parse(raw);
            if ( isObj(a) && Date.now() - a.t < AUTOPLAY_WINDOW_MS ) { autoplay = a; }
        }
    } catch { }

    function scheduleAutoplay() {
        if ( autoplay === null ) { return; }
        for ( const ms of AUTOPLAY_TRY_MS ) { setTimeout(tryAutoplay, ms); }
    }

    /**
     * Trạng thái trình phát: { answered, playing, video, ready, age }. Iframe khác tên miền: hỏi qua postMessage
     * (chưa trả lời = trang trong iframe chưa tải xong). `playing` = video không ở trạng thái dừng — đúng cả lúc
     * đang tải sau lệnh phát, nên chạm thêm khi playing = false không thể biến thành bấm dừng.
     */
    function playerState(player) {
        if ( player.tagName === 'VIDEO' ) {
            return Promise.resolve({ answered: true, playing: !player.paused && !player.ended, video: true, ready: true, age: 1e9 });
        }
        const none = { answered: false, playing: false, video: false, ready: false, age: 0 };
        const win = player.contentWindow;
        if ( win === null ) { return Promise.resolve(none); }
        return new Promise(resolve => {
            const done = st => { removeEventListener('message', onReply); clearTimeout(timer); resolve(st); };
            const onReply = ev => {
                const st = isObj(ev.data) ? ev.data[PLAY_STATE_TAG] : null;
                if ( ev.source !== win || !isObj(st) ) { return; }
                done({ answered: true, playing: st.playing === true, video: st.video === true, ready: st.ready === true, age: Number(st.age) || 0 });
            };
            const timer = setTimeout(( ) => done(none), 400);
            addEventListener('message', onReply);
            try { win.postMessage({ [PLAY_ASK_TAG]: true }, '*'); } catch { done(none); }
        });
    }

    /**
     * Trang vừa nạp mới thường chưa có trình phát, chỉ có ảnh bìa + nút ▶ to giữa khung 16:9 (vd. Cobephim):
     * khung lớn nhất có tỉ lệ ~16:9 nằm ở nửa trên trang → chạm vào giữa nó như người xem bấm ▶.
     */
    function findPosterBox() {
        const vw = innerWidth, vh = innerHeight;
        let best = null, bestArea = 0;
        for ( const el of document.querySelectorAll('div, section, figure, a, button') ) {
            const r = el.getBoundingClientRect();
            if ( r.width < vw * 0.5 || r.height < 120 || r.top > vh * 0.6 || r.bottom < 0 ) { continue; }
            const ratio = r.width / r.height;
            if ( ratio < 1.4 || ratio > 2.4 ) { continue; }
            const area = r.width * r.height;
            if ( area < bestArea ) { continue; }
            const cs = getComputedStyle(el);
            if ( cs.visibility === 'hidden' || cs.display === 'none' || cs.opacity === '0' ) { continue; }
            // Cùng kích thước với khung cha → giữ khung trong cùng (gần nút ▶ hơn).
            if ( area === bestArea && best !== null && !best.contains(el) ) { continue; }
            best = el;
            bestArea = area;
        }
        return best;
    }

    function tryAutoplay() {
        if ( autoplay === null ) { return; }
        if ( Date.now() - autoplay.t > AUTOPLAY_WINDOW_MS ) { autoplay = null; return; }
        const player = findPlayer();
        if ( player === null ) {
            // Chưa có trình phát: chạm ảnh bìa (nút ▶) một lần để trang dựng trình phát.
            if ( autoplay.posterTapped || document.readyState !== 'complete' ) { return; }
            const poster = findPosterBox();
            if ( poster === null ) { return; }
            autoplay.posterTapped = true;
            autoplay.lastTap = Date.now();
            select(poster);
            activate();
            return;
        }
        playerState(player).then(st => {
            if ( autoplay === null ) { return; }
            if ( st.playing ) {
                const fs = autoplay.fs;
                autoplay = null;
                if ( fs && !isFullscreen() ) { setPseudoFullscreen(player, true); }
                return;
            }
            // Trình phát chưa sẵn sàng (iframe chưa tải xong / chưa kịp dựng nút ▶) → chờ lần sau.
            if ( !st.answered || !st.ready || (!st.video && st.age < AUTOPLAY_SETTLE_MS) ) { return; }
            const taps = autoplay.taps || 0;
            if ( taps >= 2 || Date.now() - (autoplay.lastTap || 0) < AUTOPLAY_RETAP_MS ) { return; }
            autoplay.taps = taps + 1;
            autoplay.lastTap = Date.now();
            select(player);
            activate(); // chạm thật (cử chỉ người dùng) → trình phát chịu phát cả khi có tiếng
            // Phim thường chạy ngay sau cú chạm: xem lại sớm để vào toàn màn hình liền, khỏi chờ tới nhịp thử kế
            // (cách nhau 1,5 giây trở lên). Chưa chạy thì lần xem lại không làm gì — không chạm thêm trong 4 giây.
            for ( const ms of AUTOPLAY_RECHECK_MS ) { setTimeout(tryAutoplay, ms); }
        });
    }

    // ── Nguồn phát / bản dịch / chất lượng ──────────────────────────────────
    // Nút chọn server, bản dịch hay chất lượng ngay trên trang (ngoài trình phát): "Server 1", "#2", "Vietsub",
    // "Thuyết minh", "Phụ đề #1", "1080", "4K-"… → app đưa vào bảng Tùy chọn video và mục Chất lượng của trình phát mượt.
    // Nút chất lượng (q): mỗi nút là một luồng riêng, thường nằm dưới trình phát nên phải kéo xuống mới chọn được
    // (vd. YanHH3D: 1080 / 1080- / HD / 4K / 4K-; dấu "-" là máy chủ phụ của cùng chất lượng).
    const SOURCE_TEXT = /^(?:server|sever|sv|nguon|link|backup|du phong|vip)\b|^#\d{1,2}$|vietsub|thuyet minh|long tieng|song ngu|phu de/;
    const QUALITY_TEXT = /^(?:4k|2k|uhd|fhd|full hd|hd|sd|(?:2160|1440|1080|720|480|360)p?)[-+]?$/;
    const MAX_SOURCES = 12;
    const MAX_CANDIDATES = 60;      // trang dán nhãn "Vietsub" khắp nơi: dừng quét sớm
    const samePage =href => href.split('#')[0] === location.href.split('#')[0];

    function sourceButtons() {
        const out = [];
        const seen = new Set();
        for ( const el of document.querySelectorAll('a, button, [role=button], [role=tab], li, span, div') ) {
            const raw = el.textContent;
            if ( raw.length > 40 ) { continue; }
            const text = fold(raw);
            const q = QUALITY_TEXT.test(text);
            if ( text.length < 2 || text.length > 30 || (!q && !SOURCE_TEXT.test(text)) || /^(?:tap|ep|episode)\b/.test(text) ) { continue; }
            // Lớp bọc ngoài cùng chữ y hệt → để lớp ngoài đại diện (thường là nút thật).
            const parent = el.parentElement;
            if ( parent !== null && parent.textContent.length <= 40 && fold(parent.textContent) === text ) { continue; }
            // Nhãn dán trên ảnh bìa phim khác ("Vietsub", "4K" trong thẻ <a> trỏ trang khác) → không phải nút nguồn.
            const link = el.closest('a[href]');
            if ( link !== null && link !== el && fold(link.textContent) !== text ) { continue; }
            // Nhãn chất lượng mà bấm vào là sang trang khác (nhãn "HD" phủ kín ảnh bìa) → không phải nút đổi chất lượng.
            if ( q && link !== null && /^https?:/.test(link.href) && !samePage(link.href) ) { continue; }
            const r = el.getBoundingClientRect();
            if ( r.width < 8 || r.height < 8 ) { continue; }
            // Nút thật: chính nó, hoặc liên kết / nút bên trong (vd. <li class="active"><a>Vietsub</a></li>).
            const BTN = 'a[href], button, [role=button], [role=tab], [onclick]';
            // Khung bọc nhiều nút đứng liền nhau (chữ dính lại thành "Thuyết MinhVietsub") không phải là một nút.
            if ( !el.matches(BTN) && el.querySelectorAll(BTN).length > 1 ) { continue; }
            const target = el.matches(BTN) || getComputedStyle(el).cursor === 'pointer' ? el : el.querySelector(BTN);
            if ( target === null ) { continue; }
            const label = raw.replace(/\s+/g, ' ').trim();
            const key = `${label}|${r.top >> 3}`;
            if ( seen.has(key) ) { continue; }
            seen.add(key);
            out.push({ el: target, label, active: isActiveEp(el) || (target !== el && isActiveEp(target)), q, box: groupOf(el) });
            if ( out.length >= MAX_CANDIDATES ) { break; }
        }
        // Nút chất lượng thật đứng thành một cụm, mỗi nút một nhãn: giữ cụm nhiều nhãn nhất (từ 2 nhãn trở lên);
        // nhãn "HD" lẻ loi ở chỗ khác chỉ là chữ trang trí.
        const boxes = new Map();
        for ( const s of out ) {
            if ( !s.q ) { continue; }
            const labels = boxes.get(s.box) || new Set();
            labels.add(s.label);
            boxes.set(s.box, labels);
        }
        let best = null;
        for ( const [ box, labels ] of boxes ) {
            if ( labels.size >= 2 && (best === null || labels.size > boxes.get(best).size) ) { best = box; }
        }
        const taken = new Set();
        const list = [];
        for ( const s of out ) {
            if ( s.q ) {
                if ( s.box !== best || taken.has(s.label) ) { continue; }
                taken.add(s.label);
            }
            list.push(s);
        }
        // Trang nhiều nút: giữ trọn cụm chất lượng, phần còn lại lấy theo thứ tự trên trang.
        const kept = list.filter(s => s.q).slice(0, MAX_SOURCES);
        const room = MAX_SOURCES - kept.length;
        const others = new Set(list.filter(s => !s.q).slice(0, Math.max(0, room)));
        const result = list.filter(s => (s.q && kept.includes(s)) || others.has(s));
        return result.length >= 2 ? result : [];
    }

    const sourcesReply = list => ({ sources: list.map(s => ({ l: s.label, a: s.active, q: s.q })) });

    /** Nút app muốn chọn: `value` là vị trí (bảng Tùy chọn video cũ) hoặc { i, l, fs } — ưu tiên đúng vị trí, lệch thì tìm theo nhãn. */
    function wantedSource(list, value) {
        if ( !isObj(value) ) {
            const index = Number(value);
            return Number.isInteger(index) && index >= 0 && index < list.length ? index : -1;
        }
        const label = typeof value.l === 'string' ? value.l : null;
        const i = Number(value.i);
        if ( Number.isInteger(i) && i >= 0 && i < list.length && (label === null || list[i].label === label) ) { return i; }
        return label === null ? -1 : list.findIndex(s => s.label === label);
    }

    // Chất lượng người xem chọn (trong app hoặc bấm thẳng trên trang) được nhớ theo tên miền: tập nào mở ra cũng bấm
    // sẵn nút đó — không phải kéo xuống chọn lại mỗi tập.
    const hasStorage = typeof browser !== 'undefined' && browser.storage && browser.storage.local;
    function rememberQuality(label) {
        if ( typeof browser === 'undefined' || !browser.runtime ) { return; }
        browser.runtime.sendMessage({ type: 'qualityPref', host: location.hostname, label }).catch(( ) => {});
    }
    const QUALITY_PREF_TRIES = 3;
    let qualityPrefDone = false;
    function applyQualityPref(attempt) {
        if ( qualityPrefDone || !hasStorage ) { return; }
        browser.storage.local.get('qualityPref').then(r => {
            const want = isObj(r) && isObj(r.qualityPref) ? r.qualityPref[location.hostname] : null;
            if ( qualityPrefDone || typeof want !== 'string' || want === '' ) { return; }
            const list = sourceButtons().filter(s => s.q);
            const hit = list.find(s => s.label === want);
            if ( hit === undefined ) {
                // Danh sách nút dựng muộn → thử lại; có danh sách mà không có nhãn đã nhớ (tập này thiếu mức đó) → thôi.
                if ( list.length === 0 && attempt + 1 < QUALITY_PREF_TRIES ) { setTimeout(( ) => applyQualityPref(attempt + 1), 1500); }
                return;
            }
            qualityPrefDone = true;
            if ( !hit.active ) { hit.el.click(); }
        }, ( ) => {});
    }
    if ( /^https?:$/.test(location.protocol) ) {
        applyQualityPref(0);
        // Người xem bấm thẳng một nút chất lượng trên trang → cũng nhớ.
        addEventListener('click', ev => {
            if ( !ev.isTrusted || !(ev.target instanceof Element) ) { return; }
            const el = ev.target.closest('a, button, [role=button], [role=tab], li, span, div');
            if ( el === null || el.textContent.length > 12 || !QUALITY_TEXT.test(fold(el.textContent)) ) { return; }
            const hit = sourceButtons().find(s => s.q && (s.el === el || s.el.contains(el) || el.contains(s.el)));
            if ( hit !== undefined ) { qualityPrefDone = true; rememberQuality(hit.label); }
        }, true);
    }

    if ( typeof browser !== 'undefined' && browser.runtime && browser.runtime.onMessage ) browser.runtime.onMessage.addListener(msg => {
        if ( !isObj(msg) || msg.phim275Video !== true ) { return; }
        if ( msg.cmd !== 'sources' && msg.cmd !== 'source' ) { return; }
        let list = sourceButtons();
        const index = msg.cmd === 'source' ? wantedSource(list, msg.value) : -1;
        if ( index >= 0 ) {
            // Đổi nguồn thường dựng lại trình phát → tự phát lại; giữ toàn màn hình nếu đang toàn màn hình, hoặc khi
            // app yêu cầu (fs: đang xem bằng trình phát mượt → nguồn mới phát là mở lại trình phát mượt).
            const appFs = isObj(msg.value) && msg.value.fs === true;
            autoplay = { t: Date.now(), fs: appFs || isFullscreen() };
            if ( pseudoFull !== null ) { setPseudoFullscreen(null, false); }
            // Trình phát mượt chỉ mở lại khi trang VÀO toàn màn hình: khung bao trình phát còn giữ toàn màn hình qua lần
            // đổi nguồn thì không có lần "vào" nào nữa → thoát trước (app đang che màn hình chờ nên không thấy giật).
            if ( appFs && document.fullscreenElement ) { try { document.exitFullscreen().catch(( ) => {}); } catch { } }
            qualityPrefDone = true;
            if ( list[index].q ) { rememberQuality(list[index].label); }
            list[index].el.click();
            scheduleAutoplay();
            return new Promise(resolve => setTimeout(( ) => {
                list = sourceButtons();
                resolve(Object.assign(sourcesReply(list), { picked: index }));
            }, 800));
        }
        return Promise.resolve(sourcesReply(list));
    });

    // Trang chính đã thật sự lên hình (Gecko chỉ chạy tiếp các khung sau khi khung trước đã vẽ ra màn hình) → app tắt
    // màn hình chờ lúc khởi động đúng lúc, không để lộ khoảng trống.
    if ( window.top === window && /^https?:$/.test(location.protocol) ) {
        let frames = 0;
        const painted = ( ) => {
            if ( ++frames < 4 ) { requestAnimationFrame(painted); } else { notifyApp({ type: 'painted' }); }
        };
        requestAnimationFrame(painted);
    }

    const onPageReady = ( ) => { schedulePlayerPick(); scheduleNextCheck(); schedulePageMeta(); scheduleAutoplay(); setTimeout(warmBlocks, 400); };
    if ( document.readyState === 'complete' ) { onPageReady(); } else { addEventListener('load', onPageReady, { once: true }); }

    addEventListener('keydown', ev => {
        if ( ev.altKey || ev.ctrlKey || ev.metaKey ) { return; }
        if ( handleKey(ev.key) ) {
            ev.preventDefault();
            ev.stopImmediatePropagation();
        }
    }, true);

    // Phím được chuyển lên từ iframe (focus đang nằm trong trình phát).
    addEventListener('message', ev => {
        const data = ev.data;
        if ( isObj(data) && typeof data[FORWARD_TAG] === 'string' ) {
            handleKey(data[FORWARD_TAG]);
        }
        // iframe báo đang / thôi hiện hộp thoại.
        if ( isObj(data) && typeof data[DIALOG_STATE_TAG] === 'boolean' && ev.source !== null ) {
            if ( data[DIALOG_STATE_TAG] ) { dialogFrames.add(ev.source); } else { dialogFrames.delete(ev.source); }
            if ( current !== null && current.tagName === 'IFRAME' && current.contentWindow === ev.source ) {
                tellFrame(current, 'show');
            }
        }
    });
})();
