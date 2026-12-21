// LibreTemp web UI: a read/edit view on the LibreTemp server API (same endpoints as the app).
'use strict';

const API_KEY = document.querySelector('meta[name="beuno-api-key"]').content;
const $ = (id) => document.getElementById(id);

// ---------------------------------------------------------------- i18n
const I18N = {
  en: {
    tagline: 'Your implant readings, on your own server', logout: 'Sign out', signIn: 'Sign in',
    signInHelp: 'Use the account you set in LibreTemp (Server button).', email: 'E-mail', password: 'Password',
    signInBtn: 'Sign in', createAccount: 'Create an account with these details', badLogin: 'Wrong e-mail or password.',
    registered: 'Account created, signing in…', regFailed: 'Could not create the account: ', serverError: 'Server error: ',
    allImplants: 'All implants', r24h: '24 h', r7d: '7 days', r30d: '30 days', r1y: '1 year', rAll: 'All',
    refresh: 'Refresh', last: 'Last reading', average: 'Average', min: 'Minimum', max: 'Maximum', count: 'Readings',
    chartTitle: 'Body temperature', normalBand: 'Normal range ({band})', unit: 'Temperature unit', noData: 'No readings in this period',
    periods: 'Personal baseline by time of day', periodsHelp: 'Average and usual range per period (last 60 readings each, 3 needed).',
    implant: 'Implant', name: 'Name', location: 'Location', locCustom: 'Other', locArm: 'Arm', locChest: 'Chest',
    locAbdomen: 'Abdomen', save: 'Save', saved: 'Saved.', since: 'registered', readings: 'Readings',
    exportCsv: 'Export CSV', colDate: 'Date', colImplant: 'Implant', colSensor: 'Sensor {u}', colEstimate: 'Estimated {u}',
    colStatus: 'Status', colNotes: 'Notes', simulated: 'Simulated', showMore: 'Show more', confirmDelete: 'Delete this reading from the server?',
    deleteTitle: 'Delete', ago_now: 'just now', ago_min: '{n} min ago', ago_h: '{n} h ago', ago_d: '{n} days ago',
    veryLow: 'Very low', low: 'Low', normal: 'Normal', high: 'High', outOfRange: 'Out of range',
    Morning: 'Morning', Day: 'Day', Afternoon: 'Afternoon', Evening: 'Evening', Night: 'Night',
    selectImplant: 'Select one implant to see its baseline and settings.', records: '{n} readings',
  },
  fr: {
    tagline: 'Les lectures de votre implant, sur votre propre serveur', logout: 'Déconnexion', signIn: 'Connexion',
    signInHelp: "Utilisez le compte configuré dans LibreTemp (bouton Serveur).", email: 'E-mail', password: 'Mot de passe',
    signInBtn: 'Se connecter', createAccount: 'Créer un compte avec ces informations', badLogin: 'E-mail ou mot de passe incorrect.',
    registered: 'Compte créé, connexion…', regFailed: 'Création du compte impossible : ', serverError: 'Erreur serveur : ',
    allImplants: 'Tous les implants', r24h: '24 h', r7d: '7 jours', r30d: '30 jours', r1y: '1 an', rAll: 'Tout',
    refresh: 'Actualiser', last: 'Dernière lecture', average: 'Moyenne', min: 'Minimum', max: 'Maximum', count: 'Lectures',
    chartTitle: 'Température corporelle', normalBand: 'Plage normale ({band})', unit: 'Unité de température', noData: 'Aucune lecture sur cette période',
    periods: 'Référence personnelle par moment de la journée', periodsHelp: 'Moyenne et plage habituelle par période (60 dernières lectures, 3 requises).',
    implant: 'Implant', name: 'Nom', location: 'Emplacement', locCustom: 'Autre', locArm: 'Bras', locChest: 'Poitrine',
    locAbdomen: 'Abdomen', save: 'Enregistrer', saved: 'Enregistré.', since: 'enregistré le', readings: 'Lectures',
    exportCsv: 'Exporter CSV', colDate: 'Date', colImplant: 'Implant', colSensor: 'Capteur {u}', colEstimate: 'Estimée {u}',
    colStatus: 'Statut', colNotes: 'Notes', simulated: 'Simulé', showMore: 'Afficher plus', confirmDelete: 'Supprimer cette lecture du serveur ?',
    deleteTitle: 'Supprimer', ago_now: "à l'instant", ago_min: 'il y a {n} min', ago_h: 'il y a {n} h', ago_d: 'il y a {n} jours',
    veryLow: 'Très basse', low: 'Basse', normal: 'Normale', high: 'Élevée', outOfRange: 'Hors plage',
    Morning: 'Matin', Day: 'Journée', Afternoon: 'Après-midi', Evening: 'Soirée', Night: 'Nuit',
    selectImplant: 'Choisissez un implant pour voir sa référence et ses réglages.', records: '{n} lectures',
  },
};
let lang = localStorage.getItem('lang') || (navigator.language || 'en').slice(0, 2);
if (!I18N[lang]) lang = 'en';
const t = (k, n) => (I18N[lang][k] ?? I18N.en[k] ?? k).replace('{n}', n).replace('{u}', '°' + unit)
  .replace('{band}', () => `${temp(NORMAL_MIN)}–${temp(NORMAL_MAX)} °${unit}`);
