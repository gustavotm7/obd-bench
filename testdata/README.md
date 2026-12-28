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
| `fixtures/genesis_20261226_180853.csv.gz` | 13,285 frames, app v0.1.62, town and 2 s above 95 km/h. The phone put the app to sleep for 205 s | **0** |
| `fixtures/genesis_20261228_174721.csv.gz` | 6,798 frames, app v0.1.76, the C1207 test in town, never above 76 km/h | **1**, at 52 km/h |
| `fixtures/genesis_highway_abs_events.csv` | ABS reads and clears of the first highway drive. Ignore the "km/h" in the ALARM rows: they were 2x too high | |

The logs of 2026-12-22 and 2026-12-26 are the app's session CSV, cut down to what matters here: wheel frames, the ends of the listening windows (`ATMA`), other commands as `other_command`, reads and clears of the ABS (7D1) and 7D2, OBD speeds. The VIN and the Bluetooth address are not in them. The app's own results of those days (speeds, faults) are left out too: they were wrong, see below. The rows `setup_…` were added afterwards.

**What was fitted** (all with the suspected cracked tone ring; the air gap was not measured):

| Drive | Sensor | Spacer | Faults | RL step |
|---|---|---|---|---|
| Dec 22, 12:35 | new | 1.6 mm | 2 | 0.94 |
| Dec 22, 23:26 | new | 1.6 mm | 6 | 0.97 |
| Dec 26, 18:08 | new | none | 0, but only 2 s above 95 km/h | 0.78 |

The step stayed about the same with the spacer and without: it is about the spacing of the teeth, not about the air gap, and neither the sensor nor a spacer causes it. What was fitted on 2026-12-18 is not noted.

`analyze_4b1.py` is the reference analysis (`python3 analyze_4b1.py fixtures/genesis_4b1*.csv fixtures/*.gz`). The app's results must match it; the tests are `FixtureAcceptanceTest` and `Dec22Test`.

## Decoding

- Bytes 1–4 (1-based) are FL, FR, RL and RR, 2 pulses per tooth: 92 pulses per turn at the front, 94 at the rear. Byte 8 is the sum of the others (low byte), in every frame.
- **The counters run from 0 to 254.** FF never appears on a healthy wheel, in any of more than 100,000 frames, and each of about 20,000 steps over the wrap is exactly one pulse too big when it is unwrapped with 256. Unwrap with Δ mod **255**.
- **FF is the ABS module's "invalid".** On a fault RL goes to FF and stays there until the code is cleared (KWP `14 FF 00`) or the ignition is cycled. The step to FF is no pulses. The last counts before it were 59, 9 and 123 in the first highway drive: RL does not freeze at its last value.
- **The car sends one frame every 20 ms.** They arrive in bursts, up to a second late, so speed is km/h = pulses per frame × 50 ÷ pulses per turn × circumference × 3.6, over at least 0.5 s. By arrival times the logs showed up to 358 km/h, and one fault at 59 km/h that was at 116.
- About 48 of 50 frames per second arrive. How many are missing follows from the pulses, and after the adapter was told to listen again also from the clock: that frame is punctual, as nothing is left in the adapter. Checked: the clock alone then predicts the pulses to within half a pulse (median).
- When the phone puts the app to sleep, the frames of long ago arrive first, all at once and partly damaged, then a hole, then those of now (Dec 26: 205 s). The time that is lost is what no frame accounts for.
- Gaps while codes are cleared reach 2 s. At 115 km/h the counters begin again every 170 ms; the speeds before and after tell how often.
- Circumference about 2.00 m, not calibrated. The front wheels turn 1.7 % more often than the rear ones (the rear tyres are bigger). First comparison with the car's own speed: 2.019 m at the front, from 69 km/h only, so provisional.

## Expected results

Speeds with 2.00 m, the average of the other three wheels over the 0.5 s before the fault.

