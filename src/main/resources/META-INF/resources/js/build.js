// The tab "Build": uploads the files and follows the job.

import { MAINTENANCE, showMaintenanceMode } from './mode.js';
import { isLoggedIn, SESSION_ENDED } from './session.js';

const $ = id => document.getElementById(id);

const POLL_INTERVAL = 700;
const LIST_INTERVAL = 3000;
const BUNDLE_FILE = 'bundle.zip';
const CHECKSUM_FILE = 'setup.msi.sha256.txt';
const GOALS = {
  INSTALLER: { url: '/api/jobs', label: 'Installer' },
  BUNDLE: { url: '/api/bundles', label: 'Bundle' },
};
const LABELS = {
  QUEUED: 'Waiting…', RUNNING: 'Building…', CANCELLING: 'Cancelling…',
  SUCCEEDED: 'Succeeded', FAILED: 'Failed', CANCELLED: 'Cancelled',
};
const BADGES = {
  QUEUED: 'secondary', RUNNING: 'info', CANCELLING: 'secondary',
  SUCCEEDED: 'success', FAILED: 'danger', CANCELLED: 'secondary',
};

/** The job that is shown. The others continue on the server. */
let current = null;
/** Increased each time a job is shown, to end the loop for the one before. */
let view = 0;
/** Whether the state of the job that is shown is final. */
let ended = false;

/** The jobs of the user, the newest one first. The server stores them, so they are the same on every computer. */
let jobs = [];
let listTimer = null;
/** Increased with each request for the list, to ignore the answers to those before. */
let listRequest = 0;

export const isActive = status => ['QUEUED', 'RUNNING', 'CANCELLING'].includes(status);

function label(job) {
  // The same on every computer: 29 Dec 2026, 17:42:05. The language of the browser could result in AM and PM.
  const time = new Date(job.created).toLocaleString('en-GB', { dateStyle: 'medium', timeStyle: 'medium' });
  // Jobs from older versions have no goal, and those that never started have no name.
  return [time, GOALS[job.goal]?.label, job.name || `Job ${job.id.slice(0, 8)}`, LABELS[job.status]].filter(text => text)
    .join(' – ');
}

function renderJobs() {
  const select = $('job-select');
  $('job-row').hidden = !jobs.some(job => job.id !== current); // there has to be a way back to each other job
  if (jobs.length !== select.length || jobs.some((job, i) => job.id !== select.options[i].value)) {
    select.replaceChildren(...jobs.map(job => new Option('', job.id)));
  }
  // The list may be open, so the entries must not be replaced if only a status is different.
  jobs.forEach((job, i) => { select.options[i].textContent = label(job); });
  select.selectedIndex = jobs.findIndex(job => job.id === current);
  if (current === null && $('build-badge').hidden) {
    $('build-status').textContent = jobs.length > 0 ? 'Select a job to see its output' : 'Your build history is empty';
  }
}

/**
 * Gets the list from the server, also with the jobs that the user has started on another computer. That is repeated as long
 * as some of them have not ended and the tab is visible, but not longer, because the session would never end then.
 *
 * @returns the jobs
 */
export async function loadJobs() {
  const own = ++listRequest;
  clearTimeout(listTimer);
  try {
    const response = await fetch('/api/jobs');
    if (isLoggedIn(response) && response.ok) {
      const list = await response.json();
      if (own === listRequest) {
        const isShown = job => job.id === current;
        if (jobs.some(isShown) && !list.some(isShown)) {
          showNothing(); // the user has emptied the history, maybe on another computer
        }
        jobs = list;
        renderJobs();
      }
    }
  } catch {
    // The list stays as it is until the next request.
  }
  if (own === listRequest && jobs.some(job => isActive(job.status)) && !$('view-build').hidden) {
    listTimer = setTimeout(loadJobs, LIST_INTERVAL);
  }
  return jobs;
}

window.addEventListener('focus', () => {
  if (!$('view-build').hidden) {
    loadJobs();
  }
});

$('job-select').addEventListener('change', event => {
  showJob(event.target.value);
  loadJobs();
});

function showStatus(status, text = LABELS[status]) {
  $('build-status').textContent = text;
  $('build-status').className = `status-${status}`;
  $('build-badge').textContent = LABELS[status];
  $('build-badge').className = `badge text-bg-${BADGES[status]}`;
  $('build-badge').hidden = false;
}

function appendLines(lines) {
  const view = $('console');
  const atEnd = view.scrollHeight - view.scrollTop - view.clientHeight < 30;
  view.append(...lines.map(line => {
    const element = document.createElement('div');
    element.className = `line-${line.stream.toLowerCase()}`;
    element.textContent = line.text;
    return element;
  }));
  if (atEnd) {
    view.scrollTop = view.scrollHeight;
  }
}

function showArtifacts(id, artifacts) {
  $('artifacts').hidden = artifacts.length === 0;
  $('artifacts').replaceChildren(...artifacts.map(artifact => {
    const link = document.createElement('a');
    link.href = `/api/jobs/${id}/files/${artifact.file}`;
    link.download = ''; // stays on the page, even if the server answers with an error
    link.className = ['setup.msi', 'installer.zip', BUNDLE_FILE].includes(artifact.file)
      ? 'btn btn-primary btn-sm' : 'btn btn-outline-secondary btn-sm';
    if (artifact.file === CHECKSUM_FILE) {
      link.textContent = 'SHA256';
      link.title = `Download ${artifact.downloadName}`;
    } else {
      link.textContent = `Download ${artifact.downloadName} (${Math.ceil(artifact.size / 1024).toLocaleString('en')} KB)`;
    }
    const item = document.createElement('li');
    item.className = 'list-inline-item mb-1';
    item.append(link);
    return item;
  }));
}