const num = (v, d = 1) => v == null || isNaN(v) ? '–' : v.toLocaleString(lang, { minimumFractionDigits: d, maximumFractionDigits: d });

// Everything is stored, compared and exported in °C; the unit only changes what is displayed.
let unit = localStorage.getItem('unit') === 'F' ? 'F' : 'C';
const conv = (c) => (c == null || unit === 'C' ? c : c * 1.8 + 32);
const temp = (c, d = 1) => num(conv(c), d);

function applyI18n() {
  document.documentElement.lang = lang;
  document.querySelectorAll('[data-i18n]').forEach((el) => { el.textContent = t(el.dataset.i18n); });
  $('langBtn').textContent = lang === 'en' ? 'FR' : 'EN';
  $('unitChips').setAttribute('aria-label', t('unit'));
  document.querySelectorAll('#unitChips button').forEach((b) => {
    b.classList.toggle('on', b.dataset.unit === unit);
    b.setAttribute('aria-pressed', b.dataset.unit === unit);
  });
}

// ---------------------------------------------------------------- status (thresholds of the original app)
const NORMAL_MIN = 36.5, NORMAL_MAX = 37.8;
const STATUS = [[35, 'veryLow', '#306AFF'], [NORMAL_MIN, 'low', '#89C2D9'], [NORMAL_MAX, 'normal', '#A7C957'], [42.5, 'high', '#FF8FAB'], [Infinity, 'outOfRange', '#FF3A33']];
const status = (v) => STATUS.find(([max]) => v < max);

// ---------------------------------------------------------------- API
const session = {
  get access() { return localStorage.getItem('access'); },
  get refresh() { return localStorage.getItem('refresh'); },
  get user() { return localStorage.getItem('user'); },
  set(login) {
    localStorage.setItem('access', login.Token ?? login.AccessToken);
    localStorage.setItem('refresh', login.RefreshToken);
    if (login.UserInfo) {
      localStorage.setItem('user', login.UserInfo.UserId);
      localStorage.setItem('email', login.UserInfo.Email);
    }
  },
  clear() { ['access', 'refresh', 'user', 'email'].forEach((k) => localStorage.removeItem(k)); },
};

