# Car test: Genesis Coupe, 15 minutes

This is the list for one visit to the car, most important first. Stop whenever you like: every line helps by itself.
"As before" means as in the build you used last.

**Seen on 2026-12-26 with build 62:** lines 1 and 3 are right (connected in 3 seconds, engine, ABS and airbag codes
read), and the wheels count when turned by hand. Not tried yet: the report, the engine running, a drive.

**Before you start:** install the latest build over the old one from
[the download page](https://github.com/gustavotm7/obd-bench/releases/tag/android-debug). The version is at the
bottom of the connection page (button at the top right).

## Standing, ignition on, engine off (5 min)

| # | Do | Right if |
|---|---|---|
| 1 | Open the app, let it connect | About as quick as before; the title says 2014 Genesis Coupe by itself |
| 2 | Look at the ECU tiles after the scan | The ECUs you saw before, each with a tick or a number, none with a "?" |
| 3 | Hold the **ABS / ESC** tile, then **Airbag** | The same codes as before, not "could not be read" |
| 4 | **Report**, then Share PDF | VIN right, all ECUs named, nothing you know to be wrong |
| 5 | Ignition off, wait a minute, **Scan all**; ignition on, Try again | First "The car does not answer", then it works |

## Engine running (5 min)

| # | Do | Right if |
|---|---|---|
| 6 | **Live → Large** | Values change smoothly, no gaps |
| 7 | **Tools → Battery**, and start the engine when it asks | It finishes, also if the adapter blinks while cranking |
| 8 | **Tools → Catalyst / O2**, engine warm | It moves on by itself; the result is plausible |

## A short drive (5 min, a passenger holds the phone)

| # | Do | Right if |
|---|---|---|
| 9 | **Tools → Wheel speeds** | Four similar speeds, near the speedometer; no fault unless there is one |
| 10 | Stop, look at the drive report | Top speed close to what you drove |

## The first numbers for the car's history (10 min, any day it runs well)

From now on each guided test keeps its numbers and compares the next result with them. The more often a test was done while the car was fine, the
better it knows what is normal: three times is enough for "usual".

| # | Do | Right if |
|---|---|---|
| a | **Battery**, **Fuel trims**, **Sensors**, each once | "Kept as the first numbers of this car" under the result |
| b | One of them again on another day | The numbers from last time beside those of today; small changes white, not yellow |
| c | After a repair: the test again, then **Repaired something since then?** | "Before “…”" beside "Now" |

## The rear left ring (a passenger holds the phone)

First **Setup** on the wheel speeds page: sensor, spacer, the air gap you measured, axle or ring. It goes into the log.

Only with a build after 62: that one could stop recording without a word, and took the speed from the arrival of the
frames.

**In town first:** open **Tools → Wheel speeds** and drive 1 km above 30 km/h, then **Report**. "One turn of the wheel" shows RL
with one sharp step (0.7 to 1.0 pulses until now, in every drive) and RR flat. After the axle change both should be flat, and
the step below 0.25. This is the main test of the repair; it needs no fault. Send that log as well: it will be the healthy
reference.

**Then the highway:**

| # | Do | Right if |
|---|---|---|
| 11 | **Tools → Wheel sensor → Clear codes, drive** | RL and RR count together, "Above 95 km/h" goes up |
| 12 | Drive at 100–120 km/h where legal, at least 20 km | It ends by itself at the first fault, with speed, distance and wheel turns since the clear; or tap Finish: "this looks fixed" only after 20 km above 95 km/h, with left like right and no C1207 |
| 13 | Look at the result | No line "The recording ended by itself", and little or nothing "not recorded" |

Do it before and after the repair, on the same road. **Logs → the session → Analyse drive → Compare** puts the two
side by side, also when both are in the same log.

## Then send

- Under each result: **Right** or **Wrong**, and a word on it if it was wrong. After a repair: did it fix it?
- **Logs → For improvement → Send** or **Download**: one file with everything new, without VIN, Bluetooth address and positions.
- If the app closed or got stuck: connection chip → **Report a problem**, and the file it makes.
- Once: **Tools → Adapter check → Share car record**. It is the first real car on file, and from then on every
  build is tested against it.

Clear codes only if you want them gone.
