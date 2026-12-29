// TaskRelay dashboard: a thin client over the same REST API that Swagger documents.
// No framework and no build step. Every value from the server is written with textContent
// (never innerHTML), so a job name like "<script>" is shown as text and cannot run (no XSS).
'use strict';

const KEY_STORAGE = 'taskrelay.apiKey';
const REFRESH_MS = 3000;
const JOBS_PAGE_SIZE = 8;
const RUNS_PAGE_SIZE = 25;
const STATUSES = ['SCHEDULED', 'RUNNING', 'SUCCESS', 'DEAD'];

const state = {
  key: localStorage.getItem(KEY_STORAGE),
  jobsPage: 0,
  runStatus: '',        // '' = all statuses
  jobFilter: null,      // {id, name} when showing one job's runs
  jobNames: new Map(),  // job id -> name, for the runs table
  lastRefresh: null,
  timer: null,
  busy: false,
};

const $ = (id) => document.getElementById(id);

/** Small DOM helper: el('td', {class: 'num'}, 'text', childNode, ...). */
function el(tag, attrs = {}, ...children) {
  const node = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (v == null || v === false) continue;
    if (k.startsWith('on')) node.addEventListener(k.slice(2), v);
    else if (k === 'class') node.className = v;
    else node.setAttribute(k, v === true ? '' : v);
  }
  for (const c of children) {
    if (c == null || c === false) continue;
    node.append(c instanceof Node ? c : document.createTextNode(String(c)));
  }
  return node;
}

// ---------- API ----------

class ApiError extends Error {
  constructor(status, body) {
    super(body?.message || `HTTP ${status}`);
    this.status = status;
    this.body = body;
  }
}

async function api(path, { method = 'GET', body } = {}) {
  const headers = { 'X-API-Key': state.key, Accept: 'application/json' };
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  const res = await fetch(path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  const data = res.status === 204 ? null : await res.json().catch(() => null);
  if (res.status === 401) {
    forgetKey('That API key was rejected (401). Check it and try again.');
    throw new ApiError(401, data);
  }
  if (!res.ok) throw new ApiError(res.status, data);
  return data;
}

// ---------- formatting ----------

function relTime(iso) {
  if (!iso) return '–';
  const s = Math.round((Date.now() - new Date(iso).getTime()) / 1000);
  const abs = Math.abs(s);
  const unit = abs < 60 ? [abs, 's'] : abs < 3600 ? [Math.round(abs / 60), 'm'] : abs < 86400
    ? [Math.round(abs / 3600), 'h'] : [Math.round(abs / 86400), 'd'];
  return s >= 0 ? `${unit[0]}${unit[1]} ago` : `in ${unit[0]}${unit[1]}`;
}

function timeCell(iso) {
  return el('td', { title: iso ? new Date(iso).toLocaleString() : '' }, relTime(iso));
}

function pill(text, cls) {
  return el('span', { class: `pill ${cls || text}` }, text);
}

function emptyRow(cols, text) {
  return el('tr', { class: 'empty' }, el('td', { colspan: cols }, text));
}

function toast(message, bad = false) {
  const t = $('toast');
  t.textContent = message;
  t.className = bad ? 'toast bad' : 'toast';
  t.hidden = false;
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => { t.hidden = true; }, 3500);
}

// ---------- rendering ----------

function renderStats(stats) {
  const j = stats.jobs;
  $('s-jobs').textContent = j.total;
  $('s-jobs-sub').textContent = `${j.active} active · ${j.paused} paused · ${j.cron} cron`;
  const total = STATUSES.reduce((sum, s) => sum + (stats.runsByStatus[s] || 0), 0);
  const bar = $('statusbar');
  bar.replaceChildren();
  for (const s of STATUSES) {
    const n = stats.runsByStatus[s] || 0;
    $(`s-${s}`).textContent = n.toLocaleString();
    if (n > 0) {
      bar.append(el('span', {
        style: `width:${(100 * n / total).toFixed(2)}%;background:var(--${s.toLowerCase()})`,
        title: `${s}: ${n}`,
      }));
    }
  }

  const body = $('workers-body');
  body.replaceChildren();
  if (stats.workers.length === 0) {
    body.append(emptyRow(5, 'No worker has claimed a run yet.'));
  }
  for (const w of stats.workers) {
    const live = w.lastActivity && Date.now() - new Date(w.lastActivity).getTime() < 60_000;
    body.append(el('tr', {},
      el('td', {}, el('span', { class: live ? 'dot live' : 'dot', title: live ? 'active in the last minute' : 'idle' }),
        el('code', {}, w.workerId)),
      el('td', { class: 'num' }, w.succeeded.toLocaleString()),
      el('td', { class: 'num' }, w.running),
      el('td', { class: 'num' }, w.dead),
      timeCell(w.lastActivity)));
  }
}

