'use strict';
/* BiliStudio 前端 */

const BUILD = 'apk-1.3';
const $ = (s) => document.querySelector(s);
const $$ = (s) => Array.from(document.querySelectorAll(s));

const state = {
  items: [],
  view: [],
  selected: new Set(),
  filter: 'all',
  sort: 'new',
  q: '',
  settings: null,
  rendered: 0,
  chunk: 40,
  scanning: false,
  scanState: null,
  jobs: [],
  picker: { path: '/storage/emulated/0', target: 'mp4', root: '/storage/emulated/0' },
  detailCid: null,
  installPrompt: null,
};

/* ------------------------------ 工具 ------------------------------ */
const fmtDur = (ms) => {
  const s = Math.round((ms || 0) / 1000);
  if (!s) return '';
  const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), ss = s % 60;
  const p = (v) => String(v).padStart(2, '0');
  return h ? h + ':' + p(m) + ':' + p(ss) : p(m) + ':' + p(ss);
};
const fmtSize = (b) => {
  if (!b) return '';
  const u = ['B', 'KB', 'MB', 'GB', 'TB'];
  let i = 0, n = b;
  while (n >= 1024 && i < u.length - 1) { n /= 1024; i++; }
  return (n >= 100 || i === 0 ? Math.round(n) : n.toFixed(1)) + ' ' + u[i];
};
const shortPath = (p) => String(p || '').replace('/storage/emulated/0', '内部存储');

function toast(msg, ms = 2200) {
  const el = $('#toast');
  el.textContent = msg;
  el.classList.add('show');
  clearTimeout(toast._t);
  toast._t = setTimeout(() => el.classList.remove('show'), ms);
}

async function api(path, opts) {
  const res = await fetch(path, Object.assign({ headers: { 'Content-Type': 'application/json' } }, opts || {}));
  let json;
  try { json = await res.json(); } catch (e) { throw new Error('服务无响应'); }
  if (!json.ok) throw new Error(json.error || '请求失败');
  return json;
}

/* ------------------------------ 面板 ------------------------------ */
let openSheets = new Set();
function openSheet(id) {
  const sheet = document.getElementById(id);
  if (!sheet) return;
  openSheets.add(id);
  $('#backdrop').hidden = false;
  requestAnimationFrame(() => {
    $('#backdrop').classList.add('show');
    sheet.classList.add('open');
    sheet.setAttribute('aria-hidden', 'false');
  });
}
function closeSheet(id) {
  const sheet = document.getElementById(id);
  if (!sheet) return;
  openSheets.delete(id);
  sheet.classList.remove('open');
  sheet.setAttribute('aria-hidden', 'true');
  if (!openSheets.size) {
    $('#backdrop').classList.remove('show');
    setTimeout(() => { if (!openSheets.size) $('#backdrop').hidden = true; }, 320);
  }
}
function closeAllSheets() { Array.from(openSheets).forEach(closeSheet); }

/* ------------------------------ 状态 ------------------------------ */
async function loadStatus() {
  try {
    const s = await api('/api/status');
    state.settings = s.settings;
    state.scanning = s.library.scanning;
    state.scanState = s.library.state;
    state.jobs = s.jobs.list || [];
    state.shizuku = s.device || null;
    const sz = s.device || {};
    if (!sz.available) {
      setStatus(false, 'Shizuku 未运行');
      showShizuku('Shizuku 还没启动', '请先在桌面打开 Shizuku 应用，保持服务运行');
    } else if (!sz.granted) {
      setStatus(false, '需要授权 Shizuku');
      showShizuku('需要 Shizuku 授权', '授权后才能读取 B 站缓存目录');
    } else {
      setStatus(true, s.library.count ? `${s.library.count} 个缓存` : '就绪，等待扫描');
      hideShizuku();
    }
    if (s.library.scanning) showScan(s.library.state);
    renderSettings();
    updateJobBadge();
  } catch (e) {
    setStatus(false, '应用服务未就绪');
  }
}

function showShizuku(title, hint) {
  const bar = $('#shizukuBar');
  if (!bar) return;
  bar.hidden = false;
  $('#shizukuTitle').textContent = title;
  $('#shizukuHint').textContent = hint;
}

function hideShizuku() {
  const bar = $('#shizukuBar');
  if (bar) bar.hidden = true;
}

async function requestShizuku() {
  try {
    await api('/api/shizuku/request', { method: 'POST', body: '{}' });
    toast('已弹出 Shizuku 授权窗口，请点「允许」', 3200);
    setTimeout(loadStatus, 2500);
    setTimeout(loadStatus, 6000);
  } catch (e) {
    toast('请求失败：' + e.message);
  }
}

function setStatus(good, text) {
  $('#statusDot').className = 'dot ' + (good ? 'on' : 'warn');
  $('#statusText').textContent = text;
}

/* ------------------------------ 列表 ------------------------------ */
async function loadLibrary(showSkeleton) {
  if (showSkeleton) { $('#skeleton').hidden = false; buildSkeleton(); }
  try {
    const data = await api('/api/library');
    state.items = data.items || [];
    if (showSkeleton) $('#skeleton').hidden = true;
    state.selected = new Set([...state.selected].filter((cid) => state.items.some((i) => i.cid === cid)));
    refreshView();
    setStatus(true, `${data.count} 个缓存 · ${state.settings ? '设备桥就绪' : ''}`);
  } catch (e) {
    $('#skeleton').hidden = true;
    toast('读取列表失败：' + e.message);
  }
}

function buildGroups(arr) {
  const map = new Map();
  const out = [];
  for (const it of arr) {
    const key = it.avid ? 'a' + it.avid : 'c' + it.cid;
    let g = map.get(key);
    if (!g) {
      g = { key: key, items: [] };
      map.set(key, g);
      out.push(g);
    }
    g.items.push(it);
  }
  for (const g of out) {
    g.items.sort((a, b) => (a.page || 0) - (b.page || 0));
    g.rep = g.items[0];
  }
  return out;
}

function refreshView() {
  const q = state.q.trim().toLowerCase();
  let arr = state.items.slice();
  if (q) {
    arr = arr.filter((it) => (it.title + ' ' + (it.part || '') + ' ' + (it.up || '') + ' ' + it.cid).toLowerCase().includes(q));
  }
  if (state.filter === 'todo') arr = arr.filter((it) => it.out === 0);
  else if (state.filter === 'done') arr = arr.filter((it) => it.out !== 0);
  const sorters = {
    new: (a, b) => b.created - a.created,
    big: (a, b) => b.size - a.size,
    long: (a, b) => b.durationMs - a.durationMs,
    old: (a, b) => a.created - b.created,
    title: (a, b) => a.title.localeCompare(b.title, 'zh-CN'),
  };
  arr.sort(sorters[state.sort] || sorters.new);
  state.view = arr;
  state.groups = buildGroups(arr);
  state.rendered = 0;
  $('#grid').innerHTML = '';
  $('#empty').hidden = true;
  if (state.items.length) $('#skeleton').hidden = true;
  if (!state.items.length) {
    showEmpty('还没有缓存索引', state.scanning ? '正在读取 B 站缓存…' : '点击右上角刷新按钮，读取 B 站已下载的视频', !state.scanning);
    return;
  }
  if (!state.groups.length) {
    showEmpty('没有匹配的视频', q ? '换个关键词试试' : '当前筛选下没有内容', false);
    return;
  }
  renderChunk();
  syncSelection();
}