/** @param status of the job, or null if there is none */
function showActions(status) {
  $('job-cancel').hidden = !isActive(status);
  $('job-cancel').disabled = status === 'CANCELLING';
  $('job-restart').hidden = status !== 'CANCELLED';
  $('job-restart').disabled = false;
}

/** Sends a request for the job that is shown. Returns false if the server did not get it, or rejects every job. */
async function send(action) {
  try {
    const response = await fetch(`/api/jobs/${current}/${action}`, { method: 'POST' });
    if (response.status === MAINTENANCE) {
      showMaintenanceMode(true);
      return false;
    }
    return isLoggedIn(response);
  } catch {
    return false;
  }
}

// The status shows what happens then. The job may finish before it is cancelled.
$('job-cancel').addEventListener('click', async () => {
  $('job-cancel').disabled = true;
  if (!await send('cancel')) {
    $('job-cancel').disabled = false;
  }
});

$('job-restart').addEventListener('click', async () => {
  const id = current;
  $('job-restart').disabled = true;
  if (!await send('restart')) {
    $('job-restart').disabled = false;
  } else if (current === id) {
    showJob(id, true);
  }
});

function reset() {
  showActions(null);
  $('console').replaceChildren();
  $('artifacts').hidden = true;
}

function showNothing() {
  current = null;
  view++; // ends the loop for the job that was shown
  reset();
  $('build-badge').hidden = true;
  $('build-status').className = 'text-body-secondary';
  history.replaceState(null, '', location.pathname);
}

const pause = () => new Promise(resolve => setTimeout(resolve, POLL_INTERVAL));

/** Sends the files and returns the id of the new job. */
function upload(url, form, onProgress, signal) {
  return new Promise((resolve, reject) => {
    const request = new XMLHttpRequest(); // fetch cannot report the progress of an upload
    request.open('POST', url);
    request.responseType = 'json';
    request.upload.addEventListener('progress', event => {
      if (event.lengthComputable) {
        onProgress(event.loaded / event.total);
      }
    });
    request.addEventListener('load', () => request.status === 200 ? resolve(request.response.id)
      : reject(new Error(!isLoggedIn(request) ? SESSION_ENDED
        : request.status === MAINTENANCE ? 'The application is in maintenance mode and does not accept new jobs'
        : request.status === 413 ? 'The files are too large for the server'
        : request.status === 507 ? 'The server does not have enough disk space'
        : request.status === 500 ? 'The server could not store the files, its disk may be full'
          : `The server answered with status ${request.status}`)));
    request.addEventListener('error', () => reject(new Error('The connection to the server failed')));
    request.addEventListener('abort', () => reject(new Error('The upload was cancelled')));
    signal.addEventListener('abort', () => request.abort());
    request.send(form);
  });
}

/** Uploads everything and returns when the job was created; the build itself continues in the background. */
export async function startJob(goal, form) {
  current = null;
  view++;
  reset();
  renderJobs();
  showStatus('RUNNING', 'Uploading…');
  const showProgress = progress => {
    const percent = Math.floor(100 * progress);
    const bar = $('upload-progress').firstElementChild;
    bar.style.width = `${percent}%`;
    bar.textContent = `${percent} %`;
    $('upload-progress').setAttribute('aria-valuenow', percent);
  };
  const controller = new AbortController();
  $('upload-cancel').onclick = () => controller.abort();
  showProgress(0);
  $('upload-row').hidden = false;
  try {
    const id = await upload(GOALS[goal].url, form, showProgress, controller.signal);
    showJob(id, goal === 'BUNDLE');
  } catch (e) {
    showStatus('FAILED', e.message);
    throw e;
  } finally {
    $('upload-row').hidden = true;
  }
}

/**
 * Follows a job until it is finished.
 *
 * @param save starts the download of the bundle as soon as it is complete
 */
export async function showJob(id, save = false) {
  const own = ++view;
  ended = false;
  current = id;
  renderJobs();
  if (!jobs.some(job => job.id === id)) {
    loadJobs(); // it is a new one, or that of another user
  }
  history.replaceState(null, '', `#job=${id}`);
  reset();
  let next = 0;
  while (view === own) {
    try {
      const response = await fetch(`/api/jobs/${id}?from=${next}`);
      if (view !== own) {
        return;
      }
      if (!isLoggedIn(response)) {
        showStatus('RUNNING', 'The progress is shown again after the login');
        await pause();
        continue;
      }
      if (response.status === 404) {
        showStatus('FAILED', 'This job does not exist any more');
        $('build-status').className = 'text-body-secondary';
        $('build-badge').hidden = true;
        ended = true;
        return;
      }
      const state = await response.json();
      next = state.next;
      appendLines(state.lines);
      showStatus(state.status, state.filesDeleted
        ? `${LABELS[state.status]}. The files of this job were deleted, only its log is left` : undefined);
      showActions(state.filesDeleted ? null : state.status);
      const listed = jobs.find(job => job.id === id);
      if (listed && listed.status !== state.status) {
        listed.status = state.status;
        renderJobs();
      }
      showArtifacts(id, state.finished ? state.artifacts : []);
      if (state.finished) {
        ended = true;
        if (save && state.artifacts.some(artifact => artifact.file === BUNDLE_FILE)) {
          const href = `/api/jobs/${id}/files/${BUNDLE_FILE}`;
          Object.assign(document.createElement('a'), { href, download: '' }).click();
        }
        return;
      }
    } catch {
      showStatus('RUNNING', 'The connection to the server is interrupted, trying again…');
    }
    await pause();
  }
}

loadJobs();

/** Has to be called after jobs were deleted on the server. One that is waiting or running still exists. */
export function refreshJob() {
  if (current !== null && ended) {
    showJob(current);
  }
}
