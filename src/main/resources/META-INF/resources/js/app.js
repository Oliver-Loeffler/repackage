import { readZip, unpackZip } from './zip.js';
import { loadJobs, showJob, startJob } from './build.js';
import { formatSize } from './format.js';
import { showMaintenance } from './maintenance.js';
import { showMaintenanceMode } from './mode.js';
import { isLoggedIn, SESSION_ENDED } from './session.js';

const $ = id => document.getElementById(id);

const TEXT_FIELDS = ['name', 'version', 'manufacturer', 'upgradeCode', 'subdirectory', 'startMenuFolder', 'fileName', 'arch', 'userLocation'];
const PROGRAMS = /\.(exe|bat|cmd|com|msc|ps1|jar|vbs)$/i;
const DOCUMENTS = /\.(chm|pdf|html?|txt|md|rtf|docx?)$/i;

/**
 * The parts of the configuration that are not plain input fields. Selected files are File objects in here; a "fileName"
 * without a "file" comes from an opened configuration, and the user has to select that file again. Icons and images are a
 * part of the configuration, so they only have to be selected again if it is from an older version. A "feature" is one of the
 * objects in the list of features, so that nothing loses its feature if the name or the ID changes.
 */
const emptyState = () => ({
  application: { iconPath: '', icon: null },
  zip: { file: null, fileName: '', entries: [] },
  shortcuts: [],
  environment: [],
  extras: [],
  fonts: [],
  executions: [],
  cleanup: [],
  features: [],
  featureFolders: [],
  banner: null,
  background: null,
  licenseFile: null,
});
const state = emptyState();

/** The plain input fields. The others do not exist yet, they are created from the state. */
const FIELDS = [...document.querySelectorAll('#zip-file, #strip-root, #view-setup :is(input, select), #view-dialogs :is(input, textarea)')];

/* Paths */

const segments = path => path.split(/[/\\]+/).filter(s => s && s !== '.');
const normalize = path => segments(path).join('/');
const isDirectory = path => /[/\\]$/.test(path);

/** Same as Payload.commonRoot in the back end. */
function commonRoot() {
  let root = null;
  for (const { path } of state.zip.entries) {
    const parts = segments(path);
    if (parts.length === 0) {
      continue;
    }
    if ((parts.length === 1 && !isDirectory(path)) || (root !== null && root !== parts[0])) {
      return null;
    }
    root = parts[0];
  }
  return root;
}

/** The entries of the ZIP as they are installed. */
function installedEntries() {
  const skip = $('strip-root').checked && commonRoot() !== null ? 1 : 0;
  return state.zip.entries.map(({ path }) => ({ directory: isDirectory(path), parts: segments(path).slice(skip) }));
}

/** The files of the ZIP by lower case path, as they are installed. */
function zipFiles() {
  const files = new Map();
  for (const { parts } of installedEntries().filter(entry => !entry.directory)) {
    const installed = parts.join('/');
    files.set(installed.toLowerCase(), installed);
  }
  return files;
}

/** The folders of the ZIP by lower case path, also those that only exist as a part of other paths. */
function zipFolders() {
  const folders = new Map();
  for (const { directory, parts } of installedEntries()) {
    for (let length = directory ? parts.length : parts.length - 1; length > 0; length--) {
      const path = parts.slice(0, length).join('/');
      if (folders.has(path.toLowerCase())) {
        break; // then the folders above are there as well
      }
      folders.set(path.toLowerCase(), path);
    }
  }
  return folders;
}

/* ZIP file */

function renderZip() {
  const { file, fileName, entries } = state.zip;
  const files = entries.filter(e => !isDirectory(e.path));
  const summary = `${files.length.toLocaleString('en')} files, ${formatSize(files.reduce((sum, e) => sum + e.size, 0))} unpacked`;
  $('zip-summary').textContent = file ? summary
    : fileName ? `Select ${fileName} again (${summary})` : 'Select a ZIP file';
  const root = commonRoot();
  $('strip-root-row').hidden = root === null;
  $('strip-root-name').textContent = root ?? '';
  renderSuggestions();
  renderExtraStates();
  const depth = path => segments(path).length;
  const { compare } = new Intl.Collator();
  $('zip-folders').replaceChildren(...[...zipFolders().values()].sort((a, b) => depth(a) - depth(b) || compare(a, b))
    .slice(0, 2000).map(path => new Option('', path)));
  renderFolderContents();
}

function renderSuggestions() {
  const paths = new Map(zipFiles());
  state.extras.filter(e => !e.directory).forEach(e => paths.set(normalize(e.path).toLowerCase(), normalize(e.path)));
  const rank = path => PROGRAMS.test(path) ? 0 : DOCUMENTS.test(path) ? 1 : 2;
  const { compare } = new Intl.Collator(); // much faster than localeCompare for many files
  const sorted = [...paths.values()].sort((a, b) => rank(a) - rank(b) || compare(a, b));
  const options = list => list.slice(0, 2000).map(path => new Option('', path));
  $('package-files').replaceChildren(...options(sorted));
  const folders = [...new Set(sorted.filter(path => path.includes('/')).map(path => segments(path)[0]))];
  $('package-folders').replaceChildren(...options(['[INSTALLDIR]', ...folders.map(name => `[INSTALLDIR]${name}`)]));
  $('package-programs').replaceChildren(...options(sorted.filter(path => /\.exe$/i.test(path))));
  // Real icons first, packages may have many other images.
  const icon = path => /\.ico$/i.test(path);
  const images = sorted.filter(path => /\.(svg|png|jpe?g)$/i.test(path));
  $('package-icons').replaceChildren(...options([...sorted.filter(icon), ...images]));
}

