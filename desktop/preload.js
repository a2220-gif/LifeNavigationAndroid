const { contextBridge, ipcRenderer } = require('electron');
contextBridge.exposeInMainWorld('DesktopBridge', { fetchImageCandidates: (url) => ipcRenderer.invoke('background:get-images', url) });
