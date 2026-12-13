# Runtime contract

The existing desktop registry adds `LINUX_TOUCH`. Its exact registered descriptor or Programs entry opens one ordinary DeskPanels window. A descriptor never supplies a path, arguments or environment. The native launcher lists Ink pad and, only when the private archive marker is present, LBreakoutHD. No WebView action can start an arbitrary program through this module.

## Launch

One file lock per WinDeck private installation prevents simultaneous writers. A stopped instance in another WinDeck copy has its own app-private storage. A new run directory under `no_backup/DeskTouch` receives only a checked save. Installed files live in `pad-190dddb2d7de3847` and `game-190dddb2d7de3847`. The current ABI must include ARM64. The existing DeskXLBinary verifier owns all XL extraction. DeskTouchPack then verifies the two shared files needed by Ink or nine by the game, by size and individual SHA-256. No fixed editor ZIP hash appears in the Touch runtime.

All link and executable names come from compiled constants. The 17 dependencies, the loader and game program are pinned. A changed installed file can be repaired from verified APK assets. An unexpected file or directory fails the launch. Regular files must have the authorized sizes and hashes. The optional package assets end in `.apk.bin`. They are Alpine archives. On first use and repair the whole archive is hashed, then the compiled offsets select the signed data bytes. The Android side does not run package scripts, use TAR paths or install an Android app.

The dedicated Linux adapter relocates exactly the guest resource prefix `/usr/share/lbreakouthd` into the verified working directory. It loads with the musl loader's fixed `--preload` switch. The final `--` keeps six consumed pointers at ARM64 entry. There is no system-wide loader hook. HOME and TMPDIR point to the private run directory. The environment is rebuilt with nine known entries. The guest shares WinDeck's ordinary Android UID and privileges. Paths, hashing and the adapter provide no general security sandbox.

## Transport

The guest's stdout pipe carries little-endian frames. Ordinary program diagnostics go to a separately drained stderr pipe. The header consists of six 32-bit fields in this order.

| Field | Expected value |
|---|---|
| Magic | `0x31544457` |
| Sequence | Starts at 1 and increments on every exchange |
| Width, height | 640 × 360 or 853 × 480 |
| First row, number of rows | Bounded by height, full height on a geometry change |

The payload is a consecutive row span of RGB565, aligned to an even number of pixels per row. A zero span asks for input without changing the image. One 20-byte response contains five unsigned 32-bit values in order, sequence, operation, x or SDL scancode, y, and a flag for time spent paused. Operations 0 through 7 mean idle, down, up, move, key down, key up, reset and quit. Only Return, Escape, Up and Down are valid key codes. Unrecognized dimensions, sequence numbers or incomplete frames fail closed.

At most one frame is in flight. The worker stages complete rows, patches the latest full buffer under a lock and coalesces UI callbacks. The UI alone owns and updates the Android bitmap. The surface draws the true content width excluding the padded column. DeskSmallClient handles the outer window transform. The surface handles letterboxing and ignores a down outside the image. One active pointer drives the SDL mouse. Resizing, loss of focus, cancellation or changed geometry release active input. The 24-entry queue coalesces consecutive moves and clears to a reset on overflow. Normal input exchange is capped at 30 Hz. Closing skips this rate limit.

## Session, pause and failure

The session moves through OPENING, STARTING, RUNNING, PAUSED, STOPPING and CLOSED or FAILED. The private result object supplies the phase, exit code, elapsed and first-frame times, frame count, pixel bytes, timeout, restore, commit, cleanup and resumability. The launcher shows an English outcome. It never renders guest log text.

Pause blocks the child at its next frame exchange. Hidden, covered or unfocused views pause automatically. An explicit pause persists when the window is uncovered. A resumed packet excludes the waiting interval from the guest's SDL tick clock. The current profile has no audio playback device. The old idle audio thread is absent. Missing audio and initial preference or global high-score messages can appear in upstream diagnostics.

**Save & exit** and the title-bar close both ask for a clean SDL quit. Repeated quit requests cover transitions that discard events. The startup I/O budget is 30 seconds. The running and closing budgets are 9 seconds and ordinary pause waiting is exempt from the inactivity check. The supervisor detects child loss even while paused. Forced close or malformed data leaves the last published profile in place. The title-bar callback completes only on a successful close.

Ink uses `pad.profile` with validated `Ink.dat`. The game uses `game.profile` with `.lbreakouthd/lbreakouthd.conf`, `.hscr` and `.sav` companions. High scores and the save are optional. Each source is bounded to 128 KiB. The profile bundles its files with a type tag, lengths and a SHA-256 checksum. A clean exit with a frame permits validation, a forced temporary file write and same-directory atomic replacement. The hash detects corruption. It does not authenticate changes made by another component of the same UID. There is no mid-session autosave or claim of recovery from power loss during the final filesystem operation.