function showEmpty(title, text, btn) {
  $('#empty').hidden = false;
  $('#emptyTitle').textContent = title;
  $('#emptyText').textContent = text;
  $('#emptyBtn').hidden = !btn;
}

function buildSkeleton() {
  const sk = $('#skeleton');
  if (sk.childElementCount) return;
  let html = '';
  for (let i = 0; i < 6; i++) {
    html += '<div class="sk"><div class="sk-thumb"></div><div class="sk-line"></div><div class="sk-line"></div></div>';
  }
  sk.innerHTML = html;
}

function renderChunk() {
  const start = state.rendered;
  const end = Math.min(start + state.chunk, state.groups.length);
  if (start >= end) return;
  const frag = document.createDocumentFragment();
  for (let i = start; i < end; i++) frag.appendChild(buildCard(state.groups[i], i));
  $('#grid').appendChild(frag);
  state.rendered = end;
}

function buildCard(group, idx) {
  const it = group.rep;
  const multi = group.items.length > 1;
  const card = document.createElement('button');
  card.className = 'card';
  card.dataset.cid = it.cid;
  card.style.animationDelay = Math.min(idx % 20, 12) * 18 + 'ms';

  const thumb = document.createElement('div');
  thumb.className = 'thumb';

  const ph = document.createElement('div');
  ph.className = 'ph';
  ph.textContent = (it.title || '?').trim().slice(0, 2);
  thumb.appendChild(ph);

  const img = document.createElement('img');
  img.loading = 'lazy';
  img.decoding = 'async';
  img.alt = '';
  img.referrerPolicy = 'no-referrer';
  // 优先直连 B 站图床的缩略图（快），失败再走本地接口读缓存里的 cover.jpg
  img.src = it.coverUrl || ('/api/cover?cid=' + encodeURIComponent(it.cid));
  img.addEventListener('load', () => { img.classList.add('ready'); ph.style.display = 'none'; });
  img.addEventListener('error', () => {
    if (!img.dataset.fb) {
      img.dataset.fb = '1';
      img.src = '/api/cover?cid=' + encodeURIComponent(it.cid);
    } else {
      img.remove();
    }
  });
  thumb.appendChild(img);

  if (it.qualityLabel) {
    const q = document.createElement('span');
    q.className = 'qual';
    q.textContent = it.qualityLabel;
    thumb.appendChild(q);
  } else if (it.quality) {
    const q = document.createElement('span');
    q.className = 'qual';
    q.textContent = it.quality + 'P';
    thumb.appendChild(q);
  }

  const dur = fmtDur(it.durationMs);
  if (dur) {
    const d = document.createElement('span');
    d.className = 'dur';
    d.textContent = dur;
    thumb.appendChild(d);
  }

  if (it.out) {
    const flag = document.createElement('div');
    flag.className = 'flag';
    if (it.out & 1) { const s = document.createElement('span'); s.textContent = 'MP4'; flag.appendChild(s); }
    if (it.out & 2) { const s = document.createElement('span'); s.className = 'mp3'; s.textContent = 'MP3'; flag.appendChild(s); }
    thumb.appendChild(flag);
  }

  if (it.completed === false) {
    const w = document.createElement('span');
    w.className = 'warn-flag';
    w.textContent = '未下载完';
    thumb.appendChild(w);
  } else if (multi) {
    const w = document.createElement('span');
    w.className = 'warn-flag pcount';
    w.textContent = '共 ' + group.items.length + ' P';
    thumb.appendChild(w);
  }

  const check = document.createElement('div');
  check.className = 'check';
  check.innerHTML = '<svg viewBox="0 0 24 24"><path d="m5 12.5 4.6 4.6L19 7.5" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round" stroke-linejoin="round"/></svg>';
  thumb.appendChild(check);

  const meta = document.createElement('div');
  meta.className = 'meta';
  const title = document.createElement('div');
  title.className = 'title';
  title.textContent = it.title;
  meta.appendChild(title);

  const sub = document.createElement('div');
  sub.className = 'sub';
  const up = document.createElement('span');
  up.textContent = it.up || '未知 UP 主';
  up.style.overflow = 'hidden';
  up.style.textOverflow = 'ellipsis';
  sub.appendChild(up);
  if (it.size) {
    const i = document.createElement('i'); i.textContent = '·'; sub.appendChild(i);
    const sz = document.createElement('span'); sz.textContent = fmtSize(it.size); sub.appendChild(sz);
  }
  meta.appendChild(sub);

  if (it.part) {
    const p = document.createElement('div');
    p.className = 'part';
    p.textContent = 'P ' + it.part;
    meta.appendChild(p);
  }

  card.appendChild(thumb);
  card.appendChild(meta);

  let pressTimer = null;
  let longPressed = false;
  card.addEventListener('pointerdown', () => {
    longPressed = false;
    pressTimer = setTimeout(() => {
      longPressed = true;
      if (navigator.vibrate) navigator.vibrate(8);
      openDetail(it.cid);
    }, 480);
  });
  const cancel = () => { clearTimeout(pressTimer); };
  card.addEventListener('pointerup', cancel);
  card.addEventListener('pointerleave', cancel);
  card.addEventListener('pointercancel', cancel);
  card.addEventListener('click', () => {
    clearTimeout(pressTimer);
    if (longPressed) { longPressed = false; return; }
    if (multi) { openParts(group); return; }
    toggleSelect(it.cid, card);
  });

  if (!multi && state.selected.has(it.cid)) card.classList.add('selected');
  return card;
}

/* ------------------------------ 选择 ------------------------------ */
function toggleSelect(cid, card) {
  if (state.selected.has(cid)) {
    state.selected.delete(cid);
    card && card.classList.remove('selected');
  } else {
    state.selected.add(cid);
    card && card.classList.add('selected');
    if (navigator.vibrate) navigator.vibrate(6);
  }
  syncSelection();
}

function syncSelection() {
  const n = state.selected.size;
  const bar = $('#actionbar');
  if (n > 0) {
    bar.hidden = false;
    $('#selCount').textContent = n;
    const delMode = state.filter === 'done';
    bar.classList.toggle('delete-mode', delMode);
    const dt = $('#deleteSelText');
    if (dt) dt.textContent = '删除导出文件（' + n + '）';
  } else {
    bar.hidden = true;
    bar.classList.remove('delete-mode');
  }
  $$('#grid .card').forEach((c) => c.classList.toggle('selected', state.selected.has(c.dataset.cid)));
}

/* ------------------------------ 转码 ------------------------------ */
async function convert(type) {
  const cids = Array.from(state.selected);
  if (!cids.length) return;
  try {
    const r = await api('/api/jobs', {
      method: 'POST',
      body: JSON.stringify({ cids, type }),
    });
    toast(`已加入 ${r.created} 个 ${type.toUpperCase()} 任务 → ${shortPath(r.dir)}`, 2600);
    state.selected.clear();
    syncSelection();
    await loadJobs();
    openSheet('jobsSheet');
  } catch (e) {
    toast('加入任务失败：' + e.message, 3000);
  }
}

/* ------------------------------ 任务 ------------------------------ */
async function loadJobs() {
  try {
    const r = await api('/api/jobs');
    state.jobs = r.jobs || [];
    state.settings = r.settings || state.settings;
    renderJobs();
    updateJobBadge();
    renderSettings();
  } catch (e) { /* ignore */ }
}

