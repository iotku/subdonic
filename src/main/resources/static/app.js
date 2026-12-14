'use strict';
const $ = id => document.getElementById(id);
let defaultVolume = 45, volumeTimer = null, volumePending = null;
let seekHold = null; // {pos, at}: lavaplayer seeks asynchronously, so replies right after a seek still carry the old position
let ytMaxMinutes = 0;
let guildId = null, state = null, stateAt = 0, seeking = false, volumeTouched = 0;

function csrf() {
  const m = document.cookie.match(/(?:^|; )XSRF-TOKEN=([^;]*)/);
  return m ? decodeURIComponent(m[1]) : '';
}

async function api(path, opts = {}) {
  const headers = { 'X-XSRF-TOKEN': csrf() };
  if (opts.body) headers['Content-Type'] = 'application/json';
  const res = await fetch('/web/api' + path, { credentials: 'same-origin', ...opts, headers });
  if (res.status === 401) { showLogin(); throw new Error('unauthenticated'); }
  if (!res.ok) throw new Error(res.status + ' ' + (await res.text()).slice(0, 200));
  return res.json();
}

const guildApi = (path, opts) => api(`/guilds/${guildId}${path}`, opts);
const send = (path, method, body) => guildApi(path, { method, body: body === undefined ? undefined : JSON.stringify(body) }).then(render, showError);

const post = (action, body) => api(`/guilds/${guildId}/player/${action}`,
  { method: 'POST', body: body === undefined ? undefined : JSON.stringify(body) }).then(render, showError);

function fmt(ms) {
  const s = Math.max(0, Math.floor(ms / 1000));
  return Math.floor(s / 60) + ':' + String(s % 60).padStart(2, '0');
}

// Album art and YouTube thumbnails are fetched through our own origin (/web/api/art/..., /web/api/yt-art/...),
// never directly from Subsonic or any third party
function setArt(img, id, source) {
  if (!id) { img.hidden = true; img.removeAttribute('src'); return; }
  const src = (source === 'YOUTUBE' ? '/web/api/yt-art/' : '/web/api/art/') + encodeURIComponent(id);
  if (img.getAttribute('src') !== src) { img.hidden = false; img.src = src; }
  img.onerror = () => { img.hidden = true; };
}

const fmtDur = ms => ms > 0 ? fmt(ms) : '\u2013:\u2013\u2013'; // -1 = length unknown

function showError(e) {
  $('status').hidden = false;
  $('statustext').textContent = 'Error: ' + e.message;
  $('joinvc').hidden = true;
}

function showLogin() { $('login').hidden = false; $('app').hidden = true; $('user').hidden = true; }

function canControlState(s) { return Boolean(s && s.connected && s.inSameVoiceChannel); }

const SEEK_HOLD_MS = 1500;
function render(s) {
  if (seekHold) {
    const waited = performance.now() - seekHold.at;
    if (waited < SEEK_HOLD_MS && s.nowPlaying) s = { ...s, positionMs: seekHold.pos + (s.paused ? 0 : waited) };
    else seekHold = null;
  }
  state = s; stateAt = performance.now();
  const canControl = canControlState(s);
  const status = $('status'), text = $('statustext'), joinBtn = $('joinvc');
  if (canControl) {
    status.hidden = true;
    joinBtn.hidden = true;
  } else {
    status.hidden = false;
    if (!s.connected) {
      if (s.userInVoiceChannel) {
        text.textContent = 'The bot is not in a voice channel.';
        joinBtn.textContent = s.userVoiceChannelName ? `Join ${s.userVoiceChannelName}` : 'Join my voice channel';
        joinBtn.hidden = false;
      } else {
        text.textContent = 'The bot is not in a voice channel. Join a voice channel in Discord to summon it.';
        joinBtn.hidden = true;
      }
    } else {
      const botCh = s.botVoiceChannelName ? ` (${s.botVoiceChannelName})` : '';
      text.textContent = `You must be in the same voice channel as the bot${botCh} to control playback.`;
      if (s.userInVoiceChannel) {
        joinBtn.textContent = s.userVoiceChannelName ? `Move bot to ${s.userVoiceChannelName}` : 'Move bot to my voice channel';
        joinBtn.hidden = false;
      } else {
        joinBtn.hidden = true;
      }
    }
  }
  const np = s.nowPlaying;
  setArt($('art'), np && np.coverArt, np && np.source);
  $('title').replaceChildren(np ? np.title : 'Nothing playing');
  if (np && np.source === 'YOUTUBE') $('title').append(' ', ytBadge());
  $('meta').textContent = np ? [np.artist, np.album].filter(Boolean).join(' — ') : '';
  $('toggle').textContent = (np && !s.paused) ? '⏸' : '▶';
  $('toggle').disabled = !canControl;
  $('clear').disabled = !canControl;
  const known = np && np.durationMs > 0;
  $('seek').disabled = !canControl || !s.seekable || !known;
  $('seek').max = known ? np.durationMs : 0;
  $('dur').textContent = np ? fmtDur(np.durationMs) : '0:00';
  $('prev').disabled = !canControl || (!s.hasPrevious && !np);
  $('next').disabled = !canControl || s.queue.length === 0;
  $('volume').disabled = !canControl;
  $('volreset').disabled = !canControl;
  defaultVolume = s.defaultVolume;
  if (performance.now() - volumeTouched > 1500) setVolumeUi(s.volume);
  $('qcount').textContent = s.queue.length ? `(${s.queue.length})` : '';
  if (!dragging) renderQueue(s.queue, canControl);
  for (const b of $('library').querySelectorAll('button.add-song, button.add-all')) {
    if (!b.dataset.added) b.disabled = !canControl;
  }
  tick();
}