function scheduleText(job) {
  if (job.scheduleType === 'CRON') return [el('code', {}, job.cronExpression), el('div', { class: 'meta' }, job.timeZone)];
  return [el('span', {}, 'once'), el('div', { class: 'meta', title: new Date(job.runAt).toLocaleString() }, relTime(job.runAt))];
}

function renderJobs(page) {
  const body = $('jobs-body');
  body.replaceChildren();
  if (page.content.length === 0) body.append(emptyRow(5, 'No jobs yet. Create one with “+ New job”.'));
  for (const job of page.content) {
    state.jobNames.set(job.id, job.name);
    const actions = el('td', { class: 'actions' },
      el('button', { class: 'btn ghost small', onclick: () => showJobRuns(job) }, 'Runs'));
    if (job.scheduleType === 'CRON') {
      actions.append(job.paused
        ? el('button', { class: 'btn ghost small', onclick: () => jobAction(job, 'resume') }, 'Resume')
        : el('button', { class: 'btn ghost small', onclick: () => jobAction(job, 'pause') }, 'Pause'));
    }
    body.append(el('tr', {},
      el('td', {}, el('div', { class: 'name' }, job.name), el('div', { class: 'meta' }, `#${job.id} · ${job.type}`)),
      el('td', {}, ...scheduleText(job)),
      job.scheduleType === 'CRON' && !job.paused ? timeCell(job.nextFireAt) : el('td', { class: 'muted' }, '–'),
      el('td', {}, job.paused ? pill('paused', 'paused') : pill('active', 'active')),
      actions));
  }
  $('jobs-page').textContent = page.totalPages > 0
    ? `page ${page.page + 1} of ${page.totalPages} · ${page.totalElements} jobs` : '';
  $('jobs-prev').disabled = page.page <= 0;
  $('jobs-next').disabled = page.page + 1 >= page.totalPages;
}

function renderRuns(runs) {
  const body = $('runs-body');
  body.replaceChildren();
  if (runs.length === 0) body.append(emptyRow(9, 'No runs match this filter.'));
  for (const r of runs) {
    const name = state.jobNames.get(r.jobId);
    const statusCell = el('td', {}, pill(r.status));
    if (r.lastError) statusCell.append(el('span', { class: 'err-text', title: r.lastError }, r.lastError));
    body.append(el('tr', {},
      el('td', {}, el('code', {}, `#${r.id}`)),
      el('td', {}, name ? el('span', {}, name) : null, el('div', { class: 'meta' }, `job #${r.jobId}`)),
      statusCell,
      el('td', { class: 'num' }, r.attempt),
      el('td', {}, r.workerId ? el('code', {}, r.workerId) : el('span', { class: 'muted' }, '–')),
      el('td', { class: 'num', title: 'fencing token: increases on every claim' }, r.claimNumber),
      timeCell(r.scheduledTime),
      timeCell(r.updatedAt),
      el('td', { class: 'actions' }, r.status === 'DEAD'
        ? el('button', { class: 'btn small danger', onclick: () => retryRun(r) }, 'Retry') : null)));
  }
}

// ---------- data loading ----------

async function loadRuns() {
  if (state.jobFilter) {
    // One job's runs come newest scheduled first; the status tab filters them here.
    const page = await api(`/api/jobs/${state.jobFilter.id}/runs?size=100`);
    return page.content.filter((r) => !state.runStatus || r.status === state.runStatus).slice(0, RUNS_PAGE_SIZE);
  }
  const q = new URLSearchParams({ size: RUNS_PAGE_SIZE });
  if (state.runStatus) q.set('status', state.runStatus);
  return (await api(`/api/runs?${q}`)).content;
}