function updateJobBadge() {
  const running = state.jobs.filter((j) => j.status === 'running' || j.status === 'queued').length;
  const badge = $('#jobBadge');
  badge.hidden = running === 0;
  badge.textContent = running > 9 ? '9+' : running;
  const chip = $('#taskChip');
  if (running > 0) {
    chip.hidden = false;
    const job = state.jobs.find((j) => j.status === 'running') || state.jobs.find((j) => j.status === 'queued');
    const pct = job ? job.progress : 0;
    $('#ringFg').style.strokeDashoffset = String(94.2 * (1 - pct / 100));
    $('#taskChipText').textContent = running > 1 ? `转码中 ${running} 个` : (job && job.status === 'running' ? `转码 ${pct}%` : '排队中…');
  } else {
    chip.hidden = true;
  }
}

function renderJobs() {
  const list = $('#jobList');
  const empty = $('#jobEmpty');
  if (!state.jobs.length) {
    list.innerHTML = '';
    empty.hidden = false;
    return;
  }
  empty.hidden = true;
  list.innerHTML = '';
  for (const j of state.jobs.slice(0, 60)) {
    const el = document.createElement('div');
    el.className = 'job' + (j.status === 'done' ? ' out' : '');
    const top = document.createElement('div');
    top.className = 'job-top';
    const type = document.createElement('span');
    type.className = 'job-type ' + j.type;
    type.textContent = j.type.toUpperCase();
    const title = document.createElement('span');
    title.className = 'job-title';
    title.textContent = j.title || j.cid;
    const st = document.createElement('span');
    st.className = 'job-state';
    if (j.status === 'done') { st.classList.add('ok'); st.textContent = fmtSize(j.size) || '完成'; }
    else if (j.status === 'error') { st.classList.add('err'); st.textContent = '失败'; }
    else if (j.status === 'canceled') { st.textContent = '已取消'; }
    else if (j.status === 'queued') { st.textContent = '排队'; }
    else { st.textContent = j.progress + '%'; }
    top.appendChild(type); top.appendChild(title); top.appendChild(st);
    if (j.status === 'error') {
      const rt = document.createElement('button');
      rt.className = 'job-x';
      rt.textContent = '重试';
      rt.addEventListener('click', async (ev) => {
        ev.stopPropagation();
        await api('/api/jobs/retry', { method: 'POST', body: JSON.stringify({ id: j.id }) }).catch(() => {});
        loadJobs();
      });
      top.appendChild(rt);
    }
    if (j.status === 'running' || j.status === 'queued') {
      const x = document.createElement('button');
      x.className = 'job-x'; x.textContent = '取消';
      x.addEventListener('click', async (ev) => {
        ev.stopPropagation();
        await api('/api/jobs/cancel', { method: 'POST', body: JSON.stringify({ id: j.id }) }).catch(() => {});
        loadJobs();
      });
      top.appendChild(x);
    }
    el.appendChild(top);
    const bar = document.createElement('div');
    bar.className = 'job-bar';
    const fill = document.createElement('i');
    fill.style.width = (j.status === 'done' ? 100 : j.progress || 0) + '%';
    bar.appendChild(fill);
    el.appendChild(bar);
    const msg = document.createElement('div');
    msg.className = 'job-msg';
    msg.textContent = j.status === 'done' ? shortPath(j.outPath) : (j.message || '');
    el.appendChild(msg);
    list.appendChild(el);
  }
}

/* ------------------------------ 详情 ------------------------------ */
async function openDetail(cid) {
  const it = state.items.find((i) => i.cid === cid);
  if (!it) return;
  state.detailCid = cid;
  const body = $('#detailBody');
  body.innerHTML = '';

  const hero = document.createElement('div');
  hero.className = 'detail-hero';
  const img = document.createElement('img');
  img.referrerPolicy = 'no-referrer';
  img.src = it.coverUrl || ('/api/cover?cid=' + encodeURIComponent(cid));
  img.alt = '';
  img.addEventListener('error', () => {
    if (!img.dataset.fb) { img.dataset.fb = '1'; img.src = '/api/cover?cid=' + encodeURIComponent(cid); }
    else img.remove();
  });
  hero.appendChild(img);
  const play = document.createElement('button');
  play.className = 'hero-play';
  play.innerHTML = '<span><svg viewBox="0 0 24 24"><path d="M8 5.5v13l11-6.5z" fill="currentColor"/></svg></span>';
  play.addEventListener('click', () => playVideo(cid, it.title));
  hero.appendChild(play);
  body.appendChild(hero);

  const h = document.createElement('div');
  h.className = 'detail-title';
  h.textContent = it.title;
  body.appendChild(h);

  const chips = document.createElement('div');
  chips.className = 'detail-chips';
  const add = (t) => { if (!t) return; const s = document.createElement('span'); s.textContent = t; chips.appendChild(s); };
  add(it.up ? 'UP · ' + it.up : '');
  add(fmtDur(it.durationMs) ? '时长 ' + fmtDur(it.durationMs) : '');
  add(it.qualityLabel || (it.quality ? it.quality + 'P' : ''));
  add(it.size ? fmtSize(it.size) : '');
  add(it.completed === false ? '缓存未完整' : '缓存完整');
  add(it.cid ? 'cid ' + it.cid : '');
  body.appendChild(chips);

  const actions = document.createElement('div');
  actions.className = 'detail-actions';
  const bMp4 = document.createElement('button');
  bMp4.className = 'to-mp4';
  bMp4.innerHTML = '转 MP4<small>合流音视频</small>';
  bMp4.addEventListener('click', () => { state.selected = new Set([cid]); syncSelection(); convert('mp4'); closeSheet('detailSheet'); });
  const bMp3 = document.createElement('button');
  bMp3.className = 'to-mp3';
  const af = (state.settings && state.settings.audioFormat) === 'm4a' ? 'm4a' : 'mp3';
  bMp3.innerHTML = (af === 'm4a' ? '转 M4A<small>无损 · 秒出</small>' : '转 MP3<small>封面 + 歌词</small>');
  bMp3.addEventListener('click', () => { state.selected = new Set([cid]); syncSelection(); convert(af); closeSheet('detailSheet'); });
  actions.appendChild(bMp4); actions.appendChild(bMp3);
  if (it.hasAudio === false) bMp3.disabled = true;
  body.appendChild(actions);

  const out = document.createElement('div');
  out.className = 'detail-out';
  if (it.outPaths && it.outPaths.mp4) out.innerHTML += '<b>已导出 MP4：</b>' + escapeHtml(it.outPaths.mp4) + '<br>';
  if (it.outPaths && it.outPaths.mp3) out.innerHTML += '<b>已导出 MP3：</b>' + escapeHtml(it.outPaths.mp3) + '<br>';
  out.innerHTML += '<b>缓存位置：</b>' + escapeHtml(shortPath('/storage/emulated/0/Android/data/tv.danmaku.bili/download/'));
  body.appendChild(out);

  const clean = document.createElement('button');
  clean.className = 'ghost-btn danger';
  clean.style.cssText = 'width:100%;margin:12px 0 0';
  clean.textContent = '清理 B 站原缓存';
  clean.addEventListener('click', async () => {
    const ok = await askConfirm('清理这个视频的原缓存？', '会删除 B 站缓存里的 m4s 等文件；已经导出的 MP4/MP3 不受影响，但之后不能再从缓存重新导出。');
    if (!ok) return;
    try {
      const r = await api('/api/cache/clean', { method: 'POST', body: JSON.stringify({ cids: [cid] }) });
      toast('已清理，释放 ' + (fmtSize(r.freed) || '0 B'));
      closeSheet('detailSheet');
      await loadLibrary(false);
    } catch (e) {
      toast('清理失败：' + e.message);
    }
  });
  body.appendChild(clean);

  if (it.out) {
    const del = document.createElement('button');
    del.className = 'ghost-btn danger';
    del.style.cssText = 'width:100%;margin:12px 0 0';
    del.textContent = '删除已导出的文件';
    del.addEventListener('click', () => {
      closeSheet('detailSheet');
      deleteOutputs([cid], '');
    });
    body.appendChild(del);
  }

  const sel = document.createElement('button');
  sel.className = 'ghost-btn';
  sel.style.cssText = 'width:100%;margin:14px 0 6px';
  sel.textContent = state.selected.has(cid) ? '取消选择' : '加入选择';
  sel.addEventListener('click', () => {
    toggleSelect(cid, null);
    closeSheet('detailSheet');
  });
  body.appendChild(sel);
  const pad = document.createElement('div');
  pad.className = 'sheet-pad';
  body.appendChild(pad);

  openSheet('detailSheet');
}

