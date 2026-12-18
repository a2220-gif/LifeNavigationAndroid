#!/usr/bin/env python3
"""Fetch a small rotating set of openly licensed cosplay/costume backgrounds from Wikimedia Commons.
# Also builds both distributables after each scheduled refresh.

Only public-domain, CC0, CC BY 4.0 and CC BY-SA 4.0 files are eligible.
The crawler does not log in, bypass access controls, or scrape adult-site galleries.
"""
from __future__ import annotations
import hashlib, json, mimetypes, os, re, shutil, time
from urllib.error import HTTPError
from pathlib import Path
from urllib.parse import urlencode
from urllib.request import Request, urlopen

ROOT = Path(__file__).resolve().parents[1]
ANDROID_DIR = ROOT / "app" / "src" / "main" / "assets" / "backgrounds"
DESKTOP_DIR = ROOT / "desktop" / "backgrounds"
API = "https://commons.wikimedia.org/w/api.php"
USER_AGENT = "LifeNavigationBackgroundCrawler/1.0 (https://github.com/a2220-gif/LifeNavigationAndroid; open-license background fetcher)"
MAX_IMAGES = 10
MAX_BYTES = 1200 * 1024
MIN_WIDTH, MIN_HEIGHT = 700, 420
BLOCKED = re.compile(r"\b(nude|nudity|porn|pornographic|erotic|sexually explicit|sexual content|xxx)\b", re.I)
SEARCH_TERMS = ["cosplay", "cosplay costume", "costume photography"]

def request(url: str, accept: str = "*/*") -> tuple[bytes, str]:
    for attempt in range(4):
        req = Request(url, headers={"User-Agent": USER_AGENT, "Accept": accept})
        try:
            with urlopen(req, timeout=25) as response:
                data = response.read(6 * 1024 * 1024 + 1)
                return data, response.headers.get("Content-Type", "").split(";")[0].lower()
        except HTTPError as exc:
            if exc.code not in (429, 500, 502, 503, 504) or attempt == 3:
                raise
            delay = int(exc.headers.get("Retry-After", 0) or (2 ** (attempt + 1)))
            print("Rate limited; retrying in", delay, "seconds")
            time.sleep(min(delay, 20))

def plain(meta: dict, key: str) -> str:
    return re.sub(r"<[^>]+>", "", str(meta.get(key, {}).get("value", ""))).strip()

def allowed_license(meta: dict) -> bool:
    name = plain(meta, "LicenseShortName").lower().replace("-", " ")
    url = plain(meta, "LicenseUrl").lower()
    if any(x in name for x in ("noncommercial", "no derivatives", "nc", "nd")):
        return False
    if "public domain" in name or "cc0" in name:
        return True
    return "cc by" in name and (
        "creativecommons.org/licenses/by/" in url or
        "creativecommons.org/licenses/by-sa/" in url
    )

def main() -> None:
    ANDROID_DIR.mkdir(parents=True, exist_ok=True)
    DESKTOP_DIR.mkdir(parents=True, exist_ok=True)
    manifest_path = ANDROID_DIR / "manifest.json"
    old = []
    if manifest_path.exists():
        try: old = json.loads(manifest_path.read_text("utf-8"))
        except Exception: old = []
    entries = {item.get("sha256"): item for item in old if item.get("sha256")}
    for term in SEARCH_TERMS:
        if len(entries) >= MAX_IMAGES: break
        params = {
            "action": "query", "format": "json", "formatversion": "2",
            "generator": "search", "gsrnamespace": "6", "gsrlimit": "30",
            "gsrsearch": term,
            "prop": "imageinfo|categories",
            "iiprop": "url|size|extmetadata", "iiurlwidth": "1200",
            "cllimit": "30", "iiextmetadatafilter": "LicenseShortName|LicenseUrl|Artist|Credit"
        }
        try:
            raw, _ = request(API + "?" + urlencode(params), "application/json")
            pages = json.loads(raw).get("query", {}).get("pages", [])
            print("Search", term, "returned", len(pages), "file records")
        except Exception as exc:
            print("Commons query failed:", exc)
            continue
        for page in pages:
            if len(entries) >= MAX_IMAGES: break
            title = page.get("title", "")
            cats = " ".join(c.get("title", "") for c in page.get("categories", []))
            if BLOCKED.search(title + " " + cats):
                print("Filtered explicit category/title:", title)
                continue
            info = (page.get("imageinfo") or [{}])[0]
            width, height = int(info.get("width", 0)), int(info.get("height", 0))
            if width < MIN_WIDTH or height < MIN_HEIGHT or width / max(height, 1) < 1.05:
                continue
            meta = info.get("extmetadata", {})
            print("Candidate metadata:", title, width, height, plain(meta, "LicenseShortName"), plain(meta, "LicenseUrl"))
            if not allowed_license(meta):
                print("License not approved:", title, plain(meta, "LicenseShortName"), plain(meta, "LicenseUrl"))
                continue
            url = info.get("thumburl") or info.get("url")
            if not url or not url.startswith("https://upload.wikimedia.org/"): continue
            try:
                time.sleep(1.2)
                data, mime = request(url, "image/avif,image/webp,image/jpeg,image/png")
                if len(data) < 12000 or len(data) > MAX_BYTES:
                    print("Image size outside limit:", title, len(data))
                    continue
                ext = mimetypes.guess_extension(mime) or Path(url.split("?")[0]).suffix.lower()
                if ext not in (".jpg", ".jpeg", ".png", ".webp"): continue
                digest = hashlib.sha256(data).hexdigest()
                if digest in entries: continue
                filename = digest + ext
                (ANDROID_DIR / filename).write_bytes(data)
                entries[digest] = {
                    "file": filename,
                    "sha256": digest,
                    "sourcePage": info.get("descriptionurl", ""),
                    "sourceFile": title,
                    "license": plain(meta, "LicenseShortName"),
                    "licenseUrl": plain(meta, "LicenseUrl"),
                    "artist": plain(meta, "Artist"),
                    "credit": plain(meta, "Credit"),
                    "width": width,
                    "height": height
                }
                print("Added", title, filename, entries[digest]["license"])
                time.sleep(0.4)
            except Exception as exc:
                print("Skipped image:", title, exc)
    selected = list(entries.values())[:MAX_IMAGES]
    manifest_path.write_text(json.dumps(selected, ensure_ascii=False, indent=2) + "\n", "utf-8")
    js = "window.LIFE_NAV_BACKGROUND_MANIFEST = " + json.dumps(
        [{"file": x["file"], "sourcePage": x.get("sourcePage", ""), "license": x.get("license", ""), "artist": x.get("artist", "")} for x in selected],
        ensure_ascii=False, separators=(",", ":")
    ) + ";\n"
    (ANDROID_DIR / "manifest.js").write_text(js, "utf-8")
    for item in selected:
        source = ANDROID_DIR / item["file"]
        if source.exists():
            shutil.copy2(source, DESKTOP_DIR / item["file"])
    (DESKTOP_DIR / "manifest.js").write_text(js, "utf-8")
    (DESKTOP_DIR / "manifest.json").write_text(manifest_path.read_text("utf-8"), "utf-8")
    print("Background library contains", len(selected), "licensed images")

if __name__ == "__main__":
    main()