function ytBadge() {
  const b = document.createElement('span'); b.className = 'badge'; b.textContent = 'YouTube';
  return b;
}

let dragging = null, lastQueueKey = null;
function iconButton(label, title, fn, disabled) {
  const b = document.createElement('button');
  b.className = 'icon'; b.textContent = label; b.title = title; b.setAttribute('aria-label', title);
  b.disabled = Boolean(disabled); b.onclick = fn;
  return b;
}

function renderQueue(queue, canControl) {
  const key = JSON.stringify([Boolean(canControl), queue.map(t => [t.uid, t.title, t.artist, t.durationMs, t.coverArt, t.source])]);
  if (key === lastQueueKey) return;
  lastQueueKey = key;
  $('qempty').hidden = queue.length > 0;
  const q = $('queue'); q.replaceChildren();
  queue.forEach((t, i) => {
    const li = document.createElement('li');
    li.draggable = Boolean(canControl); li.dataset.uid = t.uid;
    const thumb = document.createElement('img'); thumb.className = 'thumb'; thumb.alt = ''; thumb.loading = 'lazy'; thumb.draggable = false;
    setArt(thumb, t.coverArt, t.source);
    const text = document.createElement('span'); text.className = 'grow';
    text.append(t.title || '(unknown)');
    if (t.source === 'YOUTUBE') text.append(' ', ytBadge());
    const sp = document.createElement('span');
    sp.textContent = ' \u2014 ' + [t.artist, t.durationMs > 0 ? fmt(t.durationMs) : null].filter(Boolean).join(' \u00b7 ');
    text.append(sp);
    li.append(thumb, text,
      iconButton('\u25B2', 'Move up', () => send(`/queue/${t.uid}/move`, 'POST', { index: i - 1 }), !canControl),
      iconButton('\u25BC', 'Move down', () => send(`/queue/${t.uid}/move`, 'POST', { index: i + 1 }), !canControl),
      iconButton('\u2715', 'Remove', () => send(`/queue/${t.uid}`, 'DELETE'), !canControl));
    li.ondragstart = e => { if (!canControl) return; dragging = t.uid; li.classList.add('dragging'); e.dataTransfer.effectAllowed = 'move'; e.dataTransfer.setData('text/plain', t.uid); };
    li.ondragend = () => { dragging = null; li.classList.remove('dragging'); poll(); };
    li.ondragover = e => { if (dragging) { e.preventDefault(); li.classList.add('over'); } };
    li.ondragleave = () => li.classList.remove('over');
    li.ondrop = e => {
      e.preventDefault(); li.classList.remove('over');
      const uid = dragging; dragging = null;
      if (canControl && uid && uid !== t.uid) send(`/queue/${uid}/move`, 'POST', { index: i });
    };
    q.append(li);
  });
}

function tick() {
  if (!state || seeking) return;
  const np = state.nowPlaying;
  let pos = state.positionMs;
  if (np && !state.paused) pos += performance.now() - stateAt;
  if (np && np.durationMs > 0) pos = Math.min(pos, np.durationMs);
  $('pos').textContent = fmt(np ? pos : 0);
  $('seek').value = np && np.durationMs > 0 ? pos : 0;
}

async function poll() {
  if (!guildId) return;
  try { render(await api(`/guilds/${guildId}/player`)); } catch (e) { if (e.message !== 'unauthenticated') showError(e); }
}

function selectGuild(id) {
  guildId = id; state = null; lastQueueKey = null;
  for (const b of $('guilds').children) b.classList.toggle('active', b.dataset.id === id);
  $('player').hidden = false;
  resetBrowserForGuild();
  poll();
}

