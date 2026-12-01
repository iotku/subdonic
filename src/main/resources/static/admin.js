'use strict';
const $ = id => document.getElementById(id);
const days = () => $('days').value;

function csrf() {
  const m = document.cookie.match(/(?:^|; )XSRF-TOKEN=([^;]*)/);
  return m ? decodeURIComponent(m[1]) : '';
}
async function api(path, opts = {}) {
  const headers = { 'X-XSRF-TOKEN': csrf() };
  if (opts.body) headers['Content-Type'] = 'application/json';
  const res = await fetch('/web/api/admin' + path, { credentials: 'same-origin', ...opts, headers });
  if (res.status === 401) { location.href = '/oauth2/authorization/discord'; throw new Error('login'); }
  if (res.status === 403) { $('main').hidden = true; $('denied').hidden = false; throw new Error('forbidden'); }
  if (!res.ok) throw new Error(res.status + ' ' + (await res.text()).slice(0, 200));
  const text = await res.text();
  return text ? JSON.parse(text) : null;
}
function showError(e) { if (['login', 'forbidden'].includes(e.message)) return; const s = $('status'); s.hidden = false; s.textContent = 'Error: ' + e.message; }

function cell(v, cls) { const td = document.createElement('td'); if (cls) td.className = cls; td.textContent = v == null ? '' : v; return td; }
function table(id, head, rows) {
  const t = $(id); t.replaceChildren();
  const hr = t.insertRow(); for (const h of head) { const th = document.createElement('th'); th.textContent = h; hr.append(th); }
  if (!rows.length) { const r = t.insertRow(); const td = cell('Nothing yet'); td.colSpan = head.length; r.append(td); }
  for (const cells of rows) { const r = t.insertRow(); for (const c of cells) r.append(c instanceof Node ? c : cell(c)); }
}
// Two-click button instead of a modal confirm dialog
function confirmButton(label, fn) {
  const b = document.createElement('button'); b.textContent = label;
  let armed = false, timer;
  b.onclick = async () => {
    if (!armed) { armed = true; b.textContent = 'Sure?'; timer = setTimeout(() => { armed = false; b.textContent = label; }, 3000); return; }
    clearTimeout(timer); b.disabled = true;
    try { await fn(); } catch (e) { showError(e); }
    b.disabled = false; armed = false; b.textContent = label;
  };
  return b;
}
const cellOf = (...nodes) => { const td = document.createElement('td'); td.append(...nodes); return td; };
const who = (id, name) => name ? `${name} (${id})` : String(id);
const when = ts => new Date(ts).toLocaleString();

function tile(label, value) {
  const d = document.createElement('div'); d.className = 'tile';
  const b = document.createElement('b'); b.textContent = value; const s = document.createElement('span'); s.textContent = label;
  d.append(b, s); return d;
}
function uptime(sec) { const d = Math.floor(sec / 86400), h = Math.floor(sec % 86400 / 3600), m = Math.floor(sec % 3600 / 60); return d ? `${d}d ${h}h` : `${h}h ${m}m`; }

async function loadOverview() {
  const o = await api('/overview?days=' + days());
  $('main').hidden = false;
  $('tiles').replaceChildren(
    tile('servers', o.system.guilds), tile('uptime', uptime(o.system.uptimeSeconds)),
    tile('tracks played (24h)', o.last24h.tracks), tile(`tracks played (${o.days}d)`, o.period.tracks),
    tile(`active users (${o.days}d)`, o.period.users), tile(`active servers (${o.days}d)`, o.period.guilds),
    tile(`blocked attempts (${o.days}d)`, o.period.blocked), tile('memory (MB)', o.system.memoryUsedMb));

  const chart = $('chart'); chart.replaceChildren();
  const max = Math.max(1, ...o.daily.map(d => d.tracks + d.actions + d.blocked));
  for (const d of o.daily) {
    const bar = document.createElement('div'); bar.className = 'bar';
    bar.title = `${d.day}: ${d.tracks} tracks, ${d.actions} actions, ${d.blocked} blocked`;
    for (const k of ['tracks', 'actions', 'blocked']) { const i = document.createElement('i'); i.className = k; i.style.height = (d[k] / max * 100) + '%'; bar.append(i); }
    chart.append(bar);
  }
  table('topUsers', ['User', 'Events', 'Blocked'], o.topUsers.map(u => [who(u.id, u.name), cell(u.count, 'num'), cell(u.blocked, u.blocked ? 'num warn' : 'num')]));
  table('topGuilds', ['Server', 'Events', 'Tracks'], o.topGuilds.map(g => [who(g.id, g.name), cell(g.count, 'num'), cell(g.tracks, 'num')]));
  table('topSongs', ['Song', 'Plays'], o.topSongs.map(s => [s.song, cell(s.count, 'num')]));
}

async function loadGuilds() {
  const gs = await api('/guilds');
  table('guilds', ['Server', 'Members', 'Voice', 'Now playing', 'Queued', ''], gs.map(g => [
    g.name + (g.banned ? ' [banned]' : '') + ` (${g.id})`, cell(g.members, 'num'), g.connected ? 'connected' : '', g.nowPlaying || '', cell(g.queued, 'num'),
    cellOf(confirmButton('Disconnect', async () => { await api(`/guilds/${g.id}/disconnect`, { method: 'POST' }); loadGuilds(); }),
           ' ',
           confirmButton('Leave', async () => { await api(`/guilds/${g.id}/leave`, { method: 'POST' }); loadGuilds(); }))]));
}

async function loadBans() {
  const bs = await api('/bans');
  table('bans', ['Kind', 'Id', 'Reason', 'Since', ''], bs.map(b => [b.kind, b.id, b.reason || '', when(b.createdAt),
    cellOf(confirmButton('Unban', async () => { await api(`/bans/${b.kind}/${b.id}`, { method: 'DELETE' }); loadBans(); }))]));
}

async function loadEvents() {
  const es = await api('/events?limit=100&filter=' + encodeURIComponent($('filter').value));
  table('events', ['Time', 'Source', 'User', 'Server', 'Action', 'Detail'], es.map(e =>
    [when(e.ts), e.source, e.userId == null ? '' : who(e.userId, e.userName), e.guildId == null ? '' : e.guildId, e.action, e.detail || '']));
}

const refresh = () => Promise.all([loadOverview(), loadGuilds(), loadBans(), loadEvents()]).catch(showError);

$('banform').onsubmit = async e => {
  e.preventDefault();
  try {
    await api('/bans', { method: 'POST', body: JSON.stringify({ kind: $('bankind').value, id: $('banid').value.trim(), reason: $('banreason').value.trim() || null }) });
    $('banid').value = ''; $('banreason').value = ''; loadBans(); loadGuilds();
  } catch (err) { showError(err); }
};
$('days').onchange = () => loadOverview().catch(showError);
$('filter').onchange = () => loadEvents().catch(showError);
refresh();
setInterval(() => { loadGuilds().catch(() => {}); loadEvents().catch(() => {}); }, 10000);
