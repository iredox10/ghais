# Admin responsive checks

The existing Ghaith emerald and dark interface is the visual reference. The layout now uses a mobile navigation drawer, wrapping header and page actions, contained horizontal table scrolling, viewport-sized dialogs, and a wrapping audio player. Desktop navigation remains visible from 1024px.

## Verification

- All nine admin routes checked with populated API responses at 320, 390, 768 and 1280px. No page-level horizontal scrolling.
- At 320px: login, navigation, listener and reciter profiles, reciter form, Archive import, mood editor, playlist form, broadcast preview, search, playback speed and ambient mixer checked for overflow.
- Navigation closes after selection, Escape and desktop resize; keyboard Space opens the menu. Focus is trapped in dialogs and restored on close.
- Production Vite build passed. Admin tests: 25 passed, 3 database integration tests skipped.
- Checks use headless Chrome with the real read-only API. No broadcasts, imports or edits were submitted. Audio playback was stubbed for layout checks.

Physical iOS/Safari and Android browsers have not been tested. Data tables deliberately scroll horizontally to preserve access to every column.
