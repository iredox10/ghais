# Android downloads

## Screen-off fix

Previously, OkHttp transfers ran in an application coroutine scope with an ordinary progress notification. That did not give them foreground execution priority or keep the CPU awake after locking the screen.

User-requested transfers now start `QuranDownloadService`, declared as a non-exported `dataSync` foreground service. It posts the download notification immediately (including when notification permission is denied), holds a bounded partial CPU wake lock, and watches the active progress map. Completion, pause, cancellation and network-wait states stop the service; destruction releases the wake lock. Android 15+ timeout callbacks pause transfers and stop the service. Partial-file range resumption remains in the existing download engine.

Concurrent progress and completed-key updates use atomic StateFlow updates so one transfer cannot hide another. Jobs are registered before execution starts. Delete/clear cancel their sockets and remove retry entries so deleted transfers do not return through the retry queue.

## Recommended next features

1. **Durable queue recovery:** save active, queued and explicitly paused requests, restore them after app/process restart, preserve user pauses, and schedule eligible recovery through Android's transfer/job APIs. Current persistence only covers the network-retry queue.
2. **Transfer details:** downloaded/total MB, speed, remaining time and a distinct queued/waiting/failed state. Avoid estimating ETA until enough data is available.
3. **Wi-Fi queue:** retain requests when Wi-Fi-only blocks them, explain why they are waiting, and resume when an eligible network arrives. The current gate marks these requests failed instead of retaining them.
4. **Storage checks:** estimate required space before large batches, stop safely on low storage and offer selective cleanup.
5. **File validation:** verify audio responses and completed lengths; add server-supplied checksums/validators for safe partial resumption if a source file changes.
6. **Queue controls:** per-item pause/resume/cancel, reorder/priority and configurable parallelism in the downloads screen, alongside the existing notification-wide controls.

## Verification scope

Automated service tests cover foreground notification creation, CPU-lock lifetime, keeping the service alive with another active transfer, stopping when all transfers finish and handling system timeouts. No physical phone was connected during this change. Lock-screen/Doze and manufacturer-specific battery management still require a device check; a user force-stop is not a supported way to continue work.

Platform references: [dataSync foreground service](https://developer.android.com/develop/background-work/services/fgs/service-types#data-sync), [service timeouts](https://developer.android.com/develop/background-work/services/fgs/timeout), [wake locks](https://developer.android.com/develop/background-work/background-tasks/awake/wakelock), [user-initiated transfers](https://developer.android.com/develop/background-work/background-tasks/uidt).

Verification on 2026-12-01: shared Android unit tests 881 passed; app unit tests 7 passed, including four new download-service lifecycle tests. Release assembly passed. The release APK is `androidApp/build/outputs/apk/release/androidApp-release.apk`.
