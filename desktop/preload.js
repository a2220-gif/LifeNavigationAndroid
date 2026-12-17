const { contextBridge, ipcRenderer } = require('electron');
contextBridge.exposeInMainWorld('DesktopBridge', { fetchBackgroundImage: (url) => ipcRenderer.invoke('background:get-image', url) });
