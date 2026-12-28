// The tab "Maintenance": the disk space, and actions for the jobs of all users.

import { refreshJob } from './build.js';
import { formatSize } from './format.js';
import { showMaintenanceMode } from './mode.js';
import { isLoggedIn, SESSION_ENDED } from './session.js';

const $ = id => document.getElementById(id);

const INTERVAL = 3000;
let timer = null;
let used = 0;

function show(state) {
  used = state.used;
  $('work-directory').textContent = state.directory;
  $('free-space').textContent = formatSize(state.free);
  $('reserve').textContent = `(new jobs have to leave ${formatSize(state.reserve)})`;
  $('used-space').textContent = formatSize(state.used);
  $('deletable').textContent = state.used > 0 ? `(${formatSize(state.deletable)} can be deleted)` : '';
  $('running-jobs').textContent = state.running;
  $('waiting-jobs').textContent = state.waiting;
  $('delete-files').disabled = state.deletable === 0;
  $('stop-jobs').disabled = state.running + state.waiting === 0;
  $('mode-status').textContent = !state.maintenanceMode ? 'Off'
    : state.running + state.waiting > 0 ? 'On, some jobs are not finished yet' : 'On, the application can be restarted';
  $('start-mode').disabled = state.maintenanceMode;
  showMaintenanceMode(state.maintenanceMode);
}

/**
 * Sends a request and shows the state after it. That is repeated as long as there are jobs and the tab is visible, but
 * not longer, because the session would never end then.
 */
async function load(method = 'GET', action = '') {
  clearTimeout(timer);
  let state = null;
  try {
    const response = await fetch(`/api/maintenance${action}`, { method });
    if (!isLoggedIn(response)) {
      throw new Error(SESSION_ENDED);
    }
    if (!response.ok) {
      throw new Error(response.status === 403 ? 'You are not allowed to use this'
        : `The server answered with status ${response.status}`);
    }
    state = await response.json();
    show(state);
    message('');
  } catch (e) {
    message(e instanceof TypeError ? 'The connection to the server failed' : e.message, true);
  }
  clearTimeout(timer);
  if (state !== null && state.running + state.waiting > 0 && !$('view-maintenance').hidden) {
    timer = setTimeout(load, INTERVAL);
  }
  return state;
}

function message(text, error = false) {
  $('maintenance-message').textContent = text;
  $('maintenance-message').className = error ? 'text-danger-emphasis' : 'text-body-secondary';
}

/** Has to be called when the tab is selected. */
export function showMaintenance() {
  load();
}

$('maintenance-refresh').addEventListener('click', () => load());

$('delete-files').addEventListener('click', async () => {
  if (!confirm('Delete the results and uploaded files of all jobs that have ended, also those of other users?\n\n'
    + 'Installers and bundles that were not downloaded yet are lost. Only the logs are kept.')) {
    return;
  }
  $('delete-files').disabled = true;
  const before = used;
  const state = await load('POST', '/delete-files');
  if (state !== null) {
    message(`Deleted ${formatSize(Math.max(before - state.used, 0))}`);
    refreshJob();
  }
});

$('start-mode').addEventListener('click', () => {
  if (confirm('Start the maintenance mode?\n\nNobody can start new jobs then. This cannot be undone here: only a restart '
    + 'of the application ends the maintenance mode.')) {
    $('start-mode').disabled = true;
    load('POST', '/start-mode');
  }
});

$('stop-jobs').addEventListener('click', () => {
  $('stop-jobs').disabled = true;
  load('POST', '/stop-jobs');
});
