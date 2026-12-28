"""Reference analysis of the wheel pulse counters (CAN ID 4B1) of the 2014 Genesis Coupe (BK2).

Usage:  python3 analyze_4b1.py fixtures/*.csv fixtures/*.csv.gz

Needs only Python. The app (android/app/src/main/.../wheels) follows the same rules in its own way; its tests
check it against the numbers printed here.

- Bytes 1-4 are FL, FR, RL, RR: counters from 0 to 254, 2 pulses per tooth. FF is no count. It is the ABS module's
  "invalid", from a fault until the code is cleared.
- The car sends a frame every 20 ms. Frames arrive in bursts, up to a second late, so speed is pulses per frame x 50,
  never pulses by arrival time.
- The first frame after the adapter was told to listen again is punctual. How many frames are missing there follows
  from the clock and the pulses together. In between, only the pulses tell.
"""
import cmath
import collections
import csv
import gzip
import math
import sys

WHEELS = ("FL", "FR", "RL", "RR")
PER_TURN = (92, 92, 94, 94)  # 46 / 47 teeth x 2
CIRCUMFERENCE = 2.0          # m, not calibrated
STEPS, INVALID, PERIOD = 255, 255, 20.0
FL, FR, RL, RR = range(4)
OTHERS = (FL, FR, RR)


def load(path):
    """[(arrival ms, bytes, starts a window)], times of ABS code clears."""
    with (gzip.open if path.endswith(".gz") else open)(path, "rt", newline="") as f:
        rows = list(csv.reader(f))
    head = rows[0]
    t, raw = head.index("timestamp_ms"), head.index("raw_hex")
    out, clears, starts = [], [], True
    for r in rows[1:]:
        if "source" in head:  # a log of the app
            if r[1] == "ELM":
                starts = True
            if r[1] == "DIAG" and r[2] == "7D1" and r[3].endswith("_clear") and r[5] == "Codes cleared":
                clears.append(int(r[0]))
            if r[1] != "CAN" or r[2] != "4B1":
                continue
        else:  # the web tool's fixtures do not say when it listened: a pause tells
            starts = not out or int(r[t]) - out[-1][0] > 85
        out.append((int(r[t]), bytes.fromhex(r[raw].replace(" ", "")), starts))
        starts = False
    return out, clears


def count(frames):
    """Frame periods and unwrapped pulses up to each frame. A pause of more than 5 s has period None."""
    periods, totals = [0], [[0, 0, 0, 0]]
    recent = collections.deque(maxlen=25)
    base, k = frames[0][0], 0
    for a, b in zip(frames, frames[1:]):
        d = [(b[1][w] - a[1][w]) % STEPS for w in range(4)]
        if b[0] - a[0] > 5000:
            recent.clear()
            base, k = b[0], 0
            periods.append(None)
            totals.append(list(totals[-1]))
            continue
        known = sum(n for n, _ in recent)
        rate = [sum(q[w] for _, q in recent) / known for w in OTHERS] if known >= 5 else None
        late = b[0] - base - k * PERIOD
        c = late / PERIOD
        best = None
        for n in range(max(1, int(c) - 6), max(2, int(c) + 4)) if b[2] else range(1, max(2, min(8, int(c) + 2))):
            cost = 0
            if rate and min(rate) >= 1.5:
                for w, p in zip(OTHERS, rate):
                    off = (d[w] - n * p + STEPS / 2) % STEPS - STEPS / 2
                    cost += (off / (0.8 + 0.012 * n * p + 0.02 * n ** 1.5)) ** 2 / 3
            left = late - n * PERIOD
            if b[2]:
                cost += (left / (35 if left > 0 else 12)) ** 2
            else:
                cost += n - 1 + ((min(0, left) / 25) ** 2 if n > 1 else 0)
            if best is None or cost < best[0]:
                best = cost, n
        n = best[1]
        k += n
        left = b[0] - base - k * PERIOD
        if left < 0:
            base += left * (0.3 if b[2] else 0.1)
        elif b[2] and left < 60:
            base += left * 0.02
        q = [d[w] + STEPS * max(0, round((n * rate[OTHERS.index(w) if w in OTHERS else 2] - d[w]) / STEPS)) if rate else d[w] for w in range(4)]
        if INVALID in (a[1][RL], b[1][RL]):
            q[RL] = 0
        recent.append((n, q))
        periods.append(n)
        totals.append([x + y for x, y in zip(totals[-1], q)])
    return periods, totals


