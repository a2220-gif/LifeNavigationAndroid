const MAX_HTML = 2 * 1024 * 1024;
const MAX_IMAGE = 5 * 1024 * 1024;
const TIMEOUT = 12000;

function absolute(value, base) {
  if (!value) return null;
  value = value.trim().replace(/^['"]|['"]$/g, '');
  if (!value || /^(data:|blob:|javascript:|#)/i.test(value)) return null;
  try { const u = new URL(value, base); return /^https?:$/.test(u.protocol) ? u.href : null; }
  catch (_) { return null; }
}
function candidatesFrom(html, base) {
  const out = [], seen = new Set();
  const add = value => { const u = absolute(value, base); if (u && !/(?:avatar|logo|icon|sprite|banner|emoji|badge|button|qrcode|favicon|placeholder|loading|tracking|pixel)(?:[._/?=-]|$)/i.test(u) && !seen.has(u)) { seen.add(u); out.push(u); } };
  const tags = html.match(/<(?:meta|img|source|link)\b[^>]*>/gi) || [];
  for (const tag of tags) {
    const attrs = {};
    for (const m of tag.matchAll(/([\w:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))/g)) attrs[m[1].toLowerCase()] = m[2] ?? m[3] ?? m[4] ?? '';
    const tagName = /^<\s*(\w+)/.exec(tag)?.[1]?.toLowerCase();
    if (tagName === 'meta') {
      const key = (attrs.property || attrs.name || '').toLowerCase();
      if (['og:image','og:image:url','twitter:image','twitter:image:src'].includes(key)) add(attrs.content);
    } else if (tagName === 'img' || tagName === 'source') {
      for (const key of ['data-src','data-original','data-lazy-src','data-url','data-image','src']) add(attrs[key]);
      for (const key of ['srcset','data-srcset']) if (attrs[key]) {
        for (const entry of attrs[key].split(',').slice(-3)) add(entry.trim().split(/\s+/)[0]);
      }
    } else if (tagName === 'link' && /image_src/i.test(attrs.rel || '')) add(attrs.href);
    if (out.length >= 60) break;
  }
  if (out.length < 60) for (const m of html.matchAll(/background-image\s*:\s*url\(\s*(['"]?)(.*?)\1\s*\)/gi)) {
    add(m[2]); if (out.length >= 60) break;
  }
  return out;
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
async function fetchBackgroundImage(pageUrl) {
  try {
    const page = new URL(pageUrl);
    if (!/^https?:$/.test(page.protocol)) return null;
    const response = await fetchWithTimeout(page.href, { headers: {
      'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124 Safari/537.36',
      'Accept': 'text/html,application/xhtml+xml'
    }});
    if (!response.ok || !/html/i.test(response.headers.get('content-type') || '')) return null;
    const html = (await response.text()).slice(0, MAX_HTML);
    const urls = candidatesFrom(html, response.url || page.href);
    for (const imageUrl of urls) {
      try {
        const image = await fetchWithTimeout(imageUrl, { headers: {
          'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124 Safari/537.36',
          'Accept': 'image/avif,image/webp,image/apng,image/*,*/*;q=0.8',
          'Referer': response.url || page.href
        }});
        if (!image.ok) continue;
        const type = (image.headers.get('content-type') || '').split(';')[0].trim().toLowerCase();
        if (!/^image\/(jpeg|png|webp|gif|avif|bmp)$/i.test(type)) continue;
        if (Number(image.headers.get('content-length') || 0) > MAX_IMAGE) continue;
        const bytes = Buffer.from(await image.arrayBuffer());
        if (!bytes.length || bytes.length > MAX_IMAGE) continue;
        const size = imageDimensions(bytes);
        if (!size || size.w < 260 || size.h < 180 || size.w / size.h <= 1.18) continue;
        return 'data:' + type + ';base64,' + bytes.toString('base64');
      } catch (_) { }
    }
  } catch (_) { }
  return null;
}
module.exports = { fetchBackgroundImage, candidatesFrom, imageDimensions };
