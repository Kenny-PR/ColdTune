# ColdTune

**Cooler. Quieter. Longer.**

ColdTune was created because the AYN Odin2 Portal does not have a quick menu like the Thor. It gives the Portal that missing in-game quick panel with M1/M2, plus tuning that lowers CPU and GPU limits in controlled steps so your Portal can run cooler and quieter, without root. One tap applies a mode, Stock restores your original limits exactly, and everything is verified by reading the values back from the device.

## Changelog — v1.0.2-updater-ranking-fix-test (tester build, not published)

versionCode: 67

- Updater no longer offers the old v1.1.1-beta-op3-fix over
  v1.0.2-beta (Kenjiro, 2026-12-28 20:25: update available said
  v1.1.1 beta op3 fix). Cause: that release's notes carry no
  versionCode, so it fell back to name comparison and 1.1.1
  looked newer than 1.0.2, even though its build is code 51 and
  v1.0.2-beta is code 65. Now versionCode in the notes ranks
  first across all releases: the highest coded release is the
  update, semantic version is only a fallback for uncoded
  releases that no coded release proves older (published after
  the highest coded release with a higher version). Verified
  against the live release list: v1.0.1 code 56, v1.1.1-beta
  no code, v1.0.2-beta code 65.

## Changelog — v1.0.2-log-format-test (tester build, not published)

versionCode: 66

- Copy report is now a proper log (Kenjiro, 2026-12-28 20:22:
  "Logs should be in a log format"). Every line is
  `yyyy-MM-dd HH:mm:ss.SSS L/Tag: key=value ...` (logcat style:
  I info, W warning, E error, D debug), grouped in sections
  DEVICE / LIMITS / BATTERY / ACTION LOG / FPS / WATCHDOG /
  SCRIPT LOG. No prose paragraphs; multi-line entries become
  one log line each; old persisted "[HH:mm:ss]" entries are
  normalized at report time. All evidence kept.

## Changelog — v1.0.2-desired-mode-fix-test (tester build, not published)

versionCode: 65

- Desired mode wins (Kenjiro, 2026-12-28 20:10: stuck on
  Checking… with "current limits do not match any mode or Stock"
  after a kill; "I want to stay at the mode I set"). Root cause:
  apply refused unknown caps, so revival restore could never win
  when AYN changed caps while ColdTune was dead, and UI detection
  looped on unknown. Now a central desired-mode reconciler runs
  on revival, app open, panel open/detection and service
  heartbeat: if the mode the user set differs from readback
  (Stock, unknown, or another mode) it reapplies that mode
  verified, deduped with a 20 s failure-retry cooldown. Engine
  apply no longer rejects unknown caps when originals are valid
  or known Portal Stock originals are recoverable (OP3 still
  refuses without a valid baseline). Panel/main show
  "Restoring <mode>…" (or the real failure) instead of Checking,
  panel detection has an 8 s stale-result timeout, and a user
  Stock selection is never fought.

## Changelog — v1.0.2-mode-restore-fix-test (tester build, not published)

versionCode: 64

- Mode restore after revival (Kenjiro test, 2026-12-28: process
  came back after an Android kill but stayed on Stock and never
  returned to the previous mode). AYN/Android can reset caps to
  Stock while ColdTune is dead, and detection then cleared the
  persisted mode, so nothing reapplied it. On service start in
  the same boot, ColdTune now checks the mode left active
  (manual via persisted/last verified mode, Auto via its toggle)
  against readback caps and reapplies it once through the
  verified path if they differ, logging the restore. A heartbeat
  from before this boot means reboot: it stays on Stock unless
  boot reapply is on. A verified user Stock selection clears the
  desired mode, and a Stock tap during revival wins, so the
  restore never fights the user.

## Changelog — v1.0.2-watchdog-revival-fix-test (tester build, not published)

versionCode: 63

- Watchdog revival fix: Kenjiro's 20:00 report showed heartbeat 59 s,
  LOW MEMORY exit 49 s earlier, pid file none, and every relaunch
  exiting on flock. Cause: the flock fd was inherited by child
  processes; when the watchdog shell died, a hung am/dumpsys child
  kept the lock forever. Watchdog v3 drops flock, uses mkdir lock +
  owner pid + owner heartbeat, kills/takes over a wedged owner
  (own heartbeat >20 s), timeouts am/dumpsys/ps, logs every check
  and revive result. Version bump kills the old watchdog.

## Changelog — v1.0.2-performance-detection-fix-test (tester build, not published)

versionCode: 62

- Exact Performance caps no longer read UNKNOWN (Kenjiro report
  2026-12-28 19:57: caps 1785600/2323200/2476800, GPU 615,
  persisted rendimiento, but recorded originals were corrupted to
  672/1785, 1536/2323, 595/2227, GPU 615). Exact manual/Auto caps
  now classify by readback regardless of mins or recorded
  originals. Originals validation rejects mode-like tuples and
  Portal GPU below 680 MHz; invalid originals recover known Portal
  Stock originals (prime normalized 2956800). Capture/refresh
  refuse to record a mode/Auto profile as Stock originals, while a
  single AYN intermediate cap with GPU 680 remains a valid baseline.
  Restore proceeds after recovery instead of lockout.