async function start() {
  let me;
  try { me = await api('/me'); } catch { return; }
  $('username').textContent = me.name + (me.botAdmin ? ' (admin)' : '');
  if (me.botAdmin) $('adminlink').hidden = false;
  if (me.youtube) {
    $('tab-youtube').hidden = false;
    ytMaxMinutes = me.youtubeMaxMinutes;
    $('ytq').placeholder = 'Search YouTube or paste a video link' + (ytMaxMinutes ? ` (up to ${ytMaxMinutes} min)` : '');
  }
  $('user').hidden = false; $('login').hidden = true; $('app').hidden = false;
  const guilds = await api('/guilds');
  $('noguilds').hidden = guilds.length > 0;
  for (const g of guilds) {
    const b = document.createElement('button'); b.dataset.id = g.id;
    if (g.iconUrl) { const i = document.createElement('img'); i.src = g.iconUrl; i.alt = ''; b.append(i); }
    b.append(g.name);
    b.onclick = () => selectGuild(g.id);
    $('guilds').append(b);
  }
  if (guilds.length) selectGuild(guilds[0].id);
}

// ---- Library browser & search ----
const SEARCH_PAGE_SIZE = 30;
const SEARCH_ALBUM_PAGE_SIZE = 10;
const ALBUM_PAGE_SIZE = 40;
let activeTab = 'search';
let navStack = []; // [{type: 'artist'|'album'|'dir', id, label}]
let detailReqId = 0;
let searchQuery = '', searchOffset = 0, searchAlbumOffset = 0;
let artistsCache = null; // List<ArtistIndex>
let albumsOffset = 0, albumsLoaded = false, albumSearchQuery = '', albumSearchTimer = null;
let foldersCache = null, folderIndexesCache = new Map();

function navHash(tab, stack) {
  if (!stack.length) return '#' + tab;
  const top = stack[stack.length - 1];
  return `#${tab}/${top.type}/${encodeURIComponent(top.id)}`;
}

function pushNavState(replace) {
  const snapshot = { tab: activeTab, stack: navStack.map(c => ({ type: c.type, id: c.id, label: c.label })) };
  const url = navHash(snapshot.tab, snapshot.stack);
  if (replace) history.replaceState(snapshot, '', url);
  else history.pushState(snapshot, '', url);
}

function openCrumb(crumb, opts) {
  if (crumb.type === 'artist') openArtist(crumb.id, crumb.label, opts);
  else if (crumb.type === 'album') openAlbum(crumb.id, crumb.label, opts);
  else if (crumb.type === 'dir') openDirectory(crumb.id, crumb.label, opts);
}

function resetBrowserForGuild() {
  navStack = [];
  $('pane-detail').hidden = true;
  showTab(activeTab, { push: false });
  pushNavState(true);
}

function showTab(tab, opts = {}) {
  detailReqId++;
  const push = opts.push !== false;
  const changed = activeTab !== tab || navStack.length > 0;
  activeTab = tab;
  navStack = [];
  $('pane-detail').hidden = true;
  for (const b of document.querySelectorAll('.tabs .tab')) {
    const on = b.dataset.tab === tab;
    b.classList.toggle('active', on);
    b.setAttribute('aria-selected', on ? 'true' : 'false');
  }
  for (const name of ['search', 'artists', 'albums', 'folders', 'youtube']) {
    $('pane-' + name).hidden = name !== tab;
  }
  if (push && changed) pushNavState(false);
  if (tab === 'artists' && !artistsCache) loadArtists();
  if (tab === 'albums' && !albumsLoaded) loadAlbums(true);
  if (tab === 'folders' && !foldersCache) loadFolders();
}

for (const b of document.querySelectorAll('.tabs .tab')) {
  b.onclick = () => showTab(b.dataset.tab);
}

window.addEventListener('popstate', e => {
  if (!guildId) return;
  const st = e.state;
  if (!st || !st.tab) {
    showTab('search', { push: false });
    return;
  }
  const stack = Array.isArray(st.stack) ? st.stack : [];
  if (!stack.length) {
    showTab(st.tab, { push: false });
    return;
  }
  activeTab = st.tab;
  for (const b of document.querySelectorAll('.tabs .tab')) {
    const on = b.dataset.tab === activeTab;
    b.classList.toggle('active', on);
    b.setAttribute('aria-selected', on ? 'true' : 'false');
  }
  navStack = stack.slice(0, -1);
  openCrumb(stack[stack.length - 1], { push: false });
});

function renderBreadcrumbs() {
  const nav = $('breadcrumbs');
  nav.replaceChildren();
  const rootLabel = activeTab.charAt(0).toUpperCase() + activeTab.slice(1);
  const back = document.createElement('button');
  back.type = 'button';
  back.textContent = '\u2190 ' + rootLabel;
  back.onclick = () => showTab(activeTab);
  nav.append(back);
  navStack.forEach((crumb, i) => {
    const sep = document.createElement('span'); sep.className = 'sep'; sep.textContent = '\u203A';
    nav.append(sep);
    if (i === navStack.length - 1) {
      const cur = document.createElement('span'); cur.className = 'current'; cur.textContent = crumb.label;
      nav.append(cur);
    } else {
      const btn = document.createElement('button'); btn.type = 'button'; btn.textContent = crumb.label;
      btn.onclick = () => { navStack = navStack.slice(0, i); openCrumb(crumb); };
      nav.append(btn);
    }
  });
}