$('zip-file').addEventListener('change', async event => {
  const file = event.target.files[0];
  if (!file) {
    return;
  }
  // It takes a moment to read a large file, and the user can select another one or start from scratch meanwhile.
  const outdated = () => event.target.files[0] !== file;
  try {
    const entries = await readZip(file);
    if (outdated()) {
      return;
    }
    // Keep the choice of an opened configuration, otherwise leave out a folder that is around everything.
    const reopened = !state.zip.file && state.zip.fileName;
    state.zip = { file, fileName: file.name, entries };
    if (!reopened) {
      $('strip-root').checked = commonRoot() !== null;
    }
    message('');
  } catch (e) {
    if (outdated()) {
      return;
    }
    state.zip = emptyState().zip;
    event.target.value = '';
    message(`${file.name}: ${e.message}`, true);
  }
  renderZip();
});

$('strip-root').addEventListener('change', renderZip);

/* Application */

const scope = () => document.querySelector('input[name=scope]:checked').value;

function renderLocation() {
  document.querySelectorAll('[data-scope]').forEach(e => { e.hidden = e.dataset.scope !== scope(); });
  const base = scope() === 'PER_MACHINE'
    ? ($('arch').value === 'X64' ? 'C:\\Program Files' : 'C:\\Program Files (x86)')
    : ($('userLocation').value === 'LOCAL' ? '%LOCALAPPDATA%' : '%APPDATA%');
  const name = $('name').value.trim() || '…';
  $('location-preview').textContent = [base, ...segments($('subdirectory').value.trim() || name)].join('\\') + '\\';
  $('subdirectory').placeholder = $('startMenuFolder').placeholder = $('name').value.trim() || 'Name of the application';
}

$('panel-application').addEventListener('input', renderLocation);

function randomUuid() {
  // crypto.randomUUID only exists for https and localhost.
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  bytes[6] = bytes[6] & 0x0f | 0x40;
  bytes[8] = bytes[8] & 0x3f | 0x80;
  const hex = Array.from(bytes, b => b.toString(16).padStart(2, '0')).join('').toUpperCase();
  return [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20)].join('-');
}

$('new-uuid').addEventListener('click', () => { $('upgradeCode').value = randomUuid(); });

function renderApplicationIcon() {
  const icon = iconInput(state.application, 'iconPath', 'First icon of the start menu');
  icon.querySelector('[data-key=iconPath]').id = 'application-icon';
  $('panel-application').querySelector('[data-role=icon]').replaceChildren(icon);
}

/* Icons of the application and the start menu */

/** An input for a file of the package or an upload, which are "iconPath" and "icon" of the item. */
function iconInput(item, field, placeholder) {
  const element = clone('icon-input');
  const input = element.querySelector('[data-key=iconPath]');
  input.dataset.field = field;
  input.placeholder = placeholder;
  input.addEventListener('input', () => { item.iconPath = input.value; });
  const show = () => {
    const upload = item.icon;
    clearProblem(input);
    input.readOnly = upload !== null;
    input.value = upload ? (upload.file ? `Upload: ${upload.fileName}` : `Select ${upload.fileName} again`) : item.iconPath;
  };
  show();
  element.querySelector('[data-action=icon]').addEventListener('change', event => {
    const file = event.target.files[0];
    if (file) {
      item.icon = { file, fileName: file.name };
      event.target.value = ''; // otherwise the same file could not be selected again after "clear-icon"
      show();
    }
  });
  element.querySelector('[data-action=clear-icon]').addEventListener('click', () => {
    item.icon = null;
    item.iconPath = '';
    show();
  });
  return element;
}

/* Features */

/** The lists with things that can belong to a feature. */
const FEATURE_LISTS = ['shortcuts', 'environment', 'extras', 'fonts', 'executions', 'featureFolders'];

const featureOptions = () => [new Option('Always installed'),
  ...state.features.map((feature, i) => new Option(feature.name || `Feature ${i + 1}`))];

/** An ID for the MSI, for example "OnlineHelp" for "Online help". The ConfigValidator in the back end has the same rules. */
function featureId(name) {
  const words = name.normalize('NFD').replace(/\p{M}/gu, '').split(/[^A-Za-z0-9]+/).filter(word => word);
  let id = words.map(word => word[0].toUpperCase() + word.slice(1)).join('');
  if (!/^[A-Z]/.test(id) || /^(all|main\d*)$/i.test(id)) {
    id = `Feature${id}`;
  }
  id = id.slice(0, 25);
  const used = state.features.map(feature => feature.id.toLowerCase());
  let result = id;
  for (let i = 2; used.includes(result.toLowerCase()); i++) {
    result = `${id}_${i}`;
  }
  return result;
}

function renderFeatures() {
  $('features').hidden = state.features.length === 0;
  $('features').tBodies[0].replaceChildren(...state.features.map((item, i) => {
    const row = clone('feature-row');
    bind(row, item, `features[${i}]`);
    row.querySelector('[data-key=name]').addEventListener('change', () => {
      if (!item.id && item.name.trim()) {
        const id = row.querySelector('[data-key=id]');
        id.value = item.id = featureId(item.name);
        clearProblem(id);
      }
      renderFeatureOptions();
    });
    removeButton(row, state.features, item, () => {
      state.featureFolders = state.featureFolders.filter(folder => folder.feature !== item);
      FEATURE_LISTS.flatMap(list => state[list]).filter(other => other.feature === item)
        .forEach(other => { other.feature = null; });
      renderFeatures();
      renderAssignments();
    });
    return row;
  }));
}