def without_trend(turns, extra):
    """(turn, pulses) without the slow trend: a parabola per 12 turns."""
    rest, a = [], 0
    while a < len(turns):
        b = a
        while b < len(turns) and turns[b] - turns[a] < 12:
            b += 1
        if b - a >= 12 and turns[b - 1] - turns[a] >= 6:
            x = [t - turns[a] for t in turns[a:b]]
            m = [[sum(v ** (p + q) for v in x) for p in range(3)] + [sum(y * v ** q for v, y in zip(x, extra[a:b]))] for q in range(3)]
            for c in range(3):
                for r in range(3):
                    if r != c:
                        g = m[r][c] / m[c][c]
                        m[r] = [u - g * v for u, v in zip(m[r], m[c])]
            co = [m[c][3] / m[c][c] for c in range(3)]
            rest += [(t, y - co[0] - co[1] * v - co[2] * v * v) for t, v, y in zip(turns[a:b], x, extra[a:b])]
        a = b
    return rest


def ring(w, stretches, totals):
    """Once per turn of wheel w, its background, and the biggest step from two teeth to the next two."""
    orders = [1.0] + [o / 50 for o in range(30, 71) if abs(o / 50 - 1) > 0.07]
    teeth = PER_TURN[w] // 2
    strength, fold, hits, points, way = [0.0] * len(orders), [0.0] * teeth, [0] * teeth, 0, 0.0
    others = (FL, FR) if w in (RL, RR) else (RR,)
    for a, b in stretches:
        turns = [(totals[x][w] - totals[a][w]) / PER_TURN[w] for x in range(a, b)]
        extra = [(totals[x][w] - totals[a][w]) - sum((totals[x][o] - totals[a][o]) * PER_TURN[w] / PER_TURN[o] for o in others) / len(others) for x in range(a, b)]
        rest = without_trend(turns, extra)
        if len(rest) < 60:
            continue
        z = [sum(y * cmath.exp(-2j * math.pi * o * t) for t, y in rest) for o in orders]
        strength = [s + 2 * abs(v) for s, v in zip(strength, z)]
        points += len(rest)
        way += turns[-1]
        # Where the wheel stands is not known: each stretch is turned so that its rhythm begins at the same place.
        by = cmath.phase(z[0]) / (2 * math.pi)
        for t, y in rest:
            i = int((t + by) % 1 * teeth) % teeth
            fold[i] += y
            hits[i] += 1
    p = [f / max(1, h) for f, h in zip(fold, hits)]
    step = max((p[i] + p[(i + 1) % teeth] - p[i - 1] - p[i - 2] for i in range(teeth)), key=abs) / 2
    near = sorted(s / points for s in strength[1:])
    return way, strength[0] / points, near[int(len(near) * 0.95)], step