| Drive | Faults at | Turns of RL from the clear to the fault (time) | RL/RR on straights | Top speed |
|---|---|---|---|---|
| Highway, Dec 18 | 101, 116, 103 km/h | pauses in between | 1.000 | 117 km/h |
| City, Dec 18 | none | | 1.000 | 84 km/h |
| Dec 22, 12:35 | 97, 107 km/h | at least 1,061 (346 s, 28 of them not recorded); 589 (40 s) | 0.9995 | 114 km/h |
| Dec 28, 17:47 | 52 km/h | 951 | 1.000 | 76 km/h |
| Dec 26, 18:08 | none; too short to judge (2 s above 95 km/h) | | 1.000 | 97 km/h |
| Dec 22, 23:26 | 116, 116, 116, 116, 66, 68 km/h | 304 (19.5 s), 273 + 5.5 s unseen (23.2 s), 318 (21.0 s), 372 (23.6 s), 315 (33.0 s), 314 (33.7 s) | 1.000 | 124 km/h |

A short time without frames (up to 10 s) is filled in by the speed after it, a long one is left out ("at least"). So the app adds what the wheel turned before it could be counted (it takes 0.1 to 0.8 s until RL counts again after the clear, and in the second case the recording began later), and says how much of the number that is: 310, 361, 337, 378, 317, 315.

In that drive the turns are alike (within 20 %) while the time differs by 70 %: that points to a part that turns with the wheel. Between the drives they are not alike (300 to more than 1,000), so it is no fixed number.

## One wheel turn: is the tone ring whole?

A wheel's pulses, minus those that the wheels of the other axle let expect, without the slow trend, laid over one turn of the wheel tooth by tooth (47 at the rear, 46 at the front). "Step" is from the mean of two teeth to the mean of the next two; "once" is the strength of the rhythm of exactly once per turn, in pulses.

| Drive | RL step | RL once | Its background (0.6 to 1.4 per turn) | FL, FR, RR: step, once |
|---|---|---|---|---|
| Highway, Dec 18 | 0.84 | 0.35 | 0.04 | up to 0.15, 0.03 |
| City, Dec 18 | 0.69 | 0.33 | 0.05 | up to 0.22, 0.06 |
| Dec 22, 12:35 | 0.94 | 0.35 | 0.03 | up to 0.09, 0.04 |
| Dec 22, 23:26 | 0.97 | 0.35 | 0.04 | up to 0.09, 0.03 |
| Dec 26, 18:08 | 0.78 | 0.33 | 0.03 | up to 0.10, 0.04 |
| Dec 28, 17:47 | 0.87 | 0.33 | 0.02 | up to 0.12, 0.03 |

- **One sharp step per turn = one gap that is too wide**, as in a cracked ring. That is RL, in every drive and every stretch from 45 to 124 km/h, also in the city drive without a fault: it falls back by about a pulse (half a tooth) at one spot and wins it back evenly over the rest of the turn.
- **Roughly how wide:** step / 2 × tooth spacing. With 5.5 mm (from a 3D scan of the ring) that is 1.9 to 2.7 mm more than the other spaces, ± 0.5 mm. Approximate.
- **The faults begin when the wide gap has just passed the sensor.** Of the 12 recorded faults 11 have both the last good frame and the first FF without a
  frame missing in between. In all 11 the wheel stood at the same place in between: 0.14 to 0.17 turns (about 7 teeth, ± 1) after the gap. Random places
  would share one 4 times in 60,000. So the gap does not only stand beside the fault, it sets it off. Why one turn does and the 300 to 1,000 before it do not is
  not known. (`analyze_4b1.py` prints the place for each fault.)
- **No highway needed:** faults at 52, 66 and 68 km/h too. Turns from the clear to the fault: 270 to 370 in one drive, 590 to 1,061 in others.
- **"No fault" and "healthy ring" are two results.** The drive of Dec 26 has no fault and no code, and still the step: "No fault this drive, but the RL ring has an uneven gap. Not fixed."
- A smooth wave would be a ring or hub off centre. Flat is healthy. (A missing tooth would show in RL/RR.)
- It needs no fault and no special drive: 200 m above 30 km/h show a crack, 600 m a healthy ring or one off centre. **This is the main test before and after the axle change.** Until the axle is out, the crack itself is a strong suspicion.
- It needs the right unwrapping. With 256 instead of 255 each wrap adds a pulse, which moves the place on the ring: the step of 0.94 becomes 0.11.

## What the hand-turn log is good for

The log of 2026-12-26 (rear wheels turned by hand on stands) is not in here. It confirms the mapping of RL and RR and 94 pulses per turn. It says nothing about speed, the FF rule or faults: the wheels turned too slowly, and the faults only came while driving.
