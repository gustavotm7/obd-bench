"""What a package from "Send for improvement" says, as a list of what to look at.

Usage:  python3 -I read_package.py OBDBench_improve_*.zip [more.zip | log.csv ...]

Needs only Python. For each log: the tests with their results and what the user said about them, what was cancelled,
trouble with the adapter, requests that failed or were slow, and the pages that were used.
"""
import collections
import csv
import io
import statistics
import sys
import zipfile
from datetime import datetime, timezone

TROUBLE = ("link_lost", "connect_failed", "init_failed", "wheel_monitor_error", "wheel_monitor_trouble", "workflow_error",
           "foreground_service_failed", "damaged_frames", "response_digit")
FAILED = ("NO DATA", "?", "CAN ERROR", "BUS INIT", "STOPPED", "BUFFER FULL", "UNABLE TO CONNECT", "TIMEOUT", "<DATA ERROR", "FB ERROR", "BUS ERROR")


def clock(ms):
    return datetime.fromtimestamp(ms / 1000, timezone.utc).strftime("%m-%d %H:%M:%S")


def log(name, text):
    rows = [r for r in csv.reader(io.StringIO(text)) if len(r) >= 7 and r[0].isdigit()]
    if not rows:
        return
    first, last = int(rows[0][0]), int(rows[-1][0])
    print(f"\n== {name}: {clock(first)} UTC, {(last - first) / 60000:.0f} min, {len(rows)} rows")
    pages, slow, failed = collections.Counter(), collections.defaultdict(list), collections.Counter()
    gap, before = (0, 0), None
    for t, source, id_, what, raw, value, unit in (r[:7] for r in rows):
        t = int(t)
        if source == "SYS":
            if what == "app_start":
                print(f"   app {raw}")
            elif what == "connect":
                print(f"   {clock(t)} adapter {raw}")
            elif what == "page":
                pages[value] += 1
            elif what == "rating":
                print(f"   {clock(t)} >>> USER SAYS {value.upper()}: {raw}")
            elif what in ("repair", "repair_outcome"):
                print(f"   {clock(t)} {what}: {raw} {value}".rstrip())
            elif what == "workflow_cancelled":
                print(f"   {clock(t)} test cancelled after {value} s, at: {raw}")
            elif what in TROUBLE:
                print(f"   {clock(t)} ! {what} {raw} {value}".rstrip())
        elif source == "REPORT" and what.startswith("workflow "):
            print(f"   {clock(t)} [{raw}] {what[9:]}: {value[:150]}")
        elif source == "DIAG" and value.startswith(("FAILED", "No valid", "Clear not")):
            failed[f"{id_} {what}: {value[:70]}"] += 1
        elif source == "ELM":
            if value.isdigit() and not what.startswith("ATMA"):
                slow[what].append(int(value))
            # Listening always ends with STOPPED.
            if raw.upper().startswith(FAILED) and not what.startswith("ATMA"):
                failed[f"{what} → {raw[:24]}"] += 1
        elif source == "CAN" and id_ == "4B1":
            if before and t - before > gap[0]:
                gap = (t - before, before)
            before = t
    if gap[0] > 3000:
        print(f"   longest time without wheel frames: {gap[0] / 1000:.0f} s from {clock(gap[1])}")
    if failed:
        print("   failed: " + "; ".join(f"{k} ({n}×)" for k, n in failed.most_common(8)))
    worst = sorted(((statistics.median(v), k, len(v)) for k, v in slow.items() if len(v) >= 3), reverse=True)[:4]
    if worst:
        print("   slowest: " + "; ".join(f"{k} {m:.0f} ms ({n}×)" for m, k, n in worst))
    if pages:
        print("   pages: " + ", ".join(f"{k} {n}" for k, n in pages.most_common()))


def main(paths):
    for p in paths:
        if not p.endswith(".zip"):
            with open(p, encoding="utf-8", errors="replace", newline="") as f:
                log(p.rsplit("/", 1)[-1], f.read())
            continue
        with zipfile.ZipFile(p) as z:
            names = z.namelist()
            for n in names:
                if not n.startswith("logs/"):
                    print(f"-- {n}\n" + z.read(n).decode("utf-8", "replace").rstrip())
            for n in sorted(x for x in names if x.startswith("logs/")):
                log(n[5:], z.read(n).decode("utf-8", "replace"))


if __name__ == "__main__":
    main(sys.argv[1:])
