# Genesis Coupe 4B1 test data

Real logs from my 2014 Genesis Coupe 2.0T with a Veepeak OBDCheck BLE (ELM327 v1.5, `ATCRA4B1` + `ATMA`). The unit and acceptance tests of the wheel-speed and fault-detection code use them.

**All of these drives are from the car with the suspected cracked ring** at the rear left. Photos strongly suggest the crack; it is not confirmed until the axle is out. A log after the axle change will be the healthy reference.

## Files

| File | What | RL faults |
|---|---|---|
| `fixtures/genesis_4b1_highway_faults.csv` | 4,968 frames, 2026-12-18, web tool. About 30 s around each fault plus 30 s of healthy running; there are pauses between the segments | **3** |
| `fixtures/genesis_4b1_city_clean.csv` | 15,000 frames (about 6 min), 2026-12-18, web tool, up to 84 km/h | **0** |
| `fixtures/genesis_20261222_123527.csv.gz` | 17,381 frames, app v0.1.23: 5 min of town, then the highway | **2** |
| `fixtures/genesis_20261222_232630.csv.gz` | 68,304 frames (25 min), app v0.1.23, highway | **6**, and RL already latched at the start |
| `fixtures/genesis_highway_abs_events.csv` | ABS reads and clears of the first highway drive. Ignore the "km/h" in the ALARM rows: they were 2x too high | |

The two logs of 2026-12-22 are the app's session CSV, cut down to what matters here: wheel frames, the ends of the listening windows (`ATMA`), other commands as `other_command`, reads and clears of the ABS (7D1) and 7D2, OBD speeds. The VIN and the Bluetooth address are not in them. The app's own results of that day (speeds, faults) are left out too: they were wrong, see below.

`analyze_4b1.py` is the reference analysis (`python3 analyze_4b1.py fixtures/genesis_4b1*.csv fixtures/*.gz`). The app's results must match it; the tests are `FixtureAcceptanceTest` and `Dec22Test`.

## Decoding

- Bytes 1–4 (1-based) are FL, FR, RL and RR, 2 pulses per tooth: 92 pulses per turn at the front, 94 at the rear. Byte 8 is the sum of the others (low byte), in every frame.
- **The counters run from 0 to 254.** FF never appears on a healthy wheel, in any of more than 100,000 frames, and each of about 20,000 steps over the wrap is exactly one pulse too big when it is unwrapped with 256. Unwrap with Δ mod **255**.
- **FF is the ABS module's "invalid".** On a fault RL goes to FF and stays there until the code is cleared (KWP `14 FF 00`) or the ignition is cycled. The step to FF is no pulses. The last counts before it were 59, 9 and 123 in the first highway drive: RL does not freeze at its last value.
- **The car sends one frame every 20 ms.** They arrive in bursts, up to a second late, so speed is km/h = pulses per frame × 50 ÷ pulses per turn × circumference × 3.6, over at least 0.5 s. By arrival times the logs showed up to 358 km/h, and one fault at 59 km/h that was at 116.
- About 48 of 50 frames per second arrive. How many are missing follows from the pulses, and after the adapter was told to listen again also from the clock: that frame is punctual, as nothing is left in the adapter. Checked: the clock alone then predicts the pulses to within half a pulse (median).
- Gaps while codes are cleared reach 2 s. At 115 km/h the counters begin again every 170 ms; the speeds before and after tell how often.
- Circumference about 2.00 m, not calibrated. The front wheels turn 1.7 % more often than the rear ones (the rear tyres are bigger). First comparison with the car's own speed: 2.019 m at the front, from 69 km/h only, so provisional.

## Expected results

Speeds with 2.00 m, the average of the other three wheels over the 0.5 s before the fault.

| Drive | Faults at | Turns of RL from the clear to the fault (time) | RL/RR on straights | Top speed |
|---|---|---|---|---|
| Highway, Dec 18 | 101, 116, 103 km/h | pauses in between | 1.000 | 117 km/h |
| City, Dec 18 | none | | 1.000 | 84 km/h |
| Dec 22, 12:35 | 97, 107 km/h | more than 1,061 (346 s, with a pause); 589 (40 s) | 0.9995 | 114 km/h |
| Dec 22, 23:26 | 116, 116, 116, 116, 66, 68 km/h | 304 (19.5 s), 273 + 5.5 s unseen (23.2 s), 318 (21.0 s), 372 (23.6 s), 315 (33.0 s), 314 (33.7 s) | 1.000 | 124 km/h |

The app adds what the wheel turned before it could be counted (it takes 0.1 to 0.8 s until RL counts again after the clear, and in the second case the recording began later), and says how much of the number that is: 310, 361, 337, 378, 317, 315.

In that drive the turns are alike (within 20 %) while the time differs by 70 %: that points to a part that turns with the wheel. Between the drives they are not alike (300 to more than 1,000), so it is no fixed number.

## Once per turn (experimental)

RL's pulses minus what the front wheels let expect, without the slow trend, repeat with each turn of the wheel:

| Drive | RL | RR | Other rhythms of RL (0.6 to 1.4 per turn) |
|---|---|---|---|
| Highway, Dec 18 | 0.35 pulses | 0.02 | up to 0.04 |
| City, Dec 18 | 0.33 | 0.04 | 0.05 |
| Dec 22, 12:35 | 0.35 | 0.04 | 0.03 |
| Dec 22, 23:26 | 0.35 | 0.03 | 0.04 |

It is there in every stretch from 45 to 124 km/h, also in the city drive without a fault. Laid over one turn it is a sawtooth: at one spot RL drops back by about 1.1 pulses (half a tooth), and wins it back evenly over the rest of the turn. A ring off centre would give a smooth wave, a missing tooth would change RL/RR. One gap that is too wide, with the other teeth a little closer together, fits a ring that has cracked and opened. This is a hint and not a proof, until the axle is out.

(With 256 instead of 255 for the unwrapping, this drowns: every wrap adds a pulse that was not there.)

## What the hand-turn log is good for

The log of 2026-12-26 (rear wheels turned by hand on stands) is not in here. It confirms the mapping of RL and RR and 94 pulses per turn. It says nothing about speed, the FF rule or faults: the wheels turned too slowly, and the faults only came while driving.
