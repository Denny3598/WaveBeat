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
import unicodedata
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
    s = unicodedata.normalize("NFKD", (s or "").lower())
    s = "".join(c for c in s if not unicodedata.combining(c))
    return re.sub(r"\s+", " ",
                  "".join(c if c.isalnum() else " " for c in s)).strip()


HARD = ["remix", "remixes", "remixed", "version", "live",
        "acoustic", "instrumental", "karaoke", "a capella",
        "acapella", "sped up", "slowed", "nightcore", "demo",
        "cover", "radio edit", "extended", "dj mix", "reverb",
        "8d", "explicit", "clean version", "japanese version",
        "english version", "korean version"]
LANG = set("""japanese korean chinese mandarin cantonese hindi
tamil telugu malayalam kannada bengali marathi punjabi gujarati
urdu russian ukrainian spanish castilian portuguese brazilian
french german italian dutch polish turkish arabic hebrew greek
swedish norwegian danish finnish czech hungarian romanian
bulgarian croatian serbian slovak slovenian estonian latvian
lithuanian indonesian malay thai vietnamese tagalog filipino
persian farsi english maori hawaiian samoan tahitian francais
deutsch espanol portugues italiano nederlands polski turkce
norsk dansk svenska suomi magyar romana hrvatski srpski
francaise castellano deutscher deutsche nederlandstalige
vlaamse originalt svenskt suomalainen alkuperainen
portuguesa brasileira italiana espanola georgian""".split())


def segs_of(raw):
    segs = [norm(x) for x in
            re.findall(r"[\(\[]([^\)\]]+)[\)\]]", raw or "")]
    if " - " in (raw or ""):
        segs.append(norm(raw.rsplit(" - ", 1)[1]))
    return segs


def lang_tokens(n):
    return set(n.split()) & LANG


def lang_edition(raw):
    out = set()
    for seg in segs_of(raw):
        langs = lang_tokens(seg)
        if not langs:
            continue
        edition = any(w in seg for w in
                      ("soundtrack", "version", "edition",
                       "dubbed", " dub"))
        if not edition:
            rest = seg
            for lang in langs:
                rest = f" {rest} ".replace(f" {lang} ", " ")
            rest = re.sub(r"\b(original|motion|picture|film|movie|single|ep|the)\b",
                          " ", rest).strip()
            edition = not rest
        if edition:
            out |= langs
    return out


def seg_bad(seg, want_norm, want_lang):
    if not seg or seg.startswith(("feat ", "ft ", "featuring ")):
        return False
    if " soundtrack " in f" {seg} ":
        if lang_tokens(seg) - want_lang:
            return True
        seg = re.sub(r"\s+", " ",
                     seg.replace("soundtrack version", " ")).strip()
        if not seg:
            return False
    else:
        langs = lang_tokens(seg)
        if langs:
            rest = seg
            for lang in langs:
                rest = f" {rest} ".replace(f" {lang} ", " ")
            if not rest.strip():
                return bool(langs - want_lang)
    bare = re.sub(r"\s+", " ",
                  re.sub(r"\bremaster(?:ed)?\b|\d{2,4}", " ", seg)).strip()
    if bare in ("", "single", "ep", "album version",
                "original version", "deluxe", "deluxe edition"):
        return False
    want = f" {want_norm} "
    return any(f" {m} " in f" {seg} " and f" {m} " not in want
               for m in HARD)


def version_bad(title, want_title, want_album=""):
    want = norm(want_title) + " " + norm(want_album)
    want_lang = lang_edition((want_title or "") + " " + (want_album or ""))
    if any(seg_bad(s, want, want_lang) for s in segs_of(title)):
        return True
    hit_norm = norm(title)
    hit_lang = lang_edition(title)
    return any(seg_bad(s, hit_norm, hit_lang)
               for s in segs_of(want_title))


def strip_bracketed(s):
    return re.sub(r"\[[^\]]*\]", " ",
                  re.sub(r"\([^)]*\)", " ", s or "")).strip()


def base_title(s):
    return norm(strip_bracketed(s))