function openDetailPane(crumb, opts = {}) {
  const reqId = ++detailReqId;
  const push = opts.push !== false;
  for (const name of ['search', 'artists', 'albums', 'folders', 'youtube']) {
    $('pane-' + name).hidden = true;
  }
  navStack.push(crumb);
  if (push) pushNavState(false);
  renderBreadcrumbs();
  $('pane-detail').hidden = false;
  $('detail-body').replaceChildren();
  $('detail-msg').hidden = false;
  $('detail-msg').textContent = 'Loading\u2026';
  return reqId;
}

function makeSongRow(s, opts = {}) {
  const li = document.createElement('li');
  if (opts.trackNum != null) {
    const num = document.createElement('span'); num.className = 'track-num'; num.textContent = opts.trackNum;
    li.append(num);
  } else {
    const thumb = document.createElement('img'); thumb.className = 'thumb'; thumb.alt = ''; thumb.loading = 'lazy';
    setArt(thumb, s.coverArt, s.source);
    li.append(thumb);
  }
  const text = document.createElement('div'); text.className = 'grow';
  text.append(s.title || '(unknown)');
  const subParts = opts.hideAlbum
    ? [s.artist]
    : [s.artist, opts.yt ? null : s.album];
  const sub = subParts.filter(Boolean).join(' \u2014 ');
  if (sub) {
    const small = document.createElement('small'); small.textContent = sub;
    text.append(small);
  }
  li.append(text);
  if (s.duration && s.duration > 0) {
    const dur = document.createElement('span'); dur.className = 'track-dur'; dur.textContent = fmt(s.duration * 1000);
    li.append(dur);
  }
  const add = document.createElement('button'); add.type = 'button'; add.className = 'add-song'; add.textContent = 'Add';
  add.disabled = !canControlState(state);
  add.onclick = async () => {
    add.disabled = true;
    try {
      await guildApi('/queue', { method: 'POST', body: JSON.stringify({ songId: s.id, source: s.source }) });
      add.dataset.added = '1';
      add.textContent = 'Added';
      setTimeout(poll, opts.yt ? 2500 : 800);
    } catch (err) {
      add.disabled = !canControlState(state);
      showError(err);
    }
  };
  li.append(add);
  return li;
}

function makeAlbumCard(a, opts = {}) {
  const card = document.createElement('div');
  card.className = 'album-card';
  const openBtn = document.createElement('button');
  openBtn.type = 'button'; openBtn.className = 'album-open';
  if (a.coverArt) {
    const img = document.createElement('img'); img.className = 'album-art'; img.alt = ''; img.loading = 'lazy';
    setArt(img, a.coverArt, 'SUBSONIC');
    openBtn.append(img);
  } else {
    const ph = document.createElement('div'); ph.className = 'album-art placeholder'; ph.textContent = '\u266B';
    openBtn.append(ph);
  }
  const title = document.createElement('span'); title.className = 'album-title'; title.textContent = a.name || '(untitled)';
  openBtn.append(title);
  openBtn.onclick = () => openAlbum(a.id, a.name || 'Album');

  const sub = document.createElement('div'); sub.className = 'album-sub';
  if (opts.linkArtist !== false && a.artistId && a.artist) {
    const artistBtn = document.createElement('button');
    artistBtn.type = 'button'; artistBtn.className = 'link album-artist';
    artistBtn.textContent = a.artist;
    artistBtn.onclick = () => openArtist(a.artistId, a.artist);
    sub.append(artistBtn);
    if (a.year) sub.append(' \u00b7 ' + a.year);
  } else {
    sub.textContent = [a.artist, a.year].filter(Boolean).join(' \u00b7 ');
  }
  card.append(openBtn, sub);
  return card;
}

function makeQueueAllButton(songs) {
  const btn = document.createElement('button');
  btn.type = 'button'; btn.className = 'btn add-all';
  btn.textContent = `Queue all (${songs.length})`;
  btn.disabled = !canControlState(state) || songs.length === 0;
  btn.onclick = async () => {
    btn.disabled = true;
    try {
      const res = await guildApi('/queue/batch', {
        method: 'POST',
        body: JSON.stringify({ songIds: songs.map(s => s.id) })
      });
      btn.dataset.added = '1';
      btn.textContent = res.skipped > 0
        ? `Added ${res.queued} (${res.skipped} skipped)`
        : `Added ${res.queued}`;
      setTimeout(poll, 1200);
    } catch (err) {
      btn.disabled = !canControlState(state);
      showError(err);
    }
  };
  return btn;
}