function escapeHtml(s) {
  return String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
}

/* ------------------------------ 设置 ------------------------------ */
function renderSettings() {
  if (!state.settings) return;
  const s = state.settings;
  $('#mp4Path').textContent = shortPath(s.mp4Dir);
  $('#mp3Path').textContent = shortPath(s.mp3Dir);
  $('#abMp4Path').textContent = shortPath(s.mp4Dir);
  $('#abMp3Path').textContent = shortPath(s.mp3Dir);
  $('#optAuto').checked = !!s.autoScan;
  $('#optLyrics').checked = !!s.lyrics;
  $('#optByUp').checked = !!s.subfolderByUp;
  $('#optByDate').checked = !!s.subfolderByDate;
  const fmt = s.audioFormat === 'm4a' ? 'M4A' : 'MP3';
  $('#audioFmtText').textContent = fmt === 'M4A' ? 'M4A（无损、秒出）' : 'MP3（可写封面/歌词）';
  $$('#audioFmtSeg button').forEach((b) => b.classList.toggle('active', (b.dataset.fmt || 'mp3') === (s.audioFormat || 'mp3')));
  $('#cacheRootText').textContent = shortPath(s.cacheRoot || '');
  $('#abMp3Path').textContent = shortPath(s.mp3Dir);
  const icon = $('#btnMp3 .ab-icon');
  if (icon) icon.textContent = fmt;
  const lbl = $('#btnMp3 .ab-text b');
  if (lbl) lbl.textContent = '转 ' + fmt;
  $$('#nameChips button').forEach((b) => b.classList.toggle('active', b.dataset.tpl === s.nameTemplate));
  const sample = state.items[0];
  const tpl = s.nameTemplate || '{title}';
  const d = sample && sample.created ? new Date(sample.created) : new Date();
  const p2 = (v) => String(v).padStart(2, '0');
  const dateStr = d.getFullYear() + '-' + p2(d.getMonth() + 1) + '-' + p2(d.getDate());
  const example = tpl
    .replace('{title}', sample ? sample.title.slice(0, 18) : '视频标题')
    .replace('{up}', (sample && sample.up) || 'UP主')
    .replace('{date}', dateStr)
    .replace('{quality}', (sample && (sample.qualityLabel || sample.quality + 'P')) || '1080P')
    .replace(/[\\/:*?"<>|]/g, ' ');
  $('#nameExample').textContent = example + ('.mp4 / .mp3');
  const st = state.scanState || {};
  $('#aboutStats').innerHTML =
    '缓存索引：' + state.items.length + ' 条' +
    (state.settings ? '<br>MP4 → ' + escapeHtml(s.mp4Dir) + '<br>MP3 → ' + escapeHtml(s.mp3Dir) : '');
}

async function saveSettings(patch) {
  try {
    const r = await api('/api/settings', { method: 'POST', body: JSON.stringify(patch) });
    state.settings = r.settings;
    renderSettings();
  } catch (e) {
    toast('保存失败：' + e.message);
  }
}

/* ------------------------------ 目录选择 ------------------------------ */
async function openPicker(target) {
  state.picker.target = target;
  const current = target === 'mp3' ? state.settings.mp3Dir
    : target === 'cache' ? state.settings.cacheRoot : state.settings.mp4Dir;
  $('#pickerTitle').textContent = target === 'mp3' ? '选择音频文件夹'
    : target === 'cache' ? '选择 B 站缓存目录' : '选择视频文件夹';
  await browse(current || '/storage/emulated/0');
  openSheet('pickerSheet');
}

async function browse(path) {
  try {
    const r = await api('/api/fs?path=' + encodeURIComponent(path));
    state.picker.path = r.path;
    $('#pickerPath').textContent = r.path + '/';
    const list = $('#pickerList');
    list.innerHTML = '';
    const up = document.createElement('button');
    up.className = 'picker-item';
    up.innerHTML = '<svg viewBox="0 0 24 24"><path d="M5 12h13M11 5l-7 7 7 7" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/></svg><span>上一级</span>';
    up.addEventListener('click', () => { if (r.parent) browse(r.parent); });
    list.appendChild(up);
    if (!r.dirs.length) {
      const e = document.createElement('div');
      e.className = 'picker-empty';
      e.textContent = '这里没有子文件夹';
      list.appendChild(e);
    }
    for (const d of r.dirs) {
      const b = document.createElement('button');
      b.className = 'picker-item';
      b.innerHTML = '<svg viewBox="0 0 24 24"><path d="M3 7.5A2.5 2.5 0 0 1 5.5 5h3.2l1.6 2h8.2A2.5 2.5 0 0 1 21 9.5v7A2.5 2.5 0 0 1 18.5 19h-13A2.5 2.5 0 0 1 3 16.5v-9Z" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linejoin="round"/></svg>';
      const sp = document.createElement('span');
      sp.textContent = d;
      b.appendChild(sp);
      b.addEventListener('click', () => browse(r.path + '/' + d));
      list.appendChild(b);
    }
  } catch (e) {
    toast('无法打开：' + e.message);
  }
}

/* ------------------------------ 扫描 ------------------------------ */
function showScan(st) {
  if (!st) return;
  const bar = $('#scanbar');
  bar.hidden = false;
  $('#scanText').textContent = st.message || '正在扫描…';
  const pct = st.total ? Math.round((st.done / st.total) * 100) : (st.phase === 'done' ? 100 : 8);
  $('#scanPct').textContent = st.phase === 'done' ? '完成' : pct + '%';
  $('#scanFill').style.width = pct + '%';
  if (st.phase === 'done') {
    setTimeout(() => { bar.hidden = true; }, 1400);
  }
  if (st.phase === 'error') {
    $('#scanText').textContent = '扫描失败：' + st.message;
  }
}

async function startScan() {
  if (state.scanning) { toast('正在扫描中…'); return; }
  state.scanning = true;
  $('#btnScan').classList.add('spinning');
  $('#empty').hidden = true;
  $('#skeleton').hidden = false;
  buildSkeleton();
  showScan({ phase: 'listing', message: '正在读取缓存目录…', done: 0, total: 0 });
  try {
    const r = await api('/api/scan', { method: 'POST', body: '{}' });
    if (r.busy) toast('已在扫描中');
  } catch (e) {
    state.scanning = false;
    $('#btnScan').classList.remove('spinning');
    $('#skeleton').hidden = true;
    toast('扫描失败：' + e.message, 3000);
  }
}

/* ------------------------------ SSE ------------------------------ */
function connectSSE() {
  try {
    const es = new EventSource('/api/events');
    es.addEventListener('scan', (ev) => {
      const st = JSON.parse(ev.data);
      state.scanState = st;
      state.scanning = !!st.running;
      showScan(st);
      if (st.running) {
        $('#btnScan').classList.add('spinning');
      } else {
        $('#btnScan').classList.remove('spinning');
        if (st.phase === 'done') {
          $('#skeleton').hidden = true;
          loadLibrary(false);
        }
      }
    });
    es.addEventListener('job', (ev) => {
      const job = JSON.parse(ev.data);
      const i = state.jobs.findIndex((j) => j.id === job.id);
      if (i >= 0) state.jobs[i] = Object.assign(state.jobs[i], job);
      else state.jobs.unshift(job);
      renderJobs();
      updateJobBadge();
      if (job.status === 'done') {
        const it = state.items.find((x) => x.cid === job.cid);
        if (it) it.out = (it.out || 0) | (job.type === 'mp4' ? 1 : 2);
        const card = document.querySelector('.card[data-cid="' + job.cid + '"]');
        if (card) {
          const old = card.querySelector('.flag');
          if (old) old.remove();
          const flag = document.createElement('div');
          flag.className = 'flag';
          if (it && (it.out & 1)) { const s = document.createElement('span'); s.textContent = 'MP4'; flag.appendChild(s); }
          if (it && (it.out & 2)) { const s = document.createElement('span'); s.className = 'mp3'; s.textContent = 'MP3'; flag.appendChild(s); }
          const thumb = card.querySelector('.thumb');
          if (thumb) thumb.appendChild(flag);
        }
      }
    });
    es.addEventListener('stats', () => { updateJobBadge(); });
    es.addEventListener('library', () => { loadLibrary(false); });
    es.onerror = () => { /* 浏览器会自动重连 */ };
  } catch (e) { /* ignore */ }
}

/* ------------------------------ 事件绑定 ------------------------------ */
function bind() {
  $('#btnScan').addEventListener('click', () => {
    if (state.shizuku && state.shizuku.available && !state.shizuku.granted) { requestShizuku(); return; }
    startScan();
  });
  $('#emptyBtn').addEventListener('click', () => {
    if (state.shizuku && state.shizuku.available && !state.shizuku.granted) { requestShizuku(); return; }
    startScan();
  });
  $('#btnShizuku').addEventListener('click', requestShizuku);

  $('#btnSettings').addEventListener('click', () => { renderSettings(); openSheet('settingsSheet'); });
  $('#btnJobs').addEventListener('click', () => { loadJobs().then(() => openSheet('jobsSheet')); });
  $('#taskChip').addEventListener('click', () => { loadJobs().then(() => openSheet('jobsSheet')); });

  $('#btnTheme').addEventListener('click', () => {
    const next = effectiveDark() ? 'light' : 'dark';
    applyTheme(next);
    toast(next === 'dark' ? '已切换到夜间模式' : '已切换到浅色模式', 1200);
  });
  $('#discBtn').addEventListener('click', () => {
    if ($('#discBtn').disabled) return;
    $('#disclaimer').hidden = true;
    clearInterval(discTimer);
    saveSettings({ disclaimerAccepted: true });
    if (!(state.settings && state.settings.profileShown)) setTimeout(showProfile, 260);
  });
  $('#rowLicenses').addEventListener('click', () => {
    closeSheet('settingsSheet');
    setTimeout(() => openSheet('licensesSheet'), 260);
  });
  $('#rowDisclaimer').addEventListener('click', () => {
    closeSheet('settingsSheet');
    showDisclaimer();
  });
  $('#optLyrics').addEventListener('change', async (e) => {
    if (!e.target.checked) {
      saveSettings({ lyrics: false });
      return;
    }
    await refreshModel();
    if (state.model && state.model.ready) {
      saveSettings({ lyrics: true });
    } else {
      e.target.checked = false;
      openModelModal(true);
    }
  });
  $('#rowModel').addEventListener('click', () => openModelModal(false));
  $('#modelStart').addEventListener('click', async () => {
    $('#modelStart').disabled = true;
    $('#modelMsg').textContent = '正在连接…';
    try {
      await api('/api/lyrics/download', { method: 'POST', body: '{}' });
      startModelPoll();
    } catch (err) {
      toast('启动下载失败：' + err.message);
      $('#modelStart').disabled = false;
    }
  });
  $('#modelCancel').addEventListener('click', closeModelModal);
  $('#profClose').addEventListener('click', () => {
    hideProfile();
    saveSettings({ profileShown: true });
  });
  $('#profGo').addEventListener('click', () => {
    hideProfile();
    saveSettings({ profileShown: true });
    window.location.href = 'https://b23.tv/Tm0y6b3';
  });
  $('#rowProfile').addEventListener('click', () => {
    closeSheet('settingsSheet');
    setTimeout(showProfile, 260);
  });
  $('#playerClose').addEventListener('click', closePlayer);
  $('#playerVideo').addEventListener('error', () => {
    if (!playerCid) return;
    failPreview('播放失败：网页播放器可能不支持这个视频的编码（多半是 HEVC），导出 MP4 后用系统播放器看即可');
  });

  $('#backdrop').addEventListener('click', closeAllSheets);
  $$('[data-close]').forEach((b) => b.addEventListener('click', () => closeSheet(b.dataset.close)));

  const search = $('#search');
  let t = null;
  search.addEventListener('input', () => {
    $('#searchClear').hidden = !search.value;
    clearTimeout(t);
    t = setTimeout(() => { state.q = search.value; refreshView(); }, 180);
  });
  $('#searchClear').addEventListener('click', () => {
    search.value = ''; state.q = ''; $('#searchClear').hidden = true; refreshView();
  });

  $$('#seg button').forEach((b) => b.addEventListener('click', () => {
    $$('#seg button').forEach((x) => x.classList.toggle('active', x === b));
    state.filter = b.dataset.filter;
    movePill();
    state.selected.clear();
    syncSelection();
    refreshView();
  }));

  $('#btnSort').addEventListener('click', (ev) => {
    ev.stopPropagation();
    const pop = $('#sortPopover');
    const r = $('#btnSort').getBoundingClientRect();
    pop.hidden = false;
    pop.style.top = (r.bottom + 8) + 'px';
    pop.style.left = Math.min(r.left, window.innerWidth - 170) + 'px';
    pop.style.right = 'auto';
    $$('#sortPopover button').forEach((b) => b.classList.toggle('active', b.dataset.sort === state.sort));
  });
  document.addEventListener('click', (ev) => {
    const pop = $('#sortPopover');
    if (!pop.hidden && !pop.contains(ev.target)) pop.hidden = true;
  });
  $$('#sortPopover button').forEach((b) => b.addEventListener('click', () => {
    state.sort = b.dataset.sort;
    const labels = { new: '最新', big: '最大', long: '最长', old: '最早', title: '标题' };
    $('#sortLabel').textContent = labels[state.sort] || '最新';
    $('#sortPopover').hidden = true;
    refreshView();
  }));

  $('#btnSelectAll').addEventListener('click', () => {
    const visible = state.view.slice(0, state.rendered);
    const allSelected = visible.every((it) => state.selected.has(it.cid)) && state.view.every((it) => state.selected.has(it.cid));
    if (allSelected) state.selected.clear();
    else state.view.forEach((it) => state.selected.add(it.cid));
    syncSelection();
  });
  $('#btnSelClear').addEventListener('click', () => { state.selected.clear(); syncSelection(); });
  $('#confirmYes').addEventListener('click', () => closeConfirm(true));
  $('#confirmNo').addEventListener('click', () => closeConfirm(false));
  $('#btnDeleteSel').addEventListener('click', () => deleteOutputs(Array.from(state.selected), ''));
  $('#btnMp4').addEventListener('click', () => convert('mp4'));
  $('#btnMp3').addEventListener('click', () => convert((state.settings && state.settings.audioFormat) === 'm4a' ? 'm4a' : 'mp3'));

  $('#rowMp4').addEventListener('click', () => openPicker('mp4'));
  $('#rowMp3').addEventListener('click', () => openPicker('mp3'));
  $('#rowCacheRoot').addEventListener('click', () => openPicker('cache'));
  $$('#audioFmtSeg button').forEach((b) => b.addEventListener('click', (ev) => {
    ev.stopPropagation();
    saveSettings({ audioFormat: b.dataset.fmt || 'mp3' });
  }));
  $('#optByUp').addEventListener('change', (e) => saveSettings({ subfolderByUp: e.target.checked }));
  $('#optByDate').addEventListener('change', (e) => saveSettings({ subfolderByDate: e.target.checked }));
  $('#rowStats').addEventListener('click', openStats);
  $('#statsClean').addEventListener('click', cleanExportedCache);
  $('#partsAll').addEventListener('click', () => { if (partsGroup) { partsGroup.items.forEach((x) => partsSel.add(x.cid)); renderParts(); } });
  $('#partsNone').addEventListener('click', () => { partsSel.clear(); renderParts(); });
  $('#partsMp4').addEventListener('click', () => convertParts('mp4'));
  $('#partsAudio').addEventListener('click', () => convertParts(state.settings && state.settings.audioFormat === 'm4a' ? 'm4a' : 'mp3'));
  $$('#nameChips button').forEach((b) => b.addEventListener('click', () => saveSettings({ nameTemplate: b.dataset.tpl })));
  $('#optAuto').addEventListener('change', (e) => saveSettings({ autoScan: e.target.checked }));

  $('#pickerUp').addEventListener('click', async () => {
    const parts = state.picker.path.split('/');
    parts.pop();
    const up = parts.join('/') || '/storage/emulated/0';
    browse(up);
  });
  $('#pickerChoose').addEventListener('click', () => {
    const p = state.picker.path;
    if (state.picker.target === 'mp3') saveSettings({ mp3Dir: p });
    else if (state.picker.target === 'cache') {
      saveSettings({ cacheRoot: p });
      toast('已切换缓存目录，正在重新扫描');
      closeSheet('pickerSheet');
      setTimeout(startScan, 300);
      return;
    } else saveSettings({ mp4Dir: p });
    toast('已保存：' + shortPath(p));
    closeSheet('pickerSheet');
  });


  const io = new IntersectionObserver((entries) => {
    for (const e of entries) {
      if (e.isIntersecting) {
        if (state.rendered < state.groups.length) renderChunk();
      }
    }
  }, { rootMargin: '300px' });
  io.observe($('#sentinel'));

  window.addEventListener('scroll', () => {
    const top = $('#topbar');
    top.classList.toggle('stuck', window.scrollY > 6);
  }, { passive: true });

  document.addEventListener('visibilitychange', () => {
    if (!document.hidden) { loadStatus(); }
  });
}

function movePill() {
  const active = $('#seg button.active');
  const pill = $('#segPill');
  if (!active) return;
  const parent = $('#seg');
  const pr = parent.getBoundingClientRect();
  const ar = active.getBoundingClientRect();
  pill.style.width = ar.width + 'px';
  pill.style.transform = 'translateX(' + (ar.left - pr.left - 3) + 'px)';
}

/* ------------------------------ 前端自检 ------------------------------ */
function report(msg) {
  try {
    fetch('/api/client-log', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ message: msg }),
    }).catch(() => {});
  } catch (e) { /* ignore */ }
}
window.addEventListener('error', (e) => {
  report('JS 错误: ' + (e.message || '') + ' @' + (e.filename || '').split('/').pop() + ':' + (e.lineno || 0));
});
window.addEventListener('unhandledrejection', (e) => {
  report('Promise 未处理: ' + ((e.reason && e.reason.message) || e.reason));
});