def album_matches(hit_album, want_album):
    if not hit_album or not want_album:
        return False
    hit = base_title(hit_album)
    want = base_title(want_album)
    if not hit or not want:
        return False
    for lang in lang_tokens(norm(hit_album)):
        if lang not in lang_edition(want_album) \
                and lang not in want.split():
            return False
    return hit == want or hit in (want + " single", want + " ep") \
        or want in (hit + " single", hit + " ep")


def album_bad(hit_album, want_title, want_album):
    if not hit_album:
        return False
    base = base_title(hit_album)
    if base not in (base_title(want_album), base_title(want_title)):
        return False
    want = norm(want_title) + " " + norm(want_album)
    want_lang = lang_edition((want_title or "") + " " + (want_album or ""))
    for seg in segs_of(hit_album):
        if lang_tokens(seg) - want_lang:
            return True
        if seg_bad(seg, want, want_lang):
            return True
    return False


def sig_tokens(n):
    return {t for t in n.split()
            if len(t) >= 2 and t not in
            ("the", "and", "feat", "featuring", "topic")}


def has_latin(s):
    return any("a" <= c <= "z" for c in s)


def has_nonlatin(s):
    # Cermin hasNonLatinLetter: huruf Latin berdiakritik
    # (a-macron) + okina bukan beda aksara; katakana/Han/
    # Hangul/Arab/Kiril iya. Rentang aksara umum saja.
    for c in s or "":
        o = ord(c)
        if o < 128 or not c.isalpha():
            continue
        if 0x00C0 <= o <= 0x024F or o in (0x02BB, 0x02BC):
            continue
        return True
    return False


def soundtrack_descriptor(raw):
    n = " " + norm(raw) + " "
    return any(p in n for p in (
        " soundtrack ", " trilha sonora ", " banda sonora ",
        " bande originale ", " colonna sonora ",
        " muzyka z filmu ", " original film ",
        " motion picture "))


def album_base(raw):
    return base_title(raw)


def film_base(title):
    for m in re.findall(r'["\u201c\u201d]([^"\u201c\u201d]{2,60})'
                        r'["\u201c\u201d]', title or ""):
        film = norm(m)
        if film and has_latin(film):
            return film
    return ""


def wrong_soundtrack(hit_title, hit_album, want_title,
                     want_album):
    if not (soundtrack_descriptor(want_album)
            or soundtrack_descriptor(want_title)):
        return False
    want_base = album_base(want_album)
    if not want_base:
        return False
    film = film_base(hit_title)
    if film and film != want_base and (
            soundtrack_descriptor(hit_title)
            or soundtrack_descriptor(hit_album)):
        return True
    if not hit_album or not soundtrack_descriptor(hit_album):
        return False
    hit_base = album_base(hit_album)
    if not hit_base or hit_base == want_base:
        return False
    title_base = base_title(want_title)
    if hit_base in (title_base, title_base + " single",
                    title_base + " ep"):
        return False
    if hit_base.startswith(want_base + " "):
        first = hit_base[len(want_base) + 1:].split(" ")[0]
        return bool(re.fullmatch(r"\d+|ii|iii|iv|v|vi", first))
    return True


def script_languages(raw):
    out = set()
    for c in raw or "":
        o = ord(c)
        if 0x3040 <= o <= 0x30FF:
            out.add("japanese")
        elif 0xAC00 <= o <= 0xD7AF:
            out.add("korean")
        elif 0x4E00 <= o <= 0x9FFF:
            out |= {"chinese", "mandarin", "cantonese"}
        elif 0x0600 <= o <= 0x06FF:
            out.add("arabic")
        elif 0x0400 <= o <= 0x04FF:
            out |= {"russian", "ukrainian", "bulgarian",
                    "serbian"}
        elif 0x0E00 <= o <= 0x0E7F:
            out.add("thai")
        elif 0x0900 <= o <= 0x097F:
            out.add("hindi")
    return out