async function openArtist(artistId, label, opts) {
  const reqId = openDetailPane({ type: 'artist', id: artistId, label }, opts);
  try {
    const artist = await guildApi('/library/artists/' + encodeURIComponent(artistId));
    if (reqId !== detailReqId) return;
    $('detail-msg').hidden = true;
    const body = $('detail-body');
    const hdr = document.createElement('div'); hdr.className = 'detail-header';
    if (artist.coverArt) {
      const img = document.createElement('img'); img.className = 'art'; img.alt = '';
      setArt(img, artist.coverArt, 'SUBSONIC');
      hdr.append(img);
    }
    const info = document.createElement('div'); info.className = 'detail-info';
    const t = document.createElement('div'); t.className = 'detail-title'; t.textContent = artist.name;
    const sub = document.createElement('div'); sub.className = 'detail-sub';
    sub.textContent = `${artist.albums.length} album${artist.albums.length === 1 ? '' : 's'}`;
    info.append(t, sub);
    hdr.append(info);
    body.append(hdr);
    if (!artist.albums.length) {
      const p = document.createElement('p'); p.className = 'meta'; p.textContent = 'No albums found.';
      body.append(p);
      return;
    }
    const grid = document.createElement('div'); grid.className = 'album-grid';
    for (const a of artist.albums) grid.append(makeAlbumCard(a, { linkArtist: false }));
    body.append(grid);
  } catch (err) {
    $('detail-msg').textContent = 'Failed to load artist: ' + err.message;
  }
}

async function openAlbum(albumId, label, opts) {
  const reqId = openDetailPane({ type: 'album', id: albumId, label }, opts);
  try {
    const album = await guildApi('/library/albums/' + encodeURIComponent(albumId));
    if (reqId !== detailReqId) return;
    $('detail-msg').hidden = true;
    const body = $('detail-body');
    const hdr = document.createElement('div'); hdr.className = 'detail-header';
    if (album.coverArt) {
      const img = document.createElement('img'); img.className = 'art'; img.alt = '';
      setArt(img, album.coverArt, 'SUBSONIC');
      hdr.append(img);
    }
    const info = document.createElement('div'); info.className = 'detail-info';
    const t = document.createElement('div'); t.className = 'detail-title'; t.textContent = album.name;
    const sub = document.createElement('div'); sub.className = 'detail-sub';
    const tail = [album.year, `${album.songs.length} track${album.songs.length === 1 ? '' : 's'}`].filter(Boolean).join(' \u00b7 ');
    if (album.artistId && album.artist) {
      const artistBtn = document.createElement('button');
      artistBtn.type = 'button'; artistBtn.className = 'link detail-artist';
      artistBtn.textContent = album.artist;
      artistBtn.onclick = () => openArtist(album.artistId, album.artist);
      sub.append(artistBtn);
      if (tail) sub.append(' \u00b7 ' + tail);
    } else {
      sub.textContent = [album.artist, tail].filter(Boolean).join(' \u00b7 ');
    }
    info.append(t, sub);
    hdr.append(info);
    if (album.songs.length) hdr.append(makeQueueAllButton(album.songs));
    body.append(hdr);
    if (!album.songs.length) {
      const p = document.createElement('p'); p.className = 'meta'; p.textContent = 'No tracks found.';
      body.append(p);
      return;
    }
    const ul = document.createElement('ul'); ul.className = 'track-list';
    album.songs.forEach((s, idx) => ul.append(makeSongRow(s, { trackNum: idx + 1, hideAlbum: true })));
    body.append(ul);
  } catch (err) {
    $('detail-msg').textContent = 'Failed to load album: ' + err.message;
  }
}

async function openDirectory(dirId, label, opts) {
  const reqId = openDetailPane({ type: 'dir', id: dirId, label }, opts);
  try {
    const dir = await guildApi('/library/directories/' + encodeURIComponent(dirId));
    if (reqId !== detailReqId) return;
    $('detail-msg').hidden = true;
    const body = $('detail-body');
    const hdr = document.createElement('div'); hdr.className = 'detail-header';
    const info = document.createElement('div'); info.className = 'detail-info';
    const t = document.createElement('div'); t.className = 'detail-title'; t.textContent = dir.name || label;
    const sub = document.createElement('div'); sub.className = 'detail-sub';
    const parts = [];
    if (dir.directories.length) parts.push(`${dir.directories.length} folder${dir.directories.length === 1 ? '' : 's'}`);
    if (dir.songs.length) parts.push(`${dir.songs.length} track${dir.songs.length === 1 ? '' : 's'}`);
    sub.textContent = parts.join(' \u00b7 ') || 'Empty folder';
    info.append(t, sub);
    hdr.append(info);
    if (dir.songs.length) hdr.append(makeQueueAllButton(dir.songs));
    body.append(hdr);

    if (dir.directories.length) {
      const ul = document.createElement('ul'); ul.className = 'nav-list';
      for (const d of dir.directories) {
        const li = document.createElement('li');
        const btn = document.createElement('button'); btn.type = 'button'; btn.className = 'nav-row';
        btn.append('\uD83D\uDCC1 ' + d.name);
        btn.onclick = () => openDirectory(d.id, d.name);
        li.append(btn); ul.append(li);
      }
      body.append(ul);
    }
    if (dir.songs.length) {
      const ul = document.createElement('ul'); ul.className = 'track-list';
      for (const s of dir.songs) ul.append(makeSongRow(s));
      body.append(ul);
    }
  } catch (err) {
    $('detail-msg').textContent = 'Failed to load folder: ' + err.message;
  }
}