/* ------------------------------ 夜间模式 ------------------------------ */
const THEME_KEY = 'bilistudio.theme';
const SUN_SVG = '<svg class="sun" viewBox="0 0 24 24"><circle cx="12" cy="12" r="4.2" fill="none" stroke="currentColor" stroke-width="1.9"/><path d="M12 2.8v2.2M12 19v2.2M4.2 12H2M22 12h-2.2M5.6 5.6 7.2 7.2M16.8 16.8l1.6 1.6M18.4 5.6l-1.6 1.6M7.2 16.8l-1.6 1.6" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round"/></svg>';
const MOON_SVG = '<svg class="moon" viewBox="0 0 24 24"><path d="M20.2 14.6A8.4 8.4 0 0 1 9.4 3.8 8.5 8.5 0 1 0 20.2 14.6Z" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linejoin="round"/></svg>';

function effectiveDark() {
  const t = document.documentElement.dataset.theme;
  if (t === 'dark') return true;
  if (t === 'light') return false;
  return window.matchMedia('(prefers-color-scheme: dark)').matches;
}
function renderThemeIcon() {
  const btn = $('#btnTheme');
  if (btn) btn.innerHTML = effectiveDark() ? SUN_SVG : MOON_SVG;
}
function syncNativeTheme() {
  try {
    fetch('/api/ui/theme', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ dark: effectiveDark() }),
    }).catch(() => {});
  } catch (e) { /* ignore */ }
}
function applyTheme(mode) {
  if (mode === 'dark' || mode === 'light') document.documentElement.dataset.theme = mode;
  else document.documentElement.removeAttribute('data-theme');
  try { localStorage.setItem(THEME_KEY, mode || 'auto'); } catch (e) { /* ignore */ }
  renderThemeIcon();
  syncNativeTheme();
}
function initTheme() {
  let saved = 'auto';
  try { saved = localStorage.getItem(THEME_KEY) || 'auto'; } catch (e) { /* ignore */ }
  if (saved === 'dark' || saved === 'light') document.documentElement.dataset.theme = saved;
  renderThemeIcon();
  syncNativeTheme();
  const mq = window.matchMedia('(prefers-color-scheme: dark)');
  const onChange = () => { renderThemeIcon(); syncNativeTheme(); };
  if (mq.addEventListener) mq.addEventListener('change', onChange);
  else if (mq.addListener) mq.addListener(onChange);
}