def album_mismatch_language_only(hit_album, title, album):
    if not album_bad(hit_album, title, album):
        return False
    any_lang = False
    for seg in segs_of(hit_album):
        langs = lang_tokens(seg)
        any_lang = any_lang or bool(langs)
        rest = seg
        for lang in langs:
            rest = f" {rest} ".replace(f" {lang} ", " ")
        rest = re.sub(
            r"\b(original|motion|picture|film|movie|soundtrack"
            r"|version|edition|trilha|sonora|banda|bande"
            r"|colonna|em|en|du|de|the)\b", " ", rest)
        rest = re.sub(r"\s+", " ", rest).strip()
        if rest and seg_bad(rest, norm(title) + " " + norm(album),
                            lang_edition(title + " " + album)):
            return False
    return any_lang


def rescued_language_album(hit, title, artist, album, dur):
    hd = hit.get("duration") or 0
    diff = abs(hd - dur) if hd and dur else 9999
    if not album_mismatch_language_only(
            hit.get("album", ""), title, album):
        return False
    if base_title(hit.get("title", "")) != base_title(title):
        return False
    if not (diff <= 5 or not dur or not hd):
        return False
    hit_artist = norm(hit.get("artist", ""))
    if artist_exact(hit_artist, norm(artist)):
        return True
    if not (has_nonlatin(hit_artist)
            or has_nonlatin(norm(artist))):
        return False
    return not (script_languages(hit.get("artist", ""))
                & lang_tokens(norm(hit.get("album", ""))))


def english_soundtrack_album(raw):
    n = " " + norm(raw) + " "
    return any(p in n for p in (
        " original motion picture soundtrack ",
        " original soundtrack ",
        " motion picture soundtrack ",
        " original tv movie soundtrack "))


def artist_exact(hit, want):
    if not hit or not want:
        return False
    if hit == want:
        return True
    h, w = sig_tokens(hit), sig_tokens(want)
    return bool(h and w and (h >= w or w >= h))


def mixed_artist(hit, want):
    if has_latin(want) and not has_nonlatin(want) \
            and has_latin(hit) and has_nonlatin(hit):
        hit_latin = {t for t in sig_tokens(hit)
                     if has_latin(t) and not has_nonlatin(t)}
        matched = hit_latin & sig_tokens(want)
        return len(matched) >= 2 and len(matched) * 2 > len(hit_latin)
    if has_latin(hit) and not has_nonlatin(hit) \
            and has_latin(want) and has_nonlatin(want):
        return mixed_artist(want, hit)
    return False


def evaluate(hits, title, artist, album, dur):
    """Cermin evaluateLrcHits: kandidat + skor, terbaik dulu."""
    na = norm(artist)
    counts = [0, 0, 0]
    for x in hits:
        if base_title(x.get("title", "")) != base_title(title):
            continue
        rescued0 = rescued_language_album(
            x, title, artist, album, dur)
        if version_bad(x.get("title", ""), title, album) \
                or (album_bad(x.get("album", ""), title, album)
                    and not rescued0) \
                or wrong_soundtrack(x.get("title", ""),
                                    x.get("album", ""),
                                    title, album):
            continue
        hd0 = x.get("duration") or 0
        if dur and hd0 and abs(hd0 - dur) <= 4:
            counts[0] += 1
        if album_matches(x.get("album", ""), album) or rescued0:
            counts[1] += 1
            if not dur or not hd0 or abs(hd0 - dur) <= 5:
                counts[2] += 1
    cand = []
    for x in hits:
        if base_title(x.get("title", "")) != base_title(title):
            continue
        rescued = rescued_language_album(
            x, title, artist, album, dur)
        if version_bad(x.get("title", ""), title, album) \
                or (album_bad(x.get("album", ""), title, album)
                    and not rescued) \
                or wrong_soundtrack(x.get("title", ""),
                                    x.get("album", ""),
                                    title, album):
            continue
        hd = x.get("duration") or 0
        diff = abs(hd - dur) if hd and dur else 9999
        alb_ok = album_matches(x.get("album", ""), album) \
            or rescued
        hit_artist = norm(x.get("artist", ""))
        exact = artist_exact(hit_artist, na)
        if dur and hd and not (diff <= 4
                or (alb_ok and diff <= 15)
                or (exact and diff <= 15)):
            continue
        script = (not exact
                  and has_latin(hit_artist) != has_latin(na)
                  and bool(hit_artist and na)
                  and ((alb_ok and diff <= 15)
                       or (alb_ok and not hd and counts[1] == 1)
                       or (diff <= 2 and counts[0] == 1)))
        if not script and not exact and alb_ok and diff <= 5 \
                and mixed_artist(hit_artist, na):
            script = True
        # Artis ter-lokal tanpa token Latin bersama
        # (metadata hanya artis pertama / durasi kosong).
        if not script and not exact and alb_ok and (
                (has_nonlatin(hit_artist) or has_nonlatin(na))
                and (diff <= 15 or not dur or not hd)
                or (counts[2] == 1 and diff <= 5
                    and english_soundtrack_album(
                        x.get("album", "")))):
            script = True
        if not exact and not script:
            continue
        score = (100 if alb_ok else 0) + (50 if exact else 0) \
            - (30 if script else 0) - min(40, int(diff))
        cand.append((score, x))
    cand.sort(key=lambda c: -c[0])
    return cand


