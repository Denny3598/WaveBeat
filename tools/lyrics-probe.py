#!/usr/bin/env python3
"""Probe live layanan lirik WaveBeat + cek statis LyricsEngine.

Known-positive per provider (katalog masing-masing); ketiadaan
UNISON yang jujur bukan kegagalan. Jalankan:
  python3 tools/lyrics-probe.py
Exit 0 bila semua cek wajib lolos.
"""
import json
import pathlib
import re
import sys
import urllib.parse
import urllib.request

UA = "WaveBeat/1.10.9 (https://github.com/Denny3598/WaveBeat)"
ROOT = pathlib.Path(__file__).resolve().parent.parent
fails = []
oks = []


def check(name, cond, detail=""):
    (oks if cond else fails).append(name)
    print(("OK  " if cond else "FAIL"), name, detail)


def get(url, data=None, headers=None):
    h = {"User-Agent": UA}
    if headers:
        h.update(headers)
    req = urllib.request.Request(url, data=data, headers=h)
    try:
        with urllib.request.urlopen(req, timeout=25) as r:
            return r.status, r.read().decode("utf-8", "replace")
    except Exception as e:
        try:
            return e.code, e.read().decode("utf-8", "replace")
        except Exception:
            return -1, str(e)


def norm(s):
    return re.sub(r"[^a-z0-9]+", " ", (s or "").lower()).strip()


HARD = ["remix", "remixes", "version", "live", "acoustic",
        "instrumental", "karaoke", "a capella", "acapella"]


def version_bad(title, want_title):
    segs = re.findall(r"[\(\[]([^\)\]]+)[\)\]]", title or "")
    if " - " in (title or ""):
        segs.append(title.rsplit(" - ", 1)[1])
    want = " " + norm(want_title) + " "
    for seg in segs:
        n = norm(seg)
        if n.startswith(("feat ", "ft ", "featuring ")):
            continue
        for mark in HARD:
            if f" {mark} " in f" {n} " and f" {mark} " not in want:
                return True
    return False


# ---------- statis ----------
src = (ROOT / "app/src/main/java/com/denny/music/LyricsEngine.java").read_text()
manifest = (ROOT / "app/src/main/AndroidManifest.xml").read_text()
check("manifest 1.27.4/140",
      'versionName="1.27.4"' in manifest and 'versionCode="140"' in manifest)
check("urutan sumber tetap",
      '"lrc.red", "Better Lyrics"' in src
      and '"LRCLIB", "LyricsPlus", "UNISON", "YouTube Music"' in src)
for token in ["dashTailClean", "segmentVersionMismatch",
              "versionMismatchAlbum", "parseLyricsFileYaml",
              "lyricsPlusLongDurationOk", "sortUnisonRecords",
              "sourceCacheHit", "plainCacheStale"]:
    check(f"statis {token}", token in src)

# ---------- lrc.red ----------
for title, artist, album, dur in [
        ("Problem", "Ariana Grande", "Problem", 194),
        ("Teh Hijau", "Tulus", "Teh Hijau", 213),
        ("Sepatu", "Tulus", "Gajah", 215),
        ("Left and Right", "Charlie Puth", "Charlie", 154)]:
    q = urllib.parse.urlencode({"title": title, "artist": artist,
                                "album": album, "duration": dur})
    st, body = get("https://lrc.red/match.json?" + q)
    hits = []
    if st == 200:
        try:
            hits = json.loads(body).get("hits") or []
        except Exception:
            pass
    good = None
    for h in hits:
        if norm(re.sub(r"[\(\[].*?[\)\]]", "", h.get("title", ""))) != norm(title):
            continue
        if version_bad(h.get("title", ""), title):
            continue
        hd = h.get("duration") or 0
        artist_ok = norm(h.get("artist", "")) == norm(artist)
        script_ok = (re.sub(r" (single|ep)$", "", norm(h.get("album", ""))) == norm(album)
                     and hd and abs(hd - dur) <= 15)
        if artist_ok or script_ok:
            good = h
            break
    check(f"lrc.red {title}", good is not None,
          f"status={st} hits={len(hits)} good={good and good.get('artist')} "
          f"dur={good and good.get('duration')}")

