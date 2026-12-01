'use strict';
const $ = id => document.getElementById(id);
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

function showError(e) {
  const el = $('status'); el.hidden = false; el.textContent = 'Error: ' + e.message;
}

function showLogin() { $('login').hidden = false; $('app').hidden = true; $('user').hidden = true; }

function render(s) {
  state = s; stateAt = performance.now();
  $('status').hidden = s.connected;
  if (!s.connected) $('status').textContent = 'The bot is not in a voice channel. Use !join in Discord first.';
  const np = s.nowPlaying;
  $('title').textContent = np ? np.title : 'Nothing playing';
  $('meta').textContent = np ? [np.artist, np.album].filter(Boolean).join(' — ') : '';
  $('toggle').textContent = (np && !s.paused) ? '⏸' : '▶';
  $('seek').disabled = !s.seekable;
  $('seek').max = np ? np.durationMs : 0;
  $('dur').textContent = np ? fmt(np.durationMs) : '0:00';
  $('prev').disabled = !s.hasPrevious && !np;
  $('next').disabled = s.queue.length === 0;
  if (performance.now() - volumeTouched > 1500) $('volume').value = s.volume;
  $('qcount').textContent = s.queue.length ? `(${s.queue.length})` : '';
  const q = $('queue'); q.replaceChildren();
  for (const t of s.queue) {
    const li = document.createElement('li');
    li.append(t.title || '(unknown)');
    const sp = document.createElement('span');
    sp.textContent = ' — ' + [t.artist, fmt(t.durationMs)].filter(Boolean).join(' · ');
    li.append(sp); q.append(li);
  }
  tick();
}

let dragging = null;
function iconButton(label, title, fn) {
  const b = document.createElement('button');
  b.className = 'icon'; b.textContent = label; b.title = title; b.setAttribute('aria-label', title); b.onclick = fn;
  return b;
}

function renderQueue(queue) {
  $('qempty').hidden = queue.length > 0;
  const q = $('queue'); q.replaceChildren();
  queue.forEach((t, i) => {
    const li = document.createElement('li');
    li.draggable = true; li.dataset.uid = t.uid;
    const text = document.createElement('span'); text.className = 'grow';
    text.append(t.title || '(unknown)');
    const sp = document.createElement('span');
    sp.textContent = ' \u2014 ' + [t.artist, fmt(t.durationMs)].filter(Boolean).join(' \u00b7 ');
    text.append(sp);
    li.append(text,
      iconButton('\u25B2', 'Move up', () => send(`/queue/${t.uid}/move`, 'POST', { index: i - 1 })),
      iconButton('\u25BC', 'Move down', () => send(`/queue/${t.uid}/move`, 'POST', { index: i + 1 })),
      iconButton('\u2715', 'Remove', () => send(`/queue/${t.uid}`, 'DELETE')));
    li.ondragstart = e => { dragging = t.uid; li.classList.add('dragging'); e.dataTransfer.effectAllowed = 'move'; e.dataTransfer.setData('text/plain', t.uid); };
    li.ondragend = () => { dragging = null; li.classList.remove('dragging'); poll(); };
    li.ondragover = e => { if (dragging) { e.preventDefault(); li.classList.add('over'); } };
    li.ondragleave = () => li.classList.remove('over');
    li.ondrop = e => {
      e.preventDefault(); li.classList.remove('over');
      const uid = dragging; dragging = null;
      if (uid && uid !== t.uid) send(`/queue/${uid}/move`, 'POST', { index: i });
    };
    q.append(li);
  });
}

function tick() {
  if (!state || seeking) return;
  const np = state.nowPlaying;
  let pos = state.positionMs;
  if (np && !state.paused) pos += performance.now() - stateAt;
  if (np) pos = Math.min(pos, np.durationMs);
  $('pos').textContent = fmt(np ? pos : 0);
  $('seek').value = np ? pos : 0;
}

async function poll() {
  if (!guildId) return;
  try { render(await api(`/guilds/${guildId}/player`)); } catch (e) { if (e.message !== 'unauthenticated') showError(e); }
}

function selectGuild(id) {
  guildId = id; state = null;
  for (const b of $('guilds').children) b.classList.toggle('active', b.dataset.id === id);
  $('player').hidden = false;
  poll();
}

async function start() {
  let me;
  try { me = await api('/me'); } catch { return; }
  $('username').textContent = me.name + (me.botAdmin ? ' (admin)' : '');
  if (me.botAdmin) $('adminlink').hidden = false;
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

$('searchform').onsubmit = async e => {
  e.preventDefault();
  const msg = $('searchmsg'), list = $('results');
  msg.hidden = false; msg.textContent = 'Searching\u2026'; list.replaceChildren();
  try {
    const songs = await guildApi('/search?q=' + encodeURIComponent($('q').value));
    msg.hidden = songs.length > 0; msg.textContent = 'No results.';
    for (const s of songs) {
      const li = document.createElement('li');
      const text = document.createElement('div'); text.className = 'grow';
      text.append(s.title || '(unknown)');
      const small = document.createElement('small');
      small.textContent = [s.artist, s.album].filter(Boolean).join(' \u2014 ');
      text.append(small);
      const add = document.createElement('button'); add.textContent = 'Add';
      add.onclick = async () => {
        add.disabled = true;
        try { await guildApi('/queue', { method: 'POST', body: JSON.stringify({ songId: s.id }) }); add.textContent = 'Added'; setTimeout(poll, 800); }
        catch (err) { add.disabled = false; showError(err); }
      };
      li.append(text, add); list.append(li);
    }
  } catch (err) { msg.textContent = 'Search failed: ' + err.message; }
};

$('toggle').onclick = () => post(state && state.nowPlaying && !state.paused ? 'pause' : 'resume');
$('clear').onclick = () => post('clear');
$('next').onclick = () => post('next');
$('prev').onclick = () => post('previous');
$('seek').oninput = e => { seeking = true; $('pos').textContent = fmt(+e.target.value); };
$('seek').onchange = e => { seeking = false; post('seek', { positionMs: +e.target.value }); };
$('volume').oninput = e => { volumeTouched = performance.now(); };
$('volume').onchange = e => post('volume', { volume: +e.target.value });
$('logout').onclick = async () => {
  await fetch('/logout', { method: 'POST', headers: { 'X-XSRF-TOKEN': csrf() }, credentials: 'same-origin' });
  location.href = '/';
};

setInterval(() => { if (!dragging) poll(); }, 2000);
setInterval(tick, 250);
start();