def gap_place(totals, a, b):
    """Where on the rear left ring the wide gap is (0..1 turn from frame a on), by the whole saw tooth between frames a and b."""
    turns = [(totals[x][RL] - totals[a][RL]) / PER_TURN[RL] for x in range(a, b + 1)]
    extra = [(totals[x][RL] - totals[a][RL]) - sum((totals[x][o] - totals[a][o]) * PER_TURN[RL] / PER_TURN[o] for o in (FL, FR)) / 2 for x in range(a, b + 1)]
    teeth = PER_TURN[RL] // 2
    fold, hits = [0.0] * teeth, [0] * teeth
    for t, y in without_trend(turns, extra):
        i = round(t * PER_TURN[RL]) % PER_TURN[RL] // 2
        fold[i] += y
        hits[i] += 1
    p = [f / max(1, h) for f, h in zip(fold, hits)]
    mean = sum(p) / teeth
    return max(range(teeth), key=lambda j: abs(sum((p[(j + i) % teeth] - mean) * (i - teeth // 2) for i in range(teeth)))) / teeth


def analyse(path):
    frames, clears = load(path)
    if path.endswith("genesis_4b1_highway_faults.csv"):
        with open(path.replace("genesis_4b1_highway_faults", "genesis_highway_abs_events")) as f:
            clears = [int(r["timestamp_ms"]) for r in csv.DictReader(f) if r["name"] == "clear"]
    periods, totals = count(frames)
    at = [0]
    for n in periods[1:]:
        at.append(at[-1] + (n or 0))

    def speeds(i, n):
        b = i
        while b > 0 and at[i] - at[b] < n and periods[b] is not None:
            b -= 1
        return [(totals[i][w] - totals[b][w]) / max(1, at[i] - at[b]) * 1000 / PERIOD / PER_TURN[w] * CIRCUMFERENCE * 3.6 for w in range(4)]

    print(f"== {path}: {len(frames)} frames")
    top = max((sum(v[w] for w in OTHERS) / 3 for v in (speeds(i, 100) for i in range(110, len(frames), 5) if None not in periods[i - 109:i + 1])), default=0)
    print(f"   highest speed over 2 s: {top:.1f} km/h")
    i = 0
    while i < len(frames):
        if frames[i][1][RL] != INVALID:
            i += 1
            continue
        j = i
        while j < len(frames) and frames[j][1][RL] == INVALID:
            j += 1
        if j - i >= 3 and i == 0:
            print("   RL invalid from the first frame on: already latched")
        elif j - i >= 3:
            v = speeds(i - 1, 25)
            line = f"   RL fault at {sum(v[w] for w in OTHERS) / 3:5.1f} km/h, last count {frames[i - 1][1][RL]:3d}, RL/RR before {v[RL] / v[RR]:.3f}"
            before = [c for c in clears if c <= frames[i][0]]
            if before:
                r = next(x for x in range(len(frames)) if frames[x][0] >= before[-1] and frames[x][1][RL] != INVALID)
                turns = (totals[i - 1][RL] - totals[r][RL]) / PER_TURN[RL]
                line += f"; {(frames[i][0] - before[-1]) / 1000:.1f} s after the clear, {turns:.1f} turns counted from {(frames[r][0] - before[-1]) / 1000:.1f} s on"
                if None in periods[r + 1:i]:
                    line += " (a pause in it)"
            # How far the wheel had turned since the wide gap passed the sensor: at the last good frame, and at the first FF.
            a = i - 1
            while a > 1 and periods[a] is not None and frames[a - 1][1][RL] != INVALID and totals[i - 1][RL] - totals[a][RL] < 150 * PER_TURN[RL]:
                a -= 1
            if totals[i - 1][RL] - totals[a][RL] > 25 * PER_TURN[RL]:
                way = (totals[i - 1][RL] - totals[a][RL]) / PER_TURN[RL]
                good = (way - gap_place(totals, a, i - 1) + 0.5) % 1 - 0.5
                m = max(a, i - 21)
                next_frame = sum((totals[i - 1][w] - totals[m][w]) / PER_TURN[w] for w in OTHERS) / 3 / max(1, at[i - 1] - at[m]) * (periods[i] or 1)
                line += f"\n      the wide gap was {good:+.2f} turns past the sensor at the last good frame, {good + next_frame:+.2f} at the first FF"
                line += "" if periods[i] == 1 else f" ({periods[i] - 1} frames missing in between)"
            print(line)
        i = j

    # Stretches without a break, faster than 30 km/h, all counters valid.
    s, found = None, []
    for x in range(51, len(frames) + 1):
        ok = x < len(frames) and INVALID not in (frames[x][1][RL], frames[x - 1][1][RL]) and periods[x] and periods[x] < 40 and speeds(x, 50)[RR] > 30
        if ok and s is None:
            s = x
        if not ok and s is not None:
            if totals[x - 1][RR] - totals[s][RR] >= 20 * PER_TURN[RR]:
                found.append((s, x - 1))
            s = None
    for w in range(4):
        way, once, near, step = ring(w, found, totals)
        print(f"   {WHEELS[w]} over {way:5.0f} turns: step {step:+.2f} pulses, once per turn {once:.3f}, background {near:.3f}")


for p in sys.argv[1:]:
    analyse(p)
