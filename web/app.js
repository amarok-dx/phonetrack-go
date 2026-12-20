'use strict';
// Read-only PhoneTrack viewer. Must be served from the same origin as Nextcloud (e.g. /ptg/).
const ROOT = location.pathname.replace(/\/ptg\/.*$/, '');
const COLORS = ['#0082C9', '#E9322D', '#46BA61', '#ECA700', '#8E44AD', '#E91E63'];
const $ = id => document.getElementById(id);
const PL = (navigator.language || '').startsWith('pl');
const LOCALE = PL ? 'pl' : (navigator.language || 'en');
const t = (en, pl) => PL ? pl : en;
document.documentElement.lang = PL ? 'pl' : 'en';
$('grip').setAttribute('aria-label', t('Collapse or expand', 'Zwiń lub rozwiń'));
const content = $('content');
let auth = JSON.parse(localStorage.getItem('ptg.auth') || 'null');
let sessions = [], session = null, devices = [], selected = null, day = today(), markers = {}, framed = false;

const map = new maplibregl.Map({ container: 'map', style: 'https://tiles.openfreemap.org/styles/liberty',
  center: [19, 52], zoom: 5, attributionControl: false, dragRotate: false });
map.addControl(new maplibregl.AttributionControl({ compact: true }), 'top-right');
const mapReady = new Promise(ok => map.on('load', () => {
  map.addSource('track', { type: 'geojson', data: { type: 'FeatureCollection', features: [] } });
  map.addLayer({ id: 'track', type: 'line', source: 'track', layout: { 'line-cap': 'round', 'line-join': 'round' },
    paint: { 'line-color': ['get', 'color'], 'line-width': 5 } });
  ok();
}));
$('grip').onclick = () => $('sheet').classList.toggle('small');

function today() { const d = new Date(); return new Date(d - d.getTimezoneOffset() * 60000).toISOString().slice(0, 10); }

// Strings are inserted as text only: device names come from the server.
function el(tag, attrs = {}, ...children) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) if (k.startsWith('on')) e[k] = v; else e.setAttribute(k, v);
  for (const c of children) if (c != null) e.append(c);
  return e;
}
const show = (...nodes) => content.replaceChildren(...nodes.filter(n => n != null));

async function api(path) {
  // no cookies: authentication uses the app password only
  const r = await fetch(`${ROOT}/index.php/apps/phonetrack/api/${path}`, { credentials: 'omit',
    headers: { Authorization: 'Basic ' + btoa(unescape(encodeURIComponent(auth.user + ':' + auth.pass))) } });
  if (r.status === 401) { logout(); throw new Error(t('Log in again', 'Zaloguj się ponownie')); }
  if (!r.ok) throw new Error(t('Server answered ', 'Serwer odpowiedział ') + r.status);
  return r.json();
}

// ---- login (Nextcloud Login Flow v2) ----
async function login(message) {
  devices = []; selected = null; draw();
  show(el('h1', {}, 'PhoneTrack Go'), el('p', { class: 'dim' }, message || t('Preparing login…', 'Przygotowuję logowanie…')));
  try {
    const flow = await (await fetch(`${ROOT}/index.php/login/v2`, { method: 'POST', credentials: 'omit' })).json();
    const note = el('p', { class: 'dim' }, t('After logging in and granting access, come back here.', 'Po zalogowaniu i przyznaniu dostępu wróć tutaj.'));
    show(el('h1', {}, 'PhoneTrack Go'), el('p', {}, t('Log in with your Nextcloud account.', 'Zaloguj się swoim kontem Nextcloud.')),
      el('a', { class: 'btn main', href: flow.login, target: '_blank', rel: 'noopener' }, t('Log in with Nextcloud', 'Zaloguj przez Nextcloud')), note);
    const poll = async () => {
      if (auth) return;
      const r = await fetch(flow.poll.endpoint, { method: 'POST', credentials: 'omit',
        body: new URLSearchParams({ token: flow.poll.token }) }).catch(() => null);
      if (r && r.ok && !auth) {
        const a = await r.json();
        auth = { user: a.loginName, pass: a.appPassword };
        localStorage.setItem('ptg.auth', JSON.stringify(auth));
        start();
        return;
      }
      setTimeout(poll, 2500);
    };
    poll();
  } catch (e) { show(el('h1', {}, 'PhoneTrack Go'), el('p', {}, t('Cannot connect to Nextcloud.', 'Nie mogę połączyć się z Nextcloud.'))); }
}
function logout() { auth = null; session = null; framed = false; localStorage.removeItem('ptg.auth'); localStorage.removeItem('ptg.session'); login(); }

