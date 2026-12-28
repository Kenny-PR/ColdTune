# ColdTune

**Cooler. Quieter. Longer.**

ColdTune was created because the AYN Odin2 Portal does not have a quick menu like the Thor. It gives the Portal that missing in-game quick panel with M1/M2, plus tuning that lowers CPU and GPU limits in controlled steps so your Portal can run cooler and quieter, without root. One tap applies a mode, Stock restores your original limits exactly, and everything is verified by reading the values back from the device.

## Changelog — v1.0.1

versionCode: 54

- RAM survival, stronger: tester log (GameNative, 6.5 GB used) showed
  LOW MEMORY kills every few seconds despite the foreground service.
  ColdTune now trims its footprint earlier under pressure (closed
  panel views dropped at moderate trim, log capped), beats a
  heartbeat every 5 s, and the watchdog checks every ~10 s with
  accessibility rebind revival. Honest limit: Android will still
  protect the game first at extreme pressure; the goal is killed
  less, back faster, M1/M2 answering. No negative oom_score_adj.
- Cache Guard earlier and gentler: polls every 2 s and drops clean
  file cache before the kill line (free < 1.75 GB / 1.00 GB gentle
  rules, 30 s gentle cooldown; firm/critical rules keep faster
  response), instead of drops landing after kills already started.
- AYN intermediate caps handled: coherent limits below hardware
  stock (e.g. Portal 2 policy3 2.71 GHz AYN cap, OP3 policy0
  2227200) are captured as the Stock restore baseline instead of
  UNKNOWN lockout; modes and Auto only lower from that baseline and
  Stock restores exactly what was found.
- Built-in updater: Settings, Check for updates against the
  Kenny-PR/ColdTune GitHub releases. Auto check once a day (on by
  default), Stable channel by default, Beta for pre-releases.
  Release notes before download, progress, SHA-256 verified when
  published, package/version/signing certificate always verified,
  Android confirms every install. versionCode in release notes
  wins, so v1.0.1 (54) is offered over v1.0.0 and beta test builds.
- Odin 3 Portal (CQ8725S) beta support included: chip detection,
  policy0+policy6, ClusterTune-profile caps (MIT, credited),
  GPU/Auto snapped to live device tables, never above the captured
  baseline. Still experimental until OP3 testers confirm.
- Quick Panel survival foreground service while the panel is enabled.

## Changelog — v1.0.0 (first public release, 2026-12-28)

### Modes that fit how you play

- **Cold** — the coolest manual mode, for light games and long sessions.
- **Balanced** — the everyday balance between smoothness and heat.
- **Performance** — the fastest manual mode, still capped below stock for heat.
- **Auto** — pick a target of 30, 60 or 120 FPS and ColdTune walks an 8-step ladder by itself, one step at a time, looking for the coldest step that still holds your target. It remembers the sweet step per game, uses the full stock GPU ceiling only at the top step, and holds still during menus and loading screens instead of chasing ghost frames.
- **Stock** — restores your Portal's original limits and permissions exactly as captured.

Mode changes apply directly, with no confirmation screen, and confirm fast: the selected mode lights instantly and verification finishes by readback, usually in well under a second. A safety re-check runs in the background to make sure the system does not re-pin the limits.

### The M1/M2 quick panel

Press M1 or M2 anywhere — home screen or inside a game — and the ColdTune panel slides in:

- Live temperature, FPS and RAM usage at a glance.
- All five modes, with Auto shown as 8 step dots so you can see what it is doing without reading text.
- **Fan** control: Quiet, Smart or Sport.
- **LED Sticks**: 24 colors, full RGB sliders and brightness.
- Brightness and volume pill sliders with drawn icons.
- Screenshot, Clear RAM, FPS HUD toggle and Open app actions.
- Opens and closes cleanly with smooth animation — no flicker, no scrollbar flash.

### FPS you can trust

- The FPS meter reads real presentation timestamps from the game's surface, so it tracks what you actually see instead of guessing.
- Optional **FPS HUD** overlay shows FPS, target, temperature, RAM and the Auto step dots while you play. Turn it on or off from Settings or directly from the quick panel.

### Memory tools for the 8 GB Portal

- **Clear RAM** closes live background apps for real — everything except ColdTune itself, the app you are currently in, and essential system parts — then reports how many apps closed and how much memory was actually freed, measured, not promised.
- **Cache Guard** (off by default) watches memory pressure and frees clean file cache before games run out of room, so heavy titles are less likely to be killed during loading.

### Make it yours

- Five themes: Aurora, Ice Blue, Magenta Neon, Sunset and Mono Graphite.
- **Match LED color** syncs the app accent with your stick LED color.
- Everything is animated, with an Animations toggle if you prefer it still.
- Premium drawn icons throughout, English interface, Cold Gauge launcher and status icons.
- Guided setup on first launch with live permission checks, replayable anytime from Settings.

### Everyday conveniences

- Quick Settings tile showing the real active mode; tap to cycle modes.
- Optional reapply on boot, so your mode returns after a restart.
- Persistent notification with Restore Stock while a mode is active.
- Live CPU/GPU speed bars, temperature, power and battery on the main screen.
- About screen with version, safety notes and a copyable diagnostic report.

### Safe by design

- No root required. ColdTune uses the Portal's built-in system service.
- Manual modes only lower limits. No overclocking, no voltage changes, no governor changes.
- Auto never goes above stock limits.
- Original values are captured from Stock, never recaptured mid-mode, and every apply is verified by readback. If verification fails, ColdTune restores Stock.
- Do not run another tuner at the same time as ColdTune.

### Requirements

- AYN Odin2 Portal (QCS8550), Android 13.
- Permissions: display over other apps and accessibility (quick panel listens only for M1/M2 and never reads your screen), modify system settings (brightness slider), notifications (active mode with Restore Stock).

---

Created by Kenny-PR.

ColdTune is an independent project and is not affiliated with AYN.