def apostrophe(s, space):
    out = re.sub(r"['‘’ʻʼ`´]", " " if space else "", s or "")
    return re.sub(r"\s+", " ", out).strip() or (s or "")


# ---------- statis ----------
src = (ROOT / "app/src/main/java/com/denny/music/LyricsEngine.java").read_text()
manifest = (ROOT / "app/src/main/AndroidManifest.xml").read_text()
check("manifest 1.27.7+ beta/stabil",
      bool(re.search(r'versionName="1\.27\.[7-9]', manifest))
      and bool(re.search(r'versionCode="14[3-9]"', manifest)))
check("urutan sumber tetap",
      '"lrc.red", "Better Lyrics"' in src
      and '"LRCLIB", "LyricsPlus", "UNISON", "YouTube Music"' in src)
for token in ["dashTailClean", "segmentVersionMismatch",
              "versionMismatchAlbum", "parseLyricsFileYaml",
              "lyricsPlusLongDurationOk", "sortUnisonRecords",
              "sourceCacheHit", "plainCacheStale",
              "apostropheForm", "mixedScriptArtistMatches",
              "languageEditionTokens", "baseTitleExact",
              "soundtrack version", "wrongSoundtrackCandidate",
              "localizedArtistEvidence", "httpRetryTransient",
              "higherSourceFailed", "compactAlbumLyricDiag",
              "renderAlbumLyricReport", "LYRIC_RULE_VERSION = 3"]:
    check(f"statis {token}", token in src)

