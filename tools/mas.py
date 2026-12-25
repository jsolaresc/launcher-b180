"""Más portadas y letras para el launcher, desde GitHub Actions.

Discografías (álbumes y singles) de tools/artistas.txt en YouTube Music, más los discos de
tools/discos.txt. Escribe portadas2.zip (covers/: imágenes, alias.tsv, songs.tsv, names.tsv)
y letras2.zip (lyrics/: .lrc y names.tsv) con las mismas claves que Covers.kt y Lyrics.kt,
sin lo que ya está en tools/tengo-*.txt. Las letras salen de LRCLIB, despacio y con tope de tiempo.
"""
import hashlib, io, json, re, sys, time, urllib.parse, urllib.request, zipfile
from concurrent.futures import ThreadPoolExecutor

START = time.time()
LYRICS_BUDGET = float(sys.argv[1]) if len(sys.argv) > 1 else 4.5 * 3600
# "portadas", "letras" o "todo": se corren por separado para que las portadas no esperen a las letras.
MODE = sys.argv[2] if len(sys.argv) > 2 else "todo"
URL = "https://music.youtube.com/youtubei/v1/"
CTX = {"client": {"clientName": "WEB_REMIX", "clientVersion": "1.20241211.01.00", "hl": "es", "gl": "AR"}}
UA = {"user-agent": "launcher-b180 (github.com/jsolaresc/launcher-b180)"}
SEARCH_ARTISTS = "EgWKAQIgAWoKEAMQBBAJEAoQBQ%3D%3D"
MAX_SINGLES = 40
BAD = re.compile(r"grandes [eé]xitos|best of|lo mejor|antolog|en vivo|live|colecci|esencial|hits|b[aá]sica|20 |cl[aá]sicos", re.I)


def jhash(s):
    h = 0
    b = s.encode("utf-16-be")
    for i in range(0, len(b), 2):
        h = (31 * h + (b[i] << 8 | b[i + 1])) & 0xFFFFFFFF
    return format(h, "x")


def cn(s):
    s = (s or "").strip().lower()
    return re.sub(r"\s*[(\[][^)\]]*(deluxe|remaster|edition|version|versión|expanded|bonus)[^)\]]*[)\]]", "", s).strip()


def ln(s):
    s = (s or "").strip().lower()
    s = re.sub(r"\s*[(\[][^)\]]*(remaster|version|versión|live|en vivo|edit|mono|stereo)[^)\]]*[)\]]", "", s)
    return re.sub(r"\s+-\s+(remaster|remastered|live|en vivo).*$", "", s).strip()


def variants(l):
    l = [x for x in l if x]
    if not l:
        return []
    v = [l[0], ", ".join(l), " & ".join(l), " y ".join(l)]
    if len(l) > 2:
        v.append(", ".join(l[:-1]) + " y " + l[-1])
    return list(dict.fromkeys(v))


def walk(o, f):
    if isinstance(o, dict):
        f(o)
        for v in o.values():
            walk(v, f)
    elif isinstance(o, list):
        for v in o:
            walk(v, f)


def found(o, key):
    out = []
    walk(o, lambda x: out.append(x[key]) if key in x else None)
    return out


def text(r):
    return "".join(x.get("text", "") for x in (r or {}).get("runs", []))


def post(ep, body):
    data = json.dumps(dict(body, context=CTX)).encode()
    for _ in range(4):
        try:
            req = urllib.request.Request(URL + ep + "?prettyPrint=false", data, dict(UA, **{"content-type": "application/json"}))
            return json.load(urllib.request.urlopen(req, timeout=25))
        except Exception:
            time.sleep(2)
    return {}


def get(url, binary=False):
    for _ in range(3):
        try:
            r = urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=25)
            return r.read() if binary else json.load(r)
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return None
            if e.code == 429:
                time.sleep(20)
                continue
            time.sleep(2)
        except Exception:
            time.sleep(2)
    return None


def artist_releases(name):
    s = post("search", {"query": name, "params": urllib.parse.unquote(SEARCH_ARTISTS)})
    items = found(s, "musicResponsiveListItemRenderer")
    if not items:
        return None, []
    cid = items[0].get("navigationEndpoint", {}).get("browseEndpoint", {}).get("browseId")
    if not cid:
        return None, []
    page = post("browse", {"browseId": cid})
    ids = []
    for sh in found(page, "musicCarouselShelfRenderer"):
        hd = sh.get("header", {}).get("musicCarouselShelfBasicHeaderRenderer", {})
        title = text(hd.get("title"))
        if not re.search(r"lbum|Single|EP", title, re.I):
            continue
        src = sh
        more = (hd.get("title", {}).get("runs") or [{}])[0].get("navigationEndpoint", {}).get("browseEndpoint")
        if more:
            src = post("browse", {"browseId": more["browseId"], "params": more.get("params")})
        got = [t.get("navigationEndpoint", {}).get("browseEndpoint", {}).get("browseId", "") for t in found(src, "musicTwoRowItemRenderer")]
        got = [g for g in dict.fromkeys(got) if g.startswith("MPRE")]
        if not re.search(r"lbum", title, re.I):
            got = got[:MAX_SINGLES]
        ids += got
    return cid, ids


