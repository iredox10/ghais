# Home screen bug fixes

- [x] Make the Jump back in card open/resume the history item it displays, including devotional items.
- [x] Report unavailable saved reciters instead of silently playing another voice.
- [x] Show only enabled listening plans within their active dates in Today's Plan.
- [x] Make the reminder time explicit and keep the offer available when scheduling fails.
- [x] Refresh Daily Mix when the set of heard tracks changes.
- [x] Match followed-reciter releases across known reciter aliases.

## Validation

- [x] Add regression coverage for history routing, reciter resolution, plan eligibility, mix inputs, alias matching, and reminder failures.
- [x] Run shared and Android unit tests and build the debug APK.
- Device verification: not run; no phone is connected.

Validation: 877 shared tests and 3 Android app tests passed, including 8 new home regressions. Debug APK build passed. iOS compilation and on-device interaction were not checked.
