
const { app, BrowserWindow, shell, ipcMain } = require('electron');
const path = require('path');
const fs = require('fs');
const crypto = require('crypto');

const { fetchBackgroundImage } = require('./image-crawler');
const { createPrivateServer } = require('./private-server');
let privateServer = null;
ipcMain.handle('private-server:get-info', () => privateServer ? privateServer.getInfo() : { status: 'stopped' });
function imageCacheDir(){return path.join(process.env.PORTABLE_EXECUTABLE_DIR || path.dirname(app.getPath('exe')),'图片缓存');}
ipcMain.handle('background:get-image', async (_event, pageUrl) => fetchBackgroundImage(pageUrl));
ipcMain.handle('background:save-image', async (_event, dataUrl, siteUrl) => {
 try {
  const match=/^data:(image\/(?:jpeg|png|webp|gif|avif|bmp));base64,([A-Za-z0-9+/=]+)$/i.exec(String(dataUrl||''));if(!match)return false;
  const bytes=Buffer.from(match[2],'base64');if(!bytes.length||bytes.length>5*1024*1024)return false;
  const dir=imageCacheDir();fs.mkdirSync(dir,{recursive:true});const hash=crypto.createHash('sha256').update(bytes).digest('hex');
  const ext=({'image/jpeg':'.jpg','image/png':'.png','image/webp':'.webp','image/gif':'.gif','image/avif':'.avif','image/bmp':'.bmp'})[match[1].toLowerCase()]||'.img';
  const duplicate=fs.existsSync(dir)&&fs.readdirSync(dir).some(name=>name.startsWith(hash+'.'));if(!duplicate){const target=path.join(dir,hash+ext);fs.writeFileSync(target,bytes,{flag:'wx'});}
  const indexPath=path.join(dir,'cache-index.json');let index={};try{index=JSON.parse(fs.readFileSync(indexPath,'utf8'));}catch(_){}index[hash]=String(siteUrl||'asian-photo-cache');fs.writeFileSync(indexPath,JSON.stringify(index));return true;
 }catch(_){return false;}
});
ipcMain.handle('site-thumbnail:get', async (_event, pageUrl) => {
 try {
  const dir=imageCacheDir();const indexPath=path.join(dir,'cache-index.json');let index={};try{index=JSON.parse(fs.readFileSync(indexPath,'utf8'));}catch(_){}
  const hash=Object.keys(index).find(key=>index[key]===String(pageUrl||''));if(!hash)return null;
  const file=fs.readdirSync(dir).find(name=>name.startsWith(hash+'.'));if(!file)return null;
  const ext=path.extname(file).toLowerCase();const mime=({'.jpg':'image/jpeg','.png':'image/png','.webp':'image/webp','.gif':'image/gif','.avif':'image/avif','.bmp':'image/bmp'})[ext]||'image/jpeg';
  return 'data:'+mime+';base64,'+fs.readFileSync(path.join(dir,file)).toString('base64');
 }catch(_){return null;}
});
ipcMain.handle('site-thumbnail:fetch', async (_event, pageUrl) => {
 try {
  const dataUrl=await fetchBackgroundImage(String(pageUrl||''));if(!dataUrl)return null;
  const match=/^data:(image\\/(?:jpeg|png|webp|gif|avif|bmp));base64,([A-Za-z0-9+/=]+)$/i.exec(dataUrl);if(!match)return null;
  const bytes=Buffer.from(match[2],'base64');if(!bytes.length||bytes.length>5*1024*1024)return null;
  const dir=imageCacheDir();fs.mkdirSync(dir,{recursive:true});const hash=crypto.createHash('sha256').update(bytes).digest('hex');
  const ext=({'image/jpeg':'.jpg','image/png':'.png','image/webp':'.webp','image/gif':'.gif','image/avif':'.avif','image/bmp':'.bmp'})[match[1].toLowerCase()]||'.img';
  const target=path.join(dir,hash+ext);if(!fs.existsSync(target))fs.writeFileSync(target,bytes,{flag:'wx'});
  const indexPath=path.join(dir,'cache-index.json');let index={};try{index=JSON.parse(fs.readFileSync(indexPath,'utf8'));}catch(_){}index[hash]=String(pageUrl||'');fs.writeFileSync(indexPath,JSON.stringify(index));
  return dataUrl;
 }catch(_){return null;}
});
ipcMain.handle('background:get-cached-images', async () => {
 try {
  const dir=imageCacheDir();if(!fs.existsSync(dir))return [];
  const indexPath=path.join(dir,'cache-index.json');let index={};try{index=JSON.parse(fs.readFileSync(indexPath,'utf8'));}catch(_){}
  const files=fs.readdirSync(dir).filter(name=>/^[a-f0-9]{64}\.(?:jpg|png|webp|gif|avif|bmp)$/i.test(name)).map(name=>({name,mtime:fs.statSync(path.join(dir,name)).mtimeMs})).sort((a,b)=>b.mtime-a.mtime).slice(0,8);
  return files.map(({name})=>{const ext=path.extname(name).toLowerCase();const mime=({'.jpg':'image/jpeg','.png':'image/png','.webp':'image/webp','.gif':'image/gif','.avif':'image/avif','.bmp':'image/bmp'})[ext]||'image/jpeg';return {source:'data:'+mime+';base64,'+fs.readFileSync(path.join(dir,name)).toString('base64'),siteUrl:index[name.slice(0,64)]||'asian-photo-cache'};});
 }catch(_){return [];}
});
ipcMain.handle('background:delete-image', async (_event, dataUrl) => {
 try {
  const match=/^data:(image\/(?:jpeg|png|webp|gif|avif|bmp));base64,([A-Za-z0-9+/=]+)$/i.exec(String(dataUrl||''));if(!match)return false;
  const bytes=Buffer.from(match[2],'base64');if(!bytes.length||bytes.length>5*1024*1024)return false;
  const hash=crypto.createHash('sha256').update(bytes).digest('hex');const dir=imageCacheDir();if(!fs.existsSync(dir))return true;
  for(const name of fs.readdirSync(dir))if(name.startsWith(hash+'.'))fs.unlinkSync(path.join(dir,name));
  const indexPath=path.join(dir,'cache-index.json');let index={};try{index=JSON.parse(fs.readFileSync(indexPath,'utf8'));}catch(_){}delete index[hash];fs.writeFileSync(indexPath,JSON.stringify(index));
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
app.whenReady().then(()=>{app.setAppUserModelId('com.a2220gif.lifenavigation.desktop');privateServer=createPrivateServer({app});createWindow();app.on('activate',()=>{if(BrowserWindow.getAllWindows().length===0)createWindow();});});
app.on('window-all-closed',()=>{if(process.platform!=='darwin')app.quit();});
app.on('before-quit',()=>{try{privateServer?.server.close();}catch(_){}});