/** Look up names for jobs that are in the runs table but not on the current jobs page. */
async function fillJobNames(runs) {
  const missing = [...new Set(runs.map((r) => r.jobId))].filter((id) => !state.jobNames.has(id)).slice(0, 10);
  await Promise.all(missing.map((id) => api(`/api/jobs/${id}`)
    .then((j) => state.jobNames.set(j.id, j.name))
    .catch(() => state.jobNames.set(id, null))));
}

/**
 * Rebuild a table only when its data changed (or every 30 s, so "x s ago" texts stay fresh).
 * Rebuilding rows every 3 s would replace a button while the user is clicking it.
 */
const rendered = new Map();
function renderIfChanged(name, data, render) {
  const signature = JSON.stringify(data, (k, v) => (k === 'generatedAt' ? undefined : v));
  const prev = rendered.get(name);
  if (prev && prev.signature === signature && Date.now() - prev.at < 30_000) return;
  rendered.set(name, { signature, at: Date.now() });
  render(data);
}

async function refresh() {
  if (!state.key || state.busy) return;
  state.busy = true;
  try {
    const [stats, jobs, runs] = await Promise.all([
      api('/api/stats'),
      api(`/api/jobs?page=${state.jobsPage}&size=${JOBS_PAGE_SIZE}`),
      loadRuns(),
    ]);
    showApp();
    await fillJobNames(runs);
    renderIfChanged('stats', stats, renderStats);
    renderIfChanged('jobs', jobs, renderJobs);
    renderIfChanged('runs', runs, renderRuns);
    state.lastRefresh = Date.now();
    $('updated').textContent = 'updated just now';
  } catch (e) {
    if (e.status !== 401) {
      $('updated').textContent = `refresh failed: ${e.message}`;
      if (!(e instanceof ApiError)) checkHealth(); // network error: the server may be waking up
    }
  } finally {
    state.busy = false;
  }
}

async function checkHealth() {
  const h = $('health');
  try {
    const res = await fetch('/actuator/health');
    const up = res.ok && (await res.json()).status === 'UP';
    h.textContent = up ? '● server UP' : '● server DOWN';
    h.className = up ? 'health up' : 'health down';
  } catch {
    h.textContent = '● unreachable';
    h.className = 'health down';
  }
}

function startTimer() {
  clearInterval(state.timer);
  state.timer = setInterval(() => {
    if ($('auto').checked && !document.hidden) refresh();
    else if (state.lastRefresh) $('updated').textContent = `updated ${relTime(new Date(state.lastRefresh).toISOString())}`;
  }, REFRESH_MS);
}

// ---------- actions ----------

async function jobAction(job, action) {
  try {
    await api(`/api/jobs/${job.id}/${action}`, { method: 'POST' });
    toast(`Job “${job.name}” ${action === 'pause' ? 'paused' : 'resumed'}.`);
    refresh();
  } catch (e) {
    if (e.status !== 401) toast(e.message, true);
  }
}

async function retryRun(run) {
  try {
    await api(`/api/runs/${run.id}/retry`, { method: 'POST' });
    toast(`Run #${run.id} scheduled again.`);
    refresh();
  } catch (e) {
    if (e.status !== 401) toast(e.message, true);
  }
}

function showJobRuns(job) {
  state.jobFilter = { id: job.id, name: job.name };
  const chip = $('job-filter');
  chip.textContent = `job: ${job.name} ✕`;
  chip.title = 'Show runs of all jobs';
  chip.hidden = false;
  $('runs-title').textContent = 'Runs of one job';
  refresh();
}

function clearJobFilter() {
  state.jobFilter = null;
  $('job-filter').hidden = true;
  $('runs-title').textContent = 'Live runs';
  refresh();
}

// ---------- API key gate ----------

function showGate(message) {
  $('app').hidden = true;
  $('logout').hidden = true;
  $('gate').hidden = false;
  $('key-error').hidden = !message;
  $('key-error').textContent = message || '';
  $('key-input').focus();
}

function showApp() {
  $('gate').hidden = true;
  $('app').hidden = false;
  $('logout').hidden = false;
}

function forgetKey(message) {
  state.key = null;
  localStorage.removeItem(KEY_STORAGE);
  showGate(message);
}

// ---------- create-job dialog ----------

function selectedSchedule() {
  return document.querySelector('input[name=sched]:checked').value;
}

