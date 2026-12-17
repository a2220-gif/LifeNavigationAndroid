
const { app, BrowserWindow, shell, ipcMain } = require('electron');
const path = require('path');

const { fetchBackgroundImage } = require('./image-crawler');
ipcMain.handle('background:get-image', async (_event, pageUrl) => fetchBackgroundImage(pageUrl));
function createWindow() {
  const win = new BrowserWindow({width:1280,height:860,minWidth:900,minHeight:640,backgroundColor:'#090f1d',title:'生活导航',autoHideMenuBar:true,webPreferences:{preload:path.join(__dirname,'preload.js'),nodeIntegration:false,contextIsolation:true,sandbox:true}});
  win.loadFile(path.join(__dirname,'page.html'));
  win.maximize();
  win.webContents.setWindowOpenHandler(({url})=>{if(url.startsWith('https://')||url.startsWith('http://'))shell.openExternal(url);return {action:'deny'};});
  win.webContents.on('will-navigate',(event,url)=>{if(!url.startsWith('file://')){event.preventDefault();if(url.startsWith('https://')||url.startsWith('http://'))shell.openExternal(url);}});
}
app.whenReady().then(()=>{app.setAppUserModelId('com.a2220gif.lifenavigation.desktop');createWindow();app.on('activate',()=>{if(BrowserWindow.getAllWindows().length===0)createWindow();});});
app.on('window-all-closed',()=>{if(process.platform!=='darwin')app.quit();});