/** Updates the existing comboboxes after a feature was added or has got another name. */
function renderFeatureOptions() {
  document.body.classList.toggle('has-features', state.features.length > 0);
  $('add-feature-folder').disabled = state.features.length === 0;
  document.querySelectorAll('[data-key=feature]').forEach(select => {
    const { selectedIndex } = select;
    select.replaceChildren(...featureOptions());
    select.selectedIndex = selectedIndex;
  });
  document.querySelectorAll('[data-all]').forEach(select => {
    const all = document.createElement('optgroup');
    all.label = select.dataset.all === 'fonts' ? 'For all fonts' : 'For all files';
    all.append(...featureOptions());
    select.replaceChildren(new Option('Feature'), all);
  });
}

/** Shows everything that can belong to a feature. */
function renderAssignments() {
  renderFeatureOptions();
  renderShortcuts();
  renderVariables();
  renderExtras();
  renderFonts();
  renderExecutions();
  renderFeatureFolders();
}

// A folder can add many files or fonts at once.
document.querySelectorAll('[data-all]').forEach(select => select.addEventListener('input', () => {
  const feature = state.features[select.selectedIndex - 2] ?? null;
  state[select.dataset.all].forEach(item => { item.feature = feature; });
  clearProblems();
  renderAssignments();
}));

$('add-feature').addEventListener('click', () => {
  state.features.push({ id: '', name: '', description: '', selected: true });
  renderFeatures();
  renderFeatureOptions();
  $('features').tBodies[0].lastElementChild.querySelector('input').focus();
});

function renderFeatureFolders() {
  $('feature-folders').hidden = state.featureFolders.length === 0;
  $('feature-folders').tBodies[0].replaceChildren(...state.featureFolders.map((item, i) => {
    const row = clone('feature-folder-row');
    bind(row, item, `featureFolders[${i}]`);
    row.querySelector('[data-key=path]').addEventListener('change', renderFolderContents);
    removeButton(row, state.featureFolders, item, renderFeatureFolders);
    return row;
  }));
  renderFolderContents();
}

/** Shows how many files belong to each entry. The one for the nearest folder counts, like in Payload.zipFeature. */
function renderFolderContents() {
  const keys = state.featureFolders.map(item => normalize(item.path).toLowerCase());
  const counts = new Map(keys.map(key => [key, 0]));
  for (let path of keys.length > 0 ? zipFiles().keys() : []) {
    do {
      path = path.slice(0, Math.max(0, path.lastIndexOf('/')));
    } while (path && !counts.has(path));
    counts.set(path, (counts.get(path) ?? 0) + 1);
  }
  const folders = keys.length > 0 ? zipFolders() : new Map();
  [...$('feature-folders').tBodies[0].rows].forEach((row, i) => {
    row.querySelector('[data-role=files]').textContent = !keys[i] || state.zip.entries.length === 0 ? ''
      : folders.has(keys[i]) ? count(counts.get(keys[i]), 'file') : 'Not in the ZIP';
  });
}

$('add-feature-folder').addEventListener('click', () => {
  state.featureFolders.push({ path: '', feature: state.features[0] });
  renderFeatureFolders();
  $('feature-folders').tBodies[0].lastElementChild.querySelector('input').focus();
});

/* Lists: start menu, environment variables, additional files */

/** Connects the inputs with a data-key to the properties of the item. */
function bind(element, item, field) {
  element.querySelectorAll('[data-key]').forEach(input => {
    input.dataset.field = `${field}.${input.dataset.key}`;
    if (input.dataset.key === 'feature') {
      input.replaceChildren(...featureOptions());
      input.selectedIndex = state.features.indexOf(item.feature) + 1;
      input.addEventListener('input', () => { item.feature = state.features[input.selectedIndex - 1] ?? null; });
      return;
    }
    const property = input.type === 'checkbox' ? 'checked' : 'value';
    input[property] = item[input.dataset.key] ?? '';
    input.addEventListener('input', () => { item[input.dataset.key] = input[property]; });
  });
}

function clone(templateId) {
  return $(templateId).content.firstElementChild.cloneNode(true);
}

function removeButton(element, list, item, render) {
  element.querySelector('[data-action=remove]').addEventListener('click', () => {
    list.splice(list.indexOf(item), 1);
    clearProblems();
    render();
  });
}

function renderVariables() {
  $('variables').hidden = state.environment.length === 0;
  $('variables').tBodies[0].replaceChildren(...state.environment.map((item, i) => {
    const row = clone('variable-row');
    bind(row, item, `environment[${i}]`);
    removeButton(row, state.environment, item, renderVariables);
    row.querySelector('[data-action=install-dir]').addEventListener('click', () => {
      const input = row.querySelector('[data-key=value]');
      input.setRangeText('[INSTALLDIR]', input.selectionStart, input.selectionEnd, 'end');
      item.value = input.value;
      input.focus();
    });
    return row;
  }));
}

$('add-variable').addEventListener('click', () => {
  state.environment.push({ name: '', value: '', mode: 'SET' });
  renderVariables();
  $('variables').tBodies[0].lastElementChild.querySelector('input').focus();
});

