/* Native OVC Studio (Bulma + vanilla JS). Reads/writes the same edit-config JSON
 * as the wrapped Clipmint studio. No external framework, no Qute expressions here. */
(function () {
  'use strict';
  var root = document.getElementById('native-studio');
  if (!root) return;
  var jobId = root.dataset.jobId;
  var initialClipId = (root.dataset.clipId || '').trim();

  // Template specs come from the server boot JSON (AssSubtitleBuilder.templateSpecs)
  // so preview and native renderer share one source of truth.
  function templateMap() { return S.templateMap || {}; }
  function templateDef(key) {
    var m = templateMap();
    return m[key] || m.hustle || {
      key: 'hustle', name: 'Hustle', per: 3, upper: true, previewFamily: 'Montserrat',
      previewWeight: 900, scale: 1, lineHeight: 1.2, entry: 'pop', hi: '#ffd600', hi2: '#2bff88'
    };
  }

  var S = { boot: null, clip: null, cfg: null, tab: 'captions', video: null, panel: null, saveTimer: null, renderTimer: null, renderId: null, coach: null, jobPoll: null, saving: false, dirty: false,
    undoStack: [], redoStack: [], lastHistoryKey: '', lastHistoryAt: 0, searchMatches: [],
    templateMap: {}, previewGroupKey: '', previewWordEls: [], previewEmojiEl: null,
    tracking: null, splitRaf: 0,
    boxEditMode: false, boxTarget: 'cam', drawBoxMode: false, boxDrag: null, boxRect: null,
    tlDrag: null, selectedPiece: null, showKeys: false };

  function $(id) { return document.getElementById(id); }
  function esc(s) {
    return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) {
      return ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c];
    });
  }
  function fmtTime(s) {
    s = Math.max(0, Number(s) || 0);
    var m = Math.floor(s / 60), x = Math.round(s % 60);
    if (x === 60) { m++; x = 0; }
    return m + ':' + String(x).padStart(2, '0');
  }
  function clamp(v, a, b) { return Math.min(b, Math.max(a, v)); }
  function previewBack(x) {
    x = clamp(x, 0, 1);
    var c1 = 1.70158, c3 = c1 + 1;
    return 1 + c3 * Math.pow(x - 1, 3) + c1 * Math.pow(x - 1, 2);
  }

  function api(path, opts) {
    return fetch(path, opts).then(function (r) {
      return r.text().then(function (t) {
        var data = null;
        try { data = t ? JSON.parse(t) : null; } catch (e) { data = { raw: t }; }
        if (!r.ok) {
          var msg = (data && (data.error || data.message)) || ('HTTP ' + r.status);
          var err = new Error(msg); err.status = r.status; err.data = data; throw err;
        }
        return data;
      });
    });
  }

  function toast(msg, kind) {
    if (window.showToast) window.showToast(msg, kind || 'info');
    else console.log('[studio]', msg);
  }

  // ─── Config defaults / load / save ─────────────────────

  function defaultCfg(clip, boot) {
    var meta = clip.aiMeta || {};
    var tpl = templateDef('hustle');
    var start = Number(clip.start) || 0;
    var end = Number(clip.end) || Math.max(start + 5, Number((boot.job || {}).duration) || start + 10);
    return {
      aspect: '9:16', layout: 'auto', resolution: '1080p', transition: 'zoom', zoomStyle: 'smart', zoom: 100,
      zoomIntensity: 100, start: start, end: end,
      template: 'hustle', hi: tpl.hi, hi2: tpl.hi2, fg: '#ffffff', pos: 70, size: 100,
      upper: true, keywords: true, emojis: true,
      keywordList: Array.isArray(meta.keywords) ? meta.keywords.slice() : [],
      emojisList: Array.isArray(meta.emojis) ? meta.emojis.slice() : [],
      wordEdits: {},
      hook: true, hookText: meta.hookText || meta.hook_text || clip.title || 'Clip',
      progressBar: true, cutPauses: true, filler: false, sfxLevel: 'subtle',
      lookPreset: 'none', brightness: 100, contrast: 100, saturation: 100, vignette: 0, grain: 0, bars: false,
      enhance: true, music: false, musicVolume: 22, ducking: true, musicAssetId: '',
      logoAssetId: '', logoPos: 'tr', logoSize: 14, logoOpacity: 90, ctaOn: false, cta: 'Follow for more',
      splitCamTop: true, camSplitPct: 50, camBox: null, gameBox: null,
      format: 'mp4', includeSrt: true, includeCover: true,
      pieces: [], overlays: []
    };
  }

  function applyEditConfig(cfg, ec) {
    if (!ec || typeof ec !== 'object') return cfg;
    var cm = (ec.clipmint && typeof ec.clipmint === 'object') ? ec.clipmint : {};
    function pick(a, b) { return a !== undefined && a !== null ? a : b; }
    function cp(src, dst) { if (src !== undefined && src !== null) cfg[dst] = src; }
    cp(pick(ec.aspect, cm.aspect), 'aspect'); cp(pick(ec.layout, cm.layout), 'layout');
    cp(pick(ec.transition, pick(cm.trans, cm.transition)), 'transition');
    cp(pick(ec.zoomStyle, cm.zoomStyle), 'zoomStyle');
    var zz = pick(ec.zoom, cm.zoom); if (zz != null) cfg.zoom = Number(zz);
    var zi = pick(ec.zoomIntensity, cm.zoomIntensity); if (zi != null) cfg.zoomIntensity = clamp(Number(zi) || 100, 50, 200);
    if (ec.start != null && ec.start >= 0) cfg.start = Number(ec.start);
    if (ec.end != null && ec.end > 0) cfg.end = Number(ec.end);
    if (ec.upper != null) cfg.upper = !!ec.upper;
    if (Array.isArray(ec.keywordList)) cfg.keywordList = ec.keywordList.slice();
    if (Array.isArray(ec.emojisList)) cfg.emojisList = ec.emojisList.slice();
    if (ec.export && typeof ec.export === 'object') {
      if (ec.export.resolution) cfg.resolution = ec.export.resolution;
      if (ec.export.format) cfg.format = ec.export.format;
      if (ec.export.includeSrt != null) cfg.includeSrt = !!ec.export.includeSrt;
      if (ec.export.includeCover != null) cfg.includeCover = !!ec.export.includeCover;
    } else if (ec.resolution) cfg.resolution = ec.resolution;
    var cap = ec.caption && typeof ec.caption === 'object' ? ec.caption : null;
    if (cap) {
      if (cap.template) cfg.template = cap.template;
      if (cap.hi) cfg.hi = cap.hi;
      if (cap.hi2) cfg.hi2 = cap.hi2;
      if (cap.fg) cfg.fg = cap.fg;
      if (cap.pos != null) cfg.pos = Number(cap.pos);
      if (cap.size != null) cfg.size = Number(cap.size);
      if (cap.upper != null) cfg.upper = !!cap.upper;
      if (cap.keywords != null) cfg.keywords = !!cap.keywords;
      if (cap.emojis != null) cfg.emojis = !!cap.emojis;
      if (Array.isArray(cap.keywordList)) cfg.keywordList = cap.keywordList.slice();
      if (Array.isArray(cap.emojisList)) cfg.emojisList = cap.emojisList.slice();
    }
    if (ec.template) cfg.template = ec.template;
    if (ec.hookText) cfg.hookText = ec.hookText;
    if (ec.hook != null) cfg.hook = !!ec.hook;
    if (ec.progressBar != null) cfg.progressBar = !!ec.progressBar;
    if (ec.cutPauses != null) cfg.cutPauses = !!ec.cutPauses;
    if (ec.filler != null) cfg.filler = !!ec.filler;
    if (ec.sfxLevel) cfg.sfxLevel = ec.sfxLevel;
    if (ec.wordEdits && typeof ec.wordEdits === 'object') cfg.wordEdits = Object.assign({}, ec.wordEdits);
    var look = ec.look && typeof ec.look === 'object' ? ec.look : null;
    if (look) {
      if (look.preset) cfg.lookPreset = look.preset;
      if (look.brightness != null) cfg.brightness = Number(look.brightness);
      if (look.contrast != null) cfg.contrast = Number(look.contrast);
      if (look.saturation != null) cfg.saturation = Number(look.saturation);
      if (look.vignette != null) cfg.vignette = Number(look.vignette);
      if (look.grain != null) cfg.grain = Number(look.grain);
      if (look.bars != null) cfg.bars = !!look.bars;
    }
    var audio = ec.audio && typeof ec.audio === 'object' ? ec.audio : null;
    if (audio) {
      if (audio.enhance != null) cfg.enhance = !!audio.enhance;
      if (audio.music != null) cfg.music = !!audio.music;
      if (audio.musicVolume != null) cfg.musicVolume = Number(audio.musicVolume);
      if (audio.ducking != null) cfg.ducking = !!audio.ducking;
      if (audio.musicAssetId) cfg.musicAssetId = audio.musicAssetId;
    }
    if (ec.musicAssetId) cfg.musicAssetId = ec.musicAssetId;
    if (ec.logoAssetId) cfg.logoAssetId = ec.logoAssetId;
    if (ec.logoPos) cfg.logoPos = ec.logoPos;
    if (ec.logoSize != null) cfg.logoSize = Number(ec.logoSize);
    if (ec.logoOpacity != null) cfg.logoOpacity = Number(ec.logoOpacity);
    if (ec.ctaOn != null) cfg.ctaOn = !!ec.ctaOn;
    if (ec.cta) cfg.cta = ec.cta;
    var camPos = pick(ec.camPos, cm.camPos);
    if (camPos) cfg.splitCamTop = camPos !== 'bottom';
    var camSplit = pick(ec.camSplit, cm.camSplit);
    if (camSplit != null) cfg.camSplitPct = clamp(Number(camSplit) || 50, 20, 80);
    var cbox = pick(ec.camBox, cm.camBox);
    if (cbox) cfg.camBox = { x: Number(cbox.x) || 0, y: Number(cbox.y) || 0, w: Number(cbox.w) || 0.5, h: Number(cbox.h) || 0.5 };
    var gbox = pick(ec.gameBox, cm.gameBox);
    if (gbox) cfg.gameBox = { x: Number(gbox.x) || 0, y: Number(gbox.y) || 0, w: Number(gbox.w) || 0.5, h: Number(gbox.h) || 0.5 };
    if (Array.isArray(ec.pieces)) {
      cfg.pieces = ec.pieces.filter(function (p) { return p && p.end > p.start; }).map(function (p) {
        return { start: Number(p.start), end: Number(p.end), speed: Number(p.speed) || 1, volume: p.volume == null ? 1 : Number(p.volume) };
      });
    } else if (Array.isArray(cm.segs)) {
      cfg.pieces = cm.segs.filter(function (g) { return g && g.b > g.a; }).map(function (g) {
        return { start: Number(g.a), end: Number(g.b), speed: Number(g.speed) || 1,
          volume: g.vol == null ? (g.volume == null ? 1 : Number(g.volume)) : Number(g.vol) / 100 };
      });
    }
    if (Array.isArray(ec.overlays)) cfg.overlays = ec.overlays.map(function (o) { return Object.assign({ start: 0, end: 5, xPct: 50, yPct: 20, sizePct: 5, color: '#ffffff', type: 'text', text: '' }, o); });
    return cfg;
  }

  function serializeCfg() {
    var c = S.cfg;
    return {
      aspect: c.aspect, layout: c.layout, resolution: c.resolution, transition: c.transition,
      zoomStyle: c.zoomStyle, zoom: Number(c.zoom), zoomIntensity: Number(c.zoomIntensity) || 100,
      start: Number(c.start), end: Number(c.end),
      template: c.template, hookText: c.hookText, hook: !!c.hook, progressBar: !!c.progressBar,
      cutPauses: !!c.cutPauses, filler: !!c.filler, sfxLevel: c.sfxLevel,
      caption: {
        template: c.template, hi: c.hi, hi2: c.hi2, fg: c.fg,
        pos: Number(c.pos), size: Number(c.size), upper: !!c.upper, keywords: !!c.keywords, emojis: !!c.emojis,
        keywordList: c.keywordList || [], emojisList: c.emojisList || []
      },
      look: {
        preset: c.lookPreset, brightness: Number(c.brightness), contrast: Number(c.contrast),
        saturation: Number(c.saturation), vignette: Number(c.vignette), grain: Number(c.grain), bars: !!c.bars
      },
      audio: {
        enhance: !!c.enhance, music: !!c.music, musicVolume: Number(c.musicVolume), ducking: !!c.ducking,
        musicAssetId: c.musicAssetId || ''
      },
      logoAssetId: c.logoAssetId || '', logoPos: c.logoPos, logoSize: Number(c.logoSize),
      logoOpacity: Number(c.logoOpacity), ctaOn: !!c.ctaOn, cta: c.cta,
      camPos: c.splitCamTop ? 'top' : 'bottom', camSplit: Number(c.camSplitPct),
      camBox: c.camBox || null, gameBox: c.gameBox || null,
      wordEdits: c.wordEdits || {},
      pieces: (c.pieces && c.pieces.length) ? c.pieces : null,
      overlays: c.overlays || [],
      export: { format: c.format, resolution: c.resolution, includeSrt: !!c.includeSrt, includeCover: !!c.includeCover }
    };
  }

  function scheduleSave() {
    if (!S.clip || !S.clip.id || S.clip.synthetic) return;
    S.dirty = true;
    setSaveState('Saving...', '');
    clearTimeout(S.saveTimer);
    S.saveTimer = setTimeout(saveNow, 700);
  }

  function saveNow() {
    if (!S.clip || !S.clip.id || S.clip.synthetic) return Promise.resolve();
    if (S.saving) return Promise.resolve();
    S.saving = true;
    var payload = serializeCfg();
    return api('/api/jobs/' + jobId + '/suggestions/' + S.clip.id + '/edit', {
      method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(payload)
    }).then(function () {
      S.dirty = false;
      setSaveState('Saved', 'has-text-success');
      if (S.clip) {
        S.clip.editConfig = payload;
        // update local suggestion cache too
        var found = (S.boot.suggestions || []).find(function (s) { return String(s.id) === String(S.clip.id); });
        if (found) found.editConfig = payload;
      }
    }).catch(function (err) {
      setSaveState('Save failed', 'has-text-danger');
      console.warn('[studio] save failed', err);
      toast('Could not save edits: ' + err.message, 'danger');
    }).finally(function () { S.saving = false; });
  }

  function setSaveState(text, cls) {
    var el = $('ns-save-state');
    if (!el) return;
    el.textContent = text;
    el.className = 'is-size-7 ' + (cls || 'has-text-grey');
  }

  // ─── Undo / redo history ───────────────────────────────
  function cfgSnapshot() {
    if (!S.cfg) return null;
    return JSON.stringify(serializeCfg());
  }

  function updateHistoryButtons() {
    var u = $('ns-undo-btn'), r = $('ns-redo-btn');
    if (u) u.disabled = !S.undoStack.length;
    if (r) r.disabled = !S.redoStack.length;
  }

  function recordHistory(key) {
    if (!S.cfg) return;
    var now = Date.now();
    if (key && key === S.lastHistoryKey && now - S.lastHistoryAt < 800) {
      S.lastHistoryAt = now;
      return;
    }
    var snap = cfgSnapshot();
    if (snap && S.undoStack[S.undoStack.length - 1] !== snap) {
      S.undoStack.push(snap);
      if (S.undoStack.length > 50) S.undoStack.shift();
    }
    S.redoStack = [];
    S.lastHistoryKey = key || '';
    S.lastHistoryAt = now;
    updateHistoryButtons();
  }

  function restoreSnapshot(snap) {
    if (!snap || !S.clip) return;
    try {
      var parsed = JSON.parse(snap);
      S.cfg = applyEditConfig(defaultCfg(S.clip, S.boot), parsed);
      S.lastHistoryKey = ''; S.lastHistoryAt = 0;
      renderPanel();
      renderTimelineStrip();
      scheduleSave();
      onVideoTime();
      updateHistoryButtons();
    } catch (e) {
      console.warn('[studio] snapshot restore failed', e);
      toast('Could not restore history state', 'danger');
    }
  }

  function undo() {
    if (!S.undoStack.length) { toast('Nothing to undo', 'warning'); return; }
    var cur = cfgSnapshot();
    var prev = S.undoStack.pop();
    if (cur) S.redoStack.push(cur);
    restoreSnapshot(prev);
    toast('Undo', 'info');
  }

  function redo() {
    if (!S.redoStack.length) { toast('Nothing to redo', 'warning'); return; }
    var cur = cfgSnapshot();
    var next = S.redoStack.pop();
    if (cur) S.undoStack.push(cur);
    restoreSnapshot(next);
    toast('Redo', 'info');
  }

  // ─── Boot / render shell ────────────────────────────────

  function loadBoot() {
    return api('/api/jobs/' + jobId + '/studio').then(function (boot) {
      S.boot = boot;
      S.templateMap = {};
      (boot.captionTemplates || []).forEach(function (t) { if (t && t.key) S.templateMap[t.key] = t; });
      S.previewGroupKey = ''; S.previewWordEls = []; S.previewEmojiEl = null;
      renderShell();
      var list = boot.suggestions || [];
      var wanted = initialClipId;
      if (!wanted) {
        try { wanted = new URLSearchParams(location.search).get('clip') || ''; } catch (e) { wanted = ''; }
      }
      var clip = null;
      if (wanted) clip = list.find(function (s) { return String(s.id) === String(wanted); });
      if (!clip && list.length) clip = list[0];
      if (!clip) clip = syntheticClip(boot);
      selectClip(clip);
      // Preview-safe tracking lookup: reads an existing cache only (no Python run).
      api('/api/jobs/' + jobId + '/tracking?preview=1').then(function (res) {
        if (res && res.samples && res.samples.length) {
          S.tracking = res;
          if (S.cfg) onVideoTime();
        }
      }).catch(function (e) { console.warn('[studio] preview tracking unavailable:', e); });
    }).catch(function (err) {
      root.innerHTML = '<div class="notification is-danger">Could not load studio: ' + esc(err.message) + '</div>';
    });
  }

  function syntheticClip(boot) {
    var dur = Number((boot.job || {}).duration) || 10;
    return {
      id: null, synthetic: true, start: 0, end: dur, title: (boot.job || {}).title || 'Full video',
      reason: 'No clip suggestions yet - editing the whole video.', aiMeta: {}, editConfig: null
    };
  }

  function renderShell() {
    var boot = S.boot;
    var job = boot.job || {};
    var options = (boot.suggestions || []).map(function (s) {
      return '<option value="' + esc(s.id) + '">' + esc(s.title || 'Clip') + ' (' + fmtTime(s.start) + '-' + fmtTime(s.end) + ')</option>';
    }).join('');
    var tabs = [
      ['captions', 'Captions'], ['layout', 'Layout'], ['elements', 'Elements'], ['look', 'Look'],
      ['audio', 'Audio'], ['transcript', 'Transcript'], ['brand', 'Brand'], ['coach', 'AI Coach'], ['export', 'Export'], ['reanalyze', 'Re-analyze']
    ].map(function (t) {
      return '<button type="button" class="button is-small ns-tab' + (t[0] === S.tab ? ' is-info' : ' is-light') + '" data-tab="' + t[0] + '">' + t[1] + '</button>';
    }).join('');

    root.innerHTML =
      '<div class="ns-toolbar">' +
        '<div class="ns-toolbar-left">' +
          '<strong class="ns-title">' + esc(job.title || 'Video') + '</strong>' +
          '<select class="select is-small" id="ns-clip-select" style="max-width:280px;">' + (options || '<option value="">No clips</option>') + '</select>' +
          '<span id="ns-save-state" class="is-size-7 has-text-grey">Autosaves to OVC</span>' +
        '</div>' +
        '<div class="ns-toolbar-right buttons are-small">' +
          '<button class="button is-light" id="ns-undo-btn" type="button" title="Undo (Ctrl+Z)" disabled>Undo</button>' +
          '<button class="button is-light" id="ns-redo-btn" type="button" title="Redo (Ctrl+Shift+Z)" disabled>Redo</button>' +
          '<a class="button is-light" href="/job/' + jobId + '">Job</a>' +
          '<a class="button is-light" href="/job/' + jobId + '/studio">Wrapped Studio</a>' +
          '<a class="button is-light" href="/job/' + jobId + '/suggestions">Suggestions</a>' +
        '</div>' +
      '</div>' +
      '<div class="ns-layout">' +
        '<div class="ns-preview-col">' +
          '<div class="ns-preview-wrap" id="ns-preview-wrap">' +
            '<video id="ns-video" controls playsinline preload="metadata" src="/job/' + jobId + '/video"></video>' +
            '<canvas id="ns-split-canvas" class="ns-split-canvas"></canvas>' +
            '<canvas id="ns-box-canvas" class="ns-box-canvas"></canvas>' +
            '<div class="ns-box-bar" id="ns-box-bar" style="display:none;">' +
              '<button class="button is-small" type="button" data-box-action="done">Done</button>' +
              '<button class="button is-small" type="button" data-box-action="target" data-value="cam">Cam</button>' +
              '<button class="button is-small" type="button" data-box-action="target" data-value="game">Game</button>' +
              '<button class="button is-small" type="button" data-box-action="draw" id="ns-box-draw-btn">Draw new box</button>' +
            '</div>' +
            '<button id="ns-split-play" class="ns-split-play" type="button" title="Play/Pause">&#9654;</button>' +
            '<div class="ns-hook-overlay" id="ns-hook-overlay" style="display:none;"></div>' +
            '<div class="ns-logo-overlay" id="ns-logo-overlay" style="display:none;"></div>' +
            '<div class="ns-cta-overlay" id="ns-cta-overlay" style="display:none;"></div>' +
            '<div class="ns-caption-overlay" id="ns-caption-overlay"></div>' +
            '<div class="ns-progress-overlay"><div id="ns-progress-fill"></div></div>' +
            '<div class="ns-overlay-layer" id="ns-overlay-layer"></div>' +
          '</div>' +
          '<div class="ns-timeline" id="ns-timeline" title="Drag playhead to scrub; drag piece edges to trim"></div>' +
          '<div class="ns-preview-meta"><span id="ns-time-label">0:00</span> / <span>' + fmtTime(S.clip ? S.clip.end : job.duration) + '</span>' +
          '<span class="has-text-grey"> · preview uses the clip start/end and template; native render applies full filters</span>' +
          '<span class="has-text-grey"> · Space play/pause · J/K/L · S split · I/O trim · Ctrl+Z undo · ? keys</span></div>' +
        '</div>' +
        '<div class="ns-editor-col">' +
          '<div class="buttons ns-tabs" id="ns-tabs">' + tabs + '</div>' +
          '<div class="box ns-panel" id="ns-panel"></div>' +
        '</div>' +
      '</div>' +
      '<div class="ns-keys-overlay" id="ns-keys-overlay" hidden>' +
        '<div class="ns-keys-card box">' +
          '<h3 class="title is-6">Keyboard shortcuts</h3>' +
          '<ul class="is-size-7">' +
            '<li><kbd>Space</kbd> play/pause &nbsp; <kbd>K</kbd> stop &nbsp; <kbd>J</kbd>/<kbd>L</kbd> -/+2s</li>' +
            '<li><kbd>&larr;</kbd>/<kbd>&rarr;</kbd> step 1 frame &nbsp; <kbd>S</kbd> split piece at playhead</li>' +
            '<li><kbd>I</kbd> set clip start &nbsp; <kbd>O</kbd> set clip end &nbsp; <kbd>E</kbd> render</li>' +
            '<li><kbd>Delete</kbd>/<kbd>Backspace</kbd> remove selected piece</li>' +
            '<li><kbd>Ctrl</kbd>+<kbd>Z</kbd> undo &nbsp; <kbd>Ctrl</kbd>+<kbd>Shift</kbd>+<kbd>Z</kbd> redo</li>' +
            '<li><kbd>?</kbd> toggle this help &nbsp; <kbd>Esc</kbd> close</li>' +
          '</ul>' +
          '<div class="buttons are-small mt-3"><button class="button is-small" type="button" id="ns-keys-close">Close</button></div>' +
        '</div>' +
      '</div>';

    S.video = $('ns-video');
    S.panel = $('ns-panel');
    S.video.addEventListener('timeupdate', onVideoTime);
    S.video.addEventListener('loadedmetadata', function () { onVideoTime(); renderTimelineStrip(); });
    S.video.addEventListener('play', function () { updateSplitPlayLabel(); startSplitLoop(); });
    S.video.addEventListener('pause', updateSplitPlayLabel);
    S.video.addEventListener('ended', updateSplitPlayLabel);
    var splitCanvasEl = $('ns-split-canvas');
    if (splitCanvasEl) splitCanvasEl.addEventListener('click', togglePreviewPlay);
    var splitPlayEl = $('ns-split-play');
    if (splitPlayEl) splitPlayEl.addEventListener('click', function (ev) { ev.stopPropagation(); togglePreviewPlay(); });
    var boxCanvasEl = $('ns-box-canvas');
    if (boxCanvasEl) bindBoxEditorEvents(boxCanvasEl);
    var boxBarEl = $('ns-box-bar');
    if (boxBarEl) boxBarEl.addEventListener('click', function (ev) {
      var b = ev.target.closest('[data-box-action]');
      if (!b) return;
      ev.stopPropagation();
      handleBoxAction(b.dataset.boxAction, b.dataset.value);
    });
    var tlEl = $('ns-timeline');
    if (tlEl) bindTimelineEvents(tlEl);
    var keysClose = $('ns-keys-close');
    if (keysClose) keysClose.addEventListener('click', function () { S.showKeys = false; var el = $('ns-keys-overlay'); if (el) el.hidden = true; });
    $('ns-tabs').addEventListener('click', function (ev) {
      var b = ev.target.closest('button[data-tab]');
      if (!b) return;
      S.tab = b.dataset.tab;
      Array.prototype.forEach.call(document.querySelectorAll('#ns-tabs button'), function (x) {
        x.classList.toggle('is-info', x.dataset.tab === S.tab);
        x.classList.toggle('is-light', x.dataset.tab !== S.tab);
      });
      renderPanel();
    });
    $('ns-clip-select').addEventListener('change', function (ev) {
      var id = ev.target.value;
      var found = (S.boot.suggestions || []).find(function (s) { return String(s.id) === id; });
      if (found) selectClip(found);
    });
    $('ns-undo-btn').addEventListener('click', undo);
    $('ns-redo-btn').addEventListener('click', redo);
    bindPanelEvents();
    updateHistoryButtons();
  }

  function selectClip(clip) {
    S.clip = clip;
    var start = Number(clip.start || 0);
    var end = Number(clip.end || (S.boot.job.duration || 10));
    var base = defaultCfg(clip, S.boot);
    base.start = start; base.end = end;
    S.cfg = applyEditConfig(base, clip.editConfig);
    S.coach = (clip.aiMeta && clip.aiMeta.coach) || null;
    var sel = $('ns-clip-select');
    if (sel && clip.id) sel.value = String(clip.id);
    if (S.video) {
      try { S.video.currentTime = S.cfg.start + 0.05; } catch (e) { /* ignore */ }
    }
    if (clip.synthetic) {
      var warn = document.createElement('div');
      warn.className = 'notification is-warning is-light is-size-7 mt-2';
      warn.textContent = 'No AI suggestions yet - editing the whole video in preview mode. Create a manual clip from the Transcript tab or run analysis on the job page to save edits and render.';
      var p = $('ns-panel');
      if (p) p.parentNode.insertBefore(warn, p);
    }
    S.undoStack = []; S.redoStack = []; S.lastHistoryKey = ''; S.lastHistoryAt = 0; S.searchMatches = [];
    S.previewGroupKey = ''; S.previewWordEls = []; S.previewEmojiEl = null; S.previewWordData = [];
    S.selectedPiece = null;
    renderPanel();
    renderTimelineStrip();
    onVideoTime();
    updateHistoryButtons();
  }

  // ─── Preview ────────────────────────────────────────────

  function effectivePieces() {
    var c = S.cfg;
    if (c.pieces && c.pieces.length) return c.pieces.slice().sort(function (a, b) { return a.start - b.start; });
    return [{ start: Number(c.start), end: Number(c.end), speed: 1, volume: 1 }];
  }

  function outToSrcTime(outT) {
    var pieces = effectivePieces();
    var acc = 0;
    for (var i = 0; i < pieces.length; i++) {
      var p = pieces[i];
      var speed = clamp(Number(p.speed) || 1, 0.5, 3);
      var d = (p.end - p.start) / speed;
      if (outT <= acc + d) return p.start + (outT - acc) * speed;
      acc += d;
    }
    return pieces.length ? pieces[pieces.length - 1].end - 0.02 : outT;
  }

  function srcToOutTime(srcT) {
    var pieces = effectivePieces();
    var acc = 0;
    for (var i = 0; i < pieces.length; i++) {
      var p = pieces[i];
      var speed = clamp(Number(p.speed) || 1, 0.5, 3);
      if (srcT < p.start) return acc;
      if (srcT <= p.end) return acc + (srcT - p.start) / speed;
      acc += (p.end - p.start) / speed;
    }
    return acc;
  }

  function totalOutDur() {
    return effectivePieces().reduce(function (a, p) {
      return a + (p.end - p.start) / Math.max(0.5, Number(p.speed) || 1);
    }, 0);
  }

  function clipWords() {
    var out = [];
    var words = (S.boot && S.boot.words) || [];
    for (var i = 0; i < words.length; i++) {
      var w = words[i];
      var mid = (w.s + w.e) / 2;
      if (mid >= S.cfg.start - 0.05 && mid <= S.cfg.end + 0.05) {
        out.push({ i: i, w: w.w, s: w.s, e: w.e });
      }
    }
    return out;
  }

  function normalizedWord(w) {
    return String(w || '').toLowerCase().replace(/[^a-z0-9']/g, '');
  }

  function isKeyword(norm, list) {
    if (!norm) return false;
    if (/^\d+$/.test(norm)) return true;
    for (var i = 0; i < (list || []).length; i++) {
      if (normalizedWord(list[i]) === norm) return true;
    }
    return false;
  }

  function previewEmojiMap(words, c) {
    var map = {};
    if (!c.emojis) return map;
    var lookup = {};
    (c.emojisList || []).forEach(function (e) {
      var n = normalizedWord(e && e.word);
      if (n && e.emoji) lookup[n] = e.emoji;
    });
    var maxEmo = Math.max(1, Math.round((Number(c.end) - Number(c.start)) / 7));
    var used = {}, lastEmo = -9, count = 0;
    words.forEach(function (w) {
      var n = normalizedWord(w.w);
      var emoji = lookup[n];
      if (!emoji) return;
      if (count >= maxEmo || w.s - lastEmo <= 4 || used[emoji]) return;
      map[w.i] = emoji;
      used[emoji] = true;
      lastEmo = w.s;
      count++;
    });
    return map;
  }

  function previewCaptionGroups(words, tpl) {
    var per = tpl.per || 3;
    var groups = [], cur = [];
    for (var i = 0; i < words.length; i++) {
      cur.push(words[i]);
      var w = words[i];
      var next = words[i + 1];
      var punct = /[.!?,]$/.test(String(w.w || ''));
      if (cur.length >= per
          || (punct && cur.length >= Math.min(2, per))
          || (next && next.s - w.e > 0.6)) {
        groups.push(cur);
        cur = [];
      }
    }
    if (cur.length) groups.push(cur);
    return groups;
  }

  function renderCaptionPreview(capEl, c, vt, outT) {
    var wrap = $('ns-preview-wrap');
    var pw = wrap ? (wrap.clientWidth || 480) : 480;
    var tpl = templateDef(c.template);
    var words = clipWords();
    var groups = previewCaptionGroups(words, tpl);
    var activeIdx = -1, activeGroup = null;
    for (var gi = 0; gi < groups.length; gi++) {
      var grp = groups[gi];
      var gs = grp[0].s, ge = grp[grp.length - 1].e;
      var nextStart = gi + 1 < groups.length ? groups[gi + 1][0].s : ge + 0.5;
      var showEnd = Math.min(nextStart, ge + 0.7);
      if (vt >= gs - 0.05 && vt < showEnd) { activeIdx = gi; activeGroup = grp; break; }
    }
    if (!activeGroup) {
      capEl.innerHTML = '';
      capEl.style.display = 'none';
      S.previewGroupKey = '';
      return;
    }
    capEl.style.display = 'block';
    var sizePct = clamp(Number(c.size) || 100, 40, 220);
    var sizePx = Math.max(10, pw * 0.088 * (sizePct / 100) * (Number(tpl.scale) || 1));
    capEl.style.fontSize = sizePx + 'px';
    capEl.style.fontFamily = '"' + (tpl.previewFamily || 'Montserrat') + '", sans-serif';
    capEl.style.fontWeight = String(tpl.previewWeight || 900);
    capEl.style.lineHeight = String(tpl.lineHeight || 1.2);
    capEl.style.letterSpacing = tpl.spacing ? (tpl.spacing * sizePx).toFixed(2) + 'px' : '0';
    var pos = clamp(Number(c.pos) || 70, 10, 95);
    var cy = c.layout === 'split' ? 50 : pos;
    capEl.style.top = cy + '%';
    capEl.style.bottom = 'auto';
    var deg = tpl.tilt ? ((activeIdx % 3) - 1) * 0.035 * 180 / Math.PI : 0;
    var pill = !!tpl.pill;
    capEl.style.background = pill ? 'rgba(0,0,0,.62)' : 'transparent';
    capEl.style.padding = pill ? '.3em .95em' : '0';
    capEl.style.borderRadius = pill ? '.35em' : '0';
    capEl.style.left = pill ? '50%' : '8%';
    capEl.style.right = pill ? 'auto' : '8%';
    capEl.style.transform = (pill ? 'translate(-50%,-50%)' : 'translateY(-50%)')
      + (Math.abs(deg) > 0.01 ? ' rotate(' + deg.toFixed(2) + 'deg)' : '');

    var emojiMap = previewEmojiMap(words, c);
    var groupSig = [activeIdx, c.template, c.upper, c.keywords, c.emojis, c.fg, c.hi, c.hi2,
      JSON.stringify(c.keywordList || []), JSON.stringify(c.emojisList || []), JSON.stringify(c.wordEdits || {}),
      activeGroup.map(function (w) { return w.i + ':' + w.s + ':' + w.e; }).join(',')].join('|');
    var isNew = groupSig !== S.previewGroupKey;
    if (isNew) {
      var kwIdx = 0;
      var html = '';
      S.previewWordData = [];
      var groupEmojiWord = null;
      activeGroup.forEach(function (w) {
        if (!groupEmojiWord && emojiMap[w.i]) groupEmojiWord = w;
      });
      if (groupEmojiWord) html += '<span class="ns-pre-emoji" data-s="' + groupEmojiWord.s + '"></span>';
      activeGroup.forEach(function (w) {
        var idx = String(w.i);
        var text = Object.prototype.hasOwnProperty.call(c.wordEdits || {}, idx) ? c.wordEdits[idx] : w.w;
        text = String(text == null ? '' : text);
        if (c.upper) text = text.toUpperCase();
        else if (tpl.lower) text = text.toLowerCase();
        var norm = normalizedWord(w.w);
        var kw = !!c.keywords && isKeyword(norm, c.keywordList || []);
        var kwColor = kw ? ((tpl.altKw && (kwIdx++ % 2 === 1)) ? c.hi : c.hi2) : '';
        S.previewWordData.push({ w: w, text: text, kw: kw, kwColor: kwColor });
        html += '<span class="ns-pre-word">' + esc(text) + '</span>';
      });
      capEl.innerHTML = html;
      S.previewWordEls = Array.prototype.slice.call(capEl.querySelectorAll('.ns-pre-word'));
      S.previewEmojiEl = capEl.querySelector('.ns-pre-emoji');
      capEl.classList.remove('ns-anim-pop', 'ns-anim-fade', 'ns-anim-slide');
      if (tpl.entry === 'pop') capEl.classList.add('ns-anim-pop');
      else if (tpl.entry === 'fade') capEl.classList.add('ns-anim-fade');
      else if (tpl.entry === 'slide') capEl.classList.add('ns-anim-slide');
      S.previewGroupKey = groupSig;
    }

    if (S.previewEmojiEl) {
      var activeEmoji = null;
      activeGroup.forEach(function (w) {
        if (!activeEmoji && emojiMap[w.i] && vt >= w.s - 0.05) activeEmoji = w;
      });
      S.previewEmojiEl.textContent = activeEmoji ? emojiMap[activeEmoji.i] : '';
      S.previewEmojiEl.classList.toggle('on', !!activeEmoji);
    }

    var strokePx = (Number(tpl.stroke) || 0) * sizePx;
    (S.previewWordData || []).forEach(function (meta, j) {
      var el = S.previewWordEls[j];
      if (!el) return;
      var w = meta.w;
      var spoken = vt >= w.s - 0.02;
      var active = spoken && vt < w.e + 0.04;
      var color = c.fg || '#ffffff';
      if (meta.kw) color = meta.kwColor;
      else if (active && tpl.activeColor) color = c.hi;
      var scale = 1;
      if (meta.kw && tpl.kwScale) scale *= (1 + tpl.kwScale);
      if (active && tpl.activeScale) scale *= (1 + tpl.activeScale);
      var bg = 'transparent', pad = '0', radius = '0', stroke = strokePx > 0.1 ? strokePx.toFixed(1) + 'px #000' : '0';
      var transform = 'scale(' + scale.toFixed(3) + ')';
      if (tpl.box && active) {
        bg = meta.kw ? c.hi2 : c.hi;
        color = tpl.boxTextBlack === false ? c.fg : '#000000';
        pad = '0 .2em';
        radius = '.18em';
        stroke = '0';
        transform = 'rotate(-1.7deg) scale(' + scale.toFixed(3) + ')';
      }
      el.style.color = color;
      el.style.background = bg;
      el.style.padding = pad;
      el.style.borderRadius = radius;
      el.style.webkitTextStroke = stroke;
      el.style.transform = transform;
      el.style.opacity = (tpl.reveal && !spoken) ? '0' : ((tpl.dim && !spoken) ? '0.45' : '1');
      el.style.display = (tpl.reveal && !spoken) ? 'none' : 'inline-block';
      var shadow = '';
      if (tpl.glow && (active || meta.kw)) {
        shadow = '0 0 ' + (sizePx * 0.6).toFixed(1) + 'px ' + color + ', 0 0 ' + (sizePx * 0.27).toFixed(1) + 'px ' + color;
      } else if (tpl.shadow) {
        shadow = '0 ' + (sizePx * tpl.shadow).toFixed(1) + 'px ' + (sizePx * 0.25).toFixed(1) + 'px rgba(0,0,0,.55)';
      }
      el.style.textShadow = shadow;
      if (tpl.underline && meta.kw && spoken) {
        el.style.textDecoration = 'underline';
        el.style.textDecorationColor = c.hi2;
        el.style.textDecorationThickness = Math.max(2, sizePx * 0.11).toFixed(1) + 'px';
        el.style.textUnderlineOffset = (sizePx * 0.1).toFixed(1) + 'px';
      } else {
        el.style.textDecoration = 'none';
      }
    });
  }

  function trackingAt(t) {
    var samples = S.tracking && S.tracking.samples;
    if (!samples || !samples.length) return null;
    if (t <= samples[0].t) return { x: samples[0].x, y: samples[0].y };
    var last = samples[samples.length - 1];
    if (t >= last.t) return { x: last.x, y: last.y };
    for (var i = 1; i < samples.length; i++) {
      if (samples[i].t >= t) {
        var a = samples[i - 1], b = samples[i];
        var span = Math.max(0.0001, b.t - a.t);
        var k = clamp((t - a.t) / span, 0, 1);
        return { x: a.x + (b.x - a.x) * k, y: a.y + (b.y - a.y) * k };
      }
    }
    return { x: last.x, y: last.y };
  }

  function defaultSplitBoxes() {
    return {
      cam: { x: 0.25, y: 0.02, w: 0.5, h: 0.42 },
      game: { x: 0.0, y: 0.35, w: 1.0, h: 0.65 }
    };
  }

  function splitBoxesFor(c) {
    var d = defaultSplitBoxes();
    var sb = S.tracking && S.tracking.splitBoxes;
    var cam = c.camBox || (sb && sb.cam) || d.cam;
    var game = c.gameBox || (sb && sb.game) || d.game;
    return { cam: cam, game: game };
  }

  function coverSourceRect(box, panelW, panelH, vw, vh) {
    var bx = clamp(Number(box.x) || 0, 0, 1) * vw;
    var by = clamp(Number(box.y) || 0, 0, 1) * vh;
    var bw = Math.max(0.001, clamp(Number(box.w) || 0.5, 0, 1) * vw);
    var bh = Math.max(0.001, clamp(Number(box.h) || 0.5, 0, 1) * vh);
    var scale = Math.max(panelW / bw, panelH / bh);
    var sx = bx + ((bw * scale - panelW) / 2) / scale;
    var sy = by + ((bh * scale - panelH) / 2) / scale;
    var sw = panelW / scale;
    var sh = panelH / scale;
    sx = clamp(sx, 0, Math.max(0, vw - sw));
    sy = clamp(sy, 0, Math.max(0, vh - sh));
    return { sx: sx, sy: sy, sw: Math.min(sw, vw), sh: Math.min(sh, vh) };
  }

  function drawBoxPanel(ctx, video, box, dx, dy, dw, dh) {
    if (!(dw > 0 && dh > 0)) return;
    var r = coverSourceRect(box, dw, dh, video.videoWidth, video.videoHeight);
    ctx.drawImage(video, r.sx, r.sy, r.sw, r.sh, dx, dy, dw, dh);
  }

  function drawSplitPreview(c) {
    var canvas = $('ns-split-canvas');
    var wrap = $('ns-preview-wrap');
    if (!canvas || !wrap || !S.video) return;
    if (c.layout !== 'split' || !S.video.videoWidth || !S.video.videoHeight) {
      canvas.style.display = 'none';
      return;
    }
    var w = Math.max(2, Math.round(wrap.clientWidth || 360));
    var h = Math.max(2, Math.round(wrap.clientHeight || 640));
    if (canvas.width !== w || canvas.height !== h) { canvas.width = w; canvas.height = h; }
    canvas.style.display = 'block';
    var ctx = canvas.getContext('2d');
    if (!ctx) return;
    ctx.fillStyle = '#000';
    ctx.fillRect(0, 0, w, h);
    var pct = clamp(Number(c.camSplitPct) || 50, 20, 80);
    var topH = Math.round(h * pct / 100);
    var botH = h - topH;
    var boxes = splitBoxesFor(c);
    var topBox = c.splitCamTop === false ? boxes.game : boxes.cam;
    var botBox = c.splitCamTop === false ? boxes.cam : boxes.game;
    try {
      drawBoxPanel(ctx, S.video, topBox, 0, 0, w, topH);
      drawBoxPanel(ctx, S.video, botBox, 0, topH, w, botH);
    } catch (e) {
      console.warn('[studio] split preview draw failed:', e);
    }
  }

  function applyPreviewReframe(c, vt) {
    var video = S.video, wrap = $('ns-preview-wrap');
    if (!video || !wrap) return;
    if (c.layout === 'split') {
      video.style.position = '';
      video.style.left = ''; video.style.top = '';
      video.style.width = '100%'; video.style.height = '100%';
      video.style.transform = ''; video.style.transformOrigin = '';
      video.style.objectPosition = '';
      video.style.objectFit = 'cover';
      if (S.boxEditMode) {
        var splitCanvas = $('ns-split-canvas');
        if (splitCanvas) splitCanvas.style.display = 'none';
        drawBoxEditor(c);
      } else {
        var boxCanvas = $('ns-box-canvas');
        if (boxCanvas) boxCanvas.style.display = 'none';
        drawSplitPreview(c);
      }
      updateBoxEditorUi();
      return;
    }
    var canvas = $('ns-split-canvas');
    if (canvas) canvas.style.display = 'none';
    var boxCanvas2 = $('ns-box-canvas');
    if (boxCanvas2) boxCanvas2.style.display = 'none';
    updateBoxEditorUi();
    if (c.layout === 'fit') {
      video.style.position = ''; video.style.left = ''; video.style.top = '';
      video.style.width = '100%'; video.style.height = '100%';
      video.style.transform = ''; video.style.transformOrigin = '';
      video.style.objectPosition = '';
      video.style.objectFit = 'contain';
      return;
    }
    // Auto/fill: mirror AutoReframe crop math. object-position percentages on a
    // cover-fit video map exactly to FFmpeg crop=(in_w-out_w)*fraction, and keeps
    // the native video controls inside the preview box.
    var vw = video.videoWidth, vh = video.videoHeight;
    var ww = wrap.clientWidth || 0, wh = wrap.clientHeight || 0;
    if (!vw || !vh || !ww || !wh) return;
    var zoom = c.zoom > 100 ? Number(c.zoom) / 100 : 1;
    var scale = Math.max(ww / vw, wh / vh) * zoom;
    var scaledW = vw * scale, scaledH = vh * scale;
    var center = trackingAt(vt) || { x: 0.5, y: 0.5 };
    var leftFrac = scaledW > ww + 0.5 ? clamp((center.x * scaledW - ww / 2) / (scaledW - ww), 0, 1) : 0.5;
    var topFrac = scaledH > wh + 0.5 ? clamp((center.y * scaledH - wh / 2) / (scaledH - wh), 0, 1) : 0.5;
    video.style.position = '';
    video.style.left = ''; video.style.top = '';
    video.style.width = '100%'; video.style.height = '100%';
    video.style.objectFit = 'cover';
    video.style.objectPosition = (leftFrac * 100).toFixed(2) + '% ' + (topFrac * 100).toFixed(2) + '%';
    if (zoom > 1.001) {
      video.style.transformOrigin = (center.x * 100).toFixed(2) + '% ' + (center.y * 100).toFixed(2) + '%';
      video.style.transform = 'scale(' + zoom.toFixed(3) + ')';
    } else {
      video.style.transform = '';
      video.style.transformOrigin = '';
    }
  }

  function updateSplitPlayLabel() {
    var btn = $('ns-split-play');
    if (!btn) return;
    btn.style.display = S.cfg && S.cfg.layout === 'split' && !S.boxEditMode ? 'flex' : 'none';
    var playing = S.video && !S.video.paused && !S.video.ended;
    btn.innerHTML = playing ? '&#10074;&#10074;' : '&#9654;';
    btn.title = playing ? 'Pause' : 'Play';
  }

  function togglePreviewPlay() {
    if (!S.video) return;
    if (S.video.paused) {
      if (S.cfg && (S.video.currentTime < S.cfg.start || S.video.currentTime >= S.cfg.end - 0.05)) {
        S.video.currentTime = S.cfg.start + 0.02;
      }
      S.video.play().catch(function (e) { console.warn('[studio] play failed', e); });
    } else {
      S.video.pause();
    }
  }

  function startSplitLoop() {
    if (S.splitRaf) cancelAnimationFrame(S.splitRaf);
    S.splitRaf = 0;
    if (!S.cfg || !S.video) return;
    var tick = function () {
      S.splitRaf = 0;
      if (!S.cfg || !S.video || S.video.paused || S.video.ended) return;
      applyPreviewReframe(S.cfg, S.video.currentTime);
      updateTimelinePlayhead();
      S.splitRaf = requestAnimationFrame(tick);
    };
    S.splitRaf = requestAnimationFrame(tick);
  }

  // ─── Direct split-box manipulation (preview canvas) ─────

  function boxCornerPoints(x, y, w, h) {
    return [[x, y], [x + w, y], [x + w, y + h], [x, y + h]];
  }

  function materializeBox(which) {
    var c = S.cfg;
    if (!c) return null;
    if (!c[which]) {
      var b = splitBoxesFor(c);
      var src = which === 'camBox' ? b.cam : b.game;
      c[which] = { x: Number(src.x) || 0, y: Number(src.y) || 0,
        w: Number(src.w) || 0.5, h: Number(src.h) || 0.5 };
    }
    return c[which];
  }

  function updateBoxEditorUi() {
    var on = !!(S.cfg && S.cfg.layout === 'split' && S.boxEditMode);
    var bar = $('ns-box-bar');
    if (bar) {
      bar.style.display = on ? 'flex' : 'none';
      Array.prototype.forEach.call(bar.querySelectorAll('[data-box-action="target"]'), function (b) {
        b.classList.toggle('is-info', b.dataset.value === S.boxTarget);
        b.classList.toggle('is-light', b.dataset.value !== S.boxTarget);
      });
      var drawBtn = $('ns-box-draw-btn');
      if (drawBtn) {
        drawBtn.textContent = S.drawBoxMode ? 'Drawing...' : 'Draw new box';
        drawBtn.classList.toggle('is-info', S.drawBoxMode);
        drawBtn.classList.toggle('is-light', !S.drawBoxMode);
      }
    }
  }

  function drawBoxEditor(c) {
    var canvas = $('ns-box-canvas'), wrap = $('ns-preview-wrap'), video = S.video;
    if (!canvas || !wrap || !video) return;
    if (!(c && c.layout === 'split' && S.boxEditMode && video.videoWidth && video.videoHeight)) {
      canvas.style.display = 'none';
      return;
    }
    canvas.style.display = 'block';
    var w = Math.max(2, Math.round(wrap.clientWidth || 360));
    var h = Math.max(2, Math.round(wrap.clientHeight || 640));
    if (canvas.width !== w || canvas.height !== h) { canvas.width = w; canvas.height = h; }
    var ctx = canvas.getContext('2d');
    if (!ctx) return;
    ctx.fillStyle = '#000';
    ctx.fillRect(0, 0, w, h);
    var vw = video.videoWidth, vh = video.videoHeight;
    var scale = Math.min(w / vw, h / vh);
    var dw = vw * scale, dh = vh * scale;
    var ox = (w - dw) / 2, oy = (h - dh) / 2;
    S.boxRect = { ox: ox, oy: oy, dw: dw, dh: dh, w: w, h: h };
    try { ctx.drawImage(video, 0, 0, vw, vh, ox, oy, dw, dh); } catch (e) { /* video not ready */ }
    ctx.fillStyle = 'rgba(0,0,0,0.35)';
    ctx.fillRect(0, 0, w, h);
    var boxes = splitBoxesFor(c);
    ['cam', 'game'].forEach(function (kind) {
      var box = kind === 'cam' ? (c.camBox || boxes.cam) : (c.gameBox || boxes.game);
      if (!box) return;
      var bx = ox + clamp(Number(box.x) || 0, 0, 1) * dw;
      var by = oy + clamp(Number(box.y) || 0, 0, 1) * dh;
      var bw = Math.max(2, (Number(box.w) || 0.05) * dw);
      var bh = Math.max(2, (Number(box.h) || 0.05) * dh);
      var selected = S.boxTarget === kind;
      var color = kind === 'cam' ? '#ffd600' : '#3aa0ff';
      ctx.fillStyle = kind === 'cam'
        ? (selected ? 'rgba(255,214,0,0.20)' : 'rgba(255,214,0,0.10)')
        : (selected ? 'rgba(58,160,255,0.20)' : 'rgba(58,160,255,0.10)');
      ctx.fillRect(bx, by, bw, bh);
      ctx.strokeStyle = color;
      ctx.lineWidth = selected ? 3 : 2;
      if (!selected) ctx.setLineDash([6, 4]);
      ctx.strokeRect(bx, by, bw, bh);
      ctx.setLineDash([]);
      ctx.fillStyle = color;
      ctx.font = 'bold 12px sans-serif';
      ctx.fillText(kind === 'cam' ? 'CAM' : 'GAME', bx + 5, Math.max(14, by + 16));
      if (selected && !S.drawBoxMode) {
        var pts = boxCornerPoints(bx, by, bw, bh);
        ctx.fillStyle = '#ffffff';
        ctx.strokeStyle = color;
        ctx.lineWidth = 2;
        pts.forEach(function (p) {
          ctx.fillRect(p[0] - 7, p[1] - 7, 14, 14);
          ctx.strokeRect(p[0] - 7, p[1] - 7, 14, 14);
        });
      }
    });
    if (S.drawBoxMode) {
      var msg = 'Drag to draw ' + (S.boxTarget === 'cam' ? 'FACE CAM' : 'GAMEPLAY') + ' box';
      ctx.fillStyle = 'rgba(0,0,0,0.7)';
      ctx.fillRect(8, 8, Math.min(w - 16, 220), 26);
      ctx.fillStyle = '#ffffff';
      ctx.font = 'bold 12px sans-serif';
      ctx.fillText(msg, 14, 26);
    }
  }

  function canvasPointNorm(ev, canvas) {
    var rect = canvas.getBoundingClientRect();
    var cx = (ev.clientX - rect.left) * (canvas.width / Math.max(1, rect.width));
    var cy = (ev.clientY - rect.top) * (canvas.height / Math.max(1, rect.height));
    var br = S.boxRect || { ox: 0, oy: 0, dw: canvas.width, dh: canvas.height };
    return {
      nx: clamp((cx - br.ox) / Math.max(1, br.dw), 0, 1),
      ny: clamp((cy - br.oy) / Math.max(1, br.dh), 0, 1),
      cx: cx, cy: cy
    };
  }

  function syncBoxInputs() {
    if (!S.cfg || !S.panel) return;
    ['cam', 'game'].forEach(function (kind) {
      var box = kind === 'cam' ? S.cfg.camBox : S.cfg.gameBox;
      ['x', 'y', 'w', 'h'].forEach(function (k) {
        var inp = S.panel.querySelector('[data-box="' + kind + '"][data-key="' + k + '"]');
        if (inp && box) inp.value = Number(box[k]).toFixed(3).replace(/0+$/, '').replace(/\.$/, '');
      });
    });
  }

  function bindBoxEditorEvents(canvas) {
    canvas.addEventListener('pointerdown', function (ev) {
      if (!S.cfg || !S.boxEditMode || S.cfg.layout !== 'split') return;
      ev.preventDefault();
      var c = S.cfg;
      var pt = canvasPointNorm(ev, canvas);
      var br = S.boxRect;
      if (!br) return;
      var target = S.boxTarget;
      var boxes = splitBoxesFor(c);
      if (S.drawBoxMode) {
        var drawWhich = target === 'cam' ? 'camBox' : 'gameBox';
        recordHistory('boxdraw');
        c[drawWhich] = { x: pt.nx, y: pt.ny, w: 0.05, h: 0.05 };
        S.boxDrag = { mode: 'draw', target: target, startNx: pt.nx, startNy: pt.ny };
        try { canvas.setPointerCapture(ev.pointerId); } catch (e) { /* ignore */ }
        syncBoxInputs();
        drawBoxEditor(c);
        return;
      }
      var selBox = target === 'cam' ? (c.camBox || boxes.cam) : (c.gameBox || boxes.game);
      if (selBox) {
        var bx = br.ox + selBox.x * br.dw, by = br.oy + selBox.y * br.dh;
        var bw = selBox.w * br.dw, bh = selBox.h * br.dh;
        var pts = boxCornerPoints(bx, by, bw, bh);
        for (var i = 0; i < pts.length; i++) {
          if (Math.hypot(pt.cx - pts[i][0], pt.cy - pts[i][1]) <= 18) {
            var which = target === 'cam' ? 'camBox' : 'gameBox';
            var box0 = materializeBox(which);
            recordHistory('boxhandle');
            S.boxDrag = { mode: 'resize', target: target, corner: i,
              startBox: { x: box0.x, y: box0.y, w: box0.w, h: box0.h } };
            try { canvas.setPointerCapture(ev.pointerId); } catch (e) { /* ignore */ }
            drawBoxEditor(c);
            return;
          }
        }
      }
      var targets = [target, target === 'cam' ? 'game' : 'cam'];
      for (var ti = 0; ti < targets.length; ti++) {
        var tk = targets[ti];
        var b = tk === 'cam' ? (c.camBox || boxes.cam) : (c.gameBox || boxes.game);
        if (!b) continue;
        if (pt.nx >= b.x && pt.nx <= b.x + b.w && pt.ny >= b.y && pt.ny <= b.y + b.h) {
          S.boxTarget = tk;
          var which2 = tk === 'cam' ? 'camBox' : 'gameBox';
          var box2 = materializeBox(which2);
          recordHistory('boxmove');
          S.boxDrag = { mode: 'move', target: tk,
            startBox: { x: box2.x, y: box2.y, w: box2.w, h: box2.h },
            startNx: pt.nx, startNy: pt.ny };
          try { canvas.setPointerCapture(ev.pointerId); } catch (e) { /* ignore */ }
          updateBoxEditorUi();
          drawBoxEditor(c);
          return;
        }
      }
    });
    canvas.addEventListener('pointermove', function (ev) {
      if (!S.boxDrag || !S.cfg) return;
      ev.preventDefault();
      var pt = canvasPointNorm(ev, canvas);
      var d = S.boxDrag;
      var which = d.target === 'cam' ? 'camBox' : 'gameBox';
      var box = S.cfg[which] || { x: 0, y: 0, w: 0.2, h: 0.2 };
      if (d.mode === 'move') {
        box.x = clamp(d.startBox.x + (pt.nx - d.startNx), 0, 1 - d.startBox.w);
        box.y = clamp(d.startBox.y + (pt.ny - d.startNy), 0, 1 - d.startBox.h);
        box.w = d.startBox.w;
        box.h = d.startBox.h;
      } else if (d.mode === 'draw') {
        box.x = Math.min(d.startNx, pt.nx);
        box.y = Math.min(d.startNy, pt.ny);
        box.w = Math.max(0.05, Math.abs(pt.nx - d.startNx));
        box.h = Math.max(0.05, Math.abs(pt.ny - d.startNy));
        if (box.x + box.w > 1) box.x = 1 - box.w;
        if (box.y + box.h > 1) box.y = 1 - box.h;
      } else if (d.mode === 'resize') {
        var sb = d.startBox;
        var left = (d.corner === 0 || d.corner === 3);
        var top = (d.corner === 0 || d.corner === 1);
        var anchorX = left ? sb.x + sb.w : sb.x;
        var anchorY = top ? sb.y + sb.h : sb.y;
        var x1 = left ? pt.nx : anchorX, x2 = left ? anchorX : pt.nx;
        var y1 = top ? pt.ny : anchorY, y2 = top ? anchorY : pt.ny;
        var nx = clamp(Math.min(x1, x2), 0, 1), ny = clamp(Math.min(y1, y2), 0, 1);
        var nw = clamp(Math.abs(x2 - x1), 0.05, 1 - nx);
        var nh = clamp(Math.abs(y2 - y1), 0.05, 1 - ny);
        box.x = nx; box.y = ny; box.w = nw; box.h = nh;
      }
      S.cfg[which] = box;
      syncBoxInputs();
      drawBoxEditor(S.cfg);
    });
    function endDrag(ev) {
      if (!S.boxDrag) return;
      S.boxDrag = null;
      try { canvas.releasePointerCapture(ev.pointerId); } catch (e) { /* ignore */ }
      renderPanel();
      scheduleSave();
      onVideoTime();
    }
    canvas.addEventListener('pointerup', endDrag);
    canvas.addEventListener('pointercancel', endDrag);
  }

  function handleBoxAction(action, value) {
    var c = S.cfg;
    if (!c) return;
    if (action === 'done') {
      S.boxEditMode = false; S.drawBoxMode = false;
      renderPanel(); scheduleSave(); onVideoTime(); return;
    }
    if (action === 'target') {
      S.boxTarget = value === 'game' ? 'game' : 'cam';
      renderPanel(); drawBoxEditor(c); updateBoxEditorUi(); return;
    }
    if (action === 'draw') {
      S.drawBoxMode = !S.drawBoxMode;
      if (S.drawBoxMode && !S.boxEditMode) S.boxEditMode = true;
      renderPanel(); onVideoTime(); return;
    }
  }

  // ─── Timeline strip: piece trim handles + playhead scrub ───

  function ensurePieces() {
    var c = S.cfg;
    if (!c) return [];
    if (!c.pieces || !c.pieces.length) {
      c.pieces = effectivePieces().map(function (p) {
        return { start: Number(p.start), end: Number(p.end),
          speed: Number(p.speed) || 1, volume: p.volume == null ? 1 : Number(p.volume) };
      });
    }
    return c.pieces;
  }

  function timelineDuration() {
    var d = Number((S.boot && S.boot.job && S.boot.job.duration) || 0);
    if (S.video && isFinite(S.video.duration) && S.video.duration > 0) d = Math.max(d, S.video.duration);
    if (S.cfg) d = Math.max(d, Number(S.cfg.end) || 0);
    return Math.max(1, d || 1);
  }

  function syncClipBoundsFromPieces(c) {
    if (!c || !c.pieces || !c.pieces.length) return;
    var min = Infinity, max = 0;
    c.pieces.forEach(function (p) { min = Math.min(min, p.start); max = Math.max(max, p.end); });
    if (isFinite(min)) c.start = min;
    if (isFinite(max)) c.end = max;
  }

  function renderTimelineStrip() {
    var el = $('ns-timeline');
    if (!el || !S.cfg) return;
    var c = S.cfg;
    var dur = timelineDuration();
    var raw = (c.pieces && c.pieces.length) ? c.pieces : effectivePieces();
    var items = raw.map(function (p, idx) { return { p: p, idx: idx }; })
      .sort(function (a, b) { return a.p.start - b.p.start; });
    var blocks = items.map(function (it) {
      var p = it.p;
      var left = clamp(p.start / dur, 0, 1) * 100;
      var width = Math.max(0.6, clamp((p.end - p.start) / dur, 0, 1) * 100);
      var sel = S.selectedPiece === it.idx ? ' is-selected' : '';
      return '<div class="ns-tl-block' + sel + '" data-piece-index="' + it.idx + '" style="left:' + left.toFixed(3)
        + '%;width:' + width.toFixed(3) + '%" title="' + esc(fmtTime(p.start) + '–' + fmtTime(p.end)) + '">' +
        '<span class="ns-tl-handle left" data-trim="start" data-index="' + it.idx + '" title="Drag to trim start"></span>' +
        '<span class="ns-tl-label">' + esc(Number(p.speed || 1).toFixed(2)) + 'x</span>' +
        '<span class="ns-tl-handle right" data-trim="end" data-index="' + it.idx + '" title="Drag to trim end"></span>' +
        '</div>';
    }).join('');
    var ticks = [0, 0.25, 0.5, 0.75, 1].map(function (f) {
      return '<span class="ns-tl-tick" style="left:' + (f * 100) + '%">' + fmtTime(f * dur) + '</span>';
    }).join('');
    el.innerHTML = ticks + '<div class="ns-tl-blocks">' + blocks + '</div>' +
      '<div class="ns-tl-playhead" id="ns-tl-playhead"></div>';
    updateTimelinePlayhead();
  }

  function updateTimelinePlayhead() {
    var ph = $('ns-tl-playhead');
    if (!ph || !S.cfg || !S.video) return;
    var dur = timelineDuration();
    var t = Number(S.video.currentTime) || 0;
    ph.style.left = (clamp(t / dur, 0, 1) * 100).toFixed(3) + '%';
  }

  function seekTimeline(clientX) {
    var tl = $('ns-timeline');
    if (!tl || !S.video) return;
    var rect = tl.getBoundingClientRect();
    var dur = timelineDuration();
    var ratio = clamp((clientX - rect.left) / Math.max(1, rect.width), 0, 1);
    var t = ratio * dur;
    if (S.video.duration && isFinite(S.video.duration)) t = Math.min(t, S.video.duration);
    try { S.video.currentTime = Math.max(0, t); } catch (e) { /* ignore */ }
    updateTimelinePlayhead();
    onVideoTime();
  }

  function bindTimelineEvents(tl) {
    tl.addEventListener('pointerdown', function (ev) {
      if (!S.cfg) return;
      var handle = ev.target.closest('[data-trim]');
      var block = ev.target.closest('.ns-tl-block[data-piece-index]');
      if (handle) {
        ev.preventDefault();
        ensurePieces();
        var idx = Number(handle.dataset.index);
        var p = S.cfg.pieces[idx];
        if (!p) return;
        recordHistory('tltrim');
        var rect = tl.getBoundingClientRect();
        S.selectedPiece = idx;
        S.tlDrag = { type: 'trim', edge: handle.dataset.trim, index: idx,
          startX: ev.clientX, width: Math.max(1, rect.width),
          orig: { start: p.start, end: p.end } };
        try { tl.setPointerCapture(ev.pointerId); } catch (e) { /* ignore */ }
        Array.prototype.forEach.call(tl.querySelectorAll('.ns-tl-block'), function (b) {
          b.classList.toggle('is-selected', Number(b.dataset.pieceIndex) === idx);
        });
        ev.stopPropagation();
        return;
      }
      if (block) {
        S.selectedPiece = Number(block.dataset.pieceIndex);
        Array.prototype.forEach.call(tl.querySelectorAll('.ns-tl-block'), function (b) {
          b.classList.toggle('is-selected', Number(b.dataset.pieceIndex) === S.selectedPiece);
        });
      }
      ev.preventDefault();
      var rect2 = tl.getBoundingClientRect();
      S.tlDrag = { type: 'scrub', width: Math.max(1, rect2.width), left: rect2.left };
      try { tl.setPointerCapture(ev.pointerId); } catch (e) { /* ignore */ }
      seekTimeline(ev.clientX);
    });
    tl.addEventListener('pointermove', function (ev) {
      if (!S.tlDrag || !S.cfg) return;
      ev.preventDefault();
      if (S.tlDrag.type === 'scrub') { seekTimeline(ev.clientX); return; }
      if (S.tlDrag.type === 'trim') {
        var c = S.cfg;
        var p = c.pieces[S.tlDrag.index];
        if (!p) return;
        var dur = timelineDuration();
        var delta = (ev.clientX - S.tlDrag.startX) / S.tlDrag.width * dur;
        if (S.tlDrag.edge === 'start') {
          p.start = clamp(S.tlDrag.orig.start + delta, 0, p.end - 0.25);
        } else {
          p.end = clamp(S.tlDrag.orig.end + delta, p.start + 0.25, dur);
        }
        var blockEl = tl.querySelector('.ns-tl-block[data-piece-index="' + S.tlDrag.index + '"]');
        if (blockEl) {
          blockEl.style.left = (clamp(p.start / dur, 0, 1) * 100).toFixed(3) + '%';
          blockEl.style.width = (Math.max(0.6, clamp((p.end - p.start) / dur, 0, 1) * 100)).toFixed(3) + '%';
          blockEl.title = fmtTime(p.start) + '–' + fmtTime(p.end);
        }
      }
    });
    function finish(ev) {
      if (!S.tlDrag) return;
      var d = S.tlDrag;
      S.tlDrag = null;
      try { tl.releasePointerCapture(ev.pointerId); } catch (e) { /* ignore */ }
      if (d.type === 'trim') {
        syncClipBoundsFromPieces(S.cfg);
        renderPanel();
        renderTimelineStrip();
        scheduleSave();
        onVideoTime();
      }
    }
    tl.addEventListener('pointerup', finish);
    tl.addEventListener('pointercancel', finish);
  }

  function onVideoTime() {
    if (!S.cfg || !S.video) return;
    var c = S.cfg;
    var vt = S.video.currentTime;
    applyPreviewReframe(c, vt);
    updateSplitPlayLabel();
    var outT = srcToOutTime(vt);
    var total = Math.max(0.1, totalOutDur());
    var label = $('ns-time-label');
    if (label) label.textContent = fmtTime(Math.max(0, outT)) + ' (src ' + fmtTime(vt) + ')';
    updateTimelinePlayhead();

    // progress bar
    var wrapEl = $('ns-preview-wrap');
    var pw = wrapEl ? (wrapEl.clientWidth || 480) : 480;
    var progEl = document.querySelector('.ns-progress-overlay');
    if (progEl && wrapEl) {
      progEl.style.height = Math.max(3, wrapEl.clientHeight * 0.007).toFixed(1) + 'px';
      progEl.style.display = c.progressBar ? 'block' : 'none';
    }
    var pfill = $('ns-progress-fill');
    if (pfill) {
      pfill.style.display = c.progressBar ? 'block' : 'none';
      pfill.style.width = (clamp(outT / total, 0, 1) * 100) + '%';
      pfill.style.background = c.hi || '#ffd600';
    }
    // hook overlay (Canvas drawHook: white rounded card, accent bar, Archivo Black)
    var hookEl = $('ns-hook-overlay');
    if (hookEl) {
      var showHook = c.hook && c.hookText && outT <= 3.2;
      hookEl.style.display = showHook ? 'block' : 'none';
      if (showHook) {
        var hs = Math.max(10, pw * 0.062);
        hookEl.textContent = String(c.hookText).toUpperCase();
        hookEl.style.background = '#ffffff';
        hookEl.style.color = '#0b0b0b';
        hookEl.style.fontFamily = '"Archivo Black", sans-serif';
        hookEl.style.fontWeight = '400';
        hookEl.style.fontSize = hs.toFixed(1) + 'px';
        hookEl.style.lineHeight = '1.18';
        hookEl.style.padding = (hs * 0.45).toFixed(1) + 'px ' + (hs * 0.7).toFixed(1) + 'px';
        hookEl.style.borderBottom = Math.max(2, hs * 0.22).toFixed(1) + 'px solid ' + (c.hi || '#ffd600');
        hookEl.style.borderRadius = Math.max(4, hs * 0.4).toFixed(1) + 'px';
        hookEl.style.width = 'max-content';
        hookEl.style.maxWidth = (pw * 0.78 + hs * 1.4).toFixed(1) + 'px';
        hookEl.style.textWrap = 'wrap';
        hookEl.style.opacity = outT > 2.8 ? String(clamp((3.2 - outT) / 0.4, 0, 1)) : '1';
      }
    }
    // cta overlay (Canvas drawBrand: Poppins ExtraBold pill, slides in with easeOutBack)
    var ctaEl = $('ns-cta-overlay');
    if (ctaEl) {
      var showCta = c.ctaOn && c.cta && outT >= Math.max(0, total - 2.4);
      ctaEl.style.display = showCta ? 'inline-block' : 'none';
      if (showCta) {
        var left = total - outT;
        var k = previewBack((2.4 - left) / 0.4);
        ctaEl.textContent = c.cta;
        ctaEl.style.background = c.hi || '#ffd600';
        ctaEl.style.color = '#0b0b0b';
        ctaEl.style.fontFamily = '"Poppins", sans-serif';
        ctaEl.style.fontWeight = '800';
        ctaEl.style.fontSize = Math.max(9, pw * 0.05).toFixed(1) + 'px';
        var ch = pw * 16 / 9;
        ctaEl.style.opacity = String(clamp((2.4 - left) / 0.25, 0, 1));
        ctaEl.style.transform = 'translateX(-50%) translateY(' + ((1 - k) * ch * 0.08).toFixed(1) + 'px)';
      }
    }
    // logo overlay
    var logoEl = $('ns-logo-overlay');
    if (logoEl) {
      var asset = (c.logoAssetId && (S.boot.assets || []).find(function (a) { return a.id === c.logoAssetId; }));
      var logoUrl = asset ? asset.url : (c.logoAssetId ? '/api/brand-kits/logo/' + encodeURIComponent(c.logoAssetId) : '');
      if (c.logoAssetId && logoUrl) {
        logoEl.style.display = 'block';
        logoEl.style.opacity = String((Number(c.logoOpacity) || 90) / 100);
        logoEl.style.width = (Number(c.logoSize) || 14) + '%';
        var pos = c.logoPos || 'tr';
        logoEl.style.top = pos.indexOf('t') >= 0 ? '4%' : '';
        logoEl.style.bottom = pos.indexOf('b') >= 0 ? '4%' : '';
        logoEl.style.left = pos.indexOf('l') >= 0 ? '4%' : '';
        logoEl.style.right = pos.indexOf('r') >= 0 ? '4%' : '';
        var img = logoEl.querySelector('img');
        if (!img || img.getAttribute('src') !== logoUrl) {
          logoEl.innerHTML = '<img src="' + esc(logoUrl) + '" alt="logo" style="width:100%;display:block;">';
        }
      } else logoEl.style.display = 'none';
    }
    // caption overlay (uses server-shared template specs + bundled fonts)
    var capEl = $('ns-caption-overlay');
    if (capEl) renderCaptionPreview(capEl, c, vt, outT);
    // overlays: text + shapes + media (images/video with full-screen or PiP)
    var ovLayer = $('ns-overlay-layer');
    if (ovLayer) {
      // Keep media elements cached so videos/images don't reload every timeupdate
      if (!S.mediaOverlayEls) S.mediaOverlayEls = {};
      var activeMedia = {};
      (c.overlays || []).forEach(function (ov, oi) {
        if (!/^(image|video|broll|logo)/.test(ov.type || '')) return;
        if (outT < (ov.start || 0) || outT > (ov.end == null ? total : ov.end)) return;
        var asset = (S.boot.assets || []).find(function (a) { return a.id === ov.assetId; });
        if (!asset) return;
        var isImage = /\.(png|jpe?g|webp|gif|bmp)$/i.test(asset.filename || '');
        var key = 'm' + oi + '_' + asset.id;
        activeMedia[key] = true;
        var el = S.mediaOverlayEls[key];
        if (!el) {
          el = document.createElement(isImage ? 'img' : 'video');
          if (isImage) el.src = asset.url;
          else { el.src = asset.url; el.muted = true; el.loop = true; el.playsInline = true; el.autoplay = true; }
          el.style.position = 'absolute';
          el.style.zIndex = ov.fullscreen ? '4' : '3';
          el.style.borderRadius = '8px';
          el.style.boxShadow = '0 4px 16px #0008';
          ovLayer.appendChild(el);
          S.mediaOverlayEls[key] = el;
        }
        el.style.display = 'block';
        if (ov.fullscreen) {
          el.style.left = '0'; el.style.top = '0'; el.style.width = '100%'; el.style.height = '100%';
          el.style.objectFit = 'cover';
        } else {
          var pct = Number(ov.sizePct) >= 20 ? Number(ov.sizePct) : 45;
          el.style.width = pct + '%';
          el.style.height = 'auto';
          el.style.left = (Number(ov.xPct) || 50) + '%';
          el.style.top = (Number(ov.yPct) || 20) + '%';
          el.style.transform = 'translate(-50%, 0)';
          el.style.objectFit = 'cover';
        }
      });
      Object.keys(S.mediaOverlayEls).forEach(function (k) {
        if (!activeMedia[k]) S.mediaOverlayEls[k].style.display = 'none';
      });
      // Remove text/shape children (media elements are cached separately)
      Array.prototype.slice.call(ovLayer.children).forEach(function (ch) {
        if (ch.tagName !== 'IMG' && ch.tagName !== 'VIDEO') ch.remove();
      });
      (c.overlays || []).forEach(function (ov) {
        if (outT < (ov.start || 0) || outT > (ov.end == null ? total : ov.end)) return;
        if (ov.type && /^(image|video|broll|logo)/.test(ov.type)) return;
        if (ov.type && /^(box|circle|arrow|underline)$/.test(ov.type)) {
          var box = document.createElement('div');
          box.style.position = 'absolute';
          box.style.left = (Number(ov.xPct) || 50) + '%';
          box.style.top = (Number(ov.yPct) || 30) + '%';
          box.style.width = '26%';
          box.style.height = '14%';
          box.style.transform = 'translate(-50%, 0)';
          if (ov.type === 'circle') box.style.borderRadius = '50%';
          box.style.border = '4px solid ' + (ov.color || '#ffd600');
          box.style.background = ov.type === 'box' || ov.type === 'underline' ? 'transparent' : 'transparent';
          ovLayer.appendChild(box);
          return;
        }
        var d = document.createElement('div');
        var ovPw = wrapEl ? (wrapEl.clientWidth || 480) : 480;
        var ovPh = ovPw * 16 / 9;
        var fam = (ov.type === 'title' || ov.type === 'number') ? '"Archivo Black"' : (ov.type === 'marker' ? '"Permanent Marker"' : '"Poppins"');
        d.style.position = 'absolute';
        d.style.left = (ov.xPct == null ? 50 : ov.xPct) + '%';
        d.style.top = (ov.yPct == null ? 20 : ov.yPct) + '%';
        d.style.transform = 'translate(-50%,0)';
        d.style.fontFamily = fam + ', sans-serif';
        d.style.fontWeight = (ov.type === 'title' || ov.type === 'number' || ov.type === 'marker') ? '400' : '700';
        d.style.fontSize = Math.max(8, ovPh * clamp(Number(ov.sizePct) || 5, 3, 20) / 100).toFixed(1) + 'px';
        d.style.color = ov.color || '#fff';
        d.style.textShadow = '0 2px 6px #000';
        if (ov.type === 'pill' || ov.type === 'subscribe' || ov.type === 'follow' || ov.type === 'badge' || ov.type === 'lowerthird') {
          d.style.background = ov.background || '#0b0b0b';
          d.style.color = ov.color || '#fff';
          d.style.padding = '4px 14px';
          d.style.borderRadius = '999px';
          d.style.textShadow = 'none';
        }
        d.textContent = ov.type === 'comment' ? '"' + (ov.text || '') + '"' : (ov.text || '');
        ovLayer.appendChild(d);
      });
    }
  }

  // ─── Panels ─────────────────────────────────────────────

  function option(value, label, current) {
    return '<option value="' + esc(value) + '"' + (String(current) === String(value) ? ' selected' : '') + '>' + esc(label) + '</option>';
  }
  function rangeRow(label, bind, min, max, step, value, suffix) {
    return '<div class="field"><label class="label is-small">' + esc(label) + ' <span class="has-text-grey" data-out="' + bind + '">' + esc(value) + (suffix || '') + '</span></label>' +
      '<input type="range" data-bind="' + bind + '" min="' + min + '" max="' + max + '" step="' + step + '" value="' + esc(value) + '" style="width:100%"></div>';
  }
  function checkboxRow(label, bind, checked) {
    return '<label class="checkbox is-size-7" style="display:block;margin:4px 0;"><input type="checkbox" data-bind="' + bind + '"' + (checked ? ' checked' : '') + '> ' + esc(label) + '</label>';
  }

  function renderPanel() {
    if (!S.panel || !S.cfg) return;
    var c = S.cfg;
    var html = '';
    if (S.tab === 'captions') {
      var tmap = templateMap();
      var tplBtns = Object.keys(tmap).map(function (k) {
        return '<button type="button" class="button is-small ' + (c.template === k ? 'is-info' : 'is-light') + '" data-action="template" data-value="' + k + '">' + esc(tmap[k].name) + '</button>';
      }).join(' ');
      var kws = (c.keywordList || []).join(', ');
      var emojisTxt = (c.emojisList || []).map(function (e) { return e.word + '=' + e.emoji; }).join(', ');
      var words = clipWords();
      var wordRows = words.map(function (w) {
        var val = Object.prototype.hasOwnProperty.call(c.wordEdits || {}, String(w.i)) ? c.wordEdits[String(w.i)] : w.w;
        return '<input class="input is-small" style="width:110px;display:inline-block;margin:2px;" data-word-edit="' + w.i + '" value="' + esc(val) + '" title="' + fmtTime(w.s) + '">';
      }).join('');
      var langOpts = ['original'].concat((S.boot && S.boot.translationLanguages) || []).map(function (l) { return option(l, l === 'original' ? 'Original' : l, 'original'); }).join('');
      html =
        '<h3 class="title is-6">Caption template</h3><div class="buttons are-small">' + tplBtns + '</div>' +
        '<div class="columns is-variable is-2"><div class="column"><label class="label is-small">Primary / active color</label><input type="color" data-bind="hi" value="' + esc(c.hi) + '"></div>' +
        '<div class="column"><label class="label is-small">Keyword color</label><input type="color" data-bind="hi2" value="' + esc(c.hi2) + '"></div>' +
        '<div class="column"><label class="label is-small">Text color</label><input type="color" data-bind="fg" value="' + esc(c.fg) + '"></div></div>' +
        rangeRow('Size %', 'size', 40, 220, 5, c.size, '%') +
        rangeRow('Vertical position %', 'pos', 10, 95, 1, c.pos, '%') +
        '<div class="columns"><div class="column">' + checkboxRow('Uppercase', 'upper', c.upper) + checkboxRow('Color keywords', 'keywords', c.keywords) + '</div>' +
        '<div class="column">' + checkboxRow('Emojis', 'emojis', c.emojis) + checkboxRow('Remove pause jumps', 'cutPauses', c.cutPauses) + checkboxRow('Remove filler words', 'filler', c.filler) + '</div></div>' +
        '<div class="field"><label class="label is-small">Keyword list (comma separated)</label><textarea class="textarea is-small" rows="2" data-list="keywordList">' + esc(kws) + '</textarea></div>' +
        '<div class="field"><label class="label is-small">Emoji mapping (word=emoji, comma separated)</label><textarea class="textarea is-small" rows="2" data-list="emojisList">' + esc(emojisTxt) + '</textarea></div>' +
        '<div class="buttons are-small"><button class="button is-small is-light" data-action="restyle">Auto-style keywords + emojis</button>' +
        '<select class="select is-small" id="ns-translate-lang">' + langOpts + '</select>' +
        '<button class="button is-small is-info is-light" data-action="translate">Translate</button>' +
        '<button class="button is-small is-light" data-action="restore-translation">Restore original</button></div>' +
        '<h3 class="title is-6 mt-4">Edit caption words</h3><p class="help mb-1">Edit any word inline (applies to preview and native render).</p><div style="max-height:160px;overflow:auto;">' + (wordRows || '<span class="has-text-grey is-size-7">No transcript words in this clip.</span>') + '</div>' +
        '<div class="field mt-3"><label class="label is-small">Fix a word everywhere</label><div class="field has-addons"><div class="control"><input class="input is-small" id="ns-fix-find" placeholder="Find word"></div><div class="control"><input class="input is-small" id="ns-fix-replace" placeholder="Replace with"></div><div class="control"><button class="button is-small is-light" data-action="fix-all-words">Fix all</button></div></div></div>';
    } else if (S.tab === 'layout') {
      var pieceList = (c.pieces && c.pieces.length ? c.pieces : [{ start: c.start, end: c.end, speed: 1, volume: 1 }]);
      var pieceRows = pieceList.map(function (p, i) {
        var volPct = Math.round((p.volume == null ? 1 : p.volume) * 100);
        return '<tr><td><input class="input is-small" style="width:72px" type="number" step="0.1" data-piece-field="start" data-index="' + i + '" value="' + esc(Number(p.start).toFixed(2)) + '"></td>' +
          '<td><input class="input is-small" style="width:72px" type="number" step="0.1" data-piece-field="end" data-index="' + i + '" value="' + esc(Number(p.end).toFixed(2)) + '"></td>' +
          '<td><input class="input is-small" style="width:62px" type="number" step="0.05" min="0.5" max="3" data-piece-field="speed" data-index="' + i + '" value="' + esc(Number(p.speed).toFixed(2)) + '"></td>' +
          '<td><input class="input is-small" style="width:64px" type="number" step="5" min="0" max="200" data-piece-field="volume" data-index="' + i + '" value="' + esc(volPct) + '"></td>' +
          '<td><button class="button is-small is-danger is-light" data-action="remove-piece" data-index="' + i + '">Remove</button></td></tr>';
      }).join('');
      var boxEditing = S.boxEditMode && c.layout === 'split';
      html =
        '<div class="columns is-variable is-2"><div class="column"><label class="label is-small">Aspect</label><div class="select is-small is-fullwidth"><select data-bind="aspect">' +
        option('9:16', '9:16 vertical', c.aspect) + option('1:1', '1:1 square', c.aspect) + option('16:9', '16:9 horizontal', c.aspect) + '</select></div></div>' +
        '<div class="column"><label class="label is-small">Layout</label><div class="select is-small is-fullwidth"><select data-bind="layout">' +
        option('auto', 'Auto reframe', c.layout) + option('fill', 'Fill crop', c.layout) + option('fit', 'Fit letterbox', c.layout) + option('split', 'Split screen (webcam+gameplay)', c.layout) + '</select></div></div></div>' +
        '<div class="columns is-variable is-2"><div class="column"><label class="label is-small">Transition</label><div class="select is-small is-fullwidth"><select data-bind="transition">' +
        ['zoom', 'flash', 'whip', 'glitch', 'dip', 'none'].map(function (x) { return option(x, x, c.transition); }).join('') + '</select></div></div>' +
        '<div class="column"><label class="label is-small">Zoom style</label><div class="select is-small is-fullwidth"><select data-bind="zoomStyle">' +
        ['smart', 'punch', 'off'].map(function (x) { return option(x, x, c.zoomStyle); }).join('') + '</select></div></div></div>' +
        rangeRow('Smart zoom intensity %', 'zoomIntensity', 50, 200, 5, Number(c.zoomIntensity) || 100, '%') +
        rangeRow('Manual zoom %', 'zoom', 100, 200, 5, c.zoom, '%') +
        '<h4 class="title is-6 mt-3">Split-screen / gaming layout</h4>' +
        '<div class="buttons are-small mb-2">' +
        [50, 40, 30].map(function (p) { return '<button class="button is-small ' + (Number(c.camSplitPct) === p ? 'is-info' : 'is-light') + '" data-action="split-preset" data-value="' + p + '">' + p + '/' + (100 - p) + '</button>'; }).join('') +
        '</div>' +
        '<div class="columns is-variable is-2"><div class="column"><label class="label is-small">Facecam position</label><div class="select is-small is-fullwidth"><select data-bind="camTop">' +
        option('top', 'Facecam top (gameplay down)', c.splitCamTop ? 'top' : 'bottom') + option('bottom', 'Facecam bottom (gameplay up)', c.splitCamTop ? 'top' : 'bottom') + '</select></div></div>' +
        '<div class="column"><label class="label is-small">Top panel % (manual)</label><input class="input is-small" type="number" data-bind="camSplitPct" value="' + esc(c.camSplitPct) + '" min="30" max="80"></div></div>' +
        '<div class="buttons are-small mb-2">' +
        '<button class="button is-small ' + (boxEditing ? 'is-info' : 'is-info is-light') + '" data-action="toggle-box-edit" id="ns-box-edit-toggle">' + (boxEditing ? 'Finish box editing' : 'Edit boxes on preview') + '</button>' +
        '<button class="button is-small ' + (S.boxTarget === 'cam' ? 'is-info' : 'is-light') + '" data-action="box-target" data-value="cam">Facecam box</button>' +
        '<button class="button is-small ' + (S.boxTarget === 'game' ? 'is-info' : 'is-light') + '" data-action="box-target" data-value="game">Gameplay box</button>' +
        '<button class="button is-small ' + (S.drawBoxMode ? 'is-info' : 'is-light') + '" data-action="toggle-draw-box" id="ns-draw-box-toggle">' + (S.drawBoxMode ? 'Draw mode: on' : 'Draw mode: off') + '</button>' +
        '</div>' +
        '<p class="help">Split-box direct manipulation: click <strong>Edit boxes on preview</strong>, then drag boxes to move, drag a corner handle to resize, or turn on <strong>Draw mode</strong> and drag anywhere on the preview to draw the selected box (mouse or touch). Boxes also follow the numeric fields below and the wrapped editor.</p>' +
        '<div class="field"><label class="label is-small">Facecam box (normalized x, y, w, h — leave empty for auto/tracked)</label>' +
        '<div class="columns is-variable is-1 is-mobile is-multiline">' +
        ['x', 'y', 'w', 'h'].map(function (k) { return '<div class="column is-3"><input class="input is-small" type="number" step="0.01" min="0" max="1" data-box="cam" data-key="' + k + '" placeholder="' + k + '" value="' + esc(c.camBox && c.camBox[k] != null ? Number(c.camBox[k]).toFixed(3) : '') + '"></div>'; }).join('') +
        '</div></div>' +
        '<div class="field"><label class="label is-small">Gameplay box (normalized x, y, w, h — leave empty for auto)</label>' +
        '<div class="columns is-variable is-1 is-mobile is-multiline">' +
        ['x', 'y', 'w', 'h'].map(function (k) { return '<div class="column is-3"><input class="input is-small" type="number" step="0.01" min="0" max="1" data-box="game" data-key="' + k + '" placeholder="' + k + '" value="' + esc(c.gameBox && c.gameBox[k] != null ? Number(c.gameBox[k]).toFixed(3) : '') + '"></div>'; }).join('') +
        '</div></div>' +
        '<div class="buttons are-small"><button class="button is-small is-info is-light" data-action="detect-tracking">Detect faces / webcam</button>' +
        '<button class="button is-small is-light" data-action="apply-detected-boxes">Use detected boxes</button>' +
        '<button class="button is-small is-light" data-action="clear-boxes">Auto boxes</button></div>' +
        '<p class="help" id="ns-tracking-note">Auto mode uses tracked faces (two-speaker split), a detected corner webcam, or defaults.</p>' +
        '<div class="columns is-variable is-2"><div class="column"><label class="label is-small">Trim start (s)</label><input class="input is-small" type="number" step="0.1" data-bind="start" value="' + esc(c.start) + '"></div>' +
        '<div class="column"><label class="label is-small">Trim end (s)</label><input class="input is-small" type="number" step="0.1" data-bind="end" value="' + esc(c.end) + '"></div></div>' +
        '<h3 class="title is-6 mt-3">Timeline pieces</h3><p class="help mb-1">Drag the piece edges on the timeline under the preview to trim, or edit start/end/speed/volume here. Click/drag the timeline to scrub; click a piece to select it.</p>' +
        '<div style="overflow-x:auto;"><table class="table is-narrow is-fullwidth is-size-7"><thead><tr><th>Start</th><th>End</th><th>Speed</th><th>Vol %</th><th></th></tr></thead><tbody>' + pieceRows + '</tbody></table></div>' +
        '<div class="buttons are-small"><button class="button is-small is-info is-light" data-action="split-piece">Split at playhead</button>' +
        '<button class="button is-small is-light" data-action="add-piece">Add piece</button>' +
        '<button class="button is-small is-light" data-action="reset-pieces">Reset to clip range</button></div>' +
        '<p class="help">Speed range 0.5x - 3x. Splitting uses the current video playhead (source time).</p>';
    } else if (S.tab === 'look') {
      html =
        '<div class="field"><label class="label is-small">Look preset</label><div class="select is-small is-fullwidth"><select data-bind="lookPreset">' +
        ((S.boot && S.boot.lookPresets) || ['none', 'vivid', 'pop', 'warm', 'cool', 'cinematic', 'vintage', 'noir', 'fresh']).map(function (p) { return option(p, p, c.lookPreset); }).join('') +
        '</select></div></div>' +
        rangeRow('Brightness %', 'brightness', 50, 150, 1, c.brightness, '%') +
        rangeRow('Contrast %', 'contrast', 50, 160, 1, c.contrast, '%') +
        rangeRow('Saturation %', 'saturation', 0, 200, 1, c.saturation, '%') +
        rangeRow('Vignette %', 'vignette', 0, 100, 1, c.vignette, '%') +
        rangeRow('Grain %', 'grain', 0, 100, 1, c.grain, '%') +
        checkboxRow('Cinematic bars', 'bars', c.bars);
    } else if (S.tab === 'audio') {
      var musicAssets = (S.boot.assets || []).filter(function (a) { return a.kind === 'music'; });
      var logoAssets = (S.boot.assets || []).filter(function (a) { return a.kind === 'logo'; });
      html =
        checkboxRow('Voice enhance (highpass + compressor + loudness normalize)', 'enhance', c.enhance) +
        checkboxRow('Background music', 'music', c.music) +
        '<div class="field"><label class="label is-small">Music asset</label><div class="select is-small is-fullwidth"><select data-bind="musicAssetId">' +
        option('', '-- choose music --', c.musicAssetId) + musicAssets.map(function (a) { return option(a.id, a.filename, c.musicAssetId); }).join('') + '</select></div>' +
        '<div class="field has-addons mt-2"><div class="control"><input type="file" id="ns-music-file" accept="audio/*"></div><div class="control"><button class="button is-small is-info is-light" data-action="upload-music">Upload music</button></div></div></div>' +
        rangeRow('Music volume %', 'musicVolume', 0, 100, 1, c.musicVolume, '%') +
        checkboxRow('Auto-duck music under speech (sidechain)', 'ducking', c.ducking) +
        '<hr><h3 class="title is-6">Logo watermark & CTA</h3>' +
        '<div class="field"><label class="label is-small">Logo asset</label><div class="select is-small is-fullwidth"><select data-bind="logoAssetId">' +
        option('', '-- none --', c.logoAssetId) + logoAssets.map(function (a) { return option(a.id, a.filename, c.logoAssetId); }).join('') + '</select></div>' +
        '<div class="field has-addons mt-2"><div class="control"><input type="file" id="ns-logo-file" accept="image/*"></div><div class="control"><button class="button is-small is-info is-light" data-action="upload-logo">Upload logo</button></div></div></div>' +
        '<div class="columns is-variable is-2"><div class="column"><label class="label is-small">Logo position</label><div class="select is-small is-fullwidth"><select data-bind="logoPos">' +
        ['tl', 'tr', 'bl', 'br'].map(function (p) { return option(p, p.toUpperCase(), c.logoPos); }).join('') + '</select></div></div>' +
        '<div class="column"><label class="label is-small">Logo size %</label><input class="input is-small" type="number" data-bind="logoSize" value="' + esc(c.logoSize) + '" min="5" max="40"></div>' +
        '<div class="column"><label class="label is-small">Logo opacity %</label><input class="input is-small" type="number" data-bind="logoOpacity" value="' + esc(c.logoOpacity) + '" min="0" max="100"></div></div>' +
        checkboxRow('End-card CTA', 'ctaOn', c.ctaOn) +
        '<div class="field"><label class="label is-small">CTA text</label><input class="input is-small" type="text" data-bind="cta" value="' + esc(c.cta) + '"></div>';
    } else if (S.tab === 'elements') {
      var ovRows = (c.overlays || []).map(function (o, i) {
        var mediaSel = '';
        if (/^(image|video|broll|logo)/.test(o.type || '')) {
          var assets = (S.boot.assets || []).filter(function (a) { return a.kind === 'broll' || a.kind === 'logo'; });
          mediaSel = '<select class="select is-small" data-overlay-asset="' + i + '">' + option('', '-- asset --', o.assetId) + assets.map(function (a) { return option(a.id, a.filename, o.assetId); }).join('') + '</select>';
        }
        var mediaRow = /^(image|video|broll|logo)/.test(o.type || '')
          ? '<div class="is-flex is-align-items-center" style="gap:10px;margin-top:4px;">' +
            '<label class="checkbox"><input type="checkbox" data-overlay-field="fullscreen" data-index="' + i + '"' + (o.fullscreen ? ' checked' : '') + '> full-screen cutaway</label>' +
            '<label class="checkbox"><input type="checkbox" data-overlay-field="motion" data-index="' + i + '"' + (o.motion !== 'none' ? ' checked' : '') + '> Ken Burns / gentle zoom</label>' +
            '</div>'
          : '';
        return '<div class="box is-size-7" style="padding:8px;margin-bottom:8px;">' +
          '<div class="columns is-variable is-1 is-mobile"><div class="column"><input class="input is-small" data-overlay-field="text" data-index="' + i + '" value="' + esc(o.text || '') + '" placeholder="Text"></div>' +
          '<div class="column is-2"><button class="button is-small is-danger is-light" data-action="remove-overlay" data-index="' + i + '">x</button></div></div>' +
          '<div class="columns is-variable is-1 is-mobile"><div class="column"><input class="input is-small" type="number" step="0.1" data-overlay-field="start" data-index="' + i + '" value="' + esc(o.start || 0) + '" title="Start s"></div>' +
          '<div class="column"><input class="input is-small" type="number" step="0.1" data-overlay-field="end" data-index="' + i + '" value="' + esc(o.end == null ? 5 : o.end) + '" title="End s"></div>' +
          '<div class="column"><input class="input is-small" type="number" data-overlay-field="xPct" data-index="' + i + '" value="' + esc(o.xPct == null ? 50 : o.xPct) + '" title="X %"></div>' +
          '<div class="column"><input class="input is-small" type="number" data-overlay-field="yPct" data-index="' + i + '" value="' + esc(o.yPct == null ? 20 : o.yPct) + '" title="Y %"></div>' +
          '<div class="column"><input class="input is-small" type="number" data-overlay-field="sizePct" data-index="' + i + '" value="' + esc(o.sizePct == null ? 5 : o.sizePct) + '" title="Size %"></div>' +
          '<div class="column is-1"><input type="color" data-overlay-field="color" data-index="' + i + '" value="' + esc(o.color || '#ffffff') + '" title="Color"></div></div>' +
          mediaSel + mediaRow + '</div>';
      }).join('');
      html =
        checkboxRow('Hook title (first 3s)', 'hook', c.hook) +
        '<div class="field"><label class="label is-small">Hook text</label><input class="input is-small" type="text" data-bind="hookText" value="' + esc(c.hookText) + '"></div>' +
        checkboxRow('Progress bar', 'progressBar', c.progressBar) +
        '<div class="field"><label class="label is-small">Sound effects</label><div class="select is-small is-fullwidth"><select data-bind="sfxLevel">' +
        ['subtle', 'punchy', 'off'].map(function (x) { return option(x, x, c.sfxLevel); }).join('') + '</select></div></div>' +
        '<hr><h3 class="title is-6">Overlays / elements</h3>' +
        '<div class="buttons are-small">' +
        ['title', 'text', 'pill', 'lowerthird', 'badge', 'comment', 'subscribe', 'box', 'circle', 'broll', 'brollfull'].map(function (t) {
          var label = t === 'brollfull' ? 'broll full-screen' : t;
          return '<button class="button is-small is-light" data-action="add-overlay" data-type="' + t + '">+ ' + label + '</button>';
        }).join('') + '</div>' +
        '<div class="field"><label class="label is-small">Upload B-roll / image</label><div class="field has-addons"><div class="control"><input type="file" id="ns-broll-file" accept="image/*,video/*"></div><div class="control"><button class="button is-small is-info is-light" data-action="upload-broll">Upload</button></div></div></div>' +
        (ovRows || '<p class="has-text-grey is-size-7">No overlays yet.</p>');
    } else if (S.tab === 'transcript') {
      var words = (S.boot.words || []);
      html =
        '<div class="field"><label class="label is-small">Search transcript</label><div class="field has-addons"><div class="control is-expanded"><input class="input is-small" id="ns-transcript-search" placeholder="Search words..."></div><div class="control"><button class="button is-small is-light" data-action="clip-from-search" id="ns-search-clip-btn" disabled>Create clip from matches</button></div></div><p class="help" id="ns-search-count"></p></div>' +
        '<p class="help mb-2">Click words to seek. Select a passage with the mouse, then create a clip from the selection.</p>' +
        '<div class="buttons are-small"><button class="button is-small is-primary is-light" data-action="create-clip" id="ns-create-clip-btn" disabled>Create clip from selection</button><span class="is-size-7 has-text-grey" id="ns-selection-label"></span></div>' +
        '<div id="ns-transcript-body" class="ns-transcript-body">' +
        words.map(function (w, i) {
          return '<span class="ns-tw" data-wi="' + i + '" data-s="' + w.s + '" data-e="' + w.e + '">' + esc(w.w) + ' </span>';
        }).join('') + '</div>';
    } else if (S.tab === 'brand') {
      var brands = (S.boot.brandKits || []);
      html =
        '<div class="field"><label class="label is-small">Saved brand kits</label><div class="select is-small is-fullwidth"><select id="ns-brand-select">' +
        option('', '-- choose a brand kit --', '') + brands.map(function (b) { return option(b.id, b.name, ''); }).join('') + '</select></div>' +
        '<div class="buttons are-small mt-2"><button class="button is-small is-info is-light" data-action="apply-brand">Apply selected kit</button>' +
        '<button class="button is-small is-danger is-light" data-action="delete-brand">Delete</button></div></div>' +
        '<hr><div class="field"><label class="label is-small">Save current caption/look/brand style as</label><div class="field has-addons"><div class="control is-expanded"><input class="input is-small" id="ns-brand-name" placeholder="Brand name"></div>' +
        '<div class="control"><button class="button is-small is-primary is-light" data-action="save-brand">Save profile</button></div></div></div>' +
        '<p class="help">Brand kits save caption template/colors/toggles, look, logo position/size/opacity and CTA text.</p>';
    } else if (S.tab === 'coach') {
      var coach = S.coach || (S.clip && S.clip.aiMeta && S.clip.aiMeta.coach) || null;
      var coachHtml = '';
      if (!coach) coachHtml = '<p class="has-text-grey is-size-7">No AI review yet. Click "Review this clip with AI" (uses your configured local LLM).</p>';
      else {
        coachHtml += coach.tips && coach.tips.length ? '<h4 class="title is-6">How to make it stronger</h4><ul class="is-size-7">' + coach.tips.map(function (t) { return '<li>' + esc(t) + '</li>'; }).join('') + '</ul>' : '';
        coachHtml += coach.hooks && coach.hooks.length ? '<h4 class="title is-6 mt-3">Hook title variants (tap to use)</h4><div class="buttons are-small">' + coach.hooks.map(function (h) { return '<button class="button is-small is-light" data-action="apply-hook" data-value="' + esc(h) + '">' + esc(h) + '</button>'; }).join('') + '</div>' : '';
        if (coach.start != null && coach.end != null) {
          coachHtml += '<div class="mt-2"><button class="button is-small is-info is-light" data-action="apply-trim" data-start="' + coach.start + '" data-end="' + coach.end + '">Use trim ' + fmtTime(coach.start) + '–' + fmtTime(coach.end) + '</button>' +
            (coach.trimWhy ? ' <span class="is-size-7 has-text-grey">' + esc(coach.trimWhy) + '</span>' : '') + '</div>';
        }
        if (coach.platforms) {
          coachHtml += '<h4 class="title is-6 mt-3">Ready-to-post copy</h4>';
          Object.keys(coach.platforms).forEach(function (k) {
            var v = coach.platforms[k];
            if (!v) return;
            coachHtml += '<div class="box is-size-7" style="padding:8px;margin-bottom:8px;"><div class="is-flex is-justify-content-space-between"><strong>' + esc(k) + '</strong><button class="button is-small is-light" data-action="copy-platform" data-value="' + esc(v) + '">Copy</button></div><p class="mt-1" style="white-space:pre-wrap;">' + esc(v) + '</p></div>';
          });
        }
      }
      html = '<div class="buttons"><button class="button is-info is-light" data-action="coach" id="ns-coach-btn">Review this clip with AI</button></div><div id="ns-coach-out">' + coachHtml + '</div>';
    } else if (S.tab === 'export') {
      html =
        '<h3 class="title is-6">Native render (FFmpeg)</h3>' +
        '<div class="columns is-variable is-2"><div class="column"><label class="label is-small">Format</label><div class="select is-small is-fullwidth"><select data-bind="format">' +
        option('mp4', 'MP4 (H.264/AAC)', c.format) + option('webm', 'WebM (VP9/Opus)', c.format) + '</select></div></div>' +
        '<div class="column"><label class="label is-small">Resolution</label><div class="select is-small is-fullwidth"><select data-bind="resolution">' +
        option('1080p', '1080p', c.resolution) + option('720p', '720p', c.resolution) + '</select></div></div></div>' +
        checkboxRow('Export SRT captions sidecar', 'includeSrt', c.includeSrt) +
        checkboxRow('Export cover image (PNG)', 'includeCover', c.includeCover) +
        '<div class="buttons mt-3"><button class="button is-primary" data-action="render" id="ns-render-btn"' + (!S.clip || !S.clip.id ? ' disabled' : '') + '>Render clip</button>' +
        '<button class="button is-light" data-action="save-now">Save now</button></div>' +
        (!S.clip || !S.clip.id ? '<p class="help has-text-warning">Create or select a clip suggestion before rendering.</p>' : '') +
        '<p class="is-size-7 has-text-grey">Browser-only export: use <a href="/job/' + jobId + '/studio?clip=' + encodeURIComponent((S.clip && S.clip.id) || '') + '">Wrapped Studio</a> (WebCodecs export) or the existing Quick Clip export on the Suggestions page.</p>' +
        '<div id="ns-render-status" style="margin-top:12px;"></div>';
    } else if (S.tab === 'reanalyze') {
      var opts = (S.boot && S.boot.analysisOptions) || {};
      var curPrompt = (S.boot && S.boot.job && S.boot.job.analysisPrompt) || '';
      html =
        '<p class="is-size-7 has-text-grey mb-2">Re-run AI analysis for this video. Selecting "Avoid shown moments" requests a new set; unlocked suggestions and old renders are replaced.</p>' +
        '<div class="columns is-variable is-2"><div class="column"><label class="label is-small">Min length (s)</label><input class="input is-small" id="ns-ra-min" type="number" value="' + esc(opts.minLen || 15) + '" min="5" max="300"></div>' +
        '<div class="column"><label class="label is-small">Max length (s)</label><input class="input is-small" id="ns-ra-max" type="number" value="' + esc(opts.maxLen || 90) + '" min="10" max="600"></div>' +
        '<div class="column"><label class="label is-small">Clip count</label><input class="input is-small" id="ns-ra-count" type="number" value="' + esc(opts.count || 0) + '" min="0" max="50"></div></div>' +
        '<div class="field"><label class="label is-small">Genre / style</label><input class="input is-small" id="ns-ra-genre" type="text" value="' + esc(opts.genre || '') + '" placeholder="podcast, gaming, tutorial..."></div>' +
        '<div class="field"><label class="label is-small">Focus prompt</label><textarea class="textarea is-small" rows="3" id="ns-ra-focus">' + esc(opts.focus || curPrompt) + '</textarea></div>' +
        '<label class="checkbox is-size-7"><input type="checkbox" id="ns-ra-avoid" checked> Avoid already-shown moments</label>' +
        '<div class="buttons mt-3"><button class="button is-warning is-light" data-action="reanalyze">Re-analyze</button>' +
        '<button class="button is-light" data-action="regenerate">Regenerate (new set)</button></div>' +
        '<div id="ns-ra-status" class="is-size-7 has-text-grey mt-2"></div>';
    }
    S.panel.innerHTML = html;
    if (S.tab === 'transcript') bindTranscriptPanel();
  }

  function bindPanelEvents() {
    if (!S.panel) return;
    S.panel.addEventListener('input', function (ev) {
      var t = ev.target;
      if (t.dataset.bind) { applyBind(t); }
      else if (t.dataset.list) { applyList(t); }
      else if (t.dataset.wordEdit != null) { applyWordEdit(t); }
      else if (t.dataset.overlayField) { applyOverlayField(t); }
      else if (t.dataset.box) { applyBoxField(t); }
      else if (t.dataset.pieceField) { applyPieceField(t); }
      else if (t.id === 'ns-transcript-search') { filterTranscript(t.value); }
    });
    S.panel.addEventListener('change', function (ev) {
      var t = ev.target;
      if (t.dataset.bind) { applyBind(t); }
      else if (t.dataset.pieceField) { applyPieceField(t); }
      else if (t.dataset.overlayAsset != null) {
        var ov = S.cfg.overlays[Number(t.dataset.overlayAsset)];
        if (ov) { recordHistory('overlay-asset:' + t.dataset.overlayAsset); ov.assetId = t.value; scheduleSave(); onVideoTime(); }
      }
    });
    S.panel.addEventListener('click', function (ev) {
      var b = ev.target.closest('[data-action]');
      if (!b) return;
      handleAction(b.dataset.action, b);
    });
  }

  function applyBind(el) {
    var path = el.dataset.bind;
    var c = S.cfg;
    recordHistory('bind:' + path);
    var val;
    if (el.type === 'checkbox') val = el.checked;
    else if (el.type === 'number' || el.type === 'range') val = Number(el.value);
    else val = el.value;
    var out = S.panel.querySelector('[data-out="' + path + '"]');
    if (out) out.textContent = val + (out.textContent.indexOf('%') >= 0 ? '%' : '');
    if (path === 'camTop') { c.splitCamTop = val === 'top'; }
    else if (path === 'start' || path === 'end') {
      c[path] = val;
      if (c.end <= c.start + 0.2) { if (path === 'start') c.end = c.start + 0.5; else c.start = Math.max(0, c.end - 0.5); }
    }
    else if (path === 'resolution') { c.resolution = val; }
    else if (path === 'layout') {
      c.layout = val;
      if (val !== 'split') { S.boxEditMode = false; S.drawBoxMode = false; }
    }
    else c[path] = val;
    if (path === 'camSplitPct') { c.camSplitPct = clamp(Number(val) || 50, 20, 80); }
    if (path === 'zoomIntensity') { c.zoomIntensity = clamp(Number(val) || 100, 50, 200); }
    renderTimelineStrip();
    scheduleSave(); onVideoTime();
  }

  function applyPieceField(el) {
    var c = S.cfg;
    if (!c) return;
    ensurePieces();
    var idx = Number(el.dataset.index);
    var field = el.dataset.pieceField;
    var p = c.pieces[idx];
    if (!p) return;
    recordHistory('piece:' + idx + ':' + field);
    var v = Number(el.value);
    if (!isFinite(v)) return;
    var dur = timelineDuration();
    if (field === 'start') {
      p.start = clamp(v, 0, Math.max(0, p.end - 0.25));
      el.value = p.start.toFixed(2);
    } else if (field === 'end') {
      p.end = clamp(v, p.start + 0.25, Math.max(p.start + 0.25, dur));
      el.value = p.end.toFixed(2);
    } else if (field === 'speed') {
      p.speed = clamp(v, 0.5, 3);
      el.value = p.speed.toFixed(2);
    } else if (field === 'volume') {
      p.volume = clamp(v, 0, 200) / 100;
      el.value = Math.round(p.volume * 100);
    }
    if (field === 'start' || field === 'end') syncClipBoundsFromPieces(c);
    renderTimelineStrip();
    scheduleSave(); onVideoTime();
  }

  function applyList(el) {
    var key = el.dataset.list;
    recordHistory('list:' + key);
    if (key === 'keywordList') {
      S.cfg.keywordList = el.value.split(/[,\n]/).map(function (s) { return s.trim(); }).filter(Boolean);
    } else if (key === 'emojisList') {
      S.cfg.emojisList = el.value.split(/[,\n]/).map(function (s) { return s.trim(); }).filter(Boolean).map(function (pair) {
        var idx = pair.indexOf('=');
        if (idx < 0) return null;
        return { word: pair.slice(0, idx).trim(), emoji: pair.slice(idx + 1).trim() };
      }).filter(function (e) { return e && e.word && e.emoji; });
    }
    scheduleSave(); onVideoTime();
  }

  function applyWordEdit(el) {
    var idx = String(el.dataset.wordEdit);
    recordHistory('word:' + idx);
    S.cfg.wordEdits = S.cfg.wordEdits || {};
    S.cfg.wordEdits[idx] = el.value;
    scheduleSave(); onVideoTime();
  }

  function applyOverlayField(el) {
    var idx = Number(el.dataset.index);
    var ov = S.cfg.overlays[idx];
    if (!ov) return;
    var f = el.dataset.overlayField;
    recordHistory('overlay:' + idx + ':' + f);
    if (f === 'fullscreen') { ov.fullscreen = !!el.checked; scheduleSave(); onVideoTime(); return; }
    if (f === 'motion') { ov.motion = el.checked ? 'kenburns' : 'none'; scheduleSave(); onVideoTime(); return; }
    var v = el.value;
    if (['start', 'end', 'xPct', 'yPct', 'sizePct'].indexOf(f) >= 0) v = Number(v) || 0;
    ov[f] = v;
    scheduleSave(); onVideoTime();
  }

  function applyBoxField(el) {
    recordHistory('box:' + el.dataset.box + ':' + el.dataset.key);
    var which = el.dataset.box === 'game' ? 'gameBox' : 'camBox';
    var panel = S.panel;
    var vals = {};
    var complete = true;
    ['x', 'y', 'w', 'h'].forEach(function (k) {
      var inp = panel.querySelector('[data-box="' + el.dataset.box + '"][data-key="' + k + '"]');
      var raw = inp ? inp.value.trim() : '';
      if (raw === '') { complete = false; } else {
        var n = Number(raw);
        if (!isFinite(n)) complete = false;
        vals[k] = clamp(n, 0, 1);
      }
    });
    S.cfg[which] = complete ? vals : null;
    scheduleSave(); onVideoTime();
  }

  function handleAction(action, btn) {
    var c = S.cfg;
    if (action === 'template') {
      var k = btn.dataset.value;
      var t = templateDef(k);
      if (!t || !t.key) return;
      recordHistory(null);
      c.template = k; c.hi = t.hi; c.hi2 = t.hi2; c.upper = t.upper;
      S.previewGroupKey = '';
      renderPanel(); scheduleSave(); onVideoTime(); return;
    }
    if (action === 'fix-all-words') {
      var findEl = $('ns-fix-find'), replEl = $('ns-fix-replace');
      var needle = ((findEl && findEl.value) || '').trim().toLowerCase();
      var replacement = replEl ? replEl.value : '';
      if (!needle) return toast('Type a word to fix', 'warning');
      var changed = 0;
      clipWords().forEach(function (w) {
        var cur = Object.prototype.hasOwnProperty.call(c.wordEdits || {}, String(w.i)) ? c.wordEdits[String(w.i)] : w.w;
        if (String(cur || '').trim().toLowerCase() === needle) {
          if (changed === 0) recordHistory(null);
          c.wordEdits = c.wordEdits || {};
          c.wordEdits[String(w.i)] = replacement;
          changed++;
        }
      });
      if (!changed) return toast('No matching caption words in this clip', 'warning');
      renderPanel(); scheduleSave(); onVideoTime();
      toast('Replaced ' + changed + ' caption word' + (changed === 1 ? '' : 's'), 'success');
      return;
    }
    if (action === 'restyle') {
      if (!S.clip || !S.clip.id) return toast('Select a clip suggestion first', 'warning');
      btn.disabled = true;
      api('/api/jobs/' + jobId + '/suggestions/' + S.clip.id + '/restyle', { method: 'POST' })
        .then(function (res) {
          if (res.success) {
            recordHistory(null);
            c.keywordList = res.keywords || []; c.emojisList = res.emojis || [];
            S.clip.aiMeta = S.clip.aiMeta || {}; S.clip.aiMeta.keywords = c.keywordList; S.clip.aiMeta.emojis = c.emojisList;
            renderPanel(); toast('Auto-styled keywords and emojis', 'success'); onVideoTime();
          } else toast(res.error || 'Restyle failed', 'danger');
        }).catch(function (e) { toast('Restyle failed: ' + e.message, 'danger'); })
        .finally(function () { btn.disabled = false; });
      return;
    }
    if (action === 'translate') {
      if (!S.clip || !S.clip.id) return toast('Select a clip suggestion first', 'warning');
      var lang = ($('ns-translate-lang') || {}).value || 'Spanish';
      btn.disabled = true; btn.textContent = 'Translating...';
      api('/api/jobs/' + jobId + '/suggestions/' + S.clip.id + '/translate', {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ lang: lang })
      }).then(function (res) {
        if (res.success) {
          recordHistory(null);
          c.wordEdits = Object.assign({}, res.wordEdits || {});
          renderPanel(); scheduleSave(); onVideoTime(); toast('Captions translated to ' + lang, 'success');
        } else toast(res.error || 'Translation failed', 'danger');
      }).catch(function (e) { toast('Translation failed: ' + e.message, 'danger'); })
        .finally(function () { btn.disabled = false; btn.textContent = 'Translate'; });
      return;
    }
    if (action === 'restore-translation') {
      if (!S.clip || !S.clip.id) return;
      api('/api/jobs/' + jobId + '/suggestions/' + S.clip.id + '/translate', { method: 'DELETE' })
        .then(function (res) {
          recordHistory(null);
          c.wordEdits = {};
          renderPanel(); scheduleSave(); onVideoTime(); toast('Original captions restored', 'success');
        }).catch(function (e) { toast('Restore failed: ' + e.message, 'danger'); });
      return;
    }
    if (action === 'split-piece') { splitAtPlayhead(); return; }
    if (action === 'add-piece') {
      recordHistory(null);
      ensurePieces();
      var last = c.pieces[c.pieces.length - 1];
      var s = Math.min(c.end - 1, Number(last.end));
      c.pieces.push({ start: s, end: Math.min(c.end, s + 5), speed: 1, volume: 1 });
      renderPanel(); renderTimelineStrip(); scheduleSave(); return;
    }
    if (action === 'remove-piece') {
      var i = Number(btn.dataset.index);
      ensurePieces();
      if (c.pieces && c.pieces.length > 1) {
        recordHistory(null);
        c.pieces.splice(i, 1);
        c.start = Math.min.apply(null, c.pieces.map(function (p) { return p.start; }));
        c.end = Math.max.apply(null, c.pieces.map(function (p) { return p.end; }));
        S.selectedPiece = null;
      } else toast('Cannot remove the only piece', 'warning');
      renderPanel(); renderTimelineStrip(); scheduleSave(); onVideoTime(); return;
    }
    if (action === 'reset-pieces') { recordHistory(null); c.pieces = []; S.selectedPiece = null; renderPanel(); renderTimelineStrip(); scheduleSave(); onVideoTime(); return; }
    if (action === 'split-preset') {
      recordHistory(null);
      c.camSplitPct = Number(btn.dataset.value) || 50;
      renderPanel(); scheduleSave(); onVideoTime(); return;
    }
    if (action === 'toggle-box-edit') {
      S.boxEditMode = !S.boxEditMode;
      if (S.boxEditMode) {
        if (c.layout !== 'split') { recordHistory(null); c.layout = 'split'; }
        S.drawBoxMode = false;
      }
      renderPanel(); scheduleSave(); onVideoTime(); return;
    }
    if (action === 'box-target') { S.boxTarget = btn.dataset.value === 'game' ? 'game' : 'cam'; renderPanel(); drawBoxEditor(c); updateBoxEditorUi(); return; }
    if (action === 'toggle-draw-box') { S.drawBoxMode = !S.drawBoxMode; if (S.drawBoxMode && !S.boxEditMode) { S.boxEditMode = true; if (c.layout !== 'split') { c.layout = 'split'; } } renderPanel(); onVideoTime(); return; }
    if (action === 'detect-tracking') {
      btn.disabled = true;
      var note = $('ns-tracking-note');
      if (note) note.textContent = 'Scanning video for faces/webcam (first run may take a moment)...';
      api('/api/jobs/' + jobId + '/tracking').then(function(res) {
        S.tracking = res;
        if (note) {
          var wb = res.webcamBox && res.webcamBox.w ? ' webcam box detected.' : '';
          note.textContent = 'Tracking: ' + (res.source || 'unknown') + ' · ' + (res.sampleCount || 0)
            + ' samples' + wb + (res.splitBoxes ? ' · suggested split: ' + res.splitBoxes.source : '');
        }
        btn.disabled = false;
        toast('Face/webcam tracking complete', 'success');
      }).catch(function(e) {
        if (note) note.textContent = 'Tracking unavailable: ' + e.message + ' (using center crop fallback)';
        btn.disabled = false;
      });
      return;
    }
    if (action === 'apply-detected-boxes') {
      function applyRes(res) {
        if (!res || !res.splitBoxes) return toast('Nothing detected', 'warning');
        recordHistory(null);
        c.camBox = res.splitBoxes.cam || null;
        c.gameBox = res.splitBoxes.game || null;
        renderPanel(); scheduleSave(); onVideoTime();
        toast('Using ' + (res.splitBoxes.source || 'tracked') + ' boxes', 'success');
      }
      if (S.tracking) applyRes(S.tracking);
      else api('/api/jobs/' + jobId + '/tracking').then(function(res) { S.tracking = res; applyRes(res); })
        .catch(function(e) { toast('Tracking unavailable: ' + e.message, 'danger'); });
      return;
    }
    if (action === 'clear-boxes') {
      recordHistory(null);
      c.camBox = null; c.gameBox = null; renderPanel(); scheduleSave(); onVideoTime();
      toast('Using automatic/tracked boxes', 'success'); return;
    }
    if (action === 'add-overlay') {
      recordHistory(null);
      var type = btn.dataset.type || 'text';
      var defaults = {
        title: { text: 'BIG TITLE', sizePct: 9, yPct: 12, end: Math.min(3.5, c.end - c.start) },
        text: { text: 'Your text here', sizePct: 5, yPct: 22, end: 4 },
        pill: { text: 'LABEL', sizePct: 5, yPct: 82, end: 4, background: '#0b0b0b' },
        lowerthird: { text: 'Name · Role', sizePct: 5, yPct: 88, end: 5, xPct: 25, background: '#0b0b0b' },
        badge: { text: '#1', sizePct: 5, yPct: 8, xPct: 10, end: 4, background: '#ffd600' },
        comment: { text: 'Comment text', sizePct: 4, yPct: 70, end: 5, xPct: 30 },
        subscribe: { text: 'Subscribe', sizePct: 6, yPct: 84, end: 4, background: '#ff0000', color: '#ffffff' },
        box: { text: '', sizePct: 5, yPct: 40, xPct: 50, end: 4, color: '#ffd600' },
        circle: { text: '', sizePct: 5, yPct: 40, xPct: 50, end: 4, color: '#ffd600' },
        broll: { text: '', sizePct: 42, yPct: 62, xPct: 72, fullscreen: false, motion: 'kenburns', start: 0, end: Math.min(4, c.end - c.start), color: '#ffffff' },
        brollfull: { text: '', sizePct: 100, yPct: 0, xPct: 50, fullscreen: true, motion: 'kenburns', start: 0, end: Math.min(4, c.end - c.start), color: '#ffffff' }
      }[type] || {};
      var finalType = type === 'brollfull' ? 'broll' : type;
      c.overlays = c.overlays || [];
      c.overlays.push(Object.assign({ type: finalType, start: 0, xPct: 50, yPct: 20, sizePct: 5, color: '#ffffff', fullscreen: false, motion: 'kenburns' }, defaults));
      renderPanel(); scheduleSave(); onVideoTime(); return;
    }
    if (action === 'remove-overlay') {
      var oi = Number(btn.dataset.index);
      recordHistory(null);
      if (c.overlays) c.overlays.splice(oi, 1);
      renderPanel(); scheduleSave(); onVideoTime(); return;
    }
    if (action === 'upload-music' || action === 'upload-logo' || action === 'upload-broll') {
      var fileEl = action === 'upload-music' ? $('ns-music-file') : action === 'upload-logo' ? $('ns-logo-file') : $('ns-broll-file');
      if (!fileEl || !fileEl.files || !fileEl.files[0]) return toast('Choose a file first', 'warning');
      var kind = action === 'upload-music' ? 'music' : action === 'upload-logo' ? 'logo' : 'broll';
      uploadAsset(kind, fileEl.files[0], function (asset) {
        recordHistory(null);
        if (!S.boot.assets) S.boot.assets = [];
        S.boot.assets.push(asset);
        if (kind === 'music') { c.musicAssetId = asset.id; c.music = true; }
        else if (kind === 'logo') { c.logoAssetId = asset.id; }
        else {
          c.overlays = c.overlays || [];
          var lastOv = c.overlays.find(function (o) { return /^(broll|image|video)/.test(o.type) && !o.assetId; });
          if (lastOv) {
            lastOv.assetId = asset.id;
          } else {
            c.overlays.push({
              type: 'broll', assetId: asset.id, text: '', color: '#ffffff',
              start: 0, end: Math.min(4, Math.max(1, c.end - c.start)),
              xPct: 72, yPct: 62, sizePct: 42, fullscreen: false, motion: 'kenburns'
            });
          }
        }
        renderPanel(); scheduleSave(); onVideoTime(); toast('Asset uploaded', 'success');
      });
      return;
    }
    if (action === 'apply-brand') {
      var bid = ($('ns-brand-select') || {}).value;
      var kit = (S.boot.brandKits || []).find(function (b) { return String(b.id) === bid; });
      if (!kit) return toast('Choose a saved brand kit first', 'warning');
      recordHistory(null);
      var cfg = kit.config || {};
      Object.keys(cfg).forEach(function (k) {
        if (k === 'wordEdits' || k === 'pieces' || k === 'overlays' || k === 'start' || k === 'end') return;
        c[k] = cfg[k];
      });
      if (cfg.caption) {
        Object.keys(cfg.caption).forEach(function (k) { if (k !== 'keywordList' && k !== 'emojisList') c[k] = cfg.caption[k]; });
      }
      if (kit.logoAssetId) c.logoAssetId = kit.logoAssetId;
      renderPanel(); scheduleSave(); onVideoTime(); toast('Brand kit applied', 'success'); return;
    }
    if (action === 'save-brand') {
      var name = (($('ns-brand-name') || {}).value || '').trim() || ('Brand ' + ((S.boot.brandKits || []).length + 1));
      var style = serializeCfg();
      delete style.wordEdits; delete style.pieces; delete style.overlays; delete style.start; delete style.end; delete style.export;
      var body = { name: name, logoAssetId: c.logoAssetId || null, config: style };
      api('/api/brand-kits', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) })
        .then(function (created) {
          S.boot.brandKits = S.boot.brandKits || []; S.boot.brandKits.unshift(created);
          renderPanel(); toast('Saved brand kit "' + name + '"', 'success');
        }).catch(function (e) { toast('Could not save brand: ' + e.message, 'danger'); });
      return;
    }
    if (action === 'delete-brand') {
      var delId = ($('ns-brand-select') || {}).value;
      if (!delId) return;
      api('/api/brand-kits/' + encodeURIComponent(delId), { method: 'DELETE' }).then(function () {
        S.boot.brandKits = (S.boot.brandKits || []).filter(function (b) { return String(b.id) !== String(delId); });
        renderPanel(); toast('Brand kit deleted', 'success');
      }).catch(function (e) { toast('Delete failed: ' + e.message, 'danger'); });
      return;
    }
    if (action === 'coach') {
      if (!S.clip || !S.clip.id) return toast('Select a clip suggestion first', 'warning');
      btn.disabled = true; var old = btn.textContent; btn.textContent = 'Reviewing your clip...';
      api('/api/jobs/' + jobId + '/suggestions/' + S.clip.id + '/coach', { method: 'POST' })
        .then(function (res) {
          if (res.success) {
            S.coach = res.coach;
            S.clip.aiMeta = S.clip.aiMeta || {}; S.clip.aiMeta.coach = res.coach;
            renderPanel(); toast('AI review ready', 'success');
          } else { toast(res.error || 'AI review failed', 'danger'); btn.disabled = false; btn.textContent = old; }
        }).catch(function (e) { toast('AI review failed: ' + e.message, 'danger'); btn.disabled = false; btn.textContent = old; });
      return;
    }
    if (action === 'apply-hook') {
      c.hookText = btn.dataset.value || c.hookText; c.hook = true;
      renderPanel(); scheduleSave(); onVideoTime(); toast('Hook updated', 'success'); return;
    }
    if (action === 'apply-trim') {
      var s = Number(btn.dataset.start), e = Number(btn.dataset.end);
      if (isFinite(s) && isFinite(e) && e > s) {
        c.start = s; c.end = e; c.pieces = [];
        // also persist suggestion start/end for other pages
        if (S.clip && S.clip.id) {
          api('/api/jobs/' + jobId + '/suggestions/' + S.clip.id + '/time', {
            method: 'PATCH', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ start: s, end: e })
          }).catch(function (err) { console.warn('[studio] time patch failed', err); });
        }
        S.selectedPiece = null;
        renderPanel(); renderTimelineStrip(); scheduleSave(); onVideoTime(); toast('Trim applied', 'success');
      }
      return;
    }
    if (action === 'copy-platform') {
      var text = btn.dataset.value || '';
      function done() { toast('Copy copied', 'success'); }
      if (navigator.clipboard && navigator.clipboard.writeText) navigator.clipboard.writeText(text).then(done).catch(function () { fallbackCopy(text); done(); });
      else { fallbackCopy(text); done(); }
      return;
    }
    if (action === 'save-now') { saveNow(); return; }
    if (action === 'render') { startRender(btn); return; }
    if (action === 'reanalyze' || action === 'regenerate') {
      var body = {
        minLen: Number(($('ns-ra-min') || {}).value || 15),
        maxLen: Number(($('ns-ra-max') || {}).value || 90),
        count: Number(($('ns-ra-count') || {}).value || 0),
        genre: ($('ns-ra-genre') || {}).value || '',
        focus: ($('ns-ra-focus') || {}).value || '',
        avoidShown: ($('ns-ra-avoid') || {}).checked !== false
      };
      if (action === 'regenerate') body.avoidShown = true;
      btn.disabled = true;
      var statusEl = $('ns-ra-status');
      if (statusEl) { statusEl.className = 'is-size-7 has-text-info mt-2'; statusEl.textContent = 'Starting re-analysis...'; }
      saveNow().catch(function (err) { console.warn('[studio] pre-reanalysis save failed:', err); });
      api('/api/jobs/' + jobId + (action === 'regenerate' ? '/regenerate' : '/reanalyze'), {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body)
      }).then(function () {
        if (statusEl) statusEl.textContent = 'Re-analysis started. This page reloads when suggestions are ready...';
        pollJobReady();
      }).catch(function (e) {
        btn.disabled = false;
        if (statusEl) { statusEl.className = 'is-size-7 has-text-danger mt-2'; statusEl.textContent = 'Re-analysis failed: ' + e.message; }
      });
      return;
    }
    if (action === 'create-clip') { createClipFromSelection(); return; }
    if (action === 'clip-from-search') { createClipFromSearch(); return; }
  }

  function splitAtPlayhead() {
    var c = S.cfg;
    if (!c) return;
    var vt = S.video ? S.video.currentTime : c.start;
    var pieces = (c.pieces && c.pieces.length) ? c.pieces.slice() : [{ start: c.start, end: c.end, speed: 1, volume: 1 }];
    var idx = pieces.findIndex(function (p) { return vt > p.start + 0.3 && vt < p.end - 0.3; });
    if (idx < 0) return toast('Move the playhead inside a piece to split it', 'warning');
    recordHistory(null);
    var p = pieces[idx];
    var a = { start: p.start, end: vt, speed: p.speed, volume: p.volume };
    var b = { start: vt, end: p.end, speed: p.speed, volume: p.volume };
    pieces.splice(idx, 1, a, b);
    c.pieces = pieces;
    S.selectedPiece = null;
    renderPanel(); renderTimelineStrip(); scheduleSave(); onVideoTime();
    toast('Split piece at ' + fmtTime(vt), 'success');
  }

  function fallbackCopy(text) {
    var ta = document.createElement('textarea');
    ta.value = text; document.body.appendChild(ta); ta.select();
    try { document.execCommand('copy'); } catch (e) { console.warn('[studio] copy failed', e); }
    document.body.removeChild(ta);
  }

  function uploadAsset(kind, file, cb) {
    var fd = new FormData();
    fd.append('file', file);
    fd.append('kind', kind);
    api('/api/jobs/' + jobId + '/assets', { method: 'POST', body: fd })
      .then(cb)
      .catch(function (e) { toast('Upload failed: ' + e.message, 'danger'); });
  }

  // ─── Transcript tab ─────────────────────────────────────

  function bindTranscriptPanel() {
    var body = $('ns-transcript-body');
    if (!body) return;
    var selection = [];
    function updateSelection() {
      try {
        var sel = window.getSelection();
        selection = [];
        if (sel && sel.rangeCount && body.contains(sel.anchorNode) && body.contains(sel.focusNode)) {
          var range = sel.getRangeAt(0);
          Array.prototype.forEach.call(body.querySelectorAll('.ns-tw'), function (sp) {
            if (range.intersectsNode(sp)) selection.push(Number(sp.dataset.wi));
          });
        }
      } catch (e) { selection = []; }
      var btn = $('ns-create-clip-btn');
      var label = $('ns-selection-label');
      if (selection.length) {
        selection.sort(function (a, b) { return a - b; });
        var a = (S.boot.words || [])[selection[0]], b = (S.boot.words || [])[selection[selection.length - 1]];
        if (a && b && btn) {
          var dur = b.e - a.s;
          btn.disabled = dur < 3;
          if (label) label.textContent = fmtTime(a.s) + ' - ' + fmtTime(b.e) + ' (' + Math.round(dur) + 's)';
        }
      } else {
        if (btn) btn.disabled = true;
        if (label) label.textContent = '';
      }
    }
    body.addEventListener('click', function (ev) {
      var sp = ev.target.closest('.ns-tw');
      if (sp && S.video) { S.video.currentTime = Number(sp.dataset.s) + 0.01; }
      updateSelection();
    });
    document.addEventListener('selectionchange', updateSelection);
    body.addEventListener('mouseup', updateSelection);
    S._selection = selection;
    S._updateSelection = updateSelection;
  }

  function filterTranscript(q) {
    var body = $('ns-transcript-body');
    if (!body) return;
    q = (q || '').trim().toLowerCase();
    var first = null;
    var matches = [];
    Array.prototype.forEach.call(body.querySelectorAll('.ns-tw'), function (sp) {
      var hit = q.length > 1 && sp.textContent.toLowerCase().indexOf(q) >= 0;
      sp.classList.toggle('ns-hit', hit);
      if (hit) {
        matches.push(Number(sp.dataset.wi));
        if (!first) first = sp;
      }
    });
    S.searchMatches = matches;
    var countEl = $('ns-search-count');
    if (countEl) countEl.textContent = q.length > 1 ? (matches.length + ' match' + (matches.length === 1 ? '' : 'es')) : '';
    var clipBtn = $('ns-search-clip-btn');
    if (clipBtn) clipBtn.disabled = !matches.length;
    if (first) first.scrollIntoView({ block: 'center', behavior: 'smooth' });
  }

  function createClipApi(start, end, title, toastMsg) {
    api('/api/jobs/' + jobId + '/suggestions', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ start: start, end: end, title: title })
    }).then(function (created) {
      S.boot.suggestions = S.boot.suggestions || [];
      S.boot.suggestions.push(created);
      var opt = document.createElement('option');
      opt.value = created.id; opt.textContent = created.title + ' (' + fmtTime(created.start) + '-' + fmtTime(created.end) + ')';
      var selEl = $('ns-clip-select');
      if (selEl) selEl.appendChild(opt);
      selectClip(created);
      toast(toastMsg, 'success');
    }).catch(function (e) { toast('Could not create clip: ' + e.message, 'danger'); });
  }

  function createClipFromSelection() {
    var sel = S._selection || [];
    if (!sel.length) return;
    sel.sort(function (a, b) { return a - b; });
    var words = S.boot.words || [];
    var a = words[sel[0]], b = words[sel[sel.length - 1]];
    if (!a || !b) return;
    var text = words.slice(sel[0], sel[sel.length - 1] + 1).map(function (w) { return w.w; }).join(' ');
    var first = text.split(/\s+/).slice(0, 7).join(' ').replace(/[,.;:]$/, '') || 'Manual clip';
    createClipApi(Math.max(0, a.s - 0.05),
      Math.min(S.boot.job.duration || b.e + 0.25, b.e + 0.25), first,
      'Clip created from your selection');
  }

  function createClipFromSearch() {
    var matches = (S.searchMatches || []).slice().sort(function (a, b) { return a - b; });
    if (!matches.length) return toast('Search for a word or phrase first', 'warning');
    var words = S.boot.words || [];
    var firstWord = words[matches[0]];
    if (!firstWord) return;
    var dur = Number(S.boot.job.duration) || (firstWord.e + 10);
    var start = Math.max(0, firstWord.s - 1.5);
    var end = Math.min(dur, firstWord.e + 2.5);
    // Include later matches that fall within a short, contiguous excerpt.
    for (var i = 1; i < matches.length; i++) {
      var mw = words[matches[i]];
      if (mw && mw.s <= end + 8 && mw.e + 1.5 - start <= 60) {
        end = Math.min(dur, Math.max(end, mw.e + 1.5));
      }
    }
    if (end - start < 3.0) end = Math.min(dur, start + 3.0);
    var text = words.slice(matches[0], matches[matches.length - 1] + 1).map(function (w) { return w.w; }).join(' ');
    var title = text.split(/\s+/).slice(0, 7).join(' ').replace(/[,.;:]$/, '') || 'Search clip';
    createClipApi(start, end, title, 'Clip created from search matches');
  }

  // ─── Render ─────────────────────────────────────────────

  function startRender(btn) {
    if (!S.clip || !S.clip.id) return toast('Select a clip suggestion first', 'warning');
    if (btn) { btn.disabled = true; btn.textContent = 'Rendering...'; }
    var statusEl = $('ns-render-status');
    saveNow().then(function () {
      return api('/api/jobs/' + jobId + '/suggestions/' + S.clip.id + '/render', {
        method: 'POST', headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ format: S.cfg.format, resolution: S.cfg.resolution })
      });
    }).then(function (res) {
      S.renderId = res.renderId;
      if (statusEl) statusEl.innerHTML = '<p class="is-size-7 has-text-info">Rendering... <span id="ns-render-pct">0%</span></p><progress class="progress is-small is-primary" id="ns-render-bar" max="100" value="0"></progress><p class="is-size-7 has-text-grey" id="ns-render-stage"></p>';
      pollRender();
    }).catch(function (e) {
      if (btn) { btn.disabled = false; btn.textContent = 'Render clip'; }
      if (statusEl) statusEl.innerHTML = '<div class="notification is-danger is-size-7">' + esc(e.message) + '</div>';
    });
  }

  function pollRender() {
    if (!S.renderId) return;
    clearTimeout(S.renderTimer);
    api('/api/renders/' + S.renderId + '/status').then(function (st) {
      var bar = $('ns-render-bar'), pct = $('ns-render-pct'), stage = $('ns-render-stage');
      if (bar) bar.value = st.progress || 0;
      if (pct) pct.textContent = (st.progress || 0) + '%';
      if (stage) stage.textContent = st.stage || st.status || '';
      if (st.status === 'COMPLETED') {
        var btn = $('ns-render-btn');
        if (btn) { btn.disabled = false; btn.textContent = 'Render clip'; }
        var statusEl = $('ns-render-status');
        if (statusEl) {
          statusEl.innerHTML = '<div class="notification is-success is-light is-size-7">Render complete (' +
            (st.fileSize ? (st.fileSize / 1048576).toFixed(1) + ' MB' : 'done') + ')' +
            '<div class="buttons mt-2">' +
            (st.downloadUrl ? '<a class="button is-small is-primary" href="' + esc(st.downloadUrl) + '">Download ' + esc((st.format || 'mp4').toUpperCase()) + '</a>' : '') +
            (st.srtUrl ? '<a class="button is-small is-light" href="' + esc(st.srtUrl) + '">SRT captions</a>' : '') +
            (st.coverUrl ? '<a class="button is-small is-light" href="' + esc(st.coverUrl) + '" target="_blank">Cover PNG</a>' : '') +
            '</div>' + (st.coverUrl ? '<img src="' + esc(st.coverUrl) + '" alt="cover" style="max-height:180px;border-radius:6px;margin-top:8px;">' : '') + '</div>';
        }
        return;
      }
      if (st.status === 'FAILED') {
        var btn2 = $('ns-render-btn');
        if (btn2) { btn2.disabled = false; btn2.textContent = 'Render clip'; }
        var statusEl2 = $('ns-render-status');
        if (statusEl2) statusEl2.innerHTML = '<div class="notification is-danger is-size-7">Render failed: ' + esc(st.error || 'unknown error') + '</div>';
        return;
      }
      S.renderTimer = setTimeout(pollRender, 1500);
    }).catch(function (e) {
      S.renderTimer = setTimeout(pollRender, 2500);
    });
  }

  function pollJobReady() {
    clearTimeout(S.jobPoll);
    api('/api/jobs/' + jobId + '/studio').then(function (boot) {
      var status = (boot.job || {}).status;
      var statusEl = $('ns-ra-status');
      if (status === 'SUGGESTIONS_READY' || status === 'FAILED') {
        if (statusEl) {
          statusEl.className = 'is-size-7 mt-2 ' + (status === 'FAILED' ? 'has-text-danger' : 'has-text-success');
          statusEl.textContent = status === 'FAILED' ? 'Analysis failed. Check job logs.' : 'New suggestions ready - reloading...';
        }
        if (status === 'SUGGESTIONS_READY') setTimeout(function () { window.location.reload(); }, 800);
      } else {
        if (statusEl) statusEl.textContent = 'Re-analysis in progress (' + status + ')...';
        S.jobPoll = setTimeout(pollJobReady, 3000);
      }
    }).catch(function () { S.jobPoll = setTimeout(pollJobReady, 4000); });
  }

  window.addEventListener('resize', function () {
    if (S.cfg && S.video) { renderTimelineStrip(); onVideoTime(); }
  });

  function toggleKeysOverlay(show) {
    S.showKeys = show != null ? !!show : !S.showKeys;
    var el = $('ns-keys-overlay');
    if (el) el.hidden = !S.showKeys;
  }

  function removeSelectedPiece() {
    var c = S.cfg;
    if (!c) return;
    ensurePieces();
    if (S.selectedPiece == null || !c.pieces[S.selectedPiece]) return toast('Select a piece on the timeline first', 'warning');
    if (c.pieces.length <= 1) return toast('Cannot remove the only piece', 'warning');
    recordHistory(null);
    c.pieces.splice(S.selectedPiece, 1);
    S.selectedPiece = null;
    syncClipBoundsFromPieces(c);
    renderPanel(); renderTimelineStrip(); scheduleSave(); onVideoTime();
    toast('Piece removed', 'info');
  }

  document.addEventListener('keydown', function (ev) {
    if (!S.cfg) return;
    var t = ev.target;
    var tag = t && t.tagName ? t.tagName.toUpperCase() : '';
    var textTyping = tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT'
      || (t && t.isContentEditable);
    var typing = textTyping || tag === 'BUTTON';
    var mod = ev.ctrlKey || ev.metaKey;
    var key = String(ev.key || '').toLowerCase();
    if (mod && key === 'z') {
      if (textTyping && t && t.dataset && !t.dataset.wordEdit) return; // let text inputs undo normally
      ev.preventDefault();
      if (ev.shiftKey) redo(); else undo();
      return;
    }
    if (mod && key === 'y') {
      if (textTyping) return;
      ev.preventDefault(); redo(); return;
    }
    if (key === 'escape') {
      if (S.showKeys) { toggleKeysOverlay(false); ev.preventDefault(); }
      return;
    }
    if (key === '?' || (ev.shiftKey && key === '/')) {
      if (textTyping) return;
      ev.preventDefault(); toggleKeysOverlay(); return;
    }
    if (typing || mod || ev.altKey) {
      // Let focused buttons keep Space activation, but other shortcuts still work.
      if (!(tag === 'BUTTON' && !textTyping && key !== ' ' && ev.code !== 'Space')) return;
    }
    if (key === ' ' || ev.code === 'Space') {
      if (!S.video) return;
      ev.preventDefault();
      if (S.video.paused) {
        if (S.video.currentTime < S.cfg.start || S.video.currentTime >= S.cfg.end - 0.05) {
          S.video.currentTime = S.cfg.start + 0.02;
        }
        S.video.play().catch(function (e) { console.warn('[studio] play failed', e); });
      } else {
        S.video.pause();
      }
      return;
    }
    if (key === 'j' || key === 'l' || key === 'k') {
      ev.preventDefault();
      if (!S.video) return;
      if (key === 'k') { S.video.pause(); return; }
      var delta = key === 'j' ? -2 : 2;
      var maxDur = timelineDuration();
      S.video.currentTime = clamp((Number(S.video.currentTime) || 0) + delta, 0, maxDur - 0.02);
      onVideoTime();
      return;
    }
    if (key === 'arrowleft' || key === 'arrowright') {
      ev.preventDefault();
      if (!S.video) return;
      S.video.pause();
      var step = (key === 'arrowleft' ? -1 : 1) / 30;
      S.video.currentTime = clamp((Number(S.video.currentTime) || 0) + step, 0, timelineDuration() - 1 / 60);
      onVideoTime();
      return;
    }
    if (key === 'i' || key === 'o') {
      ev.preventDefault();
      if (!S.video) return;
      var vt = Number(S.video.currentTime) || 0;
      recordHistory('trim-key');
      if (key === 'i') S.cfg.start = clamp(vt, 0, Math.max(0, S.cfg.end - 0.25));
      else S.cfg.end = clamp(vt, S.cfg.start + 0.25, timelineDuration());
      renderPanel(); renderTimelineStrip(); scheduleSave(); onVideoTime();
      toast(key === 'i' ? 'Clip start set' : 'Clip end set', 'success');
      return;
    }
    if (key === 'e') {
      ev.preventDefault();
      if (!S.clip || !S.clip.id) return toast('Select a clip suggestion first', 'warning');
      S.tab = 'export';
      Array.prototype.forEach.call(document.querySelectorAll('#ns-tabs button'), function (x) {
        x.classList.toggle('is-info', x.dataset.tab === S.tab);
        x.classList.toggle('is-light', x.dataset.tab !== S.tab);
      });
      renderPanel();
      startRender($('ns-render-btn'));
      return;
    }
    if (key === 'delete' || key === 'backspace') {
      ev.preventDefault();
      removeSelectedPiece();
      return;
    }
    if (key === 's') {
      ev.preventDefault();
      splitAtPlayhead();
    }
  });

  window.addEventListener('beforeunload', function () {
    if (S.dirty && S.clip && S.clip.id && !S.clip.synthetic && navigator.sendBeacon) {
      // Best-effort: try sync save via fetch keepalive (PUT via fetch keepalive)
      try {
        fetch('/api/jobs/' + jobId + '/suggestions/' + S.clip.id + '/edit', {
          method: 'PUT', headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify(serializeCfg()), keepalive: true
        });
      } catch (e) { console.warn('[studio] final save on unload failed:', e); }
    }
  });

  loadBoot();
})();