/* ------------------------------ 免责声明 ------------------------------ */
let discTimer = null;
function showDisclaimer() {
  const el = $('#disclaimer');
  if (!el) return;
  el.hidden = false;
  const btn = $('#discBtn');
  let left = 5;
  btn.disabled = true;
  btn.textContent = `我已知晓（${left}s）`;
  clearInterval(discTimer);
  discTimer = setInterval(() => {
    left--;
    if (left > 0) {
      btn.textContent = `我已知晓（${left}s）`;
    } else {
      clearInterval(discTimer);
      btn.disabled = false;
      btn.textContent = '我已知晓，不再提醒';
    }
  }, 1000);
}

/* ------------------------------ 分P 面板 ------------------------------ */
let partsGroup = null;
let partsSel = new Set();

function openParts(group) {
  partsGroup = group;
  partsSel = new Set(group.items.map((x) => x.cid));
  const rep = group.rep;
  $('#partsTitle').textContent = '共 ' + group.items.length + ' P';
  $('#partsName').textContent = rep.title;
  $('#partsSub').textContent = (rep.up || '未知 UP 主') + (rep.qualityLabel ? ' · ' + rep.qualityLabel : '');
  const cover = $('#partsCover');
  cover.innerHTML = '';
  const img = document.createElement('img');
  img.referrerPolicy = 'no-referrer';
  img.src = rep.coverUrl || ('/api/cover?cid=' + rep.cid);
  img.addEventListener('error', () => img.remove());
  cover.appendChild(img);
  renderParts();
  openSheet('partsSheet');
}

