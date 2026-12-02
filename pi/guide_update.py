#!/usr/bin/env python3
"""
RandyFlix TV guide, meant to run every 6 hours on the Pi (see install.sh).

Reads your channel lists (channels.m3u and catalog.m3u in the RandyFlix folder), downloads free
program schedules (XMLTV) from i.mjh.nz and epgshare01, matches each of your channels to a
schedule, and writes guide.json (the next ~30 hours, for the app's Live TV screen) plus
guide-report.txt (which channels have a schedule and which don't).

Matching, in order: a guide-id="…" you put on a channel's #EXTINF line; the channel's tvg-id;
an ID that appears in its stream address (Pluto, Samsung); then its name. Channels you add or
remove are picked up on the next run, nothing to update by hand.

Usage:
    python3 guide_update.py              # the RandyFlix folder this script sits in (tools/..)
    python3 guide_update.py --folder /media/storage/_randyflix
    python3 guide_update.py --dry-run    # match and report only
"""
import argparse
import calendar
import datetime
import gzip
import io
import json
import os
import re
import sys
import time
import unicodedata
import urllib.request
import xml.etree.ElementTree as ET

HERE = os.path.dirname(os.path.abspath(__file__))
UA = "RandyFlix-guide-update/1.0 (personal home media)"
# Tried in this order; a channel takes the first schedule that matches it.
SOURCES = [
    ("Pluto TV", "https://i.mjh.nz/PlutoTV/us.xml.gz"),
    ("Pluto TV Brazil", "https://i.mjh.nz/PlutoTV/br.xml.gz"),
    ("Samsung TV Plus", "https://i.mjh.nz/SamsungTVPlus/us.xml.gz"),
    ("Roku", "https://i.mjh.nz/Roku/all.xml.gz"),
    ("Plex", "https://epgshare01.online/epgshare01/epg_ripper_PLEX1.xml.gz"),
    ("US channels", "https://epgshare01.online/epgshare01/epg_ripper_US2.xml.gz"),
    ("Brazil channels", "https://epgshare01.online/epgshare01/epg_ripper_BR1.xml.gz"),
    ("Brazil channels 2", "https://epgshare01.online/epgshare01/epg_ripper_BR2.xml.gz"),
]
PAST_S = 2 * 3600          # keep programs that ended up to 2 hours ago
AHEAD_S = 30 * 3600        # and up to 30 hours ahead
DESC_MAX = 240
STOP_WORDS = r"\b(hd|us|usa|tv|channel|the|24/7|247|fast|east|west|br|brasil|brazil|network|live)\b"


def log(*a):
    print(*a, flush=True)


def norm(s):
    s = unicodedata.normalize("NFKD", s or "").encode("ascii", "ignore").decode().lower()
    s = s.replace("&", " and ").replace("+", " and ")
    s = re.sub(STOP_WORDS, " ", s)
    return re.sub(r"[^a-z0-9]+", "", s)


def read_m3u(path):
    try:
        text = open(path, encoding="utf-8", errors="replace").read()
    except OSError:
        return []
    out, info = [], None
    for line in text.lstrip("﻿").splitlines():
        line = line.strip()
        if line.startswith("#EXTINF"):
            info = line
        elif line and not line.startswith("#") and info:
            attr = lambda k: (re.search(k + r'="([^"]*)"', info) or [None, ""])[1]
            out.append({"name": info[info.rfind(",") + 1:].strip(), "url": line,
                        "tvg": attr("tvg-id"), "guide": attr("guide-id")})
            info = None
    return out


def url_tokens(url):
    return {t.lower() for t in re.split(r"[/\-_.?=&:]+", url) if len(t) >= 6}


def xmltv_time(s):
    """'20261201073000 +0000' -> epoch seconds."""
    s = (s or "").strip()
    m = re.match(r"(\d{14})\s*([+-]\d{4})?", s)
    if not m:
        return None
    t = calendar.timegm(time.strptime(m.group(1), "%Y%m%d%H%M%S"))
    if m.group(2):
        sign = 1 if m.group(2)[0] == "+" else -1
        t -= sign * (int(m.group(2)[1:3]) * 3600 + int(m.group(2)[3:5]) * 60)
    return t


def fetch(url):
    for attempt in range(3):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": UA})
            with urllib.request.urlopen(req, timeout=180) as r:
                data = r.read()
            return gzip.decompress(data) if data[:2] == b"\x1f\x8b" else data
        except Exception as e:   # noqa: BLE001
            if attempt == 2:
                raise
            log(f"  {e}; retrying")
            time.sleep(20)


