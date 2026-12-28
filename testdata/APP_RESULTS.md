# App results on these fixtures

`FixtureAcceptanceTest` and `Dec22Test` (android/app/src/test/.../wheels/) run the drives through the app's own
`LogReader` → `PulseSpeedCalculator` → `FaultDetector` → `DriveReport`. The expected values are those of
`analyze_4b1.py` (see `README.md`), which was written separately.

| Check | Highway | City | Dec 22, 12:35 | Dec 22, 23:26 | Dec 26, 18:08 | Dec 28, 17:47 |
|---|---|---|---|---|---|---|
| New RL faults, km/h | 101, 116, 103 | none | 97, 107 | 116, 116, 116, 116, 66, 68 | none | 52 |
| Already latched at the start | – | – | – | RL | – | – |
| RL/RR just before each fault | 1.000 / 1.001 / 0.998 | – | 1.000 / 0.999 | 0.99 to 1.01 | – | 0.997 |
| Stalls / deviation alarms | 0 / 0 | 0 / 0 | 0 / 0 | 0 / 0 | 0 / 0 | 0 / 0 |
| Top speed over 2 s | 117 | 84 | 114 | 124 | 97 | 76 |
| One wheel turn: step of RL / the biggest of the others | 0.84 / 0.15 | 0.69 / 0.22 | 0.94 / 0.09 | 0.97 / 0.09 | 0.78 / 0.10 | 0.87 / 0.12 |
| Once per turn, RL / RR | 0.35 / 0.02 | 0.33 / 0.04 | 0.35 / 0.04 | 0.35 / 0.03 | 0.33 / 0.04 | 0.33 / 0.03 |

Pulse for pulse, app and script differ by nothing in the log of 12:35, and by two wraps (510 pulses of about 5 million)
in the one of 23:26.

## What changed on 2026-12-26

- Version 0.1.23 found 7 faults in the 23:26 log. The first of them was RL at FF from the first frame on: an old one.
- It gave 59 and 136 km/h for two faults that were at 116, and a top speed of 184 km/h, because it trusted the arrival
  times of the frames.
- Version 0.1.62 called the drive of Dec 26 fixed: "No fault in 21.8 km above 95 km/h". It was 2 s. The recording had ended,
  and the test counted on at the last speed. Now: "No fault this drive, but the RL ring has an uneven gap. Not fixed. Too short to
  judge the fault: only 2 s above 95 km/h".
- The earlier explanation "the counter freezes" was wrong. It goes to FF, which is no count.