function renderShortcuts() {
  $('shortcuts-empty').hidden = state.shortcuts.length > 0;
  $('shortcuts').replaceChildren(...state.shortcuts.map((item, i) => {
    const card = clone('shortcut-card');
    const url = item.type === 'URL';
    const title = url ? 'Web link' : 'Program or document';
    card.querySelector('[data-role=title]').textContent = title;
    card.setAttribute('aria-label', title);
    card.querySelector('[data-role=target-label]').textContent = url ? 'Address' : 'File';
    card.querySelectorAll('[data-type]').forEach(e => { e.hidden = e.dataset.type !== item.type; });
    bind(card, item, `shortcuts[${i}]`);
    card.querySelector('[data-role=icon]').append(iconInput(item, `shortcuts[${i}].iconPath`,
      url ? 'Default icon, or an image of the package' : 'Icon of the file, or an image of the package'));
    // Labels need the id of their input to be connected with it.
    card.querySelectorAll('[data-key]').forEach(input => {
      input.id = `shortcut-${i}-${input.dataset.key}`;
      input.closest('.row').querySelector('label').htmlFor = input.id;
    });

    const target = card.querySelector('[data-key=target]');
    target.placeholder = url ? 'https://example.org/help' : 'Select or type a file of the package';
    if (!url) {
      target.setAttribute('list', 'package-files');
      target.addEventListener('change', () => {
        const name = card.querySelector('[data-key=name]');
        if (!name.value && target.value) {
          name.value = item.name = segments(target.value).pop().replace(/\.[^.]+$/, '');
        }
      });
    }

    removeButton(card, state.shortcuts, item, renderShortcuts);
    return card;
  }));
}

function addShortcut(type) {
  state.shortcuts.push({ type, name: '', target: '', arguments: '', description: '', iconPath: '', icon: null });
  renderShortcuts();
  $('shortcuts').lastElementChild.querySelector('[data-key=target]').focus();
}

$('add-program').addEventListener('click', () => addShortcut('FILE'));
$('add-link').addEventListener('click', () => addShortcut('URL'));

function renderExtras() {
  $('extras').hidden = state.extras.length === 0;
  $('extras').tBodies[0].replaceChildren(...state.extras.map((item, i) => {
    const row = clone('extra-row');
    bind(row, item, `extras[${i}]`);
    row.querySelector('[data-key=path]').addEventListener('input', renderExtraStates);
    row.querySelector('[data-key=path]').addEventListener('change', renderSuggestions);
    const source = row.querySelector('[data-role=source]');
    const missing = !item.directory && !item.file;
    source.textContent = item.directory ? 'Empty folder' : missing ? '' : `${item.fileName} (${formatSize(item.size)})`;
    source.title = item.fileName ?? '';
    const reselect = row.querySelector('[data-role=reselect]');
    reselect.hidden = !missing;
    reselect.title = `Select ${item.fileName} again`;
    row.querySelector('[data-action=reselect]').addEventListener('change', event => {
      const file = event.target.files[0];
      if (file) {
        Object.assign(item, { file, fileName: file.name, size: file.size });
        renderExtras();
      }
    });
    removeButton(row, state.extras, item, renderExtras);
    return row;
  }));
  renderExtraStates();
  renderSuggestions();
}

function renderExtraStates() {
  const files = zipFiles();
  [...$('extras').tBodies[0].rows].forEach((row, i) => {
    const item = state.extras[i];
    const replaces = !item.directory && files.has(normalize(item.path).toLowerCase());
    row.querySelector('[data-role=status]').textContent = replaces ? 'Replaces' : 'Adds';
  });
}

function addFiles(event) {
  for (const file of event.target.files) {
    const path = file.webkitRelativePath || file.name;
    state.extras.push({ path, directory: false, size: file.size, fileName: file.name, file });
  }
  event.target.value = '';
  renderExtras();
}

$('add-files').addEventListener('change', addFiles);

function folderNote(text) {
  $('folder-note').textContent = text;
  $('folder-note').hidden = !text;
}

// Browsers ask for a confirmation, and the Enter key means "Cancel". Firefox does not tell the page about that, Chromium
// reports a selection without files. So without this note nothing seems to happen.
const FOLDER_HINT = 'Select a folder. The dialog may not show the files in it. '
  + 'Then the browser asks whether to upload them: confirm that with a click, because the Enter key means "Cancel".';
$('add-folder').addEventListener('click', () => folderNote(FOLDER_HINT));
$('add-folder').addEventListener('cancel', () => folderNote(''));
$('add-folder').addEventListener('change', event => {
  const { files } = event.target;
  folderNote(files.length === 0 ? 'No files were added. The folder is empty, or the upload was not confirmed.'
    : `Added ${files.length.toLocaleString('en')} file${files.length === 1 ? '' : 's'} from the folder "${files[0].webkitRelativePath.split('/')[0]}".`);
  addFiles(event);
});
$('add-directory').addEventListener('click', () => {
  state.extras.push({ path: '', directory: true, size: 0 });
  renderExtras();
  $('extras').tBodies[0].lastElementChild.querySelector('input').focus();
});

/* Fonts for Windows */

/** Archives from a Mac also contain files like "._Example.ttf", which are no fonts. */
const isFont = path => /^(?!\._).*\.ttf$/i.test(segments(path).pop() ?? '');
const count = (number, noun) => `${number.toLocaleString('en')} ${noun}${number === 1 ? '' : 's'}`;

