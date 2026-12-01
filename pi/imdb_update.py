#!/usr/bin/env python3
"""
RandyFlix IMDb info, meant to run weekly on the Pi (see install.sh).

Downloads IMDb's free non-commercial datasets (https://developer.imdb.com/non-commercial-datasets,
personal use), keeps only the titles in your library, and writes imdb.json next to the channel
files for the app's ☰ → IMDb info: rating, votes, genres, runtime, director, writers and cast.

Movies and shows are matched by the IMDb ID in their .nfo (tt1234567); folders without one are
matched by the "Title (Year)" folder name.

Usage:
    python3 imdb_update.py                        # share folders from /etc/samba/smb.conf
    python3 imdb_update.py --movies /media/storage --tv /media/tv
    python3 imdb_update.py --dry-run              # match and report, don't write imdb.json
"""
import argparse
import configparser
import datetime
import gzip
import json
import os
import re
import sys
import time
import unicodedata
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
DEFAULT_OUT = os.path.join(os.path.dirname(HERE), "imdb.json")   # _randyflix/imdb.json
BASE = "https://datasets.imdbws.com/"
UA = "RandyFlix-imdb-update/1.0 (personal home media library)"
MOVIE_TYPES = {"movie", "tvMovie", "video", "tvSpecial", "short"}
SHOW_TYPES = {"tvSeries", "tvMiniSeries"}
CAST_MAX = 8
SKIP = ("_", ".", "@", "#", "$")
ID_RE = [
    re.compile(r'<uniqueid[^>]*type="imdb"[^>]*>\s*(tt\d{7,9})', re.I),
    re.compile(r'<imdbid>\s*(tt\d{7,9})', re.I),
    re.compile(r'<id>\s*(tt\d{7,9})', re.I),
    re.compile(r'(tt\d{7,9})'),
]
FOLDER_RE = re.compile(r'^(.*?)\s*[\(\[]((?:19|20)\d\d)[\)\]]')


def log(*a):
    print(*a, flush=True)


def norm(s):
    s = unicodedata.normalize("NFKD", s).encode("ascii", "ignore").decode().lower()
    s = s.replace("&", " and ")
    s = re.sub(r"[^a-z0-9]+", " ", s).strip()
    return re.sub(r"^(the|a|an) ", "", s)


def share_paths():
    """[MOVIES] and [TV] paths from Samba's config."""
    cp = configparser.ConfigParser(strict=False, interpolation=None)
    try:
        cp.read("/etc/samba/smb.conf")
    except Exception:
        return None, None
    get = lambda name: next((cp[s].get("path") for s in cp.sections() if s.lower() == name), None)
    return get("movies"), get("tv")


def read_text(path):
    try:
        with open(path, "rb") as f:
            return f.read(200_000).decode("utf-8", "replace")
    except OSError:
        return ""


def library(root, kind):
    """{folder name: {"id": tt… or None, "title", "year"}} for each title folder."""
    out = {}
    if not root or not os.path.isdir(root):
        return out
    for name in sorted(os.listdir(root)):
        folder = os.path.join(root, name)
        if name.startswith(SKIP) or not os.path.isdir(folder):
            continue
        nfos = ["tvshow.nfo"] if kind == "tv" else []
        try:
            nfos += [f for f in os.listdir(folder) if f.lower().endswith(".nfo") and f.lower() != "tvshow.nfo"]
        except OSError:
            continue
        tid = None
        for n in nfos:
            text = read_text(os.path.join(folder, n))
            for rx in ID_RE:
                m = rx.search(text)
                if m:
                    tid = m.group(1)
                    break
            if tid:
                break
        m = FOLDER_RE.match(name)
        title, year = (m.group(1), int(m.group(2))) if m else (name, None)
        out[name] = {"id": tid, "title": title, "year": year}
    return out


def lines(name):
    """The rows of one dataset file, streamed and unzipped as it downloads (header skipped)."""
    for attempt in range(3):
        try:
            req = urllib.request.Request(BASE + name, headers={"User-Agent": UA})
            with urllib.request.urlopen(req, timeout=120) as r, gzip.GzipFile(fileobj=r) as g:
                next(g)
                for line in g:
                    yield line
            return
        except Exception as e:   # noqa: BLE001 - network hiccup: try again
            if attempt == 2:
                raise
            log(f"  {name}: {e}; retrying")
            time.sleep(30)