// Search tab (rich paginated search)
async function runLibrarySearch(mode) { // 'initial' | 'more-songs' | 'more-albums'
  const msg = $('searchmsg');
  if (mode === 'initial') {
    searchOffset = 0;
    searchAlbumOffset = 0;
    msg.hidden = false; msg.textContent = 'Searching\u2026';
    $('search-artists-wrap').hidden = true; $('search-artists').replaceChildren();
    $('search-albums-wrap').hidden = true; $('search-albums').replaceChildren();
    $('search-albums-more').hidden = true;
    $('search-songs-wrap').hidden = true; $('results').replaceChildren();
    $('search-more').hidden = true;
  } else if (mode === 'more-songs') {
    $('search-more').disabled = true;
  } else if (mode === 'more-albums') {
    $('search-albums-more').disabled = true;
  }
  try {
    const params = mode === 'initial'
      ? `songOffset=0&songCount=${SEARCH_PAGE_SIZE}&artistCount=10&albumCount=${SEARCH_ALBUM_PAGE_SIZE}&albumOffset=0`
      : mode === 'more-songs'
        ? `songOffset=${searchOffset}&songCount=${SEARCH_PAGE_SIZE}&artistCount=0&albumCount=0`
        : `songOffset=0&songCount=0&artistCount=0&albumCount=${SEARCH_ALBUM_PAGE_SIZE}&albumOffset=${searchAlbumOffset}`;
    const res = await guildApi(`/library/search?q=${encodeURIComponent(searchQuery)}&${params}`);
    if (mode === 'initial') {
      const any = res.artists.length || res.albums.length || res.songs.length;
      msg.hidden = Boolean(any);
      msg.textContent = 'No results.';
      if (res.artists.length) {
        $('search-artists-wrap').hidden = false;
        for (const a of res.artists) {
          const btn = document.createElement('button'); btn.type = 'button'; btn.className = 'chip';
          btn.textContent = a.name;
          btn.onclick = () => openArtist(a.id, a.name);
          $('search-artists').append(btn);
        }
      }
    }
    if (mode === 'initial' || mode === 'more-albums') {
      if (res.albums.length) {
        $('search-albums-wrap').hidden = false;
        for (const a of res.albums) $('search-albums').append(makeAlbumCard(a));
        searchAlbumOffset += res.albums.length;
      }
      $('search-albums-more').hidden = !res.hasMoreAlbums;
      $('search-albums-more').disabled = false;
    }
    if (mode === 'initial' || mode === 'more-songs') {
      if (res.songs.length) {
        $('search-songs-wrap').hidden = false;
        for (const s of res.songs) $('results').append(makeSongRow(s));
        searchOffset += res.songs.length;
      }
      $('search-more').hidden = !res.hasMoreSongs;
      $('search-more').disabled = false;
    }
  } catch (err) {
    msg.hidden = false;
    msg.textContent = 'Search failed: ' + err.message;
    $('search-more').disabled = false;
    $('search-albums-more').disabled = false;
  }
}

$('searchform').onsubmit = e => {
  e.preventDefault();
  searchQuery = $('q').value.trim();
  if (searchQuery) runLibrarySearch('initial');
};
$('search-more').onclick = () => runLibrarySearch('more-songs');
$('search-albums-more').onclick = () => runLibrarySearch('more-albums');

// Artists tab
async function loadArtists() {
  const msg = $('artists-msg');
  msg.hidden = false; msg.textContent = 'Loading artists\u2026';
  try {
    artistsCache = await guildApi('/library/artists');
    msg.hidden = artistsCache.length > 0;
    msg.textContent = 'No artists found.';
    renderArtists($('artist-filter').value);
  } catch (err) {
    msg.textContent = 'Failed to load artists: ' + err.message;
  }
}

