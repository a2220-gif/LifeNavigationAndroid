
const { app, BrowserWindow, shell, ipcMain } = require('electron');
const path = require('path');

function extractImages(html, base) {
  const result = new Set();
  const tags = html.match(/<img\b[^>]*>/gi) || [];
  for (const tag of tags) {
    const attrs = {};
    for (const m of tag.matchAll(/([\w:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))/g)) attrs[m[1].toLowerCase()] = m[2] ?? m[3] ?? m[4] ?? '';
    const values = [attrs['data-src'], attrs['data-original'], attrs['data-lazy-src'], attrs.src];
    if (attrs.srcset) values.push(attrs.srcset.split(',').pop().trim().split(/\s+/)[0]);
    for (const value of values) {
      if (!value || /^(data:|blob:|javascript:)/i.test(value)) continue;
      try { const u = new URL(value, base); if (u.protocol === 'https:' || u.protocol === 'http:') result.add(u.href); } catch (_) {}
    }
  }
  return [...result].slice(0, 18);
}
ipcMain.handle('background:get-images', async (_event, pageUrl) => {
  try {
    const u = new URL(pageUrl);
    if (!['http:', 'https:'].includes(u.protocol)) return [];
    const r = await fetch(u.href, {redirect:'follow', signal:AbortSignal.timeout(9000), headers:{'User-Agent':'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120 Safari/537.36','Accept':'text/html,application/xhtml+xml'}});
    if (!r.ok || !/html/i.test(r.headers.get('content-type') || '')) return [];
    return extractImages((await r.text()).slice(0, 1500000), r.url || u.href);
  } catch (_) { return []; }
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