function renderFonts() {
  $('fonts').hidden = state.fonts.length === 0;
  $('fonts').querySelector('tbody').replaceChildren(...state.fonts.map((item, i) => {
    const row = clone('font-row');
    bind(row, item, `fonts[${i}]`);
    const name = row.querySelector('[data-role=name]');
    name.textContent = name.title = item.fileName;
    name.dataset.field = `fonts[${i}]`;
    row.querySelector('[data-role=source]').textContent = item.file ? `${item.source} (${formatSize(item.size)})` : '';
    const reselect = row.querySelector('[data-role=reselect]');
    reselect.hidden = item.file !== null;
    reselect.title = `Select ${item.fileName} again`;
    row.querySelector('[data-action=reselect]').addEventListener('change', event => {
      const file = event.target.files[0];
      if (file) {
        Object.assign(item, { file, fileName: file.name, size: file.size, source: 'File' });
        clearProblems();
        renderFonts();
      }
    });
    removeButton(row, state.fonts, item, renderFonts);
    return row;
  }));
}

/**
 * Adds the fonts among the files. One with the name of a font in the list replaces it, for example after a configuration
 * was opened.
 *
 * @param source the text for the list
 * @param place where the files are from, for the message
 */
function addFonts(files, source, place) {
  const fonts = new Map(state.fonts.map(font => [font.fileName.toLowerCase(), font]));
  const added = new Set();
  let skipped = 0;
  for (const file of files.filter(({ name }) => isFont(name))) {
    const key = file.name.toLowerCase();
    if (added.has(key)) {
      skipped++; // all fonts are installed to the same folder
      continue;
    }
    added.add(key);
    const font = fonts.get(key);
    const values = { fileName: file.name, size: file.size, file, source };
    if (font) {
      Object.assign(font, values);
    } else {
      state.fonts.push(values);
    }
  }
  clearProblems();
  renderFonts();
  folderNote(added.size === 0 ? `No fonts were added, there are no .ttf files in ${place}.`
    : `Added ${count(added.size, 'font')} from ${place}.${skipped > 0
      ? ` ${count(skipped, 'more file')} with the same name in other folders ${skipped === 1 ? 'was' : 'were'} left out.` : ''}`);
}

document.querySelectorAll('[data-opens]').forEach(button => button.addEventListener('click', () => {
  folderNote(button.dataset.opens === 'font-folder' ? FOLDER_HINT : '');
  $(button.dataset.opens).click();
}));

/** The input is reset, otherwise the same selection would not be noticed the next time. */
function selectedFiles(input) {
  const files = [...input.files];
  input.value = '';
  return files;
}

$('font-files').addEventListener('change', event => {
  addFonts(selectedFiles(event.target), 'File', 'the selection');
});

$('font-folder').addEventListener('cancel', () => folderNote(''));
$('font-folder').addEventListener('change', event => {
  const files = selectedFiles(event.target);
  if (files.length === 0) {
    folderNote('No fonts were added. The folder is empty, or the upload was not confirmed.');
    return;
  }
  const folder = files[0].webkitRelativePath.split('/')[0];
  addFonts(files, folder, `the folder "${folder}"`);
});

$('font-zip').addEventListener('change', async event => {
  const [zip] = selectedFiles(event.target);
  if (!zip) {
    return;
  }
  const { fonts } = state; // the user can start from scratch or open a configuration while this reads the file
  folderNote(`Reading ${zip.name}…`);
  let files;
  try {
    files = await unpackZip(zip, isFont);
  } catch (e) {
    if (state.fonts === fonts) {
      folderNote(`No fonts were added from ${zip.name}: ${e.message}`);
    }
    return;
  }
  if (state.fonts === fonts) {
    addFonts(files, zip.name, zip.name);
  }
});

/* Executions after the installation */

function renderExecutions() {
  $('executions').hidden = state.executions.length === 0;
  $('executions').tBodies[0].replaceChildren(...state.executions.map((item, i) => {
    const row = clone('execution-row');
    bind(row, item, `executions[${i}]`);
    removeButton(row, state.executions, item, renderExecutions);
    return row;
  }));
}

$('add-execution').addEventListener('click', () => {
  state.executions.push({ program: '', arguments: '', onFailure: 'CANCEL', repair: false });
  renderExecutions();
  $('executions').tBodies[0].lastElementChild.querySelector('input').focus();
});

/* Cleanup after an uninstall */

function renderCleanup() {
  $('cleanup').hidden = state.cleanup.length === 0;
  $('cleanup').tBodies[0].replaceChildren(...state.cleanup.map((item, i) => {
    const row = clone('cleanup-row');
    bind(row, item, `cleanup[${i}]`);
    removeButton(row, state.cleanup, item, renderCleanup);
    return row;
  }));
}

$('add-cleanup').addEventListener('click', () => {
  state.cleanup.push({ directory: '' });
  renderCleanup();
  $('cleanup').tBodies[0].lastElementChild.querySelector('input').focus();
});

/* Dialogs */

function renderDialogFile(key, inputId) {
  const upload = state[key];
  $(`${inputId}-clear`).hidden = !upload;
  $(`${inputId}-note`).textContent = upload && !upload.file ? `Select ${upload.fileName} again` : '';
  const preview = $(`${inputId}-preview`);
  if (preview) {
    URL.revokeObjectURL(preview.src);
    preview.hidden = !upload?.file;
    if (upload?.file) {
      preview.src = URL.createObjectURL(upload.file);
    } else {
      preview.removeAttribute('src');
    }
  }
  const input = $(inputId);
  if (!upload?.file) {
    input.value = '';
  } else if (input.files[0] !== upload.file) {
    // The file is from an opened configuration. Otherwise the browser would show that none is selected.
    const files = new DataTransfer();
    files.items.add(upload.file);
    input.files = files.files;
  }
}

const DIALOG_FILES = { banner: 'banner', background: 'background', licenseFile: 'license-file' };

