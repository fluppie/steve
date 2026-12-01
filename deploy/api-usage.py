#!/usr/bin/env python3
"""
Samenvatting van het meetlogboek van de REST-API (ApiAccessLogFilter, ~/logs/steve-api.log).

Toont per account en per eindpunt hoe vaak en met welke tussenpozen er wordt aangeroepen, plus
mislukte aanmeldingen. Leest alleen; wijzigt niets.

Gebruik (op de server):
    python3 deploy/api-usage.py                       # ~/logs/steve-api.log + gearchiveerde .gz-bestanden
    python3 deploy/api-usage.py --days 14             # alleen de laatste 14 dagen
    python3 deploy/api-usage.py --csv > gebruik.csv   # als CSV, bijvoorbeeld voor Excel
    python3 deploy/api-usage.py pad/naar/logbestanden ...

Eindpunten worden samengevoegd: getallen in het pad worden {id} (/api/v1/ocppTags/12 -> /api/v1/ocppTags/{id}).
"""
import argparse
import csv
import glob
import gzip
import json
import os
import re
import statistics
import sys
from collections import Counter, defaultdict
from datetime import datetime, timedelta, timezone

NUM = re.compile(r"/\d+(?=/|$)")


def files(args):
    if args.paths:
        result = []
        for p in args.paths:
            result.extend(sorted(glob.glob(os.path.join(p, "steve-api*.log*"))) if os.path.isdir(p) else [p])
        return result
    d = os.path.expanduser("~/logs")
    return sorted(glob.glob(os.path.join(d, "steve-api-*.log.gz"))) + [os.path.join(d, "steve-api.log")]


def lines(path):
    if not os.path.exists(path):
        return
    opener = gzip.open if path.endswith(".gz") else open
    with opener(path, "rt", encoding="utf-8", errors="replace") as f:
        for line in f:
            line = line.strip()
            if line.startswith("{"):
                yield line


def fmt_interval(seconds):
    if seconds is None:
        return "-"
    if seconds < 120:
        return f"{seconds:.0f}s"
    if seconds < 7200:
        return f"{seconds / 60:.1f}m"
    if seconds < 172800:
        return f"{seconds / 3600:.1f}h"
    return f"{seconds / 86400:.1f}d"


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("paths", nargs="*", help="logbestanden of mappen (standaard ~/logs)")
    ap.add_argument("--days", type=int, help="alleen de laatste N dagen")
    ap.add_argument("--csv", action="store_true", help="uitvoer als CSV")
    args = ap.parse_args()

    since = datetime.now(timezone.utc) - timedelta(days=args.days) if args.days else None

    calls = defaultdict(list)           # (account, method, endpoint) -> [datetime]
    status = defaultdict(Counter)       # (account, method, endpoint) -> Counter(status)
    params = defaultdict(Counter)       # (account, method, endpoint) -> Counter(parameter names)
    ips = defaultdict(set)              # account -> {ip}
    failed = Counter()                  # (account, ip) -> count
    bad = 0

    for path in files(args):
        for line in lines(path):
            try:
                e = json.loads(line)
                ts = datetime.fromisoformat(e["ts"])
            except (ValueError, KeyError):
                bad += 1
                continue
            if since and ts < since:
                continue
            account = e.get("account") or "(geen)"
            ip = e.get("ip") or "?"
            if e.get("auth") in ("failed", "none") and e.get("status") == 401:
                failed[(account, ip)] += 1
                continue
            endpoint = NUM.sub("/{id}", e.get("path") or "?")
            key = (account, e.get("method") or "?", endpoint)
            calls[key].append(ts)
            status[key][e.get("status")] += 1
            params[key].update((e.get("params") or {}).keys())
            ips[account].add(ip)

    rows = []
    for key, times in calls.items():
        times.sort()
        gaps = [(b - a).total_seconds() for a, b in zip(times, times[1:])]
        rows.append({
            "account": key[0], "method": key[1], "endpoint": key[2],
            "calls": len(times),
            "first": times[0].strftime("%Y-%m-%d %H:%M"),
            "last": times[-1].strftime("%Y-%m-%d %H:%M"),
            "median_interval": fmt_interval(statistics.median(gaps)) if gaps else "-",
            "min_interval": fmt_interval(min(gaps)) if gaps else "-",
            "statuses": " ".join(f"{s}:{n}" for s, n in sorted(status[key].items(), key=lambda x: str(x[0]))),
            "params": " ".join(sorted(params[key])),
        })
    rows.sort(key=lambda r: (r["account"], -r["calls"]))

    if args.csv:
        w = csv.DictWriter(sys.stdout, fieldnames=list(rows[0].keys()) if rows else ["account"], delimiter=";")
        w.writeheader()
        w.writerows(rows)
        return

    if not rows and not failed:
        print("Geen API-aanroepen gevonden.")
    current = None
    for r in rows:
        if r["account"] != current:
            current = r["account"]
            print(f"\n== account: {current}   (IP-adressen: {', '.join(sorted(ips[current]))})")
            print(f"   {'aanroepen':>9}  {'mediaan':>8}  {'kortst':>7}  {'eerste':16}  {'laatste':16}  eindpunt")
        print(f"   {r['calls']:>9}  {r['median_interval']:>8}  {r['min_interval']:>7}  {r['first']:16}  "
              f"{r['last']:16}  {r['method']} {r['endpoint']}   [{r['statuses']}]"
              + (f"  params: {r['params']}" if r['params'] else ""))

    if failed:
        print("\n== mislukte aanmeldingen (401)")
        for (account, ip), n in failed.most_common():
            print(f"   {n:>6}  account {account}  vanaf {ip}")
    if bad:
        print(f"\n({bad} onleesbare regels overgeslagen)")


if __name__ == "__main__":
    main()