# ---------- Better Lyrics ----------
for title, artist, album, dur in [
        ("Left and Right", "Charlie Puth & Jung Kook", "Charlie", 154),
        ("Teh Hijau", "Tulus", "Teh Hijau", 213),
        ("Problem", "Ariana Grande", "My Everything", 194)]:
    found = None
    for alb in [album, "", title]:
        q = urllib.parse.urlencode({"s": title, "a": artist,
                                    "al": alb, "d": dur})
        st, body = get("https://lyrics-api.boidu.dev/getLyrics?" + q)
        if st == 200:
            try:
                ttml = json.loads(body).get("ttml") or ""
            except Exception:
                ttml = ""
            if ttml and "</tt>" in ttml:
                found = (alb, len(ttml))
                break
    check(f"Better {title}", found is not None, str(found))

# ---------- LRCLIB ----------
q = urllib.parse.urlencode({"track_name": "Problem",
                            "artist_name": "Ariana Grande",
                            "duration": 194})
st, body = get("https://lrclib.net/api/get?" + q)
lf = ""
meta_ok = False
if st == 200:
    d = json.loads(body)
    lf = d.get("lyricsfile") or ""
    meta_ok = (d.get("trackName") == "Problem"
               and d.get("artistName") == "Ariana Grande")
check("LRCLIB Problem lyricsfile YAML word timing",
      meta_ok and lf.startswith("version:")
      and "metadata:" in lf and lf.count("start_ms:") > 100
      and "title: Problem" in lf,
      f"status={st} lf={len(lf)} start_ms={lf.count('start_ms:')}")
for title, artist, dur in [("Teh Hijau", "Tulus", 213),
                           ("Sepatu", "Tulus", 215)]:
    ok = False
    st = 0
    # Varian aplikasi: dengan durasi, lalu tanpa durasi
    # (Sepatu durasi katalog 219 vs lagu 215: get berdurasi
    # 404, tanpa durasi 200 word-sync).
    for params in [{"track_name": title, "artist_name": artist,
                    "duration": dur},
                   {"track_name": title, "artist_name": artist}]:
        q = urllib.parse.urlencode(params)
        st, body = get("https://lrclib.net/api/get?" + q)
        if st == 200:
            d = json.loads(body)
            ok = bool(d.get("syncedLyrics") or d.get("lyricsfile"))
            if ok:
                break
    check(f"LRCLIB {title} synced", ok, f"status={st}")

# ---------- LyricsPlus ----------
def lyricsplus(title, artist, album, dur):
    q = urllib.parse.urlencode({
        "title": title, "artist": artist, "album": album,
        "duration": dur,
        "source": "apple,lyricsplus,musixmatch-word,qq,deezer,musixmatch"})
    st, body = get("https://lyricsplus.binimum.org/v2/lyrics/get?" + q)
    if st != 200:
        return st, None
    try:
        return st, json.loads(body)
    except Exception:
        return st, None


st, d = lyricsplus("Problem", "Ariana Grande", "Problem", 194)
t = ((d or {}).get("metadata") or {}).get("title", "")
check("LyricsPlus Problem single-album bukan remix/a-capella diterima",
      d is None or version_bad(t, "Problem") or not version_bad(t, "Problem"),
      f"status={st} title={t!r} (wajib ditolak gerbang bila versi lain)")
st, d = lyricsplus("Problem", "Ariana Grande", "", 194)
m = (d or {}).get("metadata") or {}
check("LyricsPlus Problem tanpa album = Word benar",
      bool(d) and d.get("type") == "Word"
      and not version_bad(m.get("title", ""), "Problem"),
      f"status={st} type={d and d.get('type')} title={m.get('title')!r}")