function renderArtists(filter) {
  if (!artistsCache) return;
  const q = (filter || '').trim().toLowerCase();
  const az = $('artist-az'); az.replaceChildren();
  const list = $('artists-list'); list.replaceChildren();
  let shown = 0;
  for (const idx of artistsCache) {
    const matches = q ? idx.artists.filter(a => a.name.toLowerCase().includes(q)) : idx.artists;
    if (!matches.length) continue;
    shown += matches.length;
    const anchorId = 'artist-idx-' + idx.name;
    const jump = document.createElement('button'); jump.type = 'button'; jump.textContent = idx.name;
    jump.onclick = () => { const el = document.getElementById(anchorId); if (el) el.scrollIntoView({ behavior: 'smooth', block: 'start' }); };
    az.append(jump);

    const h = document.createElement('div'); h.className = 'index-heading'; h.id = anchorId; h.textContent = idx.name;
    list.append(h);
    const ul = document.createElement('ul'); ul.className = 'nav-list';
    for (const a of matches) {
      const li = document.createElement('li');
      const btn = document.createElement('button'); btn.type = 'button'; btn.className = 'nav-row';
      btn.append(a.name);
      if (a.albumCount > 0) {
        const sm = document.createElement('small');
        sm.textContent = `${a.albumCount} album${a.albumCount === 1 ? '' : 's'}`;
        btn.append(sm);
      }
      btn.onclick = () => openArtist(a.id, a.name);
      li.append(btn); ul.append(li);
    }
    list.append(ul);
  }
  $('artists-msg').hidden = shown > 0;
  if (!shown) $('artists-msg').textContent = q ? 'No matching artists.' : 'No artists found.';
}
$('artist-filter').oninput = e => renderArtists(e.target.value);

// Albums tab
async function loadAlbums(reset) {
  const q = albumSearchQuery;
  const type = $('album-sort').value;
  $('album-sort').disabled = Boolean(q);
  $('album-refresh').hidden = Boolean(q) || type !== 'random';
  const msg = $('albums-msg');
  if (reset) {
    albumsOffset = 0;
    $('albums-grid').replaceChildren();
    $('albums-more').hidden = true;
    msg.hidden = false; msg.textContent = q ? 'Searching albums\u2026' : 'Loading albums\u2026';
  } else {
    $('albums-more').disabled = true;
  }
  try {
    let albums, hasMore;
    if (q) {
      const res = await guildApi(`/library/search?q=${encodeURIComponent(q)}&songCount=0&artistCount=0&albumCount=${ALBUM_PAGE_SIZE}&albumOffset=${albumsOffset}`);
      if (albumSearchQuery !== q) return; // superseded by newer keystroke
      albums = res.albums;
      hasMore = res.hasMoreAlbums;
    } else {
      albums = await guildApi(`/library/albums?type=${encodeURIComponent(type)}&size=${ALBUM_PAGE_SIZE}&offset=${albumsOffset}`);
      if (albumSearchQuery !== '') return;
      hasMore = type !== 'random' && albums.length >= ALBUM_PAGE_SIZE;
    }
    albumsLoaded = true;
    if (reset) {
      msg.hidden = albums.length > 0;
      msg.textContent = q ? 'No matching albums.' : 'No albums found.';
    }
    for (const a of albums) $('albums-grid').append(makeAlbumCard(a));
    albumsOffset += albums.length;
    $('albums-more').hidden = !hasMore;
    $('albums-more').disabled = false;
  } catch (err) {
    msg.hidden = false;
    msg.textContent = 'Failed to load albums: ' + err.message;
    $('albums-more').disabled = false;
  }
}
$('album-sort').onchange = () => loadAlbums(true);
$('album-refresh').onclick = () => loadAlbums(true);
$('albums-more').onclick = () => loadAlbums(false);
$('album-search').oninput = e => {
  clearTimeout(albumSearchTimer);
  const next = e.target.value.trim();
  albumSearchTimer = setTimeout(() => {
    if (next === albumSearchQuery) return;
    albumSearchQuery = next;
    loadAlbums(true);
  }, next ? 300 : 0);
};
$('album-search').onkeydown = e => {
  if (e.key === 'Enter') {
    e.preventDefault();
    clearTimeout(albumSearchTimer);
    albumSearchQuery = e.target.value.trim();
    loadAlbums(true);
  }
};

// Folders tab
async function loadFolders() {
  const msg = $('folders-msg');
  msg.hidden = false; msg.textContent = 'Loading folders\u2026';
  try {
    foldersCache = await guildApi('/library/folders');
    const sel = $('folder-select'); sel.replaceChildren();
    if (foldersCache.length > 1) {
      const allOpt = document.createElement('option'); allOpt.value = ''; allOpt.textContent = 'All music folders';
      sel.append(allOpt);
      for (const f of foldersCache) {
        const opt = document.createElement('option'); opt.value = String(f.id); opt.textContent = f.name;
        sel.append(opt);
      }
      sel.hidden = false;
    } else {
      sel.hidden = true;
    }
    await loadFolderIndexes('');
  } catch (err) {
    msg.textContent = 'Failed to load folders: ' + err.message;
  }
}

