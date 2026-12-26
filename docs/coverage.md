# Coverage: cars and adapters

What has been seen on real cars. A car is listed only after someone connected to it; the demo cars do not
count. "Not tried" means exactly that.

| Car | Adapter | Protocol | Modules found | Codes read | Compared with a professional tool | Record |
|---|---|---|---|---|---|---|
| 2014 Hyundai Genesis Coupe 2.0T (BK2) | Veepeak OBDCheck BLE (ELM327 v1.5 clone) | CAN 11-bit, 500 kbps | Engine 7E0, ABS/ESC 7D1, 7D2 (probably the airbag, not confirmed), climate 7B3 (gives its part number, not its codes); the cluster (7C6) is silent | Engine, ABS/ESC, 7D2 | No | None yet |

**Expected to work, not tried on a car:**

- Other CAN cars (most from 2008 on): engine codes and data, and a scan for all other modules.
- 2000 Honda S2000 (AP1), BMW 330i (E46): engine codes and data only.
- Honda Civic Si (FA5): engine codes and data; the other modules may not answer.

## Adding a car

1. Connect, then **Tools → Adapter check → Share car record**. It reads what was not read yet.
2. Read the file. It leaves out the last 6 characters of the VIN.
3. Put it in [testdata/cars](../testdata/cars) and add a row here. From then on, every build checks that the
   app still finds the same modules on that car.
