const MAX_HTML = 3 * 1024 * 1024;
const MAX_IMAGE = 20 * 1024 * 1024;
const TIMEOUT = 9000;
const MAX_CANDIDATES = 600;

function absolute(value, base) {
  if (!value) return null;
  value = value.trim().replace(/^['"]|['"]$/g, '').replace(/&amp;/g, '&');
  if (!value || /^(data:|blob:|javascript:|#)/i.test(value)) return null;
  try { const u = new URL(value, base); return /^https?:$/.test(u.protocol) ? u.href : null; }
  catch (_) { return null; }
}

function relevanceScore(text) {
  const s = String(text || '').toLowerCase();
  let score = 0;
  for (const word of ['asian','korean','japanese','chinese','taiwan','gravure','cosplay','coser','model','portrait','photo book','photobook','gallery','写真','写真集','人像','模特','sexy','glamour','lingerie','swimsuit','bikini','underwear','erotic','nude','uncensored']) if (s.includes(word)) score += 5;
  for (const word of ['hero','featured','main-image','mainvisual','primary-image','gallery-item','photo-item','portrait','large']) if (s.includes(word)) score += 8;
  for (const word of ['thumbnail','thumb','small','mini','preview','avatar','profile-icon']) if (s.includes(word)) score -= 12;
  for (const word of ['logo','icon','sprite','emoji','badge','button','qrcode','favicon','placeholder','loading','tracking','pixel','banner','ad-']) if (s.includes(word)) score -= 30;
  return score;
}

function candidatesFrom(html, base) {
  const ranked = new Map();
  const add = (value, hint = '') => {
    const u = absolute(value, base);
    if (!u || /(?:avatar|logo|icon|sprite|emoji|badge|button|qrcode|favicon|placeholder|loading|tracking|pixel)(?:[._/?=-]|$)/i.test(u)) return;
    const score = relevanceScore(String(hint) + ' ' + u);
    if (!ranked.has(u) || ranked.get(u) < score) ranked.set(u, score);
  };
  const tags = html.match(/<(?:meta|img|source|link|video|a)\b[^>]*>/gi) || [];
  for (const tag of tags) {
    const attrs = {};
    for (const m of tag.matchAll(/([\w:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))/g)) attrs[m[1].toLowerCase()] = m[2] ?? m[3] ?? m[4] ?? '';
    const tagName = /^<\s*(\w+)/.exec(tag)?.[1]?.toLowerCase();
    const key = (attrs.property || attrs.name || attrs.rel || '').toLowerCase();
    const hint = tag + ' ' + (attrs.alt || '') + ' ' + (attrs.title || '') + ' ' + (attrs.class || '') + ' ' + (attrs.id || '');
    if (tagName === 'meta') {
      if (/image|thumbnail|poster/.test(key)) add(attrs.content, hint + ' ' + key);
    } else if (tagName === 'img' || tagName === 'source' || tagName === 'video') {
      for (const attr of ['data-src','data-original','data-original-src','data-lazy-src','data-lazy','data-url','data-image','data-img','data-echo','data-cfsrc','data-ks-lazyload','data-actualsrc','data-zoom-image','data-flickity-lazyload','data-bg','data-background','data-poster','poster','src']) add(attrs[attr], hint);
      for (const [attr, value] of Object.entries(attrs)) if (attr.startsWith('data-') && /src|image|img|lazy|original|poster|zoom|background/.test(attr)) add(value, hint);
      for (const attr of ['srcset','data-srcset']) if (attrs[attr]) {
        for (const entry of attrs[attr].split(',')) add(entry.trim().split(/\s+/)[0], hint);
      }
    } else if (tagName === 'a') {
      if (/\\.(?:jpe?g|png|webp|gif|avif)(?:[?#]|$)/i.test(attrs.href || '')) add(attrs.href, hint);
    } else if (tagName === 'link' && /image_src|preload/i.test(attrs.rel || '') && /image/i.test(attrs.as || 'image')) add(attrs.href, hint);
    if (ranked.size >= MAX_CANDIDATES) break;
  }
  if (ranked.size < MAX_CANDIDATES) {
    const css = /background(?:-image)?\s*:[^;{}]{0,240}?url\(\s*(['"]?)(.*?)\1\s*\)/gi;
    for (const m of html.matchAll(css)) { add(m[2], m[0]); if (ranked.size >= MAX_CANDIDATES) break; }
  }
  if (ranked.size < MAX_CANDIDATES) {
    const normalized = html.replace(/\\\//g, '/').replace(/&amp;/g, '&');
    const embedded = /["']([^"'\s<>]{8,500}\.(?:jpe?g|png|webp|gif|avif)(?:\?[^"'\s<>]*)?)["']/gi;
    for (const m of normalized.matchAll(embedded)) { add(m[1], m[0]); if (ranked.size >= MAX_CANDIDATES) break; }
  }
  return [...ranked.entries()].sort((a, b) => b[1] - a[1]).map(([url, score]) => ({ url, score }));
}

function discoverPages(html, baseUrl) {
  const base = new URL(baseUrl);
  const found = new Map();
  const anchorTags = html.match(/<a\b[^>]*>/gi) || [];
  for (const tag of anchorTags) {
    const href = /href\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))/i.exec(tag);
    if (!href) continue;
    const raw = href[1] ?? href[2] ?? href[3] ?? '';
    try {
      const u = new URL(raw, base);
      if (!/^https?:$/.test(u.protocol) || u.hostname !== base.hostname) continue;
      if (/\.(?:jpe?g|png|webp|gif|avif|svg|pdf|zip|mp4|mp3|css|js|woff2?)(?:$)/i.test(u.pathname)) continue;
      if (/\/(?:login|logout|register|signup|cart|checkout|account|search)(?:\/|$)/i.test(u.pathname)) continue;
      u.hash = '';
      const value = u.href;
      const score = relevanceScore(tag + ' ' + value) +
        (/gallery|album|photo|picture|model|portrait|cosplay|coser|gravure|写真|相册|图集|作品/i.test(value) ? 20 : 0) +
        (/page=|\/page\//i.test(value) ? 8 : 0);
      if (score > 0 && value !== base.href) found.set(value, Math.max(score, found.get(value) || 0));
    } catch (_) {}
  }
  const frames = html.match(/<iframe\\b[^>]*>/gi) || [];
  for (const tag of frames) {
    const src = /src\\s*=\\s*(?:"([^"]*)"|'([^']*)'|([^\\s>]+))/i.exec(tag);
    if (!src) continue;
    try {
      const u = new URL(src[1] ?? src[2] ?? src[3] ?? '', base);
      if (/^https?:$/.test(u.protocol) && u.hostname === base.hostname) {
        const value = u.href;
        const score = relevanceScore(tag + ' ' + value) + 4;
        if (score > 0) found.set(value, Math.max(score, found.get(value) || 0));
      }
    } catch (_) {}
  }
  return [...found.entries()].sort((a,b) => b[1] - a[1]).slice(0, 24).map(([url]) => url);
}

async function fetchWithTimeout(url, options = {}) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), TIMEOUT);
  try { return await fetch(url, { ...options, signal: controller.signal, redirect: 'follow' }); }
  finally { clearTimeout(timer); }
}

function imageDimensions(b) {
  if (b.length >= 24 && b.toString('ascii', 1, 4) === 'PNG') return { w: b.readUInt32BE(16), h: b.readUInt32BE(20) };
  if (b.length >= 10 && b.toString('ascii', 0, 3) === 'GIF') return { w: b.readUInt16LE(6), h: b.readUInt16LE(8) };
  if (b.length >= 30 && b.toString('ascii', 0, 4) === 'RIFF' && b.toString('ascii', 8, 12) === 'WEBP') {
    const kind = b.toString('ascii', 12, 16);
    if (kind === 'VP8X') return { w: 1 + b.readUIntLE(24, 3), h: 1 + b.readUIntLE(27, 3) };
    if (kind === 'VP8L' && b[20] === 0x2f && b.length >= 25) {
      const bits = b.readUInt32LE(21);
      return { w: 1 + (bits & 0x3fff), h: 1 + ((bits >>> 14) & 0x3fff) };
    }
    if (kind === 'VP8 ') {
      const marker = b.indexOf(Buffer.from([0x9d,0x01,0x2a]), 20);
      if (marker >= 0 && marker + 7 <= b.length) return { w: b.readUInt16LE(marker + 3) & 0x3fff, h: b.readUInt16LE(marker + 5) & 0x3fff };
    }
  }
  if (b.length > 4 && b[0] === 0xff && b[1] === 0xd8) {
    let i = 2;
    while (i + 9 < b.length) {
      if (b[i] !== 0xff) { i++; continue; }
      const marker = b[i + 1], len = b.readUInt16BE(i + 2);
      if ([0xc0,0xc1,0xc2,0xc3,0xc5,0xc6,0xc7,0xc9,0xca,0xcb,0xcd,0xce,0xcf].includes(marker)) return { h: b.readUInt16BE(i + 5), w: b.readUInt16BE(i + 7) };
      if (len < 2) break;
      i += 2 + len;
    }
  }
  return null;
}

async function fetchOneImage(imageUrl, referer) {
  try {
    const image = await fetchWithTimeout(imageUrl, { headers: {
      'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131 Safari/537.36',
      'Accept': 'image/avif,image/webp,image/apng,image/*,*/*;q=0.8',
      'Referer': referer,
      'Accept-Language': 'zh-CN,zh;q=0.9,en;q=0.8'
    }});
    if (!image.ok) return null;
    const type = (image.headers.get('content-type') || '').split(';')[0].trim().toLowerCase();
    if (!/^image\/(jpeg|png|webp|gif|avif|bmp)$/i.test(type)) return null;
    if (Number(image.headers.get('content-length') || 0) > MAX_IMAGE) return null;
    const bytes = Buffer.from(await image.arrayBuffer());
    if (!bytes.length || bytes.length > MAX_IMAGE) return null;
    const size = imageDimensions(bytes);
    if (!size || size.w < 1 || size.h < 1 || size.h <= size.w) return null;
    return { data: 'data:' + type + ';base64,' + bytes.toString('base64'), area: size.w * size.h };
  } catch (_) { return null; }
}


async function renderPage(pageUrl) {
  let win = null;
  try {
    const { BrowserWindow } = require('electron');
    win = new BrowserWindow({
      show: false, width: 1280, height: 1800,
      webPreferences: { offscreen: true, backgroundThrottling: false, javascript: true, images: true, contextIsolation: true, sandbox: true }
    });
    win.webContents.setWindowOpenHandler(() => ({ action: 'deny' }));
    const load = win.loadURL(pageUrl, { userAgent: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131 Safari/537.36' });
    await Promise.race([load, new Promise((_, reject) => setTimeout(() => reject(new Error('page load timeout')), 14000))]);
    const script = [
      '(async function(){',
      'for(let i=0;i<5;i++){const h=Math.max(document.body?document.body.scrollHeight:0,document.documentElement?document.documentElement.scrollHeight:0);window.scrollTo(0,Math.min(h,(i+1)*Math.max(600,innerHeight*0.85)));await new Promise(r=>setTimeout(r,500));}',
      'window.scrollTo(0,0);await new Promise(r=>setTimeout(r,350));',
      'const urls=new Set();const add=v=>{if(typeof v==="string"&&/^https?:/i.test(v))urls.add(v);};',
      'for(const e of document.images){add(e.currentSrc);add(e.src);}',
      'for(const e of document.querySelectorAll("source"))add(e.src);',
      'for(const e of document.querySelectorAll("video"))add(e.poster);',
      'for(const e of Array.from(document.querySelectorAll("*")).slice(0,8000)){const b=getComputedStyle(e).backgroundImage;if(b&&b!=="none")for(const m of b.matchAll(/url\\(["]?([^")]+)["]?\\)/g))add(m[1]);}',
      'for(const e of performance.getEntriesByType("resource"))if(/\\.(jpe?g|png|webp|gif|avif)(?:[?#]|$)/i.test(e.name))add(e.name);',
      'return {html:document.documentElement?document.documentElement.outerHTML:"",urls:Array.from(urls)};',
      '})()'
    ].join('');
    return await win.webContents.executeJavaScript(script, true);
  } catch (_) { return null; }
  finally { if (win && !win.isDestroyed()) win.destroy(); }
}

async function fetchBackgroundImage(pageUrl) {
  try {
    const entry = new URL(pageUrl);
    if (!/^https?:$/.test(entry.protocol)) return null;
    const visited = new Set();
    const queue = [entry.href];
    const ranked = new Map();
    const deadline = Date.now() + 35000;
    let pages = 0;
    while (queue.length && pages < 6 && Date.now() < deadline && ranked.size < 360) {
      const current = queue.shift();
      if (!current || visited.has(current)) continue;
      visited.add(current);
      pages++;
      let html = '';
      let base = current;
      try {
        const response = await fetchWithTimeout(current, { headers: {
          'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131 Safari/537.36',
          'Accept': 'text/html,application/xhtml+xml',
          'Accept-Language': 'zh-CN,zh;q=0.9,en;q=0.8'
        }});
        if (response.ok && /html/i.test(response.headers.get('content-type') || '')) {
          html = (await response.text()).slice(0, MAX_HTML);
          base = response.url || current;
        }
      } catch (_) {}
      if (html) for (const item of candidatesFrom(html, base)) {
        if (!ranked.has(item.url) || ranked.get(item.url) < item.score) ranked.set(item.url, item.score);
        if (ranked.size >= 360) break;
      }
      const rendered = await renderPage(base);
      if (!html && !rendered) continue;
      if (rendered) {
        html += ' ' + (rendered.html || '');
        for (const url of rendered.urls || []) if (!ranked.has(url)) ranked.set(url, relevanceScore(url));
        for (const item of candidatesFrom(rendered.html || '', base)) {
          if (!ranked.has(item.url) || ranked.get(item.url) < item.score) ranked.set(item.url, item.score);
        }
      }
      for (const link of discoverPages(html, base)) {
        if (!visited.has(link) && !queue.includes(link) && queue.length < 30) queue.push(link);
      }
      queue.sort((a,b) => relevanceScore(b) - relevanceScore(a));
    }
    const urls = [...ranked.entries()].sort((a,b) => b[1] - a[1]).map(([url, score]) => ({url, score}));
    for (let i = 0; i < urls.length; i += 12) {
      const batch = await Promise.all(urls.slice(i, i + 12).map(item =>
        fetchOneImage(item.url, entry.href).then(result => result ? {...result, relevance: item.score} : null)));
      const valid = batch.filter(Boolean).sort((a,b) =>
        (b.relevance * 100000000 + b.area) - (a.relevance * 100000000 + a.area));
      if (valid.length) return valid[0].data;
    }
  } catch (_) {}
  return null;
}

module.exports = { fetchBackgroundImage, candidatesFrom, imageDimensions, renderPage };
