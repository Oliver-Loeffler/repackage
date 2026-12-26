// The tab "Build": uploads the files and follows the job.

const $ = id => document.getElementById(id);

const POLL_INTERVAL = 700;
const LABELS = { QUEUED: 'Waiting…', RUNNING: 'Building…', SUCCEEDED: 'Succeeded', FAILED: 'Failed' };

/** Only the job that was started last is shown. */
let current = null;

function showStatus(status, text = LABELS[status]) {
  $('build-status').textContent = text;
  $('build-status').className = `hint status-${status}`;
  $('build-badge').className = `badge ${status}`;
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
    link.className = artifact.file.endsWith('.msi') ? 'installer' : '';
    link.textContent = `Download ${artifact.downloadName} (${Math.ceil(artifact.size / 1024).toLocaleString('en')} KB)`;
    const item = document.createElement('li');
    item.append(link);
    return item;
  }));
}

function reset() {
  $('console').replaceChildren();
  $('artifacts').hidden = true;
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
      : reject(new Error(request.status === 413 ? 'The files are too large for the server'
        : request.status === 500 ? 'The server could not store the files, its disk may be full'
          : `The server answered with status ${request.status}`)));
    request.addEventListener('error', () => reject(new Error('The connection to the server failed')));
    request.addEventListener('abort', () => reject(new Error('The upload was cancelled')));
    signal?.addEventListener('abort', () => request.abort());
    request.send(form);
  });
}

const percent = progress => `${Math.floor(100 * progress)} %`;

/** Uploads everything and returns when the job was created; the build itself continues in the background. */
export async function startBuild(form) {
  current = null;
  reset();
  showStatus('RUNNING', 'Uploading…');
  const showProgress = progress => {
    $('upload-progress').value = progress;
    $('upload-percent').textContent = percent(progress);
  };
  const controller = new AbortController();
  $('upload-cancel').onclick = () => controller.abort();
  showProgress(0);
  $('upload-row').hidden = false;
  try {
    const id = await upload('/api/jobs', form, showProgress, controller.signal);
    history.replaceState(null, '', `#job=${id}`);
    showJob(id);
  } catch (e) {
    showStatus('FAILED', e.message);
    throw e;
  } finally {
    $('upload-row').hidden = true;
  }
}

/** Lets the server create the bundle and downloads it. */
export async function downloadBundle(form, report) {
  report('Uploading…');
  const id = await upload('/api/bundles', form, progress => report(`Uploading… ${percent(progress)}`));
  report('Creating the bundle…');
  let state;
  do {
    await pause();
    const response = await fetch(`/api/jobs/${id}`);
    if (!response.ok) {
      throw new Error(`The server answered with status ${response.status}`);
    }
    state = await response.json();
  } while (!state.finished);
  const bundle = state.artifacts.find(artifact => artifact.file === 'bundle.zip');
  if (!bundle) {
    throw new Error(state.lines.filter(line => line.stream === 'STDERR').map(line => line.text).join(' – '));
  }
  Object.assign(document.createElement('a'), { href: `/api/jobs/${id}/files/${bundle.file}`, download: '' }).click();
  return bundle.downloadName;
}

export async function showJob(id) {
  current = id;
  reset();
  let next = 0;
  while (current === id) {
    try {
      const response = await fetch(`/api/jobs/${id}?from=${next}`);
      if (current !== id) {
        return;
      }
      if (response.status === 404) {
        showStatus('FAILED', 'This build does not exist any more');
        return;
      }
      const state = await response.json();
      next = state.next;
      appendLines(state.lines);
      showStatus(state.status);
      showArtifacts(id, state.finished ? state.artifacts : []);
      if (state.finished) {
        return;
      }
    } catch {
      showStatus('RUNNING', 'The connection to the server is interrupted, trying again…');
    }
    await pause();
  }
}