function renderParts() {
  const list = $('#partsList');
  list.innerHTML = '';
  (partsGroup ? partsGroup.items : []).forEach((it, i) => {
    const row = document.createElement('button');
    row.className = 'part-row' + (partsSel.has(it.cid) ? ' sel' : '');
    const idx = document.createElement('span');
    idx.className = 'part-index';
    idx.textContent = 'P' + (it.page || (i + 1));
    const nm = document.createElement('span');
    nm.className = 'part-name';
    nm.textContent = it.part || it.title;
    const dur = document.createElement('span');
    dur.className = 'part-dur';
    dur.textContent = fmtDur(it.durationMs) || '';
    row.appendChild(idx);
    row.appendChild(nm);
    row.appendChild(dur);
    row.addEventListener('click', () => {
      if (partsSel.has(it.cid)) partsSel.delete(it.cid);
      else partsSel.add(it.cid);
      row.classList.toggle('sel', partsSel.has(it.cid));
    });
    list.appendChild(row);
  });
}

function convertParts(type) {
  if (!partsSel.size) { toast('先选几个分P'); return; }
  closeSheet('partsSheet');
  state.selected = new Set(partsSel);
  syncSelection();
  convert(type);
}

/* ------------------------------ 缓存体检 ------------------------------ */
function openStats() {
  const items = state.items;
  let total = 0, exported = 0, cleanable = 0, cleanableSize = 0;
  const byUp = new Map();
  for (const it of items) {
    total += it.size || 0;
    if (it.out) {
      exported++;
      cleanable++;
      cleanableSize += it.size || 0;
    }
    const k = it.up || '未知 UP 主';
    byUp.set(k, (byUp.get(k) || 0) + (it.size || 0));
  }
  const grid = $('#statsGrid');
  grid.innerHTML = '';
  const cells = [
    [fmtSize(total) || '0 B', '缓存总占用'],
    [String(items.length), '缓存条目'],
    [String(exported), '已导出过'],
    [fmtSize(cleanableSize) || '0 B', '可清理原缓存'],
  ];
  for (const [v, k] of cells) {
    const d = document.createElement('div');
    d.className = 'stat-cell';
    const b = document.createElement('b');
    b.textContent = v;
    const sp = document.createElement('span');
    sp.textContent = k;
    d.appendChild(b);
    d.appendChild(sp);
    grid.appendChild(d);
  }
  const ups = Array.from(byUp.entries()).sort((a, b) => b[1] - a[1]).slice(0, 8);
  const list = $('#statsUps');
  list.innerHTML = '';
  ups.forEach(([name, size], i) => {
    const row = document.createElement('div');
    row.className = 'stats-row';
    const rank = document.createElement('span');
    rank.className = 'rank';
    rank.textContent = String(i + 1);
    const nm = document.createElement('span');
    nm.className = 'nm';
    nm.textContent = name;
    const sz = document.createElement('span');
    sz.className = 'sz';
    sz.textContent = fmtSize(size);
    row.appendChild(rank);
    row.appendChild(nm);
    row.appendChild(sz);
    list.appendChild(row);
  });
  const note = $('#statsCleanNote');
  note.textContent = cleanable
    ? '已导出过的 ' + cleanable + ' 个视频，原缓存约占 ' + fmtSize(cleanableSize) + '。清理后这些视频会从列表里消失，导出好的文件不受影响。'
    : '还没有可清理的缓存：导出过的视频才会出现在这里。';
  const btn = $('#statsClean');
  btn.disabled = !cleanable;
  btn.style.opacity = cleanable ? '1' : '.45';
  openSheet('statsSheet');
}

async function cleanExportedCache() {
  const cids = state.items.filter((it) => it.out).map((it) => it.cid);
  if (!cids.length) return;
  const ok = await askConfirm('清理 ' + cids.length + ' 个视频的原缓存？', '会删除 B 站缓存里的这些视频（m4s 等），已导出的 MP4/MP3 不受影响，但之后无法再从缓存重新导出。');
  if (!ok) return;
  try {
    const r = await api('/api/cache/clean', { method: 'POST', body: JSON.stringify({ cids }) });
    toast('已清理 ' + r.removed + ' 个，释放 ' + fmtSize(r.freed));
    closeSheet('statsSheet');
    await loadLibrary(false);
  } catch (e) {
    toast('清理失败：' + e.message);
  }
}

/* ------------------------------ 语音模型 ------------------------------ */
let modelPollTimer = null;
let modelPendingEnable = false;

function fmtMB(n) {
  if (!n) return '0 MB';
  return (n / 1048576).toFixed(1) + ' MB';
}

function syncModelRow() {
  const st = state.model || {};
  const el = $('#modelState');
  if (!el) return;
  if (st.ready) el.textContent = '已下载 ' + fmtMB(st.size);
  else if (st.downloading) el.textContent = '下载中 ' + (st.progress || 0) + '%';
  else el.textContent = '未下载，开启歌词时再下载';
}

async function refreshModel() {
  try {
    const r = await api('/api/lyrics');
    state.model = r.model || {};
    syncModelRow();
    renderModelModal();
  } catch (e) { /* ignore */ }
}

function renderModelModal() {
  const st = state.model || {};
  const fill = $('#modelBarFill');
  const msg = $('#modelMsg');
  const start = $('#modelStart');
  if (!fill || !msg || !start) return;
  fill.style.width = (st.downloading || st.ready ? (st.progress || 0) : 0) + '%';
  if (st.ready) {
    msg.textContent = '模型已就绪（' + fmtMB(st.size) + '）';
    start.textContent = '已完成';
    start.disabled = true;
  } else if (st.downloading) {
    msg.textContent = st.message || '正在下载…';
    start.textContent = '下载中…';
    start.disabled = true;
  } else if (st.error) {
    msg.textContent = '下载失败：' + st.error;
    start.textContent = '重试';
    start.disabled = false;
  } else {
    msg.textContent = '还没有下载';
    start.textContent = '开始下载';
    start.disabled = false;
  }
}

function openModelModal(pendingEnable) {
  modelPendingEnable = !!pendingEnable;
  refreshModel();
  $('#modelModal').hidden = false;
}

function stopModelPoll() {
  if (modelPollTimer) {
    clearInterval(modelPollTimer);
    modelPollTimer = null;
  }
}

function startModelPoll() {
  stopModelPoll();
  modelPollTimer = setInterval(async () => {
    await refreshModel();
    const st = state.model || {};
    if (st.ready) {
      stopModelPoll();
      toast('语音模型下载完成');
      $('#optLyrics').checked = true;
      saveSettings({ lyrics: true });
      modelPendingEnable = false;
      setTimeout(() => { $('#modelModal').hidden = true; }, 900);
    } else if (!st.downloading) {
      stopModelPoll();
      if (st.error) toast('下载失败，可以稍后重试');
    }
  }, 900);
}