function syncFormVisibility() {
  const http = $('f-type').value === 'HTTP_CALL';
  $('log-fields').hidden = http;
  $('http-fields').hidden = !http;
  const s = selectedSchedule();
  $('at-fields').hidden = s !== 'AT';
  $('cron-fields').hidden = s !== 'CRON';
}

function buildJobRequest() {
  const type = $('f-type').value;
  const req = {
    name: $('f-name').value.trim(),
    type,
    payload: type === 'HTTP_CALL'
      ? { method: $('f-method').value, url: $('f-url').value.trim() }
      : { message: $('f-message').value.trim() || 'hello from the dashboard' },
    maxAttempts: Number($('f-attempts').value) || 3,
  };
  const s = selectedSchedule();
  if (s === 'CRON') {
    req.scheduleType = 'CRON';
    req.cronExpression = $('f-cron').value.trim();
    req.timeZone = $('f-tz').value.trim();
  } else {
    req.scheduleType = 'ONE_TIME';
    // datetime-local has no zone: new Date() reads it as this browser's local time, toISOString() sends UTC.
    req.runAt = s === 'AT' && $('f-at').value ? new Date($('f-at').value).toISOString() : new Date().toISOString();
  }
  return req;
}

function showFormErrors(messages) {
  const list = $('form-errors');
  list.replaceChildren(...messages.map((m) => el('li', {}, m)));
  list.hidden = messages.length === 0;
}

async function submitJob(event) {
  event.preventDefault();
  const req = buildJobRequest();
  if (!req.name) return showFormErrors(['Name is required.']);
  try {
    const job = await api('/api/jobs', { method: 'POST', body: req });
    $('job-dialog').close();
    toast(`Created job #${job.id} “${job.name}”.`);
    state.jobsPage = 0;
    refresh();
  } catch (e) {
    if (e.status === 401) { $('job-dialog').close(); return; }
    const fields = e.body?.fieldErrors || [];
    showFormErrors(fields.length ? fields.map((f) => `${f.field}: ${f.message}`) : [e.message]);
  }
}

function openJobDialog() {
  $('job-form').reset();
  $('f-tz').value = Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';
  showFormErrors([]);
  syncFormVisibility();
  $('job-dialog').showModal();
  $('f-name').focus();
}

function fillTimeZones() {
  const zones = typeof Intl.supportedValuesOf === 'function' ? Intl.supportedValuesOf('timeZone') : ['UTC'];
  $('tz-list').replaceChildren(...zones.map((z) => el('option', { value: z })));
}

// ---------- wiring ----------

function init() {
  $('key-form').addEventListener('submit', (e) => {
    e.preventDefault();
    state.key = $('key-input').value.trim();
    localStorage.setItem(KEY_STORAGE, state.key);
    $('key-input').value = '';
    refresh();
  });
  $('logout').addEventListener('click', () => forgetKey());
  $('jobs-prev').addEventListener('click', () => { state.jobsPage -= 1; refresh(); });
  $('jobs-next').addEventListener('click', () => { state.jobsPage += 1; refresh(); });
  $('job-filter').addEventListener('click', clearJobFilter);
  $('run-tabs').addEventListener('click', (e) => {
    const tab = e.target.closest('.tab');
    if (!tab) return;
    document.querySelectorAll('#run-tabs .tab').forEach((t) => t.classList.toggle('active', t === tab));
    state.runStatus = tab.dataset.status;
    refresh();
  });
  $('new-job').addEventListener('click', openJobDialog);
  $('job-cancel').addEventListener('click', () => $('job-dialog').close());
  $('job-form').addEventListener('submit', submitJob);
  $('f-type').addEventListener('change', syncFormVisibility);
  document.querySelectorAll('input[name=sched]').forEach((r) => r.addEventListener('change', syncFormVisibility));
  document.querySelectorAll('[data-cron]').forEach((b) => b.addEventListener('click', () => { $('f-cron').value = b.dataset.cron; }));
  $('auto').addEventListener('change', () => { if ($('auto').checked) refresh(); });
  document.addEventListener('visibilitychange', () => { if (!document.hidden) refresh(); });

  fillTimeZones();
  checkHealth();
  setInterval(checkHealth, 30_000);
  startTimer();
  if (state.key) refresh(); else showGate();
}

init();