function renderDialogs() {
  Object.entries(DIALOG_FILES).forEach(([key, inputId]) => renderDialogFile(key, inputId));
  const wizard = $('wizard').checked;
  [...Object.values(DIALOG_FILES), 'license-text'].forEach(id => { $(id).disabled = !wizard; });
  $('directory-choice').disabled = !wizard;
  $('license-text').disabled = !wizard || state.licenseFile !== null;
}

for (const [key, inputId] of Object.entries(DIALOG_FILES)) {
  $(inputId).addEventListener('change', event => {
    const file = event.target.files[0];
    if (file) {
      state[key] = { file, fileName: file.name };
      renderDialogs();
    }
  });
  $(`${inputId}-clear`).addEventListener('click', () => {
    state[key] = null;
    renderDialogs();
  });
}
$('wizard').addEventListener('change', renderDialogs);

/* Configuration */

/** Creates the configuration for the back end and collects the files it refers to. */
function collect() {
  const uploads = new Map();
  const upload = item => {
    if (!item) {
      return null;
    }
    const key = `upload-${uploads.size}`;
    uploads.set(key, item.file);
    return { key, fileName: item.fileName };
  };
  const feature = item => item.feature?.id ?? '';
  const config = Object.fromEntries(TEXT_FIELDS.map(id => [id, $(id).value]));
  Object.assign(config, {
    scope: scope(),
    iconPath: state.application.iconPath,
    iconUpload: upload(state.application.icon),
    environment: state.environment.map(item => ({ ...item, feature: feature(item) })),
    shortcuts: state.shortcuts.map(({ icon, ...item }) => ({ ...item, iconUpload: upload(icon), feature: feature(item) })),
    extras: state.extras.map(item => ({
      path: item.path,
      directory: item.directory,
      size: item.size,
      upload: item.directory ? null : upload(item),
      feature: feature(item),
    })),
    fonts: state.fonts.map(item => ({ fileName: item.fileName, size: item.size, upload: upload(item), feature: feature(item) })),
    executions: state.executions.map(item => ({ ...item, feature: feature(item) })),
    cleanup: state.cleanup,
    features: state.features,
    featureFolders: state.featureFolders.map(item => ({ path: item.path, feature: feature(item) })),
    dialogs: {
      wizard: $('wizard').checked,
      directoryChoice: $('directory-choice').checked,
      banner: upload(state.banner),
      background: upload(state.background),
      licenseText: $('license-text').value,
      licenseFile: upload(state.licenseFile),
    },
    packaging: {
      duplicates: $('duplicates').value,
      cabinets: $('cabinets').value,
      removePdb: $('remove-pdb').checked,
      stripDebug: $('strip-debug').checked,
    },
    zip: { fileName: state.zip.fileName, stripRoot: $('strip-root').checked, entries: state.zip.entries },
  });
  return { config, uploads };
}

/** The references to the uploaded icons and dialog images, which are a part of saved configurations. */
const images = config => [config.iconUpload, ...config.shortcuts.map(shortcut => shortcut.iconUpload),
  config.dialogs.banner, config.dialogs.background].filter(upload => upload);

function toBase64(file) {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.addEventListener('load', () => resolve(reader.result.slice(reader.result.indexOf(',') + 1)));
    reader.addEventListener('error', () => reject(new Error(`${file.name} cannot be read. If it has changed, select it again`)));
    reader.readAsDataURL(file); // the part after the comma is the content
  });
}

/** @returns null if the configuration does not contain the file, or if it is damaged */
function fromBase64({ content, fileName }) {
  if (typeof content !== 'string') {
    return null;
  }
  try {
    return new File([Uint8Array.from(atob(content), char => char.charCodeAt(0))], fileName);
  } catch {
    return null;
  }
}

function apply(config) {
  TEXT_FIELDS.forEach(id => { if (config[id] != null) $(id).value = config[id]; });
  $('fileName').value = config.fileName ?? ''; // older configurations do not have it
  document.querySelector(`input[name=scope][value=${config.scope === 'PER_MACHINE' ? 'PER_MACHINE' : 'PER_USER'}]`).checked = true;
  const missing = upload => upload ? { file: null, fileName: upload.fileName } : null;
  const image = upload => upload ? { file: fromBase64(upload), fileName: upload.fileName } : null;
  state.zip = { file: null, fileName: config.zip.fileName, entries: config.zip.entries };
  $('zip-file').value = '';
  $('strip-root').checked = config.zip.stripRoot;
  state.application = { iconPath: config.iconPath ?? '', icon: image(config.iconUpload) };
  // Older configurations do not have all of these lists.
  state.features = config.features ?? [];
  const withFeature = item => ({ ...item, feature: state.features.find(({ id }) => id === item.feature) ?? null });
  state.featureFolders = (config.featureFolders ?? []).map(withFeature);
  state.environment = config.environment.map(withFeature);
  state.shortcuts = config.shortcuts.map(withFeature)
    .map(({ iconUpload, ...shortcut }) => ({ ...shortcut, icon: image(iconUpload) }));
  state.extras = config.extras.map(withFeature).map(({ upload, ...item }) => ({ ...item, ...missing(upload) }));
  state.fonts = (config.fonts ?? []).map(withFeature).map(({ upload, ...item }) => ({ ...item, file: null }));
  state.executions = (config.executions ?? []).map(withFeature);
  state.cleanup = config.cleanup ?? [];
  $('wizard').checked = config.dialogs.wizard;
  $('directory-choice').checked = config.dialogs.directoryChoice === true;
  $('license-text').value = config.dialogs.licenseText;
  $('duplicates').value = config.packaging?.duplicates ?? 'ONCE';
  $('cabinets').value = config.packaging?.cabinets ?? 'AUTO';
  $('remove-pdb').checked = config.packaging?.removePdb === true;
  $('strip-debug').checked = config.packaging?.stripDebug === true;
  state.banner = image(config.dialogs.banner);
  state.background = image(config.dialogs.background);
  state.licenseFile = missing(config.dialogs.licenseFile);
  render();
}