async function request(method, path, body, extra = {}) {
  const headers = { 'BeUno-Api-Key': API_KEY, Accept: 'application/json', Client: 'LibreTempWeb', ...extra };
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  const res = await fetch(path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  const text = await res.text();
  return { status: res.status, data: text ? JSON.parse(text) : null };
}

async function api(method, path, body) {
  let r = await request(method, path, body, { Authorization: 'Bearer ' + session.access });
  if (r.status === 401 && session.refresh) {
    const tok = await request('GET', 'core/Authentication/refresh/' + session.user, undefined, { RefreshToken: session.refresh });
    if (tok.status === 200) {
      session.set(tok.data);
      r = await request(method, path, body, { Authorization: 'Bearer ' + session.access });
    }
  }
  if (r.status === 401) { session.clear(); showLogin(); throw new Error('signed out'); }
  if (r.status >= 400) throw new Error(t('serverError') + r.status + (r.data?.message ? ' ' + r.data.message : ''));
  return r.data;
}

// ---------------------------------------------------------------- state
const state = { devices: [], temps: [], device: '', range: 7, shown: 50, sig: '' };

/** Fetches implants and readings; with {@code auto}, re-renders only when something changed. */
async function load(auto = false) {
  const [devices, temps] = await Promise.all([api('GET', 'core/Devices'), api('GET', 'core/Temperatures')]);
  const sig = JSON.stringify([devices, temps.map((x) => [x.Id, x.Notes])]);
  if (auto && sig === state.sig) return;
  state.sig = sig;
  state.devices = devices;
  state.temps = temps.map((x) => ({ ...x, time: new Date(x.Date).getTime() })).sort((a, b) => b.time - a.time);
  fillDevices();
  await render();
}

function deviceLabel(d) { return d.Name ? `${d.Name} (${d.Id})` : d.Id; }

function fillDevices() {
  const sel = $('deviceSel');
  sel.replaceChildren(new Option(t('allImplants'), ''));
  state.devices.forEach((d) => sel.add(new Option(deviceLabel(d), d.Id)));
  if (!state.device && state.devices.length === 1) state.device = state.devices[0].Id;
  sel.value = state.device;
}

function filtered() {
  const from = state.range ? Date.now() - state.range * 86400000 : 0;
  return state.temps.filter((x) => (!state.device || x.DeviceId.toUpperCase() === state.device.toUpperCase()) && x.time >= from);
}

// ---------------------------------------------------------------- rendering
async function render() {
  document.querySelectorAll('#rangeChips button').forEach((b) => b.classList.toggle('on', +b.dataset.range === state.range));
  const rows = filtered();
  renderStats(rows);
  renderChart(rows.slice().reverse());
  renderTable(rows);
  await renderDevice();
}

function ago(ms) {
  const min = Math.floor((Date.now() - ms) / 60000);
  if (min < 1) return t('ago_now');
  if (min < 60) return t('ago_min', min);
  if (min < 1440) return t('ago_h', Math.floor(min / 60));
  return t('ago_d', Math.floor(min / 1440));
}

function renderStats(rows) {
  const last = state.temps.find((x) => !state.device || x.DeviceId.toUpperCase() === state.device.toUpperCase());
  if (last) {
    const [, key, color] = status(last.RawValue);
    $('lastValue').textContent = `${temp(last.RawValue)} °${unit}`;
    $('lastStatus').textContent = t(key);
    $('lastStatus').style.background = color;
    $('lastStatus').hidden = false;
    $('lastSim').hidden = !last.Simulated;
    $('lastWhen').textContent = `${ago(last.time)} · ${new Date(last.time).toLocaleString(lang)}`;
  } else {
    $('lastValue').textContent = '–';
    $('lastStatus').hidden = true;
    $('lastSim').hidden = true;
    $('lastWhen').textContent = '';
  }
  const v = rows.map((x) => x.RawValue);
  $('avgValue').textContent = v.length ? temp(v.reduce((a, b) => a + b, 0) / v.length, 2) : '–';
  $('minValue').textContent = v.length ? temp(Math.min(...v), 2) : '–';
  $('maxValue').textContent = v.length ? temp(Math.max(...v), 2) : '–';
  $('countValue').textContent = v.length.toLocaleString(lang);
}

const SVG = 'http://www.w3.org/2000/svg';
function el(name, attrs = {}, parent) {
  const e = document.createElementNS(SVG, name);
  for (const [k, v] of Object.entries(attrs)) e.setAttribute(k, v);
  if (parent) parent.appendChild(e);
  return e;
}

function renderChart(points) {
  const box = $('chart');
  const W = Math.max(320, box.clientWidth), H = box.clientHeight || 300, L = 44, R = 12, T = 12, B = 28;
  const svg = el('svg', { viewBox: `0 0 ${W} ${H}` });
  const defs = el('defs', {}, svg);
  const grad = el('linearGradient', { id: 'fade', x1: 0, y1: 0, x2: 0, y2: 1 }, defs);
  el('stop', { offset: 0, 'stop-color': '#E09520', 'stop-opacity': 0.25 }, grad);
  el('stop', { offset: 1, 'stop-color': '#E09520', 'stop-opacity': 0 }, grad);
  box.replaceChildren(svg);
  if (!points.length) {
    el('text', { x: W / 2, y: H / 2, 'text-anchor': 'middle', class: 'empty' }, svg).textContent = t('noData');
    return;
  }
  // The axis is in the displayed unit, so that its ticks are round numbers there.
  const vals = points.map((p) => p.RawValue);
  let lo = conv(Math.min(36, ...vals) - 0.2), hi = conv(Math.max(38, ...vals) + 0.2), step;
  if (unit === 'F') {
    lo = Math.floor(lo); hi = Math.ceil(hi); step = hi - lo > 8 ? 2 : 1;
  } else {
    lo = Math.floor(lo * 2) / 2; hi = Math.ceil(hi * 2) / 2; step = hi - lo > 4 ? 1 : 0.5;
  }
  const t0 = points[0].time, t1 = Math.max(points[points.length - 1].time, t0 + 3600000);
  const x = (tm) => L + (W - L - R) * (tm - t0) / (t1 - t0);
  const yAxis = (v) => T + (H - T - B) * (hi - v) / (hi - lo); // v in the displayed unit
  const y = (c) => yAxis(conv(c));

  el('rect', { x: L, y: y(NORMAL_MAX), width: W - L - R, height: y(NORMAL_MIN) - y(NORMAL_MAX), class: 'band' }, svg);
  for (let v = lo; v <= hi + 1e-9; v += step) {
    el('line', { x1: L, x2: W - R, y1: yAxis(v), y2: yAxis(v), class: 'grid' }, svg);
    el('text', { x: L - 6, y: yAxis(v) + 4, 'text-anchor': 'end', class: 'axis' }, svg).textContent = num(v);
  }
  const span = t1 - t0, ticks = 5;
  for (let i = 0; i <= ticks; i++) {
    const tm = t0 + span * i / ticks, d = new Date(tm);
    const label = span < 2 * 86400000 ? d.toLocaleTimeString(lang, { hour: '2-digit', minute: '2-digit' })
      : d.toLocaleDateString(lang, { day: 'numeric', month: 'short' });
    el('text', { x: x(tm), y: H - 8, 'text-anchor': i === 0 ? 'start' : i === ticks ? 'end' : 'middle', class: 'axis' }, svg).textContent = label;
  }
  const line = points.map((p, i) => `${i ? 'L' : 'M'}${x(p.time).toFixed(1)},${y(p.RawValue).toFixed(1)}`).join('');
  el('path', { d: `${line}L${x(points[points.length - 1].time)},${H - B}L${x(t0)},${H - B}Z`, class: 'area' }, svg);
  el('path', { d: line, class: 'line' }, svg);
  const r = points.length > 150 ? 1.8 : 3.5;
  points.forEach((p) => el('circle', { cx: x(p.time), cy: y(p.RawValue), r, fill: status(p.RawValue)[2] }, svg));

  const cursor = el('line', { y1: T, y2: H - B, class: 'cursor', visibility: 'hidden' }, svg);
  const tip = $('tooltip');
  svg.addEventListener('mousemove', (ev) => {
    const rect = svg.getBoundingClientRect(), mx = (ev.clientX - rect.left) * W / rect.width;
    let best = points[0];
    for (const p of points) if (Math.abs(x(p.time) - mx) < Math.abs(x(best.time) - mx)) best = p;
    cursor.setAttribute('x1', x(best.time)); cursor.setAttribute('x2', x(best.time)); cursor.setAttribute('visibility', 'visible');
    tip.textContent = `${temp(best.RawValue, 2)} °${unit} · ${new Date(best.time).toLocaleString(lang)}`;
    tip.style.left = ev.clientX + 12 + 'px'; tip.style.top = ev.clientY - 36 + 'px'; tip.hidden = false;
  });
  svg.addEventListener('mouseleave', () => { tip.hidden = true; cursor.setAttribute('visibility', 'hidden'); });
}

const PERIOD_NAMES = { 1: 'Morning', 2: 'Day', 4: 'Afternoon', 8: 'Evening', 16: 'Night' };

async function renderDevice() {
  const d = state.devices.find((x) => x.Id === state.device);
  $('deviceCard').hidden = !d;
  const box = $('periods');
  if (!d) {
    const p = document.createElement('p');
    p.className = 'muted';
    p.textContent = t('selectImplant');
    box.replaceChildren(p);
    return;
  }
  const f = $('deviceForm');
  f.name.value = d.Name || '';
  f.location.value = String(d.Location ?? 0);
  $('deviceInfo').textContent = `${d.Id} · ${t('since')} ${new Date(d.StartDate).toLocaleDateString(lang)}`;
  const base = await api('GET', 'core/Temperatures/baseline/' + encodeURIComponent(d.Id));
  box.replaceChildren(...base.map((p) => {
    const div = document.createElement('div');
    div.className = 'period';
    const b = document.createElement('b'); b.textContent = t(PERIOD_NAMES[p.DayPeriod] || 'Day');
    const v = document.createElement('span'); v.className = 'mid';
    v.textContent = p.CurrentRecords ? `${temp(p.AverageTemperature, 2)} °${unit}` : '–';
    const range = document.createElement('div'); range.className = 'muted small';
    range.textContent = p.CurrentRecords ? `${temp(p.LowerBound, 2)} – ${temp(p.UpperBound, 2)} · ${t('records', p.CurrentRecords)}`
      : t('records', 0);
    const bar = document.createElement('div'); bar.className = 'progress';
    const fill = document.createElement('div'); fill.style.width = Math.round(p.Progress * 100) + '%';
    bar.appendChild(fill);
    div.append(b, v, range, bar);
    return div;
  }));
}

function renderTable(rows) {
  const names = Object.fromEntries(state.devices.map((d) => [d.Id.toUpperCase(), d.Name || d.Id]));
  const body = $('rows');
  body.replaceChildren(...rows.slice(0, state.shown).map((x) => {
    const tr = document.createElement('tr');
    const [, key, color] = status(x.RawValue);
    const cells = [new Date(x.time).toLocaleString(lang), names[x.DeviceId.toUpperCase()] || x.DeviceId,
      temp(x.RawValue, 2), temp(x.EstimatedValue, 2), null, x.Notes || ''];
    cells.forEach((c, i) => {
      const td = document.createElement('td');
      if (i === 2 || i === 3) td.className = 'num';
      if (i === 4) {
        const dot = document.createElement('span'); dot.className = 'dot'; dot.style.background = color;
        td.append(dot, t(key));
      } else td.textContent = c;
      if (i === 1 && x.Simulated) {
        const badge = document.createElement('span'); badge.className = 'sim'; badge.textContent = t('simulated');
        td.append(' ', badge);
      }
      tr.appendChild(td);
    });
    const td = document.createElement('td');
    const del = document.createElement('button');
    del.className = 'del'; del.type = 'button'; del.title = t('deleteTitle'); del.textContent = '×';
    del.addEventListener('click', async () => {
      if (!confirm(t('confirmDelete'))) return;
      await api('DELETE', 'core/Temperatures/' + encodeURIComponent(x.Id));
      state.temps = state.temps.filter((y) => y.Id !== x.Id);
      await render();
    });
    td.appendChild(del);
    tr.appendChild(td);
    return tr;
  }));
  $('moreBtn').hidden = rows.length <= state.shown;
}

function exportCsv() {
  const lines = ['date_utc;implant;sensor_c;estimated_c;timezone;notes;simulated'];
  filtered().slice().reverse().forEach((x) => lines.push(
    [new Date(x.time).toISOString(), x.DeviceId, x.RawValue, x.EstimatedValue, x.TimeZoneId || '', (x.Notes || '').replace(/[;\n]/g, ' '), !!x.Simulated].join(';')));
  const a = document.createElement('a');
  a.href = URL.createObjectURL(new Blob([lines.join('\n') + '\n'], { type: 'text/csv' }));
  a.download = `libreuno-${new Date().toISOString().slice(0, 10)}.csv`;
  a.click();
  URL.revokeObjectURL(a.href);
}

// ---------------------------------------------------------------- views
function showLogin() {
  $('loginView').hidden = false; $('dashView').hidden = true; $('topActions').hidden = true;
}

async function showDash() {
  $('loginView').hidden = true; $('dashView').hidden = false; $('topActions').hidden = false;
  $('userEmail').textContent = localStorage.getItem('email') || '';
  await load();
}

async function signIn(email, password) {
  const r = await request('POST', 'core/Authentication/Login', { Email: email, Password: password });
  if (r.status !== 200) throw new Error(r.status === 401 ? t('badLogin') : t('serverError') + r.status);
  session.set(r.data);
  await showDash();
}

function init() {
  applyI18n();
  $('langBtn').addEventListener('click', () => {
    lang = lang === 'en' ? 'fr' : 'en'; localStorage.setItem('lang', lang); applyI18n(); fillDevices(); render();
  });
  $('logoutBtn').addEventListener('click', () => { session.clear(); showLogin(); });
  $('loginForm').addEventListener('submit', async (ev) => {
    ev.preventDefault();
    const f = ev.target, btn = f.querySelector('.primary');
    $('loginError').hidden = true; btn.disabled = true;
    try { await signIn(f.email.value.trim(), f.password.value); }
    catch (e) { $('loginError').textContent = e.message; $('loginError').hidden = false; }
    finally { btn.disabled = false; }
  });
  $('registerBtn').addEventListener('click', async () => {
    const f = $('loginForm');
    if (!f.reportValidity()) return;
    const r = await request('POST', 'core/Authentication/Register',
      { Email: f.email.value.trim(), Password: f.password.value, ConfirmPassword: f.password.value });
    const msg = $('loginError');
    msg.hidden = false;
    if (r.status !== 200) { msg.textContent = t('regFailed') + (r.data?.message || r.status); return; }
    msg.textContent = t('registered');
    try { await signIn(f.email.value.trim(), f.password.value); msg.hidden = true; } catch (e) { msg.textContent = e.message; }
  });
  $('deviceSel').addEventListener('change', (ev) => { state.device = ev.target.value; state.shown = 50; render(); });
  $('rangeChips').addEventListener('click', (ev) => {
    if (ev.target.dataset.range === undefined) return;
    state.range = +ev.target.dataset.range; state.shown = 50; render();
  });
  $('unitChips').addEventListener('click', (ev) => {
    if (!ev.target.dataset.unit) return;
    unit = ev.target.dataset.unit; localStorage.setItem('unit', unit); applyI18n(); render();
  });
  $('refreshBtn').addEventListener('click', () => load());
  $('exportBtn').addEventListener('click', exportCsv);
  $('moreBtn').addEventListener('click', () => { state.shown += 200; renderTable(filtered()); });
  $('deviceForm').addEventListener('submit', async (ev) => {
    ev.preventDefault();
    const f = ev.target;
    const d = await api('PUT', 'core/Devices/' + encodeURIComponent(state.device),
      { Name: f.name.value.trim(), Location: +f.location.value });
    state.devices = state.devices.map((x) => (x.Id === d.Id ? d : x));
    fillDevices();
    $('deviceInfo').textContent = t('saved');
  });
  let resize;
  window.addEventListener('resize', () => { clearTimeout(resize); resize = setTimeout(() => renderChart(filtered().slice().reverse()), 150); });

  // Live view: readings uploaded by the app appear without reloading the page. Polls while the
  // dashboard is visible; skipped while the implant form is being edited.
  const poll = () => {
    if (document.hidden || $('dashView').hidden || $('deviceForm').contains(document.activeElement)) return;
    load(true).catch(() => {});
  };
  setInterval(poll, 15000);
  document.addEventListener('visibilitychange', poll);

  if (session.access) showDash().catch(() => showLogin()); else showLogin();
}

init();