def album(bid):
    d = post("browse", {"browseId": bid})
    hs = found(d, "musicResponsiveHeaderRenderer")
    h = hs[0] if hs else {}
    runs = (h.get("straplineTextOne") or {}).get("runs", [])
    h_art = [r["text"] for r in runs if r.get("navigationEndpoint")] or [text(h.get("straplineTextOne"))]
    thumbs = [t for t in found(h.get("thumbnail", {}), "thumbnails")]
    thumbs = [x for l in thumbs for x in l if x.get("url")]
    thumb = max(thumbs, key=lambda x: x.get("width", 0))["url"] if thumbs else None
    tracks = []
    for m in found(d, "musicResponsiveListItemRenderer"):
        f = m.get("flexColumns") or []
        t = text(f[0]["musicResponsiveListItemFlexColumnRenderer"]["text"]) if f else ""
        ars = []
        if len(f) > 1:
            for r in f[1]["musicResponsiveListItemFlexColumnRenderer"]["text"].get("runs", []):
                if r.get("navigationEndpoint", {}).get("browseEndpoint", {}).get("browseId", "").startswith("UC"):
                    ars.append(r["text"])
        dur = text((m.get("fixedColumns") or [{}])[0].get("musicResponsiveListItemFixedColumnRenderer", {}).get("text"))
        if t:
            tracks.append({"t": t, "ars": ars or h_art, "dur": dur})
    return {"id": bid, "album": text(h.get("title")), "artist": text(h.get("straplineTextOne")), "h_art": h_art, "thumb": thumb, "tracks": tracks}


def secs(d):
    p = [int(x) for x in d.split(":") if x.isdigit()] if d else []
    return p[0] * 60 + p[1] if len(p) == 2 else (p[0] * 3600 + p[1] * 60 + p[2] if len(p) == 3 else 0)


SEARCH_SONGS = "EgWKAQIIAWoKEAMQBBAJEAoQBQ%3D%3D"


def song_album(artist, title):
    """Disco de un tema (búsqueda de canciones de YouTube Music)."""
    s = post("search", {"query": (artist + " " + title).strip(), "params": urllib.parse.unquote(SEARCH_SONGS)})
    for m in found(s, "musicResponsiveListItemRenderer"):
        for col in m.get("flexColumns") or []:
            for r in col.get("musicResponsiveListItemFlexColumnRenderer", {}).get("text", {}).get("runs", []):
                b = r.get("navigationEndpoint", {}).get("browseEndpoint", {}).get("browseId", "")
                if b.startswith("MPRE"):
                    return b
    return None