async function loadFolderIndexes(folderId) {
  const msg = $('folders-msg');
  const key = folderId || 'all';
  if (!folderIndexesCache.has(key)) {
    msg.hidden = false; msg.textContent = 'Loading folders\u2026';
    try {
      const qs = folderId ? '?folderId=' + encodeURIComponent(folderId) : '';
      folderIndexesCache.set(key, await guildApi('/library/indexes' + qs));
    } catch (err) {
      msg.textContent = 'Failed to load folders: ' + err.message;
      return;
    }
  }
  renderFolderIndexes(folderIndexesCache.get(key), $('folder-filter').value);
}

function renderFolderIndexes(indexes, filter) {
  const q = (filter || '').trim().toLowerCase();
  const list = $('folders-list'); list.replaceChildren();
  let shown = 0;
  for (const idx of indexes || []) {
    const matches = q ? idx.entries.filter(e => e.name.toLowerCase().includes(q)) : idx.entries;
    if (!matches.length) continue;
    shown += matches.length;
    const h = document.createElement('div'); h.className = 'index-heading'; h.textContent = idx.name;
    list.append(h);
    const ul = document.createElement('ul'); ul.className = 'nav-list';
    for (const entry of matches) {
      const li = document.createElement('li');
      const btn = document.createElement('button'); btn.type = 'button'; btn.className = 'nav-row';
      btn.append('\uD83D\uDCC1 ' + entry.name);
      btn.onclick = () => openDirectory(entry.id, entry.name);
      li.append(btn); ul.append(li);
    }
    list.append(ul);
  }
  $('folders-msg').hidden = shown > 0;
  if (!shown) $('folders-msg').textContent = q ? 'No matching folders.' : 'No folders found.';
}
$('folder-select').onchange = e => loadFolderIndexes(e.target.value);
$('folder-filter').oninput = e => renderFolderIndexes(folderIndexesCache.get($('folder-select').value || 'all'), e.target.value);

// YouTube tab
$('ytform').onsubmit = async e => {
  e.preventDefault();
  const msg = $('ytmsg'), list = $('yt-results');
  msg.hidden = false; msg.textContent = 'Searching\u2026'; list.replaceChildren();
  try {
    const songs = await guildApi('/youtube/search?q=' + encodeURIComponent($('ytq').value));
    msg.hidden = songs.length > 0; msg.textContent = 'No results.';
    for (const s of songs) list.append(makeSongRow(s, { yt: true }));
  } catch (err) {
    msg.textContent = 'Search failed: ' + err.message;
  }
};

$('joinvc').onclick = async () => {
  $('joinvc').disabled = true;
  try {
    render(await api(`/guilds/${guildId}/player/join`, { method: 'POST' }));
  } catch (e) {
    showError(e);
  } finally {
    $('joinvc').disabled = false;
  }
};
$('toggle').onclick = () => post(state && state.nowPlaying && !state.paused ? 'pause' : 'resume');
$('clear').onclick = () => post('clear');
$('next').onclick = () => post('next');
$('prev').onclick = () => post('previous');
$('seek').oninput = e => { seeking = true; $('pos').textContent = fmt(+e.target.value); };
$('seek').onchange = e => {
  seeking = false;
  const pos = +e.target.value;
  seekHold = { pos, at: performance.now() };
  if (state) { state.positionMs = pos; stateAt = performance.now(); } // move the playhead immediately
  tick();
  post('seek', { positionMs: pos });
  setTimeout(poll, SEEK_HOLD_MS + 100); // reconcile with the real position once the seek has landed
};
// Volume: detents at the default and every 25%, shown percentage, live (throttled) updates while dragging
const VOLUME_SEND_MS = 100, SNAP_RADIUS = 2;
function setVolumeUi(v) { $('volume').value = v; $('volpct').textContent = v + '%'; }
function snapVolume(v) {
  for (const d of [defaultVolume, 0, 25, 50, 75, 100]) if (Math.abs(v - d) <= SNAP_RADIUS) return d;
  return v;
}
function sendVolume(v) {
  volumePending = v;
  if (volumeTimer) return; // a send is already scheduled; it will pick up the latest value
  const flush = () => {
    volumeTimer = null;
    if (volumePending == null) return;
    const val = volumePending; volumePending = null;
    post('volume', { volume: val });
    volumeTimer = setTimeout(() => { volumeTimer = null; if (volumePending != null) flush(); }, VOLUME_SEND_MS);
  };
  flush();
}
function changeVolume(v) { volumeTouched = performance.now(); setVolumeUi(v); sendVolume(v); }
$('volume').oninput = e => changeVolume(snapVolume(+e.target.value));
$('volume').ondblclick = () => changeVolume(defaultVolume);
$('volreset').onclick = () => changeVolume(defaultVolume);
$('logout').onclick = async () => {
  await fetch('/logout', { method: 'POST', headers: { 'X-XSRF-TOKEN': csrf() }, credentials: 'same-origin' });
  location.href = '/';
};

setInterval(() => { if (!dragging) poll(); }, 2000);
setInterval(tick, 250);
start();