/** The property with the value of a field, and its default from the HTML of the page. */
function defaultOf(field) {
  if (['checkbox', 'radio'].includes(field.type)) {
    return ['checked', field.defaultChecked];
  }
  if (field.matches('select')) {
    return ['selectedIndex', Math.max(0, [...field.options].findIndex(option => option.defaultSelected))];
  }
  return ['value', field.defaultValue];
}

/** Whether the user has entered or selected anything. The UUID does not count, because there always is one. */
function hasChanges() {
  return JSON.stringify(state) !== JSON.stringify(emptyState())
    || FIELDS.filter(field => field.id !== 'upgradeCode').some(field => {
      const [property, value] = defaultOf(field);
      return field[property] !== value;
    });
}

$('new-installer').addEventListener('click', () => {
  if (hasChanges() && !confirm('Start from scratch?\n\nAll settings are set to their defaults, and all selected files are '
    + 'removed. Save the configuration before if you still need it.')) {
    return;
  }
  FIELDS.forEach(field => {
    const [property, value] = defaultOf(field);
    field[property] = value;
  });
  // With the same one, the new installer would replace the application of the previous one.
  $('upgradeCode').value = randomUuid();
  Object.assign(state, emptyState());
  render();
  folderNote('');
  clearProblems();
  message('Started from scratch');
  $('name').focus();
});

/** Names of files that were selected when the configuration was saved, but not since it was opened. */
function missingFiles() {
  const problems = [];
  const check = (field, item) => {
    if (item && !item.file) {
      problems.push({ field, message: `${item.fileName} has to be selected again` });
    }
  };
  if (state.zip.fileName) {
    check('zip', state.zip);
  }
  check('iconPath', state.application.icon);
  state.shortcuts.forEach((s, i) => check(`shortcuts[${i}].iconPath`, s.icon));
  state.extras.filter(e => !e.directory).forEach(e => check(`extras[${state.extras.indexOf(e)}].path`, e));
  state.fonts.forEach((font, i) => check(`fonts[${i}]`, font));
  if ($('wizard').checked) {
    Object.keys(DIALOG_FILES).forEach(key => check(`dialogs.${key}`, state[key]));
  }
  return problems;
}

async function post(url, config) {
  const response = await fetch(url, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(config),
  });
  if (!isLoggedIn(response)) {
    throw new Error(SESSION_ENDED);
  }
  if (!response.ok) {
    throw new Error(`The server answered with status ${response.status}`);
  }
  return response;
}

$('save').addEventListener('click', async () => {
  try {
    const { config, uploads } = collect();
    const response = await post('/api/configuration', config);
    // The server creates the name, because a bundle contains a file with the same one.
    const name = decodeURIComponent(response.headers.get('Content-Disposition').match(/filename\*=UTF-8''([^;]+)/)[1]);
    const saved = await response.json();
    for (const upload of images(saved)) {
      const file = uploads.get(upload.key);
      if (file) {
        upload.content = await toBase64(file);
      }
    }
    const blob = new Blob([JSON.stringify(saved, null, 2)], { type: 'application/json' });
    const link = Object.assign(document.createElement('a'), { href: URL.createObjectURL(blob), download: name });
    link.click();
    setTimeout(() => URL.revokeObjectURL(link.href), 10_000);
    message(`Saved as ${name}. Uploaded icons and dialog images are included, the other selected files are not.`);
  } catch (e) {
    message(`Cannot save: ${e.message}`, true);
  }
});

/** Only checks what is needed to fill in the form. The settings themselves are validated before a build. */
function isConfiguration(config) {
  return typeof config?.upgradeCode === 'string' && Array.isArray(config.zip?.entries)
    && typeof config.dialogs === 'object' && config.dialogs !== null
    && [config.shortcuts, config.environment, config.extras].every(Array.isArray);
}

function parseConfiguration(text) {
  let config = null;
  try {
    config = JSON.parse(text);
  } catch {
    // Not JSON at all, the message is the same.
  }
  if (!isConfiguration(config)) {
    throw new Error('it is not a configuration of Repackage (*.repackage.json)');
  }
  return config;
}

$('open').addEventListener('click', () => $('open-file').click());
$('open-file').addEventListener('change', async event => {
  const file = event.target.files[0];
  event.target.value = '';
  if (!file) {
    return;
  }
  try {
    apply(parseConfiguration(await file.text()));
    clearProblems();
    message(`Opened ${file.name}.${missingFiles().length > 0 ? ' Select the missing files again before you submit it.' : ''}`);
  } catch (e) {
    message(`Cannot open ${file.name}: ${e.message}`, true);
  }
});

/**
 * Checks the settings, uploads the configuration and all selected files, and starts a job with them.
 *
 * @param goal INSTALLER, or BUNDLE which does not need a ZIP file
 */