function closeModelModal() {
  $('#modelModal').hidden = true;
  stopModelPoll();
  if (modelPendingEnable && !(state.model && state.model.ready)) {
    $('#optLyrics').checked = false;
    saveSettings({ lyrics: false });
  }
  modelPendingEnable = false;
}

/* ------------------------------ 确认框 / 删除 ------------------------------ */
let confirmResolve = null;
function askConfirm(title, text) {
  $('#confirmTitle').textContent = title;
  $('#confirmText').textContent = text || '';
  $('#confirmModal').hidden = false;
  return new Promise((resolve) => { confirmResolve = resolve; });
}
function closeConfirm(value) {
  $('#confirmModal').hidden = true;
  const r = confirmResolve;
  confirmResolve = null;
  if (r) r(value);
}

async function deleteOutputs(cids, type) {
  if (!cids || !cids.length) return;
  const label = type === 'mp4' ? 'MP4' : type === 'mp3' ? 'MP3' : '导出文件';
  const ok = await askConfirm('删除' + label + '？', '只会删掉已导出的文件，B 站缓存里的 m4s 原文件不受影响');
  if (!ok) return;
  try {
    const r = await api('/api/delete', { method: 'POST', body: JSON.stringify({ cids, type: type || '' }) });
    toast('已删除 ' + r.deleted + ' 个文件' + (r.failed ? '，' + r.failed + ' 个失败' : ''));
    for (const cid of cids) {
      const it = state.items.find((x) => x.cid === cid);
      if (!it) continue;
      if (type === 'mp4') it.out = it.out & 2;
      else if (type === 'mp3') it.out = it.out & 1;
      else it.out = 0;
      if (it.outPaths) {
        if (type === 'mp4' || !type) delete it.outPaths.mp4;
        if (type === 'mp3' || !type) delete it.outPaths.mp3;
      }
    }
    state.selected.clear();
    syncSelection();
    refreshView();
  } catch (e) {
    toast('删除失败：' + e.message);
  }
}

/* ------------------------------ 作者主页 ------------------------------ */
function showProfile() {
  const el = $('#profile');
  if (el) el.hidden = false;
}
function hideProfile() {
  const el = $('#profile');
  if (el) el.hidden = true;
}

/* ------------------------------ 内置播放器 ------------------------------ */
let playerCid = null;
function playVideo(cid, title) {
  closeSheet('detailSheet');
  playerCid = cid;
  const v = $('#playerVideo');
  try { v.pause(); v.removeAttribute('src'); v.load(); } catch (e) { /* ignore */ }
  $('#playerTitle').textContent = title || '播放';
  $('#player').hidden = false;
  $('#playerOverlay').hidden = false;
  $('#playerSpinner').style.display = '';
  $('#playerBar').style.display = 'none';
  $('#playerBarFill').style.width = '0%';
  $('#playerMsg').textContent = '正在准备…';
  api('/api/preview?cid=' + encodeURIComponent(cid), { method: 'POST', body: JSON.stringify({ cid }) })
    .then(pollPreview)
    .catch((e) => failPreview(e.message));
}
function pollPreview() {
  const cid = playerCid;
  if (!cid) return;
  api('/api/preview?cid=' + encodeURIComponent(cid)).then((r) => {
    if (playerCid !== cid) return;
    const p = r.preview || {};
    if (p.state === 'ready') {
      const v = $('#playerVideo');
      v.src = p.url + '&t=' + Date.now();
      v.play().catch(() => {});
      $('#playerOverlay').hidden = true;
      return;
    }
    if (p.state === 'error') { failPreview(p.message || '准备失败'); return; }
    $('#playerMsg').textContent = p.message || '正在准备…';
    $('#playerBar').style.display = '';
    $('#playerBarFill').style.width = (p.progress || 0) + '%';
    setTimeout(pollPreview, 600);
  }).catch(() => setTimeout(pollPreview, 1000));
}
function failPreview(msg) {
  $('#playerOverlay').hidden = false;
  $('#playerSpinner').style.display = 'none';
  $('#playerBar').style.display = 'none';
  $('#playerMsg').textContent = msg || '准备失败';
}
function closePlayer() {
  playerCid = null;
  const v = $('#playerVideo');
  try { v.pause(); v.removeAttribute('src'); v.load(); } catch (e) { /* ignore */ }
  $('#player').hidden = true;
}

/* ------------------------------ 启动 ------------------------------ */
(async function init() {
  initTheme();
  bind();
  requestAnimationFrame(movePill); setTimeout(movePill, 300); setTimeout(movePill, 1200);
  window.addEventListener('resize', movePill);
  await loadStatus();
  if (state.settings && state.settings.disclaimerAccepted === false) showDisclaimer();
  else if (state.settings && !state.settings.profileShown) setTimeout(showProfile, 600);
  await loadLibrary(!state.items.length ? false : false);
  if (!state.items.length && !state.scanning && state.shizuku && state.shizuku.granted) {
    startScan();
  }
  await loadJobs();
  refreshModel();
  connectSSE();

  if (location.search.includes('diag')) {
    setTimeout(() => {
      const out = [];
      const grid = document.getElementById('grid');
      out.push('grid-cols=' + (getComputedStyle(grid).gridTemplateColumns || '-'));
      out.push('grid-w=' + grid.clientWidth);
      const bar = document.getElementById('actionbar');
      bar.hidden = false;
      document.getElementById('selCount').textContent = '12';
      out.push('bar-scroll=' + bar.scrollWidth + ' bar-client=' + bar.clientWidth);
      const btns = Array.from(bar.querySelectorAll('.ab-btn')).map((b) => b.clientWidth + '/' + b.scrollWidth);
      out.push('btns=' + btns.join(','));
      const top = document.querySelector('.topbar');
      out.push('topbar-h=' + top.getBoundingClientRect().height);
      const card = grid.querySelector('.card');
      if (card) out.push('card=' + Math.round(card.getBoundingClientRect().width) + 'x' + Math.round(card.getBoundingClientRect().height));
      out.push('body-scrollW=' + document.body.scrollWidth + ' win=' + window.innerWidth);
      const barDisplayBefore = getComputedStyle(bar).display;
      const chipDisplay = getComputedStyle(document.getElementById('taskChip')).display;
      const skDisplay = getComputedStyle(document.getElementById('skeleton')).display;
      out.push('hiddenDisplay bar=' + barDisplayBefore + ' chip=' + chipDisplay + ' skel=' + skDisplay);
      bar.hidden = true;
      const sheet = document.getElementById('settingsSheet');
      openSheet('settingsSheet');
      setTimeout(() => {
        const r = sheet.getBoundingClientRect();
        out.push('sheet=' + Math.round(r.width) + 'x' + Math.round(r.height) + ' top=' + Math.round(r.top) + ' vh=' + window.innerHeight);
        out.push('sheet-body-scroll=' + sheet.querySelector('.sheet-body').scrollHeight);
        closeSheet('settingsSheet');
        report('DIAG ' + out.join(' | '));
      }, 600);
    }, 1800);
  }

  setTimeout(() => {
    const grid = document.getElementById('grid');
    const card = grid.querySelector('.card');
    const cs = card ? getComputedStyle(card) : null;
    report('ready ' + BUILD + ' cards=' + grid.children.length + ' items=' + state.items.length +
      ' vw=' + window.innerWidth + ' vh=' + window.innerHeight +
      ' radius=' + (cs ? cs.borderRadius : '-') +
      ' barHidden=' + document.getElementById('actionbar').hidden +
      ' settings=' + !!state.settings);
  }, 2500);
})();