## Changelog — v1.0.2-hud-revival-fix-test (tester build, not published)

versionCode: 61

- FPS HUD returns after a kill (Kenjiro, 2026-12-28: watchdog
  revival worked, panel answered, but the HUD stayed gone until
  toggled off/on in the panel). The fpsHud preference survived
  the LMK kill while FpsHudService and its window did not, and
  nothing restarted them. FpsHudService.ensureRunning() now runs
  on ColdTuneService start/revival (posted until the service is
  foreground), accessibility rebind, quick panel close, app
  resume, and the 60 s heartbeat self-heal. It only acts when
  the HUD was left on and overlay permission is granted, defers
  its window while the panel is open, never adds a duplicate,
  and a start racing a toggle-off cannot resurrect it.

## Changelog — v1.0.2-stock-prime-fix-test (tester build, not published)

versionCode: 60

- Stock detection with prime at cpuinfo_max (Kenjiro photo
  2026-12-28: caps 2.02/2.80/3.19 GHz, GPU 680, shown
  Unregistered). Exact Stock caps now classify Stock first,
  prime 3187200 or 2956800, regardless of mins/tables/lost
  originals. Originals recover normalized: prime recorded
  2956800, never 3187200 (load/persist/capture/restore all
  normalize; restore readback accepts the 3.19 boot variant).

## Changelog — v1.0.2-unregistered-fix-test (tester build, not published)

versionCode: 59

- Quick panel no longer shows Unregistered for coherent caps
  (Kenjiro photo 2026-12-28: 48C CPU live, 32 FPS, RAM 83%, no
  mode selected). Exact mode caps classify as that mode even if
  recorded originals were lost to a kill mid-persist/update/revival;
  Portal 2 recovers known hardware Stock originals, OP3 logs caps
  without inventing a baseline. Coherent baseline detection is
  caps-primary: unreadable mins/tables/related no longer reject it.
  State persists synchronously and atomically. Panel seeds from
  persisted mode, shows Checking instead of Unregistered, and
  retries detection every second until a mode resolves.

## Changelog — v1.0.2-revival-5s-test (tester build, not published)

versionCode: 58

- Revival watchdog now checks every 5 s instead of every 10 s
  (Kenjiro, 2026-12-28). The service heartbeat remains every 5 s.
  A missing process is revived once its heartbeat is over 6 s old
  (one missed beat plus grace); a heartbeat over 15 s old (three
  missed beats) is revived even if a process remains. Revive
  attempts keep a 15 s cooldown to avoid command spam while the
  service restarts. The loop is a shell `sleep 5`, so battery cost
  is negligible. Expected revival is roughly 1–11 s after a spike
  kill (typically around 6 s), depending on where the kill lands
  between heartbeats and checks; device testing still decides.

## Changelog — v1.0.2-revival-test (tester build, not published)

versionCode: 57

- Revival fix for the v1.0.1 spike kill that never came back until
  the QS tile was tapped. The inexact watchdog alarm can be
  deferred under memory pressure, Android 13 can refuse its
  background foreground-service start, and accessibility is not
  rebound until something else binds the process. Primary revival
  is now a small detached watchdog script generated into the app's
  internal files and launched through PServer while the Quick
  Panel and/or Cache Guard is on: every 10 s it checks the
  heartbeat file the service beats every 5 s (mtime, epoch content
  as fallback) and whether the ColdTune process exists, and if the
  process is gone with a heartbeat over 8 s old, or the heartbeat
  is over 20 s old, it runs `am start-foreground-service` for
  ColdTune's own service only, as root, at most once per 20 s,
  logging every attempt to `revival-watchdog.log` (shown in Copy
  report). Single instance via flock/mkdir lock + pid check, stale
  locks reclaimed, stop file + enabled file removed when panel and
  guard are both off (script exits within 10 s), force-stopped app
  is never revived, no `oom_score_adj` changes and no other package
  is touched. Launched on service start, panel/guard enable,
  accessibility rebind, tile tap and boot, re-ensured every 60 s
  from the service heartbeat.
- Alarm fallback kept: exact alarm only if the user has already
  granted "Alarms & reminders" (`SCHEDULE_EXACT_ALARM` declared,
  never prompted, never required); otherwise the inexact window
  alarm as before. `USE_EXACT_ALARM` evaluated and rejected — it
  auto-grants but is meant for alarm-clock/calendar apps.
- Accessibility rebind now always refreshes the survival service
  and re-ensures the watchdog, not only when the service looks
  dead.
- Honest limit: revival lands roughly 10–25 s after a kill, not
  instantly, and still depends on PServer being alive to launch
  the script in the first place; without PServer only the alarm
  fallback remains.

## Changelog — v1.0.1 (replacement build)

versionCode: 56

- Quick panel CPU temperature fixed (panel view references were nulled after build, leaving the placeholder); temperature no longer shows "--": temperature
  reading now scans every thermal zone (cpu/cluster/soc/tsens and
  more), handles milli/centi/deci units, keeps the last good value
  through transient failures, falls back to a PServer read when
  direct sysfs fails, and only then to battery temperature,
  labeled Battery. Same fix in main screen, FPS HUD and Auto logs.

## Changelog — v1.0.1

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