def main():
    import os
    have_c = set(open("tools/tengo-portadas.txt").read().split())
    have_l = set(open("tools/tengo-letras.txt").read().split())
    # pendientes.txt (lo deja el launcher en el pendrive): solo los discos de esos temas.
    if os.path.exists("tools/pendientes.txt"):
        rows = [l.rstrip("\n").split("\t") for l in open("tools/pendientes.txt", encoding="utf-8") if l.strip()]
        with ThreadPoolExecutor(6) as ex:
            ids = [i for i in ex.map(lambda r: song_album(r[0], r[1] if len(r) > 1 else ""), rows) if i]
        mine = list(dict.fromkeys(ids))
        artists = []
        print("pendientes", len(rows), "discos", len(mine), flush=True)
    else:
        mine = open("tools/discos.txt").read().split()
        artists = [l.strip() for l in open("tools/artistas.txt", encoding="utf-8") if l.strip()]
    ids, seen_ch = list(mine), set()
    for name in artists:
        cid, rel = artist_releases(name)
        if cid and cid not in seen_ch:
            seen_ch.add(cid)
            ids += rel
        print("artista", name, len(rel), flush=True)
    ids = list(dict.fromkeys(ids))
    print("discos", len(ids), flush=True)
    with ThreadPoolExecutor(6) as ex:
        albums = [a for a in ex.map(album, ids) if a["album"]]
    print("discos leídos", len(albums), flush=True)

    if MODE in ("portadas", "todo"):
        # Portadas: una imagen por disco; las otras formas de escribir el artista van en alias.tsv.
        files, alias, names, songs = {}, [], {}, {}
        def cover_job(a):
            keys = []
            arts = [a["artist"]] + variants(a["h_art"])
            for t in a["tracks"]:
                arts += variants(t["ars"])
            for ar in dict.fromkeys(x for x in arts if x):
                keys.append(jhash("a|" + cn(ar) + "|" + cn(a["album"])))
            keys = list(dict.fromkeys(keys))
            new = [k for k in keys if k not in have_c]
            if not new or not a["thumb"]:
                return a, keys, None
            img = get(re.sub(r"=w\d+-h\d+.*$", "=w300-h300-l90-rj", a["thumb"]), binary=True)
            return a, keys, img
        by_md5 = {}
        with ThreadPoolExecutor(6) as ex:
            for a, keys, img in ex.map(cover_job, albums):
                name = (a["h_art"][0] if a["h_art"] else a["artist"]) + " — " + a["album"]
                if img and len(img) > 1000:
                    md = hashlib.md5(img).hexdigest()
                    for k in keys:
                        if k in have_c:
                            continue
                        have_c.add(k)
                        names[k + ".jpg"] = name
                        if md in by_md5:
                            alias.append((k + ".jpg", by_md5[md]))
                        else:
                            by_md5[md] = k + ".jpg"
                            files[k + ".jpg"] = img
        # Canción → disco (para cuando el celular no manda el álbum).
        for a in albums:
            sc = (2 if len(a["tracks"]) >= 6 else 0) + (-1 if BAD.search(a["album"]) else 1)
            for t in a["tracks"]:
                for v in variants(t["ars"]):
                    sk = cn(v) + "|" + t["t"].strip().lower()
                    if sk not in songs or sc > songs[sk][0]:
                        songs[sk] = (sc, "a|" + cn(v) + "|" + cn(a["album"]))
        with zipfile.ZipFile("portadas2.zip", "w", zipfile.ZIP_STORED) as z:
            for f, b in files.items():
                z.writestr("covers/" + f, b)
            z.writestr("covers/alias.tsv", "".join(a + "\t" + o + "\n" for a, o in alias))
            z.writestr(zipfile.ZipInfo("covers/songs.tsv"), "".join(k + "\t" + v[1] + "\n" for k, v in songs.items()), zipfile.ZIP_DEFLATED)
            z.writestr("covers/names.tsv", "".join(k + "\t" + v + "\n" for k, v in names.items()))
        print("portadas nuevas", len(names), "imágenes", len(files), "temas", len(songs), flush=True)

    if MODE not in ("letras", "todo"):
        return
    # Letras: primero los discos propios, después el resto. LRCLIB limita: una por vez.
    order = sorted(albums, key=lambda a: 0 if a["id"] in mine else 1)
    todo, seen = [], set()
    for a in order:
        for t in a["tracks"]:
            k = ln(t["ars"][0]) + "|" + ln(t["t"])
            if k in seen:
                continue
            seen.add(k)
            hs = [jhash("l|" + ln(v) + "|" + ln(t["t"])) for v in variants(t["ars"])]
            if not any(h in have_l for h in hs):
                todo.append((t, a["album"], hs))
    print("letras a buscar", len(todo), flush=True)
    lyr, lnames, done = {}, {}, 0
    for t, alb, hs in todo:
        if time.time() - START > LYRICS_BUDGET:
            break
        q = urllib.parse.quote
        d = secs(t["dur"])
        o = get("https://lrclib.net/api/get?track_name=%s&artist_name=%s&album_name=%s%s" % (q(t["t"]), q(t["ars"][0]), q(alb), "&duration=%d" % d if d else ""))
        txt = o and (o.get("syncedLyrics") or o.get("plainLyrics"))
        if not txt:
            arr = get("https://lrclib.net/api/search?track_name=%s&artist_name=%s" % (q(t["t"]), q(t["ars"][0])))
            if arr:
                arr.sort(key=lambda x: (0 if x.get("syncedLyrics") else 1, abs((x.get("duration") or 0) - d) if d else 0))
                b = arr[0]
                if not d or abs((b.get("duration") or 0) - d) <= 8:
                    txt = b.get("syncedLyrics") or b.get("plainLyrics")
        if txt:
            for h in hs:
                lyr[h + ".lrc"] = txt
                lnames[h + ".lrc"] = t["ars"][0] + " — " + t["t"]
        done += 1
        if done % 200 == 0:
            print("letras", done, "de", len(todo), "encontradas", len(lyr), flush=True)
        time.sleep(0.6)
    with zipfile.ZipFile("letras2.zip", "w", zipfile.ZIP_DEFLATED) as z:
        for f, txt in lyr.items():
            z.writestr("lyrics/" + f, txt)
        z.writestr("lyrics/names.tsv", "".join(k + "\t" + v + "\n" for k, v in lnames.items()))
    print("letras", done, "buscadas,", len(set(lnames.values())), "encontradas", flush=True)


main()
