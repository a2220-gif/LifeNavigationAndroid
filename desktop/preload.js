const { contextBridge, ipcRenderer } = require('electron');
contextBridge.exposeInMainWorld('DesktopBridge', { fetchBackgroundImage: (url) => ipcRenderer.invoke('background:get-image', url), saveBackgroundImage: (dataUrl) => ipcRenderer.invoke('background:save-image', dataUrl), openImageCacheFolder: () => ipcRenderer.invoke('background:open-cache') });
