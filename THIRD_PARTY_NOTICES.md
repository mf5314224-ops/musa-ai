# Third-Party Notices & Open-Source Licenses — Musa AI (com.musa.ai)

Musa AI is an independent Android application written in Kotlin and Jetpack Compose.
No third-party names, logos, mascots, or visual identities appear in Musa AI's branding, icon, or primary UI; references below are strictly for legal attribution.

## 1. Conceptual Attribution & Clean-Room Boundaries
- **MIKA (`https://github.com/wangzan101/Mika`) — Apache License 2.0:** Mobile-agent workflow patterns (app blocklist, task queue, capsule shortcuts, region capture, scheduled tasks, mini-apps) were independently implemented in Kotlin/Compose. Full Apache-2.0 license text: https://www.apache.org/licenses/LICENSE-2.0
- **DSH-GO (`https://github.com/ccch1mneyyy/dsh-Go`) — Clean-Room Separation from AGPL-3.0 & MIT SDK Protocol:** The upstream Flutter app is AGPL-3.0 and its mascots/assets are proprietary. **Zero AGPL-3.0 source code and zero proprietary assets were copied into Musa AI.** Application-level features were written from scratch in Kotlin/Compose (clean-room). Remote protocol and card SDK interoperability concepts follow MIT-licensed `sdk/` and `ds-harness-remote` specifications (MIT license text: https://opensource.org/license/mit).

## 2. Direct Dependencies
| Component | License | Purpose |
| :--- | :--- | :--- |
| AndroidX (Core, Compose M3, Room, WorkManager, Navigation) | Apache-2.0 | Core runtime, persistence, scheduling, UI |
| Kotlin Coroutines & Immutable Collections | Apache-2.0 | Structured concurrency |
| Haze (`dev.chrisbanes.haze`) | Apache-2.0 | Bounded API 31+ backdrop blur |
| Tesseract4Android (`cz.adaptech.tesseract4android`) | Apache-2.0 | Local Arabic/English OCR |
| Shizuku API & Provider 13.0.0 (`dev.rikka.shizuku:api:13.0.0`, `provider:13.0.0`) | MIT | Optional read-only diagnostics UserService |
## 3. Existing bundled notices (unchanged)
- `app/src/main/assets/licenses/NOTICE.txt` — in-app Linux runtime components
  (PRoot GPL-2.0, libtalloc GPL-3.0/LGPL-3.0-or-later, libandroid-shmem
  BSD-3-Clause, Ubuntu Base rootfs), with full GPL/LGPL/BSD texts alongside it
  in the same assets folder.
- `app/src/main/assets/licenses/MIKA-DSH-NOTICES.txt` — earlier short-form
  attribution for the same conceptual sources as section 1 above; this file
  is the fuller notice and supersedes it in detail, not in substance.

This file is staged identically at the repository root
(`THIRD_PARTY_NOTICES.md`) and in `app/src/main/assets/licenses/` (where the
existing notices live, so it ships inside the APK). Keep the two copies in
sync, or drop the root copy if only one home is wanted.
