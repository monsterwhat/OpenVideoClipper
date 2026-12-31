/* OVC bridge for the vendored Clipmint editor (MIT, see LICENSE-CLIPMINT.txt / NOTICE.md).
 * Boots the wrapped editor from GET /api/jobs/{id}/studio and saves edits back to OVC.
 * No Clipmint upload/transcription/AI-cloud flow is used here.
 */
(function () {
  'use strict';
  var params = new URLSearchParams(window.location.search);
  var jobId = params.get('job');
  if (!jobId) return;
  var wantClip = params.get('clip');
  var SAVE_DEBOUNCE_MS = 800;

  // Follow the host OVC light/dark theme (the vendored editor has its own
  // light-dark() palette and otherwise follows the OS preference only).
  function syncHostTheme() {
    try {
      var theme = null;
      if (window.parent && window.parent !== window && window.parent.document
          && window.parent.document.documentElement) {
        theme = window.parent.document.documentElement.getAttribute('data-theme');
      }
      if (!theme) theme = window.localStorage.getItem('ovc-theme');
      if (theme === 'dark' || theme === 'light') {
        document.documentElement.setAttribute('data-theme', theme);
      }
    } catch (e) {
      console.warn('[ovc-bridge] theme sync unavailable:', e);
    }
  }
  syncHostTheme();
  try {
    if (window.parent && window.parent !== window && window.parent.document
        && window.parent.document.documentElement) {
      new MutationObserver(syncHostTheme).observe(window.parent.document.documentElement,
        { attributes: true, attributeFilter: ['data-theme'] });
    }
  } catch (e) {
    console.warn('[ovc-bridge] theme observer unavailable:', e);
  }

  function banner(text, kind) {
    var el = document.createElement('div');
    el.style.cssText = 'position:fixed;left:50%;top:12px;transform:translateX(-50%);z-index:99999;'
      + 'background:' + (kind === 'err' ? '#e5484d' : '#0e100f') + ';color:#fff;padding:8px 14px;'
      + 'border-radius:999px;font:600 13px Inter,system-ui,sans-serif;box-shadow:0 6px 20px #0006;';
    el.textContent = text;
    document.body.appendChild(el);
    if (kind === 'ok') setTimeout(function () { el.remove(); }, 2200);
    return el;
  }

  function scoreFromMeta(meta, sug) {
    var v = meta && meta.virality != null ? Number(meta.virality)
      : (sug.momentScorePercent != null ? Number(sug.momentScorePercent)
      : Math.round((Number(sug.confidence) || 0) * 100));
    if (!isFinite(v)) v = 50;
    return Math.max(1, Math.min(99, Math.round(v)));
  }

  function subScores(meta) {
    function n(key) {
      var v = meta ? Number(meta[key]) : NaN;
      return isFinite(v) && v > 0 ? Math.max(0, Math.min(99, Math.round(v))) : 50;
    }
    return { Hook: n('hook'), Flow: n('flow'), Value: n('value'), Trend: n('trend') };
  }

  function buildAi(meta) {
    if (!meta || typeof meta !== 'object') return null;
    var has = ['virality', 'hook', 'flow', 'value', 'trend', 'evidence', 'weaknesses'].some(function (k) { return meta[k] != null; });
    if (!has) return null;
    return {
      virality: Number(meta.virality) || 0,
      hook: Number(meta.hook) || 0, flow: Number(meta.flow) || 0,
      value: Number(meta.value) || 0, trend: Number(meta.trend) || 0,
      evidence: meta.evidence && typeof meta.evidence === 'object' ? meta.evidence : {},
      weaknesses: Array.isArray(meta.weaknesses) ? meta.weaknesses : []
    };
  }

  function segmentIndexFor(segments, t) {
    for (var i = 0; i < segments.length; i++) {
      if (t >= segments[i].s - 0.15 && t <= segments[i].e + 0.15) return i;
    }
    for (var j = segIndexFallback(segments, t); j < segments.length; j++) {
      if (segments[j].s > t) return Math.max(0, j - 1);
    }
    return Math.max(0, segments.length - 1);
  }
  function segIndexFallback(segments, t) {
    for (var i = 0; i < segments.length; i++) if (segments[i].s > t) return i;
    return segments.length;
  }

  function serializeClip(c) {
    var o = c.o || {};
    return {
      clipmint: {
        tpl: o.tpl, hi: o.hi, hi2: o.hi2, fg: o.fg, pos: o.pos, size: o.size, filler: o.filler,
        upper: o.upper, hook: o.hook, prog: o.prog, keywords: o.keywords, emojis: o.emojis,
        cutPauses: o.cutPauses, sfxLevel: o.sfxLevel, zoomStyle: o.zoomStyle, aspect: o.aspect,
        layout: o.layout, trackMode: o.trackMode, zoom: o.zoom, manualX: o.manualX,
        camSplit: o.camSplit, camPos: o.camPos, logoId: o.logoId, logoPos: o.logoPos,
        logoSize: o.logoSize, logoOp: o.logoOp, cta: o.cta, ctaOn: o.ctaOn, enhance: o.enhance,
        music: o.music, musicVol: o.musicVol, look: o.look, bri: o.bri, con: o.con, sat: o.sat,
        vig: o.vig, grain: o.grain, bars: o.bars, trans: o.trans, segs: c.segs || null,
        ov: c.ov || null, edits: c.edits || null
      },
      title: c.title, start: c.start, end: c.end, hookText: c.hookText,
      aspect: o.aspect, layout: o.layout, template: o.tpl,
      caption: {
        template: o.tpl, hi: o.hi, hi2: o.hi2, fg: o.fg, pos: o.pos, size: o.size,
        upper: o.upper, keywords: o.keywords, emojis: o.emojis,
        keywordList: c.kw || [], emojisList: c.emo || []
      },
      look: { preset: o.look || 'none', brightness: o.bri, contrast: o.con, saturation: o.sat,
              vignette: o.vig, grain: o.grain, bars: !!o.bars },
      audio: { enhance: !!o.enhance, music: !!o.music, musicVolume: o.musicVol },
      hook: !!o.hook, progressBar: !!o.prog, cutPauses: !!o.cutPauses,
      zoomStyle: o.zoomStyle, sfxLevel: o.sfxLevel,
      pieces: Array.isArray(c.segs) && c.segs.length
        ? c.segs.map(function (g) { return { start: g.a, end: g.b, speed: g.speed || 1, volume: (g.vol == null ? 100 : g.vol) / 100 }; })
        : null,
      overlays: c.ov || []
    };
  }

  function applyEditConfig(c, ec) {
    if (!ec || typeof ec !== 'object') return;
    if (ec.clipmint && typeof ec.clipmint === 'object') {
      Object.keys(ec.clipmint).forEach(function (k) {
        if (['segs', 'ov', 'edits'].indexOf(k) >= 0) return;
        if (ec.clipmint[k] !== null && ec.clipmint[k] !== undefined) c.o[k] = ec.clipmint[k];
      });
      if (Array.isArray(ec.clipmint.segs) && ec.clipmint.segs.length) c.segs = ec.clipmint.segs;
      if (Array.isArray(ec.clipmint.ov)) c.ov = ec.clipmint.ov;
      if (ec.clipmint.edits && typeof ec.clipmint.edits === 'object') c.edits = ec.clipmint.edits;
    } else {
      // Normalized-only config (possible from native studio): map the shared fields
      if (ec.aspect) c.o.aspect = ec.aspect;
      if (ec.layout) c.o.layout = ec.layout;
      if (ec.template) c.o.tpl = ec.template;
      if (ec.caption && typeof ec.caption === 'object') {
        var cap = ec.caption;
        if (cap.template) c.o.tpl = cap.template;
        if (cap.hi) c.o.hi = cap.hi;
        if (cap.hi2) c.o.hi2 = cap.hi2;
        if (cap.fg) c.o.fg = cap.fg;
        if (cap.pos != null) c.o.pos = cap.pos;
        if (cap.size != null) c.o.size = cap.size;
        if (cap.upper != null) c.o.upper = !!cap.upper;
        if (cap.keywords != null) c.o.keywords = !!cap.keywords;
        if (cap.emojis != null) c.o.emojis = !!cap.emojis;
        if (Array.isArray(cap.keywordList)) c.kw = cap.keywordList.map(String);
        if (Array.isArray(cap.emojisList)) {
          c.emo = cap.emojisList.map(function (e) {
            return { word: String((e && e.word) || ''), emoji: String((e && e.emoji) || '') };
          });
        }
      }
      if (ec.hook != null) c.o.hook = !!ec.hook;
      if (ec.progressBar != null) c.o.prog = !!ec.progressBar;
      if (ec.cutPauses != null) c.o.cutPauses = !!ec.cutPauses;
      if (ec.filler != null) c.o.filler = !!ec.filler;
      if (ec.sfxLevel) c.o.sfxLevel = ec.sfxLevel;
      if (ec.zoomStyle) c.o.zoomStyle = ec.zoomStyle;
      if (ec.zoom != null) c.o.zoom = Number(ec.zoom);
      if (ec.start != null && ec.start >= 0) c.start = Number(ec.start);
      if (ec.end != null && ec.end > c.start) c.end = Number(ec.end);
      if (ec.camPos) c.o.camPos = ec.camPos;
      if (ec.camSplit != null) c.o.camSplit = Number(ec.camSplit);
      if (ec.camBox) c.o.camBox = ec.camBox;
      if (ec.gameBox) c.o.gameBox = ec.gameBox;
      if (ec.ctaOn != null) c.o.ctaOn = !!ec.ctaOn;
      if (ec.cta) c.o.cta = ec.cta;
      if (ec.logoPos) c.o.logoPos = ec.logoPos;
      if (ec.logoSize != null) c.o.logoSize = Number(ec.logoSize);
      if (ec.logoOpacity != null) c.o.logoOp = Number(ec.logoOpacity);
      if (ec.look && typeof ec.look === 'object') {
        if (ec.look.preset) c.o.look = ec.look.preset;
        if (ec.look.brightness != null) c.o.bri = ec.look.brightness;
        if (ec.look.contrast != null) c.o.con = ec.look.contrast;
        if (ec.look.saturation != null) c.o.sat = ec.look.saturation;
        if (ec.look.vignette != null) c.o.vig = ec.look.vignette;
        if (ec.look.grain != null) c.o.grain = ec.look.grain;
        if (ec.look.bars != null) c.o.bars = !!ec.look.bars;
      }
      if (ec.audio && typeof ec.audio === 'object') {
        if (ec.audio.enhance != null) c.o.enhance = !!ec.audio.enhance;
        if (ec.audio.music != null) c.o.music = !!ec.audio.music;
        if (ec.audio.musicVolume != null) c.o.musicVol = ec.audio.musicVolume;
      }
      if (ec.hookText) c.hookText = ec.hookText;
      if (Array.isArray(ec.pieces) && ec.pieces.length) {
        c.segs = ec.pieces.map(function (p) {
          return { a: p.start, b: p.end, speed: p.speed || 1, vol: Math.round((p.volume == null ? 1 : p.volume) * 100) };
        });
      }
    }
  }

  document.addEventListener('DOMContentLoaded', function () {
    boot().catch(function (err) {
      console.error('[ovc-bridge] boot failed:', err);
      banner('Studio boot failed: ' + (err && err.message ? err.message : err), 'err');
    });
  });

  async function boot() {
    var C = window.OVCStudio;
    if (!C) throw new Error('OVCStudio seam not found (app.js patch missing)');
    var res = await fetch('/api/jobs/' + encodeURIComponent(jobId) + '/studio', { headers: { 'Accept': 'application/json' } });
    if (!res.ok) throw new Error('HTTP ' + res.status + ' loading studio data');
    var bootData = await res.json();
    var S = C.S;
    var job = bootData.job || {};

    // Hide Clipmint upload shell & cloud AI bits; OVC owns those flows.
    ['home', 'empty', 'work'].forEach(function (id) { var e = document.getElementById(id); if (e) e.hidden = true; });
    var badge = document.getElementById('aiBadge'); if (badge) badge.hidden = true;
    var createNav = document.querySelector('#mainNav button[data-go="create"]'); if (createNav) createNav.hidden = true;
    var newBtn = document.getElementById('newBtn');
    if (newBtn) { newBtn.hidden = false; newBtn.textContent = 'Back to job'; newBtn.onclick = function () { location.href = '/job/' + jobId; }; }
    var resetBtn = document.getElementById('resetBtn');
    if (resetBtn) { resetBtn.title = 'Back to OVC job page'; resetBtn.onclick = function () { location.href = '/job/' + jobId; }; }
    var linkRow = document.getElementById('linkRow'); if (linkRow) linkRow.hidden = true;

    S.file = new File([new Blob([])], job.title || 'video.mp4', { type: 'video/mp4' });
    S.url = bootData.videoUrl || ('/job/' + jobId + '/video');
    S.duration = Number(job.duration) || 0;
    S.vw = Number(job.width) || 1280;
    S.vh = Number(job.height) || 720;
    S.avoid = [];
    S.clips = [];

    // Preload the full video blob in the background for frame-perfect export
    // (playback uses the range-streaming OVC endpoint directly).
    (function preloadFileBlob() {
      fetch(S.url).then(function (r) {
        if (!r.ok) throw new Error('video HTTP ' + r.status);
        return r.blob();
      }).then(function (blob) {
        var f = new File([blob], job.title || 'video.mp4', { type: blob.type || 'video/mp4' });
        S.file = f;
      }).catch(function (e) { console.warn('[ovc-bridge] video blob preload failed (export will fall back):', e); });
    })();

    var rawWords = Array.isArray(bootData.words) ? bootData.words : [];
    var rawSegments = Array.isArray(bootData.segments) ? bootData.segments : [];
    if (!rawSegments.length && rawWords.length) rawSegments = [{ s: rawWords[0].s, e: rawWords[rawWords.length - 1].e, text: rawWords.map(function (w) { return w.w; }).join(' ') }];
    S.segments = rawSegments.map(function (sg) { return { s: sg.s, e: sg.e, text: sg.text || '', words: [] }; });
    S.words = rawWords.map(function (w, i) {
      var si = segmentIndexFor(S.segments, w.s);
      return { w: w.w, s: w.s, e: w.e, id: i, si: si };
    });
    S.words.forEach(function (w) {
      if (S.segments[w.si]) S.segments[w.si].words.push({ w: w.w, s: w.s, e: w.e });
    });

    var suggestions = Array.isArray(bootData.suggestions) ? bootData.suggestions : [];
    var list = suggestions.slice();
    if (!list.length && S.duration > 0) {
      // Zero suggestions: still allow editing the whole video, without saving to a suggestion.
      list.push({
        id: 'whole-video', start: 0, end: S.duration, title: job.title || 'Full video',
        reason: 'No AI suggestions yet - editing the full video.', confidence: 0.5,
        momentScorePercent: 50, aiMeta: {}, editConfig: null, synthetic: true
      });
      banner('No AI clip suggestions yet - showing the full video. Select moments on the job page for scored clips.', 'err');
    }

    list.forEach(function (sug, idx) {
      var meta = sug.aiMeta && typeof sug.aiMeta === 'object' ? sug.aiMeta : {};
      var base = {
        start: Math.max(0, Number(sug.start) || 0),
        end: Math.max(Math.max(0, Number(sug.start) || 0) + 0.5, Number(sug.end) || S.duration),
        title: sug.title || 'Clip',
        hookText: meta.hookText || meta.hook_text || sug.title || 'Clip',
        score: scoreFromMeta(meta, sug),
        sub: subScores(meta),
        ai: buildAi(meta),
        why: sug.reason || meta.why || '',
        caption: meta.caption || '',
        tags: Array.isArray(meta.hashtags) ? meta.hashtags.map(String) : [],
        kw: Array.isArray(meta.keywords) ? meta.keywords.map(String) : [],
        emo: Array.isArray(meta.emojis) ? meta.emojis.map(function (e) { return { word: String(e.word || ''), emoji: String(e.emoji || '') }; }) : []
      };
      var c = C.finishClip(base, idx);
      c.id = String(sug.id || ('clip-' + idx));
      c.ovcSuggestionId = sug.synthetic ? null : sug.id;
      c.selected = !!sug.selected;
      c.locked = !!sug.locked;
      applyEditConfig(c, sug.editConfig);
      S.clips.push(c);
    });

    try {
      await C.loadMedia();
    } catch (e) {
      console.warn('[ovc-bridge] loadMedia failed, using boot metadata:', e);
    }
    if (!S.duration || S.duration <= 0) S.duration = Number(job.duration) || S.duration;
    S.clips.forEach(function (c) {
      if (c.end > S.duration) c.end = S.duration;
      if (c.start >= c.end) c.start = Math.max(0, c.end - 1);
    });

    C.showResults();
    try { C.renderGrid(); } catch (e) { console.warn('[ovc-bridge] renderGrid:', e); }

    // Draw thumbnails lazily (best effort)
    setTimeout(function () {
      S.clips.forEach(function (c) {
        try { C.drawThumb(c); } catch (e) { console.warn('[ovc-bridge] drawThumb failed:', e); }
      });
    }, 150);

    if (wantClip) {
      var target = S.clips.find(function (c) { return String(c.ovcSuggestionId || c.id) === String(wantClip); });
      if (target) {
        try { await C.openEditor(target); } catch (e) { console.warn('[ovc-bridge] openEditor failed:', e); }
      }
    }

    // Debounced edit save back to OVC
    var saveTimer = null;
    var saving = false;
    function scheduleSave() {
      var c = S.current;
      if (!c || !c.ovcSuggestionId) return;
      clearTimeout(saveTimer);
      saveTimer = setTimeout(function () { saveClip(c); }, SAVE_DEBOUNCE_MS);
    }
    async function saveClip(c) {
      if (!c || !c.ovcSuggestionId || saving) return;
      saving = true;
      try {
        var payload = serializeClip(c);
        var r = await fetch('/api/jobs/' + encodeURIComponent(jobId) + '/suggestions/' + encodeURIComponent(c.ovcSuggestionId) + '/edit', {
          method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(payload)
        });
        if (!r.ok) throw new Error('HTTP ' + r.status);
        var dot = document.getElementById('ovc-save-state');
        if (dot) { dot.textContent = 'Saved'; dot.style.color = '#12b76a'; setTimeout(function () { dot.textContent = 'Autosaves to OVC'; dot.style.color = ''; }, 1400); }
      } catch (e) {
        console.warn('[ovc-bridge] save failed:', e);
        var dot = document.getElementById('ovc-save-state');
        if (dot) { dot.textContent = 'Save failed'; dot.style.color = '#e5484d'; }
      } finally { saving = false; }
    }
    function onEditEvent() {
      var ed = document.getElementById('editor');
      if (!ed || ed.hidden) return;
      scheduleSave();
    }
    ['input', 'change', 'click'].forEach(function (ev) {
      document.addEventListener(ev, onEditEvent, true);
    });
    window.OVCBridge = {
      jobId: jobId, S: S, saveCurrent: function () { return saveClip(S.current); },
      serializeClip: serializeClip, boot: bootData
    };
    var note = document.createElement('span');
    note.id = 'ovc-save-state';
    note.style.cssText = 'margin-left:10px;font-size:12px;color:var(--soft,#888);align-self:center;';
    note.textContent = 'Autosaves to OVC';
    var nav = document.querySelector('header') || document.body;
    nav.appendChild(note);
  }
})();
