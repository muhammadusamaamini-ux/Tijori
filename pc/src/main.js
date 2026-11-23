// Tijori for Windows — main process: the window, the locked vault file, backups, clipboard and app updates.
const { app, BrowserWindow, ipcMain, dialog, Notification, Menu, clipboard, session } = require('electron');
const path = require('path');
const fs = require('fs');

app.setAppUserModelId('com.usama.tijori.pc');
const gotLock = app.requestSingleInstanceLock();
if (!gotLock) app.quit();

let win = null;
const dataFile = (name) => path.join(app.getPath('userData'), name);
const readJson = (name, fallback) => { try { return JSON.parse(fs.readFileSync(dataFile(name), 'utf8')); } catch (e) { return fallback; } };
const writeJson = (name, value) => { try { fs.writeFileSync(dataFile(name), JSON.stringify(value)); } catch (e) { /* ignore */ } };
const buildOf = (v) => String(v || '').split('.').pop();

function createWindow() {
  const saved = readJson('window.json', {});
  win = new BrowserWindow({
    width: saved.width || 480,
    height: saved.height || 820,
    x: saved.x, y: saved.y,
    minWidth: 360,
    minHeight: 560,
    title: 'Tijori',
    autoHideMenuBar: true,
    backgroundColor: '#0d1417',
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      spellcheck: false,
      partition: 'persist:tijori',
      devTools: !app.isPackaged,
    },
  });
  Menu.setApplicationMenu(null);
  // Screenshots, screen recording and screen sharing see a black window.
  win.setContentProtection(true);
  win.loadFile(path.join(__dirname, 'web', 'index.html'));
  // The passwords page may never open other pages or websites.
  win.webContents.setWindowOpenHandler(() => ({ action: 'deny' }));
  win.webContents.on('will-navigate', (e) => e.preventDefault());
  win.on('close', () => { if (!win.isMaximized() && !win.isMinimized()) writeJson('window.json', win.getBounds()); });
  win.on('closed', () => { win = null; });
}

app.on('second-instance', () => { if (win) { if (win.isMinimized()) win.restore(); win.focus(); } });
app.whenReady().then(() => {
  if (!gotLock) return;
  // No camera, microphone, location or anything else for the page.
  // (The update checker uses a different session, so it still reaches GitHub.)
  const ses = session.fromPartition('persist:tijori');
  ses.setPermissionRequestHandler((wc, perm, cb) => cb(false));
  // The page may not load anything from the internet.
  ses.webRequest.onBeforeRequest((d, cb) => cb({ cancel: !/^(file|devtools|chrome-extension):/.test(d.url) }));
  createWindow();
  setupUpdates();
});
app.on('window-all-closed', () => app.quit());

ipcMain.handle('app:version', () => app.getVersion());

// ---------- the locked vault file ----------
const vaultFile = () => dataFile('vault.tijori');
const prevFile = () => dataFile('vault.prev');
const looksValid = (s) => { try { return JSON.parse(s).app === 'tijori'; } catch (e) { return false; } };
const readText = (f) => { try { return fs.readFileSync(f, 'utf8'); } catch (e) { return null; } };

ipcMain.handle('vault:load', () => {
  const s = readText(vaultFile());
  if (looksValid(s)) return s;
  const p = readText(prevFile());
  if (looksValid(p)) return p; // the newest save was cut off: use the one before it
  return s || '';
});

ipcMain.handle('vault:save', (e, s) => {
  if (typeof s !== 'string' || !looksValid(s)) return false;
  try {
    const tmp = dataFile('vault.tmp');
    const fd = fs.openSync(tmp, 'w');
    fs.writeSync(fd, s); fs.fsyncSync(fd); fs.closeSync(fd);
    if (fs.existsSync(vaultFile())) fs.copyFileSync(vaultFile(), prevFile());
    fs.renameSync(tmp, vaultFile());
    return true;
  } catch (err) { return false; }
});

// ---------- clipboard: cleared after 30 seconds ----------
let clipTimer = null;
ipcMain.handle('clip:copy', (e, text, ms) => {
  const t = String(text);
  const wait = Math.max(5000, Math.min(120000, Number(ms) || 30000));
  clipboard.writeText(t);
  clearTimeout(clipTimer);
  clipTimer = setTimeout(() => { if (clipboard.readText() === t) clipboard.clear(); }, wait);
});
app.on('before-quit', () => { if (clipTimer) { clipboard.clear(); } });

// ---------- backups ----------
ipcMain.handle('backup:save', async (e, { name, text }) => {
  const r = await dialog.showSaveDialog(win, {
    title: 'Save Tijori backup (choose your Google Drive folder if you have it)',
    defaultPath: path.join(app.getPath('documents'), path.basename(String(name))),
    filters: [{ name: 'Tijori backup', extensions: ['tijori'] }],
  });
  if (r.canceled || !r.filePath) return 'cancel';
  try { fs.writeFileSync(r.filePath, String(text)); return 'saved'; } catch (err) { return 'error'; }
});