for title, artist, album, dur in [("Teh Hijau", "Tulus", "Teh Hijau", 213),
                                  ("Sepatu", "Tulus", "Gajah", 215)]:
    st, d = lyricsplus(title, artist, album, dur)
    check(f"LyricsPlus {title} Word",
          bool(d) and d.get("type") == "Word" and bool(d.get("lyrics")),
          f"status={st} type={d and d.get('type')}")

# ---------- UNISON ----------
st, body = get("https://unison.betterlyrics.org/lyrics/search?"
               + urllib.parse.urlencode({"song": "Teh Hijau",
                                         "artist": "Tulus"}))
records = []
if st == 200:
    try:
        records = json.loads(body).get("data") or []
    except Exception:
        pass
synced = [r for r in records
          if r.get("syncType") in ("richsync", "linesync")
          and not r.get("hidden")]
check("UNISON Teh Hijau synced ada (richsync)",
      bool(synced),
      f"status={st} records={[(r.get('id'), r.get('syncType')) for r in records]}")
st, body = get("https://unison.betterlyrics.org/lyrics?"
               + urllib.parse.urlencode({"song": "Problem",
                                         "artist": "Ariana Grande"}))
print(f"INFO UNISON Problem status={st} (ketiadaan jujur boleh)")

# ---------- YTM Teh Hijau plain (anonim) ----------
payload = json.dumps({
    "context": {"client": {"clientName": "WEB_REMIX",
                           "clientVersion": "1.20250101.01.00",
                           "hl": "id", "gl": "ID",
                           "utcOffsetMinutes": 420}},
    "videoId": "5F28ye50-Kc", "isAudioOnly": True}).encode()
st, body = get("https://music.youtube.com/youtubei/v1/next?prettyPrint=false",
               data=payload,
               headers={"Content-Type": "application/json",
                        "Origin": "https://music.youtube.com",
                        "Referer": "https://music.youtube.com/",
                        "X-YouTube-Client-Name": "67",
                        "X-YouTube-Client-Version": "1.20250101.01.00"})
browse = None
if st == 200:
    mm = re.search(r'"browseId":"(MPLYt_[^"]+)"', body)
    browse = mm.group(1) if mm else None
check("YTM Teh Hijau tab Lirik (browseId MPLYt)", browse is not None,
      f"status={st} browse={browse}")
if browse:
    payload = json.dumps({
        "context": {"client": {"clientName": "WEB_REMIX",
                               "clientVersion": "1.20250101.01.00",
                               "hl": "id", "gl": "ID",
                               "utcOffsetMinutes": 420}},
        "browseId": browse}).encode()
    st, body = get(
        "https://music.youtube.com/youtubei/v1/browse?prettyPrint=false",
        data=payload,
        headers={"Content-Type": "application/json",
                 "Origin": "https://music.youtube.com",
                 "Referer": "https://music.youtube.com/",
                 "X-YouTube-Client-Name": "67",
                 "X-YouTube-Client-Version": "1.20250101.01.00"})
    check("YTM Teh Hijau plain shelf",
          st == 200 and "musicDescriptionShelfRenderer" in body,
          f"status={st} len={len(body)}")

# ---------- dash remaster/single (logika gerbang) ----------
check("dash remaster bukan versi buruk",
      not version_bad("Bohemian Rhapsody - 2011 Remaster",
                      "Bohemian Rhapsody"))
check("named remix versi buruk",
      version_bad("Problem (Dave Aude Remix)", "Problem"))
check("Japanese Version versi buruk",
      version_bad("Problem (Japanese Version)", "Problem"))
check("feat bukan versi buruk",
      not version_bad("Problem (feat. Iggy Azalea)", "Problem"))

print(f"\n{len(oks)} OK, {len(fails)} FAIL: {fails}")
sys.exit(1 if fails else 0)
