"""Lista canción → disco para portadas.zip (covers/songs.tsv).

Lee los discos de YouTube Music (tools/discos.txt, ids MPREb_…) y escribe
"clave de la canción<TAB>clave del disco" con las mismas claves que Covers.kt.
"""
import json, re, sys, time, urllib.request
from concurrent.futures import ThreadPoolExecutor

URL = "https://music.youtube.com/youtubei/v1/browse?prettyPrint=false"
CTX = {"client": {"clientName": "WEB_REMIX", "clientVersion": "1.20241211.01.00", "hl": "es", "gl": "AR"}}
BAD = re.compile(r"grandes [eé]xitos|best of|lo mejor|antolog|en vivo|live|colecci|esencial|hits|b[aá]sica|20 |cl[aá]sicos", re.I)


def cn(s):
    s = (s or "").strip().lower()
    s = re.sub(r"\s*[(\[][^)\]]*(deluxe|remaster|edition|version|versión|expanded|bonus)[^)\]]*[)\]]", "", s)
    return s.strip()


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


def text(r):
    return "".join(x.get("text", "") for x in (r or {}).get("runs", []))


def browse(bid):
    body = json.dumps({"context": CTX, "browseId": bid}).encode()
    for _ in range(4):
        try:
            req = urllib.request.Request(URL, body, {"content-type": "application/json", "user-agent": "Mozilla/5.0"})
            return json.load(urllib.request.urlopen(req, timeout=20))
        except Exception as e:
            err = e
            time.sleep(2)
    print("error", bid, err, file=sys.stderr)
    return {}


def album(bid):
    d = browse(bid)
    hs, tracks = [], []
    walk(d, lambda o: hs.append(o["musicResponsiveHeaderRenderer"]) if "musicResponsiveHeaderRenderer" in o else None)
    h = hs[0] if hs else {}
    runs = (h.get("straplineTextOne") or {}).get("runs", [])
    h_art = [r["text"] for r in runs if r.get("navigationEndpoint")] or [text(h.get("straplineTextOne"))]

    def track(o):
        m = o.get("musicResponsiveListItemRenderer")
        if not m:
            return
        f = m.get("flexColumns") or []
        t = text(f[0]["musicResponsiveListItemFlexColumnRenderer"]["text"]) if f else ""
        ars = []
        if len(f) > 1:
            for r in f[1]["musicResponsiveListItemFlexColumnRenderer"]["text"].get("runs", []):
                if r.get("navigationEndpoint", {}).get("browseEndpoint", {}).get("browseId", "").startswith("UC"):
                    ars.append(r["text"])
        if t:
            tracks.append((t, ars or h_art))

    walk(d, track)
    return text(h.get("title")), tracks


def main():
    ids = open("tools/discos.txt").read().split()
    with ThreadPoolExecutor(6) as ex:
        albums = list(ex.map(album, ids))
    best = {}
    for name, tracks in albums:
        if not name:
            continue
        sc = (2 if len(tracks) >= 6 else 0) + (-1 if BAD.search(name) else 1)
        for t, ars in tracks:
            for v in variants(ars):
                sk = cn(v) + "|" + t.strip().lower()
                if sk not in best or sc > best[sk][0]:
                    best[sk] = (sc, "a|" + cn(v) + "|" + cn(name))
    with open("songs.tsv", "w", encoding="utf-8") as f:
        for k, (_, a) in best.items():
            f.write(k + "\t" + a + "\n")
    print(len([a for a in albums if a[0]]), "discos,", len(best), "temas")


main()