def main():
    ap = argparse.ArgumentParser(description="Match your channels to free TV schedules and write guide.json")
    ap.add_argument("--folder", default=os.path.dirname(HERE), help="the RandyFlix folder (channels.m3u, catalog.m3u)")
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()
    started = time.time()

    mine = {}
    for f in ("channels.m3u", "catalog.m3u"):
        for ch in read_m3u(os.path.join(args.folder, f)):
            mine.setdefault(ch["url"], ch)
    chans = list(mine.values())
    if not chans:
        log(f"No channels found in {args.folder}")
        return 1
    log(f"{len(chans)} channels in your lists")
    for ch in chans:
        ch["norm"] = norm(ch["name"])
        ch["tokens"] = url_tokens(ch["url"])

    now = int(time.time())
    lo, hi = now - PAST_S, now + AHEAD_S
    matched = {}     # url -> (source, channel id)
    programs = {}    # url -> list
    for source, url in SOURCES:
        left = [c for c in chans if c["url"] not in matched]
        if not left:
            break
        try:
            data = fetch(url)
        except Exception as e:   # noqa: BLE001 - one source down doesn't stop the rest
            log(f"{source}: couldn't download ({e})")
            continue
        # Pass 1: the source's channels (some files list each channel's programs right after
        # it, so all channels must be read before deciding what matches).
        names = {}           # source channel id -> [normalized names]
        for _, el in ET.iterparse(io.BytesIO(data), events=("end",)):
            if el.tag == "channel":
                cid = el.get("id") or ""
                names[cid] = [norm(d.text) for d in el.findall("display-name")] + [norm(cid)]
            if el.tag in ("channel", "programme"):
                el.clear()
        wanted = match(left, names)
        # Pass 2: the programs of the matched channels.
        if wanted:
            for _, el in ET.iterparse(io.BytesIO(data), events=("end",)):
                if el.tag != "programme":
                    continue
                cid = el.get("channel")
                if cid in wanted:
                    start, stop = xmltv_time(el.get("start")), xmltv_time(el.get("stop"))
                    if start and stop and stop > lo and start < hi:
                        title = (el.findtext("title") or "").strip()
                        sub = (el.findtext("sub-title") or "").strip() or None
                        desc = (el.findtext("desc") or "").strip() or None
                        if desc and len(desc) > DESC_MAX:
                            desc = desc[:DESC_MAX].rsplit(" ", 1)[0] + "…"
                        for u in wanted[cid]:
                            programs.setdefault(u, []).append([start, stop, title, sub, desc])
                el.clear()
        n = 0
        for cid, urls in wanted.items():
            for u in urls:
                if programs.get(u):
                    matched[u] = (source, cid)
                    n += 1
        log(f"{source}: {len(names)} channels, matched {n} of yours")

    out = {"updated": datetime.datetime.now().isoformat(timespec="minutes"), "channels": {}}
    for u in matched:
        lst = sorted(programs[u])
        dedup, last = [], None
        for p in lst:
            if last is None or p[0] >= last[1] - 60:   # drop overlaps from doubled listings
                dedup.append(p)
                last = p
        out["channels"][u] = dedup
    missing = sorted(c["name"] for c in chans if c["url"] not in matched)
    report = [f"TV guide update: {datetime.datetime.now().strftime('%a %b %d %Y, %I:%M %p')}",
              f"{len(matched)} of {len(chans)} channels have a schedule ({(time.time() - started):.0f} s)."]
    by_source = {}
    for u, (s, _) in matched.items():
        by_source[s] = by_source.get(s, 0) + 1
    report += [f"  {n:4}  {s}" for s, n in sorted(by_source.items(), key=lambda x: -x[1])]
    if missing:
        report += ["", f"No schedule found ({len(missing)}):"] + [f"  {m}" for m in missing]
        report += ["", "To point a channel at a schedule by hand, add guide-id=\"<id from the source>\" to its #EXTINF line."]
    text = "\n".join(report) + "\n"
    log(text)
    if args.dry_run:
        log("--dry-run: nothing written.")
        return 0
    path = os.path.join(args.folder, "guide.json")
    with open(path + ".tmp", "w", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, separators=(",", ":"))
    os.replace(path + ".tmp", path)
    with open(os.path.join(args.folder, "guide-report.txt"), "w", encoding="utf-8", newline="\n") as f:
        f.write(text)
    return 0


def match(left, names):
    """Which of your channels each source channel is: guide-id, tvg-id, ID in the address, then name."""
    by_id = {cid.lower(): cid for cid in names}
    by_name = {}
    for cid, ns in names.items():
        for n in ns:
            if n:
                by_name.setdefault(n, cid)
    wanted = {}
    for c in left:
        cid = None
        if c["guide"]:
            cid = by_id.get(c["guide"].lower())
        if not cid and c["tvg"]:
            cid = by_id.get(c["tvg"].lower())
        if not cid:
            cid = next((by_id[t] for t in c["tokens"] if t in by_id), None)
        if not cid and c["norm"]:
            cid = by_name.get(c["norm"])
        if cid:
            wanted.setdefault(cid, []).append(c["url"])
    return wanted


if __name__ == "__main__":
    sys.exit(main())