// ---- data ----
async function start() {
  try {
    // api/getsessions: [name, token, ...]
    sessions = (await api('getsessions')).filter(Array.isArray).map(s => ({ name: s[0], token: s[1] }));
    session = sessions.find(s => s.token === localStorage.getItem('ptg.session')) || (sessions.length === 1 ? sessions[0] : null);
    if (session) await refresh(); else chooseSession();
  } catch (e) { if (auth) show(el('p', {}, e.message), el('button', { class: 'btn', onclick: start }, t('Try again', 'Spróbuj ponownie'))); }
}

function chooseSession() {
  show(el('h1', {}, t('Choose a session', 'Wybierz sesję')),
    ...(sessions.length ? sessions.map(s => el('button', { class: 'btn', onclick: () => {
      session = s; localStorage.setItem('ptg.session', s.token); framed = false; refresh(); } }, s.name))
      : [el('p', {}, t('This account has no PhoneTrack session.', 'To konto nie ma żadnej sesji PhoneTrack.'))]),
    el('button', { class: 'btn', onclick: logout }, t('Log out', 'Wyloguj')));
}

let error = '';
async function refresh() {
  if (!auth || !session) return;
  try {
    const data = (await api('getuserlastpositions/' + session.token))[session.token] || {};
    devices = Object.entries(data).map(([name, d], i) => ({ name, lat: d.lat, lon: d.lon, ts: d.timestamp,
      bat: d.batterylevel, color: /^#[0-9a-f]{6}$/i.test(d.color) ? d.color : null }))
      .sort((a, b) => a.name.localeCompare(b.name, LOCALE))
      .map((d, i) => ({ ...d, color: d.color || COLORS[i % COLORS.length] }));
    error = '';
  } catch (e) { error = e.message; }
  if (!auth) return;
  draw();
  if (!selected) list();
  // frame after the list is built: its height decides the visible part of the map
  if (!framed && devices.length) { framed = true; frame(devices.map(d => [d.lon, d.lat])); }
}

function ago(ts) {
  const s = Date.now() / 1000 - ts;
  if (s < 90) return t('just now', 'przed chwilą');
  if (s < 3600) return Math.floor(s / 60) + t(' min ago', ' min temu');
  if (s < 86400) return Math.floor(s / 3600) + t(' h ago', ' godz. temu');
  return Math.floor(s / 86400) + t(' days ago', ' dni temu');
}
const summary = d => ago(d.ts) + (d.bat != null && d.bat >= 0 ? ` · ${t('battery', 'bateria')} ${Math.round(d.bat)}%` : '');
const avatar = d => el('span', { class: 'av', style: 'background:' + d.color }, d.name.slice(0, 1).toUpperCase());

// ---- map ----
function draw() {
  const shown = selected ? devices.filter(d => d.name === selected) : devices;
  for (const [name, m] of Object.entries(markers)) if (!shown.some(d => d.name === name)) { m.remove(); delete markers[name]; }
  for (const d of shown) {
    if (!markers[d.name]) {
      const pin = el('div', { class: 'pin', style: 'background:' + d.color }, el('span', {}, d.name));
      pin.addEventListener('click', ev => { ev.stopPropagation(); open(d.name); });
      markers[d.name] = new maplibregl.Marker({ element: pin }).setLngLat([d.lon, d.lat]).addTo(map);
    }
    markers[d.name].setLngLat([d.lon, d.lat]);
  }
}
function frame(points) {
  if (!points.length) return;
  const b = points.reduce((b, p) => b.extend(p), new maplibregl.LngLatBounds(points[0], points[0]));
  map.fitBounds(b, { maxZoom: 15, duration: 500, padding: { top: 80, left: 40, right: 40, bottom: Math.min(innerHeight * 0.62, $('sheet').offsetHeight) + 30 } });
}
async function setTrack(points, color) {
  await mapReady;
  // new segment after a gap longer than 15 minutes
  const lines = [];
  points.forEach((p, i) => { if (!i || p.ts - points[i - 1].ts > 900) lines.push([]); lines.at(-1).push([p.lon, p.lat]); });
  map.getSource('track').setData({ type: 'FeatureCollection', features: lines.filter(l => l.length > 1)
    .map(l => ({ type: 'Feature', properties: { color }, geometry: { type: 'LineString', coordinates: l } })) });
}

// ---- views ----
function list() {
  show(el('h1', {}, session.name),
    ...devices.map(d => el('button', { class: 'row', onclick: () => open(d.name) }, avatar(d),
      el('span', {}, el('div', { class: 'name' }, d.name), el('div', { class: 'dim' }, summary(d))))),
    devices.length ? null : el('p', { class: 'dim' }, t('No positions in this session yet.', 'W tej sesji nie ma jeszcze pozycji.')),
    error ? el('p', { class: 'dim' }, error) : null,
    el('div', { class: 'two' }, el('button', { class: 'btn', onclick: chooseSession }, t('Change session', 'Zmień sesję')),
      el('button', { class: 'btn', onclick: logout }, t('Log out', 'Wyloguj'))));
}

function open(name) {
  selected = name; day = today();
  const d = devices.find(d => d.name === name);
  draw(); $('sheet').classList.remove('small');
  const status = el('p', { class: 'dim' }, '');
  show(el('button', { class: 'btn', onclick: close }, '‹ ' + t('All devices', 'Wszystkie urządzenia')),
    el('div', { class: 'row' }, avatar(d), el('span', {}, el('div', { class: 'name' }, d.name), el('div', { class: 'dim' }, summary(d)))),
    el('a', { class: 'btn main', href: `https://maps.apple.com/?daddr=${d.lat},${d.lon}` }, t('Navigate', 'Nawiguj')),
    el('input', { type: 'date', value: day, max: day, onchange: ev => { day = ev.target.value || today(); history(name, status); } }),
    status);
  frame([[d.lon, d.lat]]);
  history(name, status);
}
function close() { selected = null; setTrack([], '#000'); draw(); list(); frame(devices.map(d => [d.lon, d.lat])); }

function metres(a, b) {
  const r = Math.PI / 180, x = (b.lon - a.lon) * r * Math.cos((a.lat + b.lat) / 2 * r), y = (b.lat - a.lat) * r;
  return Math.hypot(x, y) * 6371000;
}
// drop inaccurate fixes, jumps above 250 km/h and jitter while standing
function clean(points) {
  const out = [];
  let rejected = 0;
  for (const p of points.sort((a, b) => a.ts - b.ts)) {
    const last = out.at(-1);
    if (p.acc > 100 || (last && p.ts <= last.ts)) continue;
    if (last) {
      const d = metres(last, p);
      if (d < Math.max(15, p.acc || 0) && p.ts - last.ts < 600) continue;
      if (d / (p.ts - last.ts) > 70 && ++rejected < 3) continue;
    }
    rejected = 0;
    out.push(p);
  }
  return out;
}

async function history(name, status) {
  const wanted = day, from = new Date(wanted + 'T00:00:00').getTime() / 1000, to = from + 86400;
  const stale = () => selected !== name || day !== wanted;
  status.textContent = t('Loading history…', 'Pobieram historię…');
  setTrack([], '#000');
  try {
    let all = [];
    for (let page = 0; page < 20; page++) {
      // keep the default "limit" (1000): Nextcloud rejects larger values
      const data = (await api(`getuserpositions/${session.token}?tsmin=${from}&offset=${page * 1000}`))[session.token] || {};
      if (stale()) return;
      const part = (data[name] && data[name].points) || [];
      all = all.concat(part.map(p => ({ ts: p.timestamp, lat: p.lat, lon: p.lon, acc: p.accuracy })));
      if (part.length < 1000) break;
    }
    const points = clean(all.filter(p => p.ts >= from && p.ts < to));
    const d = devices.find(d => d.name === name);
    setTrack(points, d.color); // not awaited: the track summary must not depend on the map having loaded
    let km = 0;
    for (let i = 1; i < points.length; i++) if (points[i].ts - points[i - 1].ts <= 900) km += metres(points[i - 1], points[i]) / 1000;
    const hm = ts => new Date(ts * 1000).toLocaleTimeString(LOCALE, { hour: '2-digit', minute: '2-digit' });
    status.textContent = points.length ? `${km.toFixed(1)} km · ${hm(points[0].ts)}–${hm(points.at(-1).ts)}` : t('No points on this day', 'Brak punktów w tym dniu');
    frame(points.map(p => [p.lon, p.lat]));
  } catch (e) { if (!stale()) status.textContent = e.message; }
}

setInterval(() => { if (!document.hidden) refresh(); }, 30000);
document.addEventListener('visibilitychange', () => { if (!document.hidden) refresh(); });
if (auth) start(); else login();
