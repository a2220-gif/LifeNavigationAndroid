const MAX_HTML = 3 * 1024 * 1024;
const MAX_IMAGE = 5 * 1024 * 1024;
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
  const tags = html.match(/<(?:meta|img|source|link)\b[^>]*>/gi) || [];
  for (const tag of tags) {
    const attrs = {};
    for (const m of tag.matchAll(/([\w:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))/g)) attrs[m[1].toLowerCase()] = m[2] ?? m[3] ?? m[4] ?? '';
    const tagName = /^<\s*(\w+)/.exec(tag)?.[1]?.toLowerCase();
    const key = (attrs.property || attrs.name || attrs.rel || '').toLowerCase();
    const hint = tag + ' ' + (attrs.alt || '') + ' ' + (attrs.title || '') + ' ' + (attrs.class || '') + ' ' + (attrs.id || '');
    if (tagName === 'meta') {
      if (/image|thumbnail|poster/.test(key)) add(attrs.content, hint + ' ' + key);
    } else if (tagName === 'img' || tagName === 'source') {
      for (const attr of ['data-src','data-original','data-original-src','data-lazy-src','data-lazy','data-url','data-image','data-img','data-echo','data-cfsrc','data-ks-lazyload','data-actualsrc','data-zoom-image','data-flickity-lazyload','src']) add(attrs[attr], hint);
      for (const attr of ['srcset','data-srcset']) if (attrs[attr]) {
        for (const entry of attrs[attr].split(',')) add(entry.trim().split(/\s+/)[0], hint);
      }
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
    if (!size || size.w < 700 || size.h < 450 || size.w / size.h <= 1.18) return null;
    return { data: 'data:' + type + ';base64,' + bytes.toString('base64'), area: size.w * size.h };
  } catch (_) { return null; }
}

async function fetchBackgroundImage(pageUrl) {
  try {
    const page = new URL(pageUrl);
    if (!/^https?:$/.test(page.protocol)) return null;
    const response = await fetchWithTimeout(page.href, { headers: {
      'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131 Safari/537.36',
      'Accept': 'text/html,application/xhtml+xml',
      'Accept-Language': 'zh-CN,zh;q=0.9,en;q=0.8'
    }});
    if (!response.ok || !/html/i.test(response.headers.get('content-type') || '')) return null;
    const html = (await response.text()).slice(0, MAX_HTML);
    const urls = candidatesFrom(html, response.url || page.href);
    for (let i = 0; i < urls.length; i += 16) {
      const batch = await Promise.all(urls.slice(i, i + 16).map(item => fetchOneImage(item.url, response.url || page.href).then(result => result ? { ...result, relevance: item.score } : null)));
      const valid = batch.filter(Boolean).sort((a, b) => (b.relevance * 100000000 + b.area) - (a.relevance * 100000000 + a.area));
      if (valid.length) return valid[0].data;
    }
  } catch (_) { }
  return null;
}

module.exports = { fetchBackgroundImage, candidatesFrom, imageDimensions };
