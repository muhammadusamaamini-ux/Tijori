// Gives the passwords page a few small helpers. The page gets nothing else from Windows.
const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('tijoriPC', {
  version: () => ipcRenderer.invoke('app:version'),
  checkUpdates: () => ipcRenderer.invoke('upd:check'),
  load: () => ipcRenderer.invoke('vault:load'),
  save: (s) => ipcRenderer.invoke('vault:save', s),
  copy: (t, ms) => ipcRenderer.invoke('clip:copy', t, ms),
  saveBackup: (name, text) => ipcRenderer.invoke('backup:save', { name, text }),
  openBackup: () => ipcRenderer.invoke('backup:open'),
  gh: (method, repo, token, apiPath, body) => ipcRenderer.invoke('gh:req', method, repo, token, apiPath, body),
  openLink: (url) => ipcRenderer.invoke('link:open', url),
  helloStatus: () => ipcRenderer.invoke('hello:status'),
  helloEnable: (keyB64) => ipcRenderer.invoke('hello:enable', keyB64),
  helloUnlock: () => ipcRenderer.invoke('hello:unlock'),
  helloDisable: () => ipcRenderer.invoke('hello:disable'),
});