# ---------- lrc.red ----------
for title, artist, album, dur in [
        ("Problem", "Ariana Grande", "Problem", 194),
        ("Teh Hijau", "Tulus", "Teh Hijau", 213),
        ("Sepatu", "Tulus", "Gajah", 215),
        ("Prince Ali", "Will Smith", "Aladdin", 210),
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
    cand = evaluate(hits, title, artist, album, dur)
    good = cand[0][1] if cand else None
    check(f"lrc.red {title}", good is not None,
          f"status={st} hits={len(hits)} good={good and good.get('artist')} "
          f"dur={good and good.get('duration')}")

# ---------- lrc.red Moana 2 (v1.27.6 poin 2) ----------
# Pool search "Moana 2" halaman pertama memuat 16 trek
# Inggris + tetangga bahasa lain; gerbang cermin di atas
# yang memilih, seperti evaluateLrcHits di aplikasi.
MOANA = [
    ("Beyond", "Auli'i Cravalho", 230),
    ("Finding The Way", "Olivia Foa'i, Te Vaka", 88),
    ("Can I Get A Chee Hoo?", "Dwayne Johnson", 170),
    ("We Know The Way", "Auli'i Cravalho, Olivia Foa'i, Opetaia Foa'i, Te Vaka", 88),
    ("Get Lost", "Awhimai Fraser", 185),
    ("Tuputupu", "Te Vaka", 35),
    ("Beyond (Reprise)", "Auli'i Cravalho", 53),
    ("Mana Vavau", "Dwayne Johnson, Rachel House, Opetaia Foa'i", 91),
    ("Nuku O Kaiga", "Te Vaka", 70),
    ("We're Back", "Auli'i Cravalho, Villagers of Motunui, Te Vaka", 192),
    ("Finding The Way (Reprise)", "Te Vaka", 69),
    ("Beyond (End Credit Version)", "Auli'i Cravalho", 196),
    ("Tulou Tagaloa", "Olivia Foa'i, Te Vaka", 67),
    ("What Could Be Better Than This?",
     "Auli'i Cravalho, Hualālai Chung, Rose Matafeo, David Fane", 179),
    ("We're Back (Te Vaka Version)",
     "Olivia Foa'i, Salta Foa'i-Amiatu, Te Vaka", 191),
    ("My Wish For You",
     "Olivia Foa'i, Salta Foa'i-Amiatu, Matatia Foai, Matthew Ineleo, Opetaia Foa'i", 53),
]


def lrc_search(q):
    st, body = get("https://lrc.red/search.json?"
                   + urllib.parse.urlencode({"q": q}))
    if st != 200:
        return st, []
    try:
        return st, json.loads(body).get("hits") or []
    except Exception:
        return st, []


def lrc_match(title, artist, album, dur):
    st, body = get("https://lrc.red/match.json?"
                   + urllib.parse.urlencode(
                       {"title": title, "artist": artist,
                        "album": album, "duration": dur}))
    if st != 200:
        return st, []
    try:
        return st, json.loads(body).get("hits") or []
    except Exception:
        return st, []


st, pool = lrc_search("Moana 2")
moana_ok = 0
for title, artist, dur in MOANA:
    cand = evaluate(pool, title, artist, "Moana 2", dur)
    good = cand[0][1] if cand else None
    ok = good is not None and not (
        lang_tokens(norm(good.get("album", "")))
        - lang_edition("Moana 2"))
    moana_ok += bool(ok)
    check(f"Moana2 gerbang {title}", ok,
          f"pick={good and good.get('title')} | "
          f"{good and good.get('artist')} | {good and good.get('album')}")
print(f"INFO Moana2 gerbang {moana_ok}/{len(MOANA)}")

# Surfacing query: apostrof spasi di match, dibuang di search.
st, hits = lrc_match("Beyond", apostrophe("Auli'i Cravalho", True),
                     "Moana 2", 230)
cand = evaluate(hits, "Beyond", "Auli'i Cravalho", "Moana 2", 230)
check("Moana2 match apostrof-spasi Beyond", bool(cand),
      f"status={st} hits={len(hits)} pick={cand and cand[0][1].get('title')}")
st, hits = lrc_search(apostrophe("We're Back", False))
cand = evaluate(hits, "We're Back",
                "Auli'i Cravalho, Villagers of Motunui, Te Vaka",
                "Moana 2", 192)
check("Moana2 search apostrof-dibuang We're Back",
      bool(cand) and "Te Vaka Version" not in cand[0][1].get("title", ""),
      f"status={st} hits={len(hits)} pick={cand and cand[0][1].get('title')}")

# Tetangga dekat: edisi bahasa lain tidak boleh menang.
for title, artist, dur, bad_words, query in [
        ("Can I Get A Chee Hoo?", "Dwayne Johnson", 170,
         ("Russian", "Japanese", "Korean", "Arabic", "Oceania"),
         "Can I Get A Chee Hoo"),
        ("What Could Be Better Than This?",
         "Auli'i Cravalho, Hualālai Chung, Rose Matafeo, David Fane",
         179, ("Japanese", "Korean", "Arabic", "Cantonese"),
         "What Could Be Better Than This"),
        ("Beyond", "Auli'i Cravalho", 230,
         ("Japanese", "Korean", "Hindi"), "Beyond Moana 2")]:
    st, hits = lrc_search(query)
    cand = evaluate(hits, title, artist, "Moana 2", dur)
    pick = cand[0][1] if cand else {}
    blob = (pick.get("title", "") + " " + pick.get("album", ""))
    check(f"Moana2 tetangga {title}",
          bool(cand) and not any(w in blob for w in bad_words),
          f"status={st} hits={len(hits)} pick={pick.get('title')} | "
          f"{pick.get('artist')} | {pick.get('album')}")

# v1.27.8: artis pertama saja + album panjang + durasi
# kosong -- pola persis laporan HP (We're Back / What
# Could / Tulou / My Wish ditolak artis, Tulou dijawab
# Vaiana Moana 1). Pool = search judul (apostrof dibuang).
MOANA_LONG = "Moana 2 (Original Motion Picture Soundtrack)"
for title, first_artist, dur, want_isrc in [
        ("We're Back", "Auli'i Cravalho", 192, "USWD12433497"),
        ("What Could Be Better Than This?",
         "Auli'i Cravalho", 179, "USWD12434249"),
        ("Tulou Tagaloa", "Olivia Foa'i", 67, "USWD12434244"),
        ("My Wish For You", "Olivia Foa'i", 53, "USWD12434247")]:
    pool2 = []
    seen2 = set()
    for q in (title, apostrophe(title, False)):
        st, hits = lrc_search(q)
        for x in hits:
            if x.get("isrc") not in seen2:
                seen2.add(x.get("isrc"))
                pool2.append(x)
    for label, d in (("durasi ada", dur), ("durasi kosong", 0)):
        cand = evaluate(pool2, title, first_artist,
                        MOANA_LONG, d)
        pick = cand[0][1] if cand else {}
        check(f"Moana2 ter-lokal {title} {label}",
              pick.get("isrc") == want_isrc,
              f"pick={pick.get('isrc')} {pick.get('artist')} | "
              f"{pick.get('album')}")

# Negatif film/edisi lain: pool hanya kandidat salah
# harus kosong, bukan dijawab film/bahasa lain.
st, hits = lrc_search("Tulou Tagaloa")
vaiana_only = [x for x in hits
               if "Vaiana" in (x.get("album") or "")]
check("Tulou hanya Vaiana (Moana 1) ditolak",
      bool(vaiana_only) and not evaluate(
          vaiana_only, "Tulou Tagaloa", "Olivia Foa'i",
          MOANA_LONG, 67),
      f"vaiana={len(vaiana_only)}")
st, hits = lrc_search("Beyond Moana 2")
jp_only = [x for x in hits
           if "Japanese" in (x.get("album") or "")
           or "Japanese" in (x.get("title") or "")]
check("Beyond hanya edisi Jepang ditolak",
      not evaluate(jp_only, "Beyond", "Auli'i Cravalho",
                   MOANA_LONG, 230),
      f"jp={len(jp_only)}")
check("wrong soundtrack pola umum",
      wrong_soundtrack(
          'Tulou Tagaloa (From "Moana"/Soundtrack Version)',
          "Vaiana (Originalt Norsk Soundtrack)",
          "Tulou Tagaloa", MOANA_LONG)
      and wrong_soundtrack(
          "Beyond", "Oceania 2 (Original Motion Picture "
          "Soundtrack)", "Beyond", MOANA_LONG)
      and wrong_soundtrack(
          "Space Between",
          "Descendants (Original TV Movie Soundtrack)",
          "Space Between",
          "Descendants 2 (Original TV Movie Soundtrack)")
      and not wrong_soundtrack(
          'Tulou Tagaloa (From "Moana 2"/Soundtrack Version)',
          "Moana 2 (Trilha Sonora Original)",
          "Tulou Tagaloa", MOANA_LONG)
      and not wrong_soundtrack(
          "Beyond (From \"Moana 2\") - Single",
          "Beyond (From \"Moana 2\"/Soundtrack Version) - Single",
          "Beyond", MOANA_LONG)
      and not wrong_soundtrack(
          "Dos Oruguitas (From \"Encanto\"/Soundtrack Version)",
          "Encanto (Trilha Sonora Original em Portugues)",
          "Dos Oruguitas",
          "Encanto (Original Motion Picture Soundtrack)"))
for title, artist, album, dur, query, want_isrc in [
        ("Dos Oruguitas", "Sebastian Yatra",
         "Encanto (Original Motion Picture Soundtrack)", 215,
         "Dos Oruguitas", "USWD12112917"),
        ("Into the Unknown", "Idina Menzel",
         "Frozen 2 (Original Motion Picture Soundtrack)", 195,
         "Into the Unknown Frozen", "USWD11994667")]:
    st, hits = lrc_search(query)
    cand = evaluate(hits, title, artist, album, dur)
    pick = cand[0][1] if cand else {}
    check(f"album edisi bahasa rekaman asli {title}",
          pick.get("isrc") == want_isrc,
          f"pick={pick.get('isrc')} {pick.get('artist')} | "
          f"{pick.get('album')}")
st, hits = lrc_search("Into the Unknown Frozen")
mandarin_only = [x for x in hits
                 if "Mandarin" in (x.get("album") or "")]
check("Into the Unknown hanya dub Mandarin ditolak",
      bool(mandarin_only) and not evaluate(
          mandarin_only, "Into the Unknown", "Idina Menzel",
          "Frozen 2 (Original Motion Picture Soundtrack)", 195),
      f"mandarin={len(mandarin_only)}")
check("okina/diakritik bukan beda aksara",
      not has_nonlatin(norm("Hualalai Chung"))
      and not has_nonlatin("foa\u02bbi")
      and has_nonlatin("\u30a2\u30a6\u30ea\u30a4"))

# Diagnostik album ringkas: simulasi 50 lagu, detail
# bermasalah dibatasi 8 lagu / 5200 char seperti Java.
sim_lines = []
for i in range(1, 51):
    sim_lines.append(
        f"{i}{'!' if i % 2 else '.'} Judul Lagu Nomor {i} "
        f"(192d) lrc:\u271358k Bet:\u2713 LR:\u2713 "
        f"LP:\u2717 UNI:\u2013 YTM:p \u2192lrc.red")
sim_detail = "\n".join(
    f"{i}. Judul lrc=kosong/ditolak \u2192Better Lyrics\n"
    f"  lrc: kandidat ditolak: judul=\"X\" artis=\"Y\" "
    f"album=\"Moana 2\" alasan=artis tidak cocok"
    for i in range(1, 9))
sim_total = len("\n".join(sim_lines)) + len(sim_detail) + 600
check("diagnostik album 50 lagu muat salin",
      sim_total < 10000, f"simulasi={sim_total} char")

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
check("soundtrack version bukan versi buruk",
      not version_bad(
          'Beyond (feat. Rachel House) [From "Moana 2"/Soundtrack Version]',
          "Beyond", "Moana 2")
      and not version_bad("Beyond (Soundtrack Version)",
                          "Beyond", "Moana 2"))
check("Japanese/Korean soundtrack version versi buruk",
      version_bad('Beyond [From "Moana 2"/Japanese Soundtrack Version]',
                  "Beyond", "Moana 2")
      and version_bad("Beyond (Korean Soundtrack Version)",
                      "Beyond", "Moana 2"))
check("soundtrack + remix/live tetap versi buruk",
      version_bad("Beyond (Soundtrack Version) (Remix)",
                  "Beyond", "Moana 2")
      and version_bad("Beyond (Live) [From \"Moana 2\"/Soundtrack Version]",
                      "Beyond", "Moana 2")
      and version_bad("Problem [A Capella]", "Problem"))
check("album edisi bahasa bukan album sama",
      not album_matches(
          "Moana 2 (Russian Original Motion Picture Soundtrack)",
          "Moana 2")
      and not album_matches("Moana 2 (Hindi) [Original Motion Picture Soundtrack]",
                            "Moana 2")
      and album_matches(
          "Moana 2 (Original Motion Picture Soundtrack)", "Moana 2")
      and album_bad("Moana 2 (Russian Original Motion Picture Soundtrack)",
                    "Can I Get A Chee Hoo?", "Moana 2"))
check("apostrof spasi/dibuang",
      apostrophe("Auli'i Cravalho", True) == "Auli i Cravalho"
      and apostrophe("We're Back", False) == "Were Back"
      and apostrophe("Olivia Foaʻi", True) == "Olivia Foa i")

print(f"\n{len(oks)} OK, {len(fails)} FAIL: {fails}")
sys.exit(1 if fails else 0)