def main():
    ap = argparse.ArgumentParser(description="Match the library to IMDb's datasets and write imdb.json")
    sm, st = share_paths()
    ap.add_argument("--movies", default=sm)
    ap.add_argument("--tv", default=st)
    ap.add_argument("--out", default=DEFAULT_OUT)
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()
    started = time.time()

    lib = {"movies": library(args.movies, "movies"), "shows": library(args.tv, "tv")}
    log(f"Library: {len(lib['movies'])} movie folders ({args.movies}), {len(lib['shows'])} show folders ({args.tv})")
    if not lib["movies"] and not lib["shows"]:
        log("Nothing to match. Check the --movies and --tv folders.")
        return 1

    want = {e["id"] for part in lib.values() for e in part.values() if e["id"]}
    # Folders with no IMDb ID: find them by title (and year) in the title list.
    by_title = {}
    for kind, part in lib.items():
        for name, e in part.items():
            if not e["id"]:
                by_title.setdefault(norm(e["title"]), []).append((kind, name))
    log(f"{len(want)} titles with an IMDb ID, {sum(len(v) for v in by_title.values())} to find by name")

    # 1. Titles: genres, runtime, year, type (and candidates for the folders without an ID).
    log("Reading title.basics…")
    basics, candidates = {}, {}
    for raw in lines("title.basics.tsv.gz"):
        tab = raw.find(b"\t")
        tconst = raw[:tab].decode()
        hit = tconst in want
        if not hit and not by_title:
            continue
        f = raw.decode("utf-8", "replace").rstrip("\n").split("\t")
        if len(f) < 9:
            continue
        rec = {"title": f[2], "type": f[1], "year": int(f[5]) if f[5].isdigit() else None,
               "runtime": int(f[7]) if f[7].isdigit() else None,
               "genres": [] if f[8] == "\\N" else f[8].split(",")}
        if hit:
            basics[tconst] = rec
        elif f[1] in MOVIE_TYPES | SHOW_TYPES and f[4] != "1":
            for t in {norm(f[2]), norm(f[3])}:
                if t in by_title:
                    candidates.setdefault(t, []).append((tconst, rec))

    # 2. Ratings (also used to pick the best candidate).
    log("Reading title.ratings…")
    cand_ids = {c for lst in candidates.values() for c, _ in lst}
    ratings = {}
    for raw in lines("title.ratings.tsv.gz"):
        tab = raw.find(b"\t")
        tconst = raw[:tab].decode()
        if tconst in want or tconst in cand_ids:
            _, r, v = raw.decode().strip().split("\t")
            ratings[tconst] = (float(r), int(v))

    chosen = {}   # (kind, folder) -> tconst
    for kind, part in lib.items():
        for name, e in part.items():
            if e["id"]:
                chosen[(kind, name)] = e["id"]
    for t, folders in by_title.items():
        for kind, name in folders:
            year = lib[kind][name]["year"]
            types = SHOW_TYPES if kind == "shows" else MOVIE_TYPES
            best, best_score = None, None
            for tconst, rec in candidates.get(t, []):
                if rec["type"] not in types:
                    continue
                diff = abs(rec["year"] - year) if (year and rec["year"]) else (0 if not year else 99)
                if diff > 1:
                    continue
                score = (diff, -ratings.get(tconst, (0, 0))[1])
                if best_score is None or score < best_score:
                    best, best_score = tconst, score
            if best:
                chosen[(kind, name)] = best
                basics[best] = dict(candidates_rec(candidates[t], best))
    ids = set(chosen.values())

    # 3. Directors and writers.
    log("Reading title.crew…")
    crew = {}
    for raw in lines("title.crew.tsv.gz"):
        tab = raw.find(b"\t")
        tconst = raw[:tab].decode()
        if tconst in ids:
            _, d, w = raw.decode().strip().split("\t")
            crew[tconst] = ([] if d == "\\N" else d.split(",")[:4], [] if w == "\\N" else w.split(",")[:4])

    # 4. Cast (the largest file).
    log("Reading title.principals…")
    cast = {}
    for raw in lines("title.principals.tsv.gz"):
        tab = raw.find(b"\t")
        if raw[:tab].decode() not in ids:
            continue
        f = raw.decode("utf-8", "replace").rstrip("\n").split("\t")
        if len(f) < 6 or f[3] not in ("actor", "actress", "self"):
            continue
        lst = cast.setdefault(f[0], [])
        if len(lst) < CAST_MAX:
            role = ""
            if f[5] != "\\N":
                try:
                    role = " / ".join(json.loads(f[5]))
                except ValueError:
                    role = f[5].strip('[]"')
            lst.append((int(f[1]) if f[1].isdigit() else 99, f[2], role))

    # 5. Names of those people.
    people = {n for d, w in crew.values() for n in d + w} | {p for lst in cast.values() for _, p, _ in lst}
    log(f"Reading name.basics for {len(people)} people…")
    names = {}
    for raw in lines("name.basics.tsv.gz"):
        tab = raw.find(b"\t")
        nconst = raw[:tab].decode()
        if nconst in people:
            names[nconst] = raw.decode("utf-8", "replace").split("\t")[1]

    out = {"updated": datetime.datetime.now().isoformat(timespec="minutes"), "movies": {}, "shows": {}}
    missing = []
    for (kind, name), tconst in sorted(chosen.items()):
        b = basics.get(tconst)
        if not b:
            missing.append(name)
            continue
        r = ratings.get(tconst)
        d, w = crew.get(tconst, ([], []))
        out[kind][name] = {
            "id": tconst, "title": b["title"], "year": b["year"], "type": b["type"],
            "rating": r[0] if r else None, "votes": r[1] if r else None,
            "genres": b["genres"], "runtime": b["runtime"],
            "directors": [names[n] for n in d if n in names],
            "writers": [names[n] for n in w if n in names],
            "cast": [[names[p], role] for _, p, role in sorted(cast.get(tconst, [])) if p in names],
        }
    unmatched = [n for kind, part in lib.items() for n in part if (kind, n) not in chosen]
    log(f"Matched {len(out['movies'])} of {len(lib['movies'])} movies and {len(out['shows'])} of {len(lib['shows'])} shows "
        f"in {(time.time() - started) / 60:.0f} min.")
    if unmatched:
        log("Not found on IMDb: " + ", ".join(unmatched[:20]) + (" …" if len(unmatched) > 20 else ""))
    if missing:
        log("IMDb ID in the .nfo not in the datasets: " + ", ".join(missing[:20]))
    if args.dry_run:
        log("--dry-run: imdb.json not written.")
        return 0
    tmp = args.out + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, separators=(",", ":"))
    os.replace(tmp, args.out)
    log(f"Wrote {args.out}")
    return 0


def candidates_rec(lst, tconst):
    return next(rec for c, rec in lst if c == tconst)


if __name__ == "__main__":
    sys.exit(main())
