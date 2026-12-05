# Weekly listening and chart sync

Weekly Most Heard is a global rolling seven-day ranking. Each qualifying play (the existing completion-or-30-second rule) contributes one play. Genuine replays count; retrying the same event ID does not.

Offline events retain their original occurrence time, stable event ID and account ownership in persistent storage. Unconfirmed plays no longer disappear at the former 200-event cap or because another operation holds the queue lock. They upload after connectivity returns; no global ranking can be fetched while fully offline. The app displays its last downloaded global chart until then.

A separate five-second queue retry loop handles pending plays even after playback stops. Confirmed uploads request a chart refresh. Charts consumers on Home, Reciters and Search poll every 15 seconds while composed, retaining last-good data on network failure. This is near-real-time polling rather than a WebSocket feed; actual delivery can take longer on weak networks or while the OS suspends the app.

The server reads charts from play events on demand with a coalesced five-second cache. Both `charts/global` and `global_charts` document endpoints use this path, independent of the daily rollup job. A created-at index bounds the event scan. Scheduled rollups remain for stored snapshots and social counts.

Plays already discarded by older clients cannot be reliably reconstructed from aggregate lifetime totals. Stored historical events are re-counted by the new server path; newly recorded offline events remain queued until confirmed.

## Verification (2026-12-05)

- Backend build and 23 tests passed, including live public endpoint transport, cache coalescing, retry after failure, time-window expiry, offline timestamps and repeat-event deduplication.
- 884 shared Android tests and 7 app tests passed. New checks cover retention beyond 200 plays, restored timestamps/IDs/acknowledgements, concurrent recording and forced chart refresh inside the cache window.
- Android release build passed; APK: `androidApp/build/outputs/apk/release/androidApp-release.apk`.
- Backend-only deployment succeeded (commit `9179942`), preserving live admin files and schema additions. Read-only production verification found 219 expected weekly plays from stored events; the live endpoint returned the same 219, versus 179 before deployment.
- Updated app installed in Quran_Heroku emulator. Visible rankings automatically refreshed from the cached podium (13 / 5 / 4 plays) to the live podium (136 / 30 / 20 plays) without an app restart.
- A complete emulator offline-playback/reconnect check did not finish because the emulator closed. Physical-device and iOS build/runtime verification were not performed.