async function submit(goal) {
  const zipOptional = goal === 'BUNDLE';
  clearProblems();
  message('');
  $('submit').disabled = $('save-bundle').disabled = true;
  try {
    // Everything has to be collected before the first request, because the user can change it during that.
    const { config, uploads } = collect();
    const zip = state.zip.file;
    const missing = missingFiles().filter(problem => !zipOptional || problem.field !== 'zip');
    if (!zip) {
      config.zip = { ...config.zip, entries: [] };
    }
    const size = [zip, ...uploads.values()].reduce((sum, file) => sum + (file?.size ?? 0), 0);
    const { problems, maintenanceMode } = await (await post(`/api/validate?goal=${goal}&uploadSize=${size}`, config)).json();
    showMaintenanceMode(maintenanceMode);
    const all = [...missing, ...problems];
    if (all.length > 0) {
      showProblems(all);
      return;
    }
    const form = new FormData();
    // The server reads the entries from the ZIP itself.
    const json = JSON.stringify({ ...config, zip: { ...config.zip, entries: [] } });
    form.append('config', new Blob([json], { type: 'application/json' }), 'config.json');
    if (zip) {
      form.append('zip', zip);
    }
    uploads.forEach((file, key) => { if (file) form.append(key, file); });
    selectTab('build');
    await startJob(goal, form);
  } catch (e) {
    message(e.message, true);
  } finally {
    $('submit').disabled = $('save-bundle').disabled = false;
  }
}

$('submit').addEventListener('click', () => submit('INSTALLER'));
$('save-bundle').addEventListener('click', () => submit('BUNDLE'));

/* Messages */

function message(text, error = false) {
  $('message').textContent = text;
  $('message').className = error ? 'text-danger-emphasis' : 'text-body-secondary';
}

function clearProblems() {
  $('problems').hidden = true;
  document.querySelectorAll('[aria-invalid], [data-invalid]').forEach(e => {
    clearProblem(e);
    delete e.dataset.invalid;
  });
}

function clearProblem(input) {
  input.removeAttribute('aria-invalid');
  input.classList.remove('is-invalid');
}

// A field is not marked any more as soon as the user changes something in it.
document.addEventListener('input', event => {
  clearProblem(event.target);
  const group = event.target.closest('[data-invalid]');
  if (group) {
    delete group.dataset.invalid;
  }
});

const FIELD_NAMES = {
  name: 'Name', version: 'Version', manufacturer: 'Manufacturer', upgradeCode: 'Installer UUID', scope: 'Install for',
  arch: 'Architecture', userLocation: 'Location', subdirectory: 'Subfolder', startMenuFolder: 'Start menu folder',
  fileName: 'File name', iconPath: 'Icon', zip: 'ZIP file', server: 'Server', 'packaging.stripDebug': 'Debug symbols', 'packaging.cabinets': 'Cabinets', features: 'Features',
};
const LIST_NAMES = {
  shortcuts: 'Start menu entry', environment: 'Environment variable', extras: 'Additional file', fonts: 'Font',
  executions: 'Execution', cleanup: 'Cleanup', features: 'Feature', featureFolders: 'Folder of a feature', dialogs: 'Dialogs',
};

function describe(field) {
  const [, list, index] = field.match(/^(\w+)(?:\[(\d+)])?/);
  return FIELD_NAMES[field] ?? `${LIST_NAMES[list] ?? field}${index === undefined ? '' : ` ${Number(index) + 1}`}`;
}

function showProblems(problems) {
  $('problems-list').replaceChildren(...problems.map(problem => {
    const target = document.querySelector(`[data-field="${CSS.escape(problem.field)}"]`);
    const input = target?.matches('input, select') ? target : target?.querySelector('input');
    if (input && target === input) {
      target.setAttribute('aria-invalid', 'true');
      target.classList.add('is-invalid');
    } else if (target) {
      target.dataset.invalid = 'true';
    }
    const button = Object.assign(document.createElement('button'), {
      type: 'button', className: 'btn btn-link btn-sm alert-link p-0 text-start', textContent: `${describe(problem.field)}: ${problem.message}`,
    });
    button.addEventListener('click', () => {
      const view = target?.closest('[role=tabpanel]');
      if (view) {
        selectTab(view.id.replace('view-', ''));
      }
      input?.focus();
    });
    const item = document.createElement('li');
    item.append(button);
    return item;
  }));
  $('problems').hidden = false;
}

$('problems-close').addEventListener('click', () => { $('problems').hidden = true; });

/* Tabs */

const tabs = [...document.querySelectorAll('[role=tab]')];

function selectTab(name) {
  tabs.forEach(tab => {
    const selected = tab.id === `tab-${name}`;
    tab.setAttribute('aria-selected', selected);
    tab.classList.toggle('active', selected);
    tab.tabIndex = selected ? 0 : -1;
    $(tab.getAttribute('aria-controls')).hidden = !selected;
  });
  if (name === 'maintenance') {
    showMaintenance();
  } else if (name === 'build') {
    loadJobs();
  }
}

tabs.forEach((tab, i) => {
  tab.addEventListener('click', () => selectTab(tab.id.replace('tab-', '')));
  tab.addEventListener('keydown', event => {
    const step = { ArrowRight: 1, ArrowLeft: -1 }[event.key];
    if (step) {
      const next = tabs[(i + step + tabs.length) % tabs.length];
      next.click();
      next.focus();
    }
  });
});

function render() {
  renderLocation();
  renderApplicationIcon();
  renderFeatures();
  renderAssignments(); // before the ZIP file, which updates the rows of some tables
  renderZip();
  renderCleanup();
  renderDialogs();
}

// Browsers restore the input fields when a page is reloaded, but not the selected files.
$('zip-file').value = '';
render();

const job = new URLSearchParams(location.hash.slice(1)).get('job');
if (job) {
  selectTab('build');
  showJob(job);
}
