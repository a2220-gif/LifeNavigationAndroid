
const { app, BrowserWindow, shell, ipcMain } = require('electron');
const path = require('path');
const fs = require('fs');
const crypto = require('crypto');

const { fetchBackgroundImage } = require('./image-crawler');
function imageCacheDir(){return path.join(process.env.PORTABLE_EXECUTABLE_DIR || path.dirname(app.getPath('exe')),'图片缓存');}
ipcMain.handle('background:get-image', async (_event, pageUrl) => fetchBackgroundImage(pageUrl));
ipcMain.handle('background:save-image', async (_event, dataUrl) => {
 try {
  const match=/^data:(image\/(?:jpeg|png|webp|gif|avif|bmp));base64,([A-Za-z0-9+/=]+)$/i.exec(String(dataUrl||''));if(!match)return false;
  const bytes=Buffer.from(match[2],'base64');if(!bytes.length||bytes.length>5*1024*1024)return false;
  const dir=imageCacheDir();fs.mkdirSync(dir,{recursive:true});const hash=crypto.createHash('sha256').update(bytes).digest('hex');
  const ext=({'image/jpeg':'.jpg','image/png':'.png','image/webp':'.webp','image/gif':'.gif','image/avif':'.avif','image/bmp':'.bmp'})[match[1].toLowerCase()]||'.img';
  const duplicate=fs.existsSync(dir)&&fs.readdirSync(dir).some(name=>name.startsWith(hash+'.'));if(!duplicate){const target=path.join(dir,hash+ext);fs.writeFileSync(target,bytes,{flag:'wx'});}return true;
 }catch(_){return false;}
});
ipcMain.handle('background:delete-image', async (_event, dataUrl) => {
 try {
  const match=/^data:(image\/(?:jpeg|png|webp|gif|avif|bmp));base64,([A-Za-z0-9+/=]+)$/i.exec(String(dataUrl||''));if(!match)return false;
  const bytes=Buffer.from(match[2],'base64');if(!bytes.length||bytes.length>5*1024*1024)return false;
  const hash=crypto.createHash('sha256').update(bytes).digest('hex');const dir=imageCacheDir();if(!fs.existsSync(dir))return true;
  for(const name of fs.readdirSync(dir))if(name.startsWith(hash+'.'))fs.unlinkSync(path.join(dir,name));
  return true;
 }catch(_){return false;}
});
ipcMain.handle('background:open-cache', async () => {
 try {const dir=imageCacheDir();fs.mkdirSync(dir,{recursive:true});await shell.openPath(dir);return true;}catch(_){return false;}
});
function createWindow() {
  const win = new BrowserWindow({width:1280,height:860,minWidth:900,minHeight:640,backgroundColor:'#090f1d',title:'生活导航',autoHideMenuBar:true,webPreferences:{preload:path.join(__dirname,'preload.js'),nodeIntegration:false,contextIsolation:true,sandbox:true}});
  win.loadFile(path.join(__dirname,'page.html'));
  win.maximize();
  win.webContents.setWindowOpenHandler(({url})=>{if(url.startsWith('https://')||url.startsWith('http://'))shell.openExternal(url);return {action:'deny'};});
  win.webContents.on('will-navigate',(event,url)=>{if(!url.startsWith('file://')){event.preventDefault();if(url.startsWith('https://')||url.startsWith('http://'))shell.openExternal(url);}});
}
app.whenReady().then(()=>{app.setAppUserModelId('com.a2220gif.lifenavigation.desktop');createWindow();app.on('activate',()=>{if(BrowserWindow.getAllWindows().length===0)createWindow();});});
app.on('window-all-closed',()=>{if(process.platform!=='darwin')app.quit();});
