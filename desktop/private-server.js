const http = require('http');
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const os = require('os');

function createPrivateServer({ app }) {
  const root = path.join(app.getPath('userData'), '私人数据仓库');
  const filesDir = path.join(root, 'files');
  const tokenFile = path.join(root, 'server-token.txt');
  fs.mkdirSync(filesDir, { recursive: true });
  let token;
  try { token = fs.readFileSync(tokenFile, 'utf8').trim(); } catch (_) {}
  if (!/^[a-f0-9]{64}$/.test(token || '')) {
    token = crypto.randomBytes(32).toString('hex');
    fs.writeFileSync(tokenFile, token, { mode: 0o600 });
  }
  const sitesFile = path.join(root, 'sites.json');
  const sitesBackupDir = path.join(root, 'sites-backups');
  const readSites = () => { try { const v = JSON.parse(fs.readFileSync(sitesFile, 'utf8')); return Array.isArray(v) ? v : []; } catch (_) { return []; } };
  const backupSitesIfChanged = nextSites => {
    if (!fs.existsSync(sitesFile)) return;
    let previousText;
    try { previousText = fs.readFileSync(sitesFile, 'utf8'); } catch (_) { return; }
    let unchanged = false;
    try { unchanged = JSON.stringify(JSON.parse(previousText)) === JSON.stringify(nextSites); } catch (_) {}
    if (unchanged) return;
    fs.mkdirSync(sitesBackupDir, { recursive: true });
    const stamp = new Date().toISOString().replace(/[:.]/g, '-');
    fs.writeFileSync(path.join(sitesBackupDir, 'sites-' + stamp + '.json'), previousText);
    const backups = fs.readdirSync(sitesBackupDir).filter(name => /^sites-.*\\.json$/.test(name)).sort();
    while (backups.length > 30) fs.unlinkSync(path.join(sitesBackupDir, backups.shift()));
  };
  const writeJson = (file, value) => {
    const tmp = file + '.tmp';
    fs.writeFileSync(tmp, JSON.stringify(value, null, 2));
    fs.renameSync(tmp, file);
  };
  const readBody = req => new Promise((resolve, reject) => {
    const chunks = []; let size = 0;
    req.on('data', c => { size += c.length; if (size > 70 * 1024 * 1024) { reject(new Error('请求超过70MB限制')); req.destroy(); } else chunks.push(c); });
    req.on('end', () => resolve(Buffer.concat(chunks)));
    req.on('error', reject);
  });
  const server = http.createServer(async (req, res) => {
    res.setHeader('Access-Control-Allow-Origin', '*');
    res.setHeader('Access-Control-Allow-Methods', 'GET,POST,PUT,DELETE,OPTIONS');
    res.setHeader('Access-Control-Allow-Headers', 'Content-Type,Authorization');
    res.setHeader('Cache-Control', 'no-store');
    if (req.method === 'OPTIONS') { res.writeHead(204); return res.end(); }
    const send = (status, value) => { res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8' }); res.end(JSON.stringify(value)); };
    const url = new URL(req.url, 'http://localhost');
    if (url.pathname === '/api/health' && req.method === 'GET') return send(200, { ok: true, app: 'LifeNavigation Private Server', version: 1 });
    if (req.headers.authorization !== 'Bearer ' + token) return send(401, { error: '授权失败，请检查同步密钥' });
    try {
      if (url.pathname === '/api/sites' && req.method === 'GET') return send(200, { sites: readSites() });
      if (url.pathname === '/api/sites' && req.method === 'PUT') {
        const body = JSON.parse((await readBody(req)).toString('utf8'));
        if (!Array.isArray(body.sites) || body.sites.length > 5000) return send(400, { error: '网站数据格式不正确' });
        backupSitesIfChanged(body.sites);
        writeJson(sitesFile, body.sites);
        return send(200, { ok: true, count: body.sites.length });
      }
      if (url.pathname === '/api/files' && req.method === 'GET') {
        const list = fs.readdirSync(filesDir).filter(n => n.endsWith('.json')).map(n => {
          try { const m = JSON.parse(fs.readFileSync(path.join(filesDir, n), 'utf8')); return { id: m.id, name: m.name, type: m.type, size: m.size, savedAt: m.savedAt }; } catch (_) { return null; }
        }).filter(Boolean).sort((a,b) => b.savedAt-a.savedAt);
        return send(200, { files: list });
      }
      if (url.pathname === '/api/files' && req.method === 'POST') {
        const body = JSON.parse((await readBody(req)).toString('utf8'));
        if (!body.name || typeof body.data !== 'string' || body.data.length > 64 * 1024 * 1024) return send(400, { error: '文件内容或名称无效' });
        const bytes = Buffer.from(body.data, 'base64');
        if (bytes.length > 48 * 1024 * 1024) return send(413, { error: '单个文件最大48MB' });
        const hash = crypto.createHash('sha256').update(bytes).digest('hex');
        const id = hash;
        const meta = { id, name: String(body.name).slice(0, 240), type: String(body.type || 'application/octet-stream').slice(0,120), size: bytes.length, savedAt: Number(body.savedAt) || Date.now(), data: body.data };
        writeJson(path.join(filesDir, id + '.json'), meta);
        return send(200, { ok: true, file: { id, name: meta.name, type: meta.type, size: meta.size, savedAt: meta.savedAt } });
      }
      const fileMatch = url.pathname.match(/^\/api\/files\/([a-f0-9]{64})$/);
      if (fileMatch && req.method === 'GET') {
        const file = path.join(filesDir, fileMatch[1] + '.json');
        if (!fs.existsSync(file)) return send(404, { error: '文件不存在' });
        const m = JSON.parse(fs.readFileSync(file, 'utf8')); return send(200, m);
      }
      if (fileMatch && req.method === 'PUT') {
        const file = path.join(filesDir, fileMatch[1] + '.json');
        if (!fs.existsSync(file)) return send(404, { error: '文件不存在' });
        const body = JSON.parse((await readBody(req)).toString('utf8'));
        if (typeof body.name !== 'string' || !body.name.trim()) return send(400, { error: '文件名称无效' });
        const meta = JSON.parse(fs.readFileSync(file, 'utf8'));
        meta.name = body.name.trim().slice(0, 240);
        writeJson(file, meta);
        return send(200, { ok: true, file: { id: meta.id, name: meta.name, type: meta.type, size: meta.size, savedAt: meta.savedAt } });
      }
      if (fileMatch && req.method === 'DELETE') {
        const file = path.join(filesDir, fileMatch[1] + '.json');
        if (fs.existsSync(file)) fs.unlinkSync(file);
        return send(200, { ok: true });
      }
      return send(404, { error: '接口不存在' });
    } catch (e) { return send(400, { error: e.message || '请求处理失败' }); }
  });
  const addresses = [];
  for (const [name, list] of Object.entries(os.networkInterfaces())) {
    for (const item of (list || [])) {
      if (item.family === 'IPv4' && !item.internal && (/tailscale|100\\./i.test(name) || item.address.startsWith('100.'))) addresses.push({ name, address: item.address });
    }
  }
  // Bind only to Tailscale; without it, keep the server local to this PC.
  const bindAddress = addresses.length ? addresses[0].address : '127.0.0.1';
  server.listen(8765, bindAddress);
  const getInfo = () => ({ port: 8765, token, root, addresses, bindAddress, status: server.listening ? 'running' : 'stopped' });
  return { server, getInfo };
}
module.exports = { createPrivateServer };