ipcMain.handle('backup:open', async () => {
  const r = await dialog.showOpenDialog(win, {
    title: 'Open a Tijori backup',
    properties: ['openFile'],
    filters: [{ name: 'Tijori backup', extensions: ['tijori'] }, { name: 'All files', extensions: ['*'] }],
  });
  if (r.canceled || !r.filePaths.length) return '';
  try {
    if (fs.statSync(r.filePaths[0]).size > 20 * 1024 * 1024) return '';
    return fs.readFileSync(r.filePaths[0], 'utf8');
  } catch (err) { return ''; }
});

// ---------- updates (from the newest GitHub release) ----------
let updater = null;
let manual = false;
let downloading = false;
let lastInfo = null;

function notesText(info) {
  let n = info && info.releaseNotes;
  if (Array.isArray(n)) n = n.map((x) => x.note || '').join('\n');
  return String(n || '').replace(/<[^>]+>/g, '\n').split(/\r?\n/).map((s) => s.trim())
    .filter((l) => l && !/^(Co-Authored-By|Claude-Session)/i.test(l))
    .map((l) => (l.startsWith('- ') ? '• ' + l.slice(2) : l)).join('\n');
}

function box(opts) { return win ? dialog.showMessageBox(win, opts) : dialog.showMessageBox(opts); }

function offer(info) {
  if (!info) return;
  const notes = notesText(info);
  box({
    type: 'info', buttons: ['Download and install', 'Later'], defaultId: 0, cancelId: 1,
    title: 'Update available',
    message: `Build ${buildOf(info.version)} is ready (you have build ${buildOf(app.getVersion())}).`,
    detail: (notes ? "What's new:\n" + notes + '\n\n' : '') + 'Your passwords are kept.',
  }).then((r) => {
    if (r.response !== 0) return;
    downloading = true;
    if (win) win.setProgressBar(2);
    updater.downloadUpdate().catch(() => {});
  });
}

function notifyOnce(info) {
  const seen = readJson('updates.json', {});
  if (seen.notified === info.version) return;
  writeJson('updates.json', { notified: info.version });
  if (!Notification.isSupported()) return;
  const notes = notesText(info);
  const n = new Notification({
    title: 'Tijori update available',
    body: notes ? "What's new: " + notes.replace(/\n/g, ' ') : `Build ${buildOf(info.version)} is ready. Click to install it.`,
  });
  n.on('click', () => { if (win) { win.show(); win.focus(); } offer(lastInfo); });
  n.show();
}

function setupUpdates() {
  if (!app.isPackaged) return;
  try { updater = require('electron-updater').autoUpdater; } catch (e) { return; }
  updater.autoDownload = false;
  updater.autoInstallOnAppQuit = true;
  updater.on('update-available', (info) => {
    lastInfo = info;
    if (manual) { manual = false; offer(info); } else notifyOnce(info);
  });
  updater.on('update-not-available', () => {
    if (!manual) return;
    manual = false;
    box({ type: 'info', title: "You're up to date", message: `You have the newest version (build ${buildOf(app.getVersion())}).` });
  });
  updater.on('download-progress', (p) => { if (win) win.setProgressBar(Math.max(0.01, p.percent / 100)); });
  updater.on('update-downloaded', () => {
    downloading = false;
    if (win) win.setProgressBar(-1);
    box({
      type: 'info', buttons: ['Restart now', 'Later'], defaultId: 0, cancelId: 1,
      title: 'Update ready', message: 'The update is downloaded. Restart Tijori to finish installing it.',
    }).then((r) => { if (r.response === 0) updater.quitAndInstall(false, true); });
  });
  updater.on('error', () => {
    if (win) win.setProgressBar(-1);
    if (manual || downloading) {
      box({ type: 'warning', title: 'Update failed', message: "Couldn't reach GitHub or finish the download. Check your internet connection and try again." });
    }
    manual = false; downloading = false;
  });
  const quiet = () => { if (!manual && !downloading) updater.checkForUpdates().catch(() => {}); };
  setTimeout(quiet, 5000);
  setInterval(quiet, 6 * 60 * 60 * 1000);
}

ipcMain.handle('upd:check', async () => {
  if (!updater) {
    box({ type: 'info', title: 'Check for updates', message: 'Updates work in the installed app.' });
    return false;
  }
  if (downloading) return true;
  manual = true;
  try { await updater.checkForUpdates(); } catch (e) { /* the error event shows the message */ }
  return true;
});
