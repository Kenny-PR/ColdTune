# ColdTune

**Cooler. Quieter. Longer.**

ColdTune was created because the AYN Odin2 Portal does not have a quick menu like the Thor. It gives the Portal that missing in-game quick panel with M1/M2, plus tuning that lowers CPU and GPU limits in controlled steps so your Portal can run cooler and quieter, without root. One tap applies a mode, Stock restores your original limits exactly, and everything is verified by reading the values back from the device.

## Changelog — v1.0.4 (stable)

**Helper script:** If Android closes ColdTune while you play, the helper script brings it back and reapplies your mode, HUD, fan, and LED.

### New
- **NPU button:** Settings › Advanced can turn on Hexagon NPU until restart. Portal 2 firmware .338 confirmed. Portal 3 firmware .259 experimental.
  - **Credits:** The412Banner / O3P Tools and yantalibal-null / Nexagon. GPL-2.0.
- **NPU status:** Quick menu shows NPU ON or OFF.
- **Trigger mapping:** Choose M1 only, M2 only, both, or Off. The other button stays free for your game.
- **New main screen:** ColdTune logo, temperature, watts, battery, live speeds, RAM, modes, and NPU in one clean dashboard.
- **Cool-to-heat bars:** Cyan and green when calm. Heat colors only near the limit. Numbers show real live speed.

### Fixed
- Custom Stock speed no longer gives an error.
- Brightness and volume bars centered, exact fill, more space above bottom buttons.
- About version and Created by Kenny-PR no longer cut.
- Cleaner Settings, titles only, one Updates option.

Made for AYN Odin2 Portal. Portal 3 experimental, not confirmed. Other devices not confirmed.

Created by Kenny-PR. Not affiliated with AYN.

versionCode: 135

## Changelog — v1.0.3 (stable)

versionCode: 121

Hi everyone. This update makes the quick panel nicer, adds Custom mode, and fixes two big problems: GPU stuck at low speed, and FPS showing the wrong number in some games.

What's new

- **Helper script:** ColdTune still has a small script that runs outside the app. If Android closes ColdTune while you play, the script opens ColdTune again in a few seconds and puts back the mode you picked. The FPS number also comes back if you had it on.
- Fixed: GPU stuck at 124 MHz. Sometimes the Portal locked the GPU at its slowest speed, even in a game. ColdTune now sees that lock and removes it, so the GPU can go back up to your mode limit. It will not remove the lock if the device is too hot.
- Fixed: FPS number in DroidDeck and other games. The meter could grab the menu speed and show 90 FPS when the game was really at 20. Now it checks again by itself and finds the real game FPS. No need to turn the HUD off and on.
- New: Custom mode. Press Custom in the quick panel and move the CPU and GPU sliders to the speeds you want. You cannot go above Stock. If the device restarts, ColdTune starts in Stock for safety, and your Custom speeds stay saved.
- New small FPS HUD. It shows FPS, GPU %, CPU %, and temperature. Tap it and it also shows RAM and Auto for a few seconds. You can drag it anywhere on the screen, and it remembers the place.
- The quick panel and app look smoother now, with new animations. You can turn animations off in Settings.
- CPU and GPU bars now show live speed and your limit, so you can see what the mode is doing.
- Fan and LED colors come back by themselves if Android closes ColdTune. You do not need to pick your color again.
- Fixed a freeze when opening the app or quick panel in heavy games.
- Your picked mode now stays your mode. If Android closes ColdTune and it comes back, it puts back the mode you picked, with the exact speeds you picked.

Please read this


ColdTune is made for the AYN Odin2 Portal only. It may open on other devices, but I have not tested them, so I cannot say they work.

If something looks wrong, go to Settings > App > Save log file, and send me the .log file.

Created by Kenny-PR. Not affiliated with AYN.

## Changelog — v1.0.2 (stable)

versionCode: 85

- Helper script: a small script runs outside the app. If Android
  closes ColdTune while you play, the script opens ColdTune again
  in a few seconds and puts back the mode you picked. The FPS
  number also comes back if you had it on.
- Memory Shield (off by default, AYN Odin2 Portal only): helps
  Android close background apps before it closes your game or
  ColdTune in heavy games. Background apps may close sooner.
  Turn it off before a system update (OTA) or uninstalling.
- Cache Guard is gentler: far fewer cache drops, only when
  available RAM is truly low, with longer waits between drops.
- Settings is organized into five groups (Quick Panel,
  Performance, Memory, Display, App). The A button opens exactly
  the item the selection ring is on, and the ring no longer
  flashes on the first option or floats when going back or
  opening About.
- Panel triggers: M1/M2, both sticks L3+R3, and an optional
  floating button.
- English labels everywhere: CPU clusters read
  Efficiency / Performance / Prime.
- FPS HUD stays visible in game instead of disappearing until
  you touch the screen.
- Save log file creates a .log file you can share, instead of
  copy-pasting a long report.
- Compatibility: ColdTune is made for the AYN Odin2 Portal only.
  Other devices are not confirmed to work, even if the app opens.

## Changelog — v1.0.2-beta4 (pre-release)

versionCode: 84

- Settings A button now opens exactly the item the selection
  ring is on. Before, moving the stick moved the ring but A
  could open the first setting.
- Selection ring no longer flashes on the first option when
  going back, and no longer floats in the air when opening
  About or coming back from it. It lands directly where you
  were.
- English labels everywhere: CPU clusters read
  Efficiency / Performance / Prime in the app, panel, live
  speeds, and log file.
- Memory Shield (off by default, AYN Odin2 Portal only): helps
  Android close background apps before it closes your game or
  ColdTune in heavy games. Background apps may close sooner.
  Turn it off before a system update (OTA) or uninstalling.
- Cache Guard is gentler: far fewer cache drops, only when
  available RAM is truly low, with longer waits between drops.
- Settings is organized into five groups (Quick Panel,
  Performance, Memory, Display, App).
- Panel triggers: M1/M2, both sticks L3+R3, and an optional
  floating button.
- FPS HUD stays visible in game instead of disappearing until
  you touch the screen.
- Save log file creates a .log file you can share, instead of
  copy-pasting a long report.
- If Android closes ColdTune, the watchdog brings it back and
  reapplies the mode you set. Your setting wins.
- Compatibility: ColdTune is made for the AYN Odin2 Portal only.
  Other devices are not confirmed to work, even if the app opens.

## Changelog — v1.0.2-about-ring-transition-test (tester build, not published)

versionCode: 83

- About/child-sheet ring no longer floats during the sheet morph
  or on return to Settings. Code82 fixed the Settings page
  crossfade but missed child sheets: the focus-change listener
  ignored settingsPageAnimating yet not sheetAnimating, so a focus
  event during the 620 ms morph re-showed the ring on unscaled
  bounds while children were still staggering (About footer ended
  ~850 ms), then the landing move glided from that wrong rect.
  Now every ring is held alpha 0/GONE from transition start until
  morph + stagger settle (stagger retimed inside the morph), then
  snaps directly onto the landing button/row. Transition
  generation tokens invalidate stale animator/postDelayed/focus
  callbacks; focus events during transitions neither adopt
  selection nor show a ring. Same hold audited for Settings
  pages, setup cascade/steps/finish, main entrance and close to
  main. Code81 A target and code82 page return preserved. INPUT
  log records sheet-transition start/end, generation, target and
  ring visibility.

## Changelog — v1.0.2-settings-ring-return-test (tester build, not published)

versionCode: 82

- Settings Back no longer flashes the ring on the first/default
  item before landing where you were. Root cause: page transition
  focused the page default at animation start and only restored
  the remembered card/row 320 ms later. Landing selection is now
  chosen before the page becomes visible (explicit Back target,
  else remembered per-page selection, else default), the ring is
  hidden during the crossfade and snaps directly onto the landing
  item. Same for entering a group, Permissions back, returning
  from Theme/About/Updates/Shield child sheets, and close/reopen
  Settings. A-button target fix from code81 preserved. INPUT log
  records settings-back target and ringFirst landing.

## Changelog — v1.0.2-settings-a-target-test (tester build, not published)

versionCode: 81

- Settings A button now activates exactly the ring-selected
  item. Root cause: stick/D-pad moved the ring via the tracked
  selection, but A read Android focus and fell back to the
  first/default item when requestFocus() had silently failed,
  so A opened the first setting. Touch worked because the tap
  target itself received the click. Ring, stick, D-pad, touch
  and A now share one selected item per layer (Settings and
  sub-sheets, main menu, setup, quick panel). INPUT log now
  records selected vs activated label/index and mismatch.

## Changelog — v1.0.2-beta3 (pre-release)

versionCode: 80

- English labels everywhere: CPU clusters now read
  Efficiency / Performance / Prime in the app, panel, live
  speeds, and log file.
- Memory Shield (off by default, AYN Odin2 Portal only): helps
  Android close background apps before it closes your game or
  ColdTune in heavy games. Background apps may close sooner.
  Turn it off before a system update (OTA) or uninstalling.
- Cache Guard is gentler: far fewer cache drops, only when
  available RAM is truly low, with longer waits between drops.
- Settings is organized into five groups (Quick Panel,
  Performance, Memory, Display, App). Stick navigation and the
  selection ring are fixed.
- Panel triggers: M1/M2, both sticks L3+R3, and an optional
  floating button.
- FPS HUD stays visible in game instead of disappearing until
  you touch the screen.
- Save log file creates a .log file you can share, instead of
  copy-pasting a long report.
- If Android closes ColdTune, the watchdog brings it back and
  reapplies the mode you set. Your setting wins.
- Compatibility: ColdTune is made for the AYN Odin2 Portal only.
  Other devices are not confirmed to work, even if the app opens.

## Changelog — v1.0.2-fps-display-fallback-test (tester build, not published)

versionCode: 78

- FPS display validity separated from Auto validity (Minecraft
  Dungeons log: 324 samples, 144 ghost, 118 stale; HUD blank in
  game, touch/exit/quick menu revived it; diagnostics only showed
  the launcher after exit). HUD and panel now display any credible
  presenting signal: ghost latency/global windows display their
  computed FPS clamped to refresh, stale windows hold the last
  displayed FPS for 5 s while re-probing, and "--" appears only
  after 5 s with no credible frames. Panel and HUD read the same
  snapshot/displayFps, so opening the panel cannot change what
  displays.
- Auto validity stays strict: display-fallback and hold samples
  are ghost with autoValid=false; Auto holds and never decides or
  climbs on them.
- Unknown SurfaceView/BLAST layers are always probed even when
  foreground-package layers exist (a game launched through
  DroidDeck may draw under another package while foreground stays
  the launcher). Foreground package/activity/SurfaceView/BLAST
  layers rank first.
- FPS diagnostics: last 200, each with real timestamp, foreground
  package, full untruncated layer name, frames, verdict,
  displayed FPS, autoValid, consumers, stale age, re-probe reason,
  and top candidate layers with presents/score plus excluded
  layers with reasons on every re-probe.
- Limitation: global TimeStats is whole-screen and cannot exclude
  ColdTune HUD/panel, system bars or touch/pointer layers, so it
  is display-only fallback evidence, never Auto evidence.

## Changelog — v1.0.2-fps-hud-steady-test (tester build, not published)

versionCode: 77

- FPS HUD no longer comes and goes (Minecraft Dungeons: FPS only
  appeared on touch, then blanked after a couple of seconds while
  the quick menu showed it). Causes: the meter locked onto one
  layer and only re-probed after 1.5 s stale, so a touch-only UI
  layer could hold the lock while the game surface presented
  underneath; two >=100 ms frame gaps in the 2 s window marked a
  presenting game as ghost/idle; the display hold expired at
  1.5 s and failed across latency/TimeStats signal switches; a
  stopped sampler was never restarted by the HUD.
- One central sampler shared by panel, HUD and Auto with named
  consumers; HUD on keeps sampling at the same 1 Hz cadence with
  no touch needed, and the HUD loop restarts a dead sampler.
  Panel and HUD read the same snapshot value/source.
- Layer candidates re-probed periodically (4 s), when the locked
  layer goes quiet (800 ms), and on stale; scored by recent
  presents weighted by surface class (SurfaceView/BLAST first),
  touch/input layers excluded, hysteresis so equal layers do not
  flap. Lock only holds while frames advance.
- Hitchy-but-presenting gameplay (enough active frames covering
  the window) is valid FPS, with idle gaps counted as late so
  Auto never downshifts on hitches; idle-dominated menu/loading
  windows stay ghost and Auto holds, never climbs.
- Last valid FPS held for display up to 3 s while re-probing
  (ghost, so Auto ignores it); "--" only when truly no frames
  present (pause/exit). Touch neither required nor resets it.
- FPS log lines now include consumers, stale age, re-probe
  reason and displayed value.

## Changelog — v1.0.2-settings-ring-test (tester build, not published)

versionCode: 76

- Settings selection ring visible again. Root cause: every sheet
  carries 18dp elevation and the focus ring carried none, so
  Android drew the sheet over the ring — focus moved with the
  stick but no ring showed around the selected card/row. Rings
  (main, sheet, setup, and the quick-panel ring over its 20dp
  panel) now sit at 64dp elevation/translationZ, always above
  cards. Ring is stronger: 3dp theme-accent stroke, soft glow,
  slight accent fill lift, 3dp padding outside the item so the
  full ring stays inside the sheet.
- Selection sync: initial item ringed on sheet open with no first
  stick move; group enter, B back (returns ringed to its group
  card), permissions, child sheets, A activation and touch all
  point chain index, Android focus and ring at the same item.
  Explicit ring move even when Android fires no focus callback.
- INPUT log lines now include ring target, bounds, visible,
  alpha and Z.

## Changelog — v1.0.2-settings-stick-direction-test (tester build, not published)

versionCode: 75

- Settings stick direction bounce fixed. Kenjiro's code74 INPUT
  log proved stick events arrive and focus moves, but one
  diagonal push flipped dominant axis Y -> X (x=-0.87 y=0.91,
  then x=-0.89 y=0.88) and stepped backwards in the vertical
  list. Now Y has priority: |y| >= 0.35 chooses up/down
  regardless of x; pure left/right only when y is below the
  deadzone and |x| > 0.90. A direction latch blocks the
  opposite step until the stick returns to neutral or a clear
  opposite push (|axis| > 0.75) after 300 ms. Hold repeat:
  first step immediate, repeat after 350 ms, then every 220 ms;
  axis flips never step. Right stick follows the same rules,
  hat unchanged. INPUT log now records chosen direction and
  latch reason.
- "Save log file" (Settings > App and About) replaces
  copy-pasting report text: it creates a timestamped .log file
  (coldtune-YYYYMMDD-HHMMSS.log), saves it to
  Downloads/ColdTune via MediaStore (no storage permission,
  app-files fallback), and opens the Android share sheet with
  the file attached through a non-exported content provider, so
  it can be sent to chat/Discord as a file. Clipboard copy is
  secondary fallback only.

## Changelog — v1.0.2-settings-stick-diagnostic-test (tester build, not published)

versionCode: 74

- Settings stick, second fix: stick routing no longer checks the
  event source at all — any deflected X/Y/Z/RZ/hat axis while a
  sheet is open moves focus (deadzone 0.35, repeat 220 ms), via
  Activity dispatch, onGenericMotionEvent, and a root-view
  fallback listener. Focus chain falls back to the last ring
  target and moves the ring explicitly. Transition input trap
  expires after 350 ms even if an animation is cancelled.
- Copy report gains an INPUT section: last 20 input events with
  source, action, keycode, axes, page, focus, chain size and the
  move/block decision, so a still-dead stick leaves evidence.

## Changelog — v1.0.2-settings-stick-fix-test (tester build, not published)

versionCode: 73

- Settings stick navigation fixed: left stick, right stick and
  D-pad now move through the group cards and every row inside
  Quick Panel, Permissions, Performance, Memory, Display, App,
  Theme, Updates, About and the Memory Shield warning. One step
  per push, hold repeats steadily, Close/Back reachable.
- Removed the "Pick a group" message from the main Settings
  screen; the group breadcrumb (Settings > Quick Panel) stays.

## Changelog — v1.0.2-settings-organized-test (tester build, not published)

versionCode: 72

- Settings organized into 5 groups (Kenjiro approved the mockups):
  Quick Panel, Performance, Memory, Display and App. The main
  Settings screen shows one big card per group with a live summary
  (Ready / Permission missing, Auto target, Shield ON/OFF, theme,
  version); A or touch opens the group, B steps back one level,
  outside tap closes. Each group fits on one screen, no long scroll.
- Quick Panel group holds the panel toggle, M1/M2, L3+R3 and
  floating button triggers, plus a permissions strip (green when
  ready, amber when missing) that opens the two permission rows.
- Memory group puts Memory Shield first, then Cache Guard and
  Clear RAM. Display group holds FPS HUD, Theme, Match LED color
  (moved out of the Theme sheet), Animations and Show power use.
  App group keeps updates together with setup, Copy report, About.
- Nothing removed: same settings, same defaults, same actions.
  Theme/Updates/About/Memory Shield warning return to their group
  on B or Close.

## Changelog — v1.0.2-panel-triggers-test (tester build, not published)

versionCode: 71

- Alternate quick panel triggers (Kenjiro approved): Settings
  "Panel trigger" toggles, independent so Portal users keep
  M1/M2. M1/M2 buttons ON by default (exact proven codes,
  unchanged). Both sticks L3+R3 ON by default as backup for
  devices without rear buttons: panel toggles only when the
  second stick is pressed while the first is held, latches
  until both are released, 500 ms debounce; a single L3/R3
  click always passes through to the game untouched.
- Floating button OFF by default: small Cold Gauge glass circle
  over other apps, tap toggles the panel, drag moves it and
  snaps to the nearest edge (position remembered), long-press
  turns it off. Hides while the panel or ColdTune itself is in
  front; only its own bounds capture touch.
- Watchdog v7: getevent wake-on-press also honors L3+R3
  (BTN_THUMBL/BTN_THUMBR) and the per-trigger toggles while
  ColdTune is dead; still never acts while the app is alive.
- Copy report gains a PANEL_TRIGGERS section (trigger states,
  last trigger source, floating position); panel footer and
  setup/About text mention M1/M2 or L3+R3.
- Compatibility wording: confirmed on AYN Odin2 Portal; Odin 2
  and Odin 2 Mini are the same hardware family and may work but
  are not confirmed; other devices are not confirmed to work.

## Changelog — v1.0.2-cache-guard-spacing-test (tester build, not published)

versionCode: 70

- Cache Guard spacing fix (Kenjiro log 2026-12-29: Memory Shield
  kept ColdTune alive ~19 min at real pressure, but Cache Guard
  dropped cache 63 times in ~18 min, many freeing 0-35 MB).
  Decisions now use available RAM first, not free RAM alone:
  gentle drops wait 60 s, firm 30 s, critical 20 s only when
  available RAM is truly low (<384 MB, or free <96 MB with
  available <512 MB), emergency under 256 MB available. Small
  new-cache amounts are ignored. A drop freeing under 64 MB
  doubles the next cooldown (max 5 min); under 32 MB pauses
  non-emergency drops for 5 min. Backoff resets when available
  RAM recovers over 1.5 GB or the foreground app changes.
- With Memory Shield on, Cache Guard backs off further: gentle
  and firm in-app drops are off, only critical/emergency remain,
  because the game and ColdTune are already protected and the
  root shield watcher is the safety net (its gentle cache drops
  are now spaced 60 s too). In-app and watchdog drops share a
  timestamp so they cannot double-drop within 20 s.
- Watchdog v6 + report fix: Memory Shield state/foreground/
  candidate/watcher files now live where the watchdog actually
  looks (internal files dir; code69 wrote external, so the
  watcher never saw the foreground game and Copy report falsely
  said watcher=no-actions-yet). Watcher actions are counted,
  persisted across watchdog restarts, and the report falls back
  to the watchdog log if the state file is missing.
- Builds on code69 Memory Shield, unchanged apply/restore/gate.

## Changelog — v1.0.2-memory-shield-test (tester build, not published)

versionCode: 69

- Memory Shield (experimental, Portal 2 only, off by default):
  Settings toggle with a warning confirm. When on, Android's
  low-memory killer can only close background apps (adj 201 and
  above), so your game and ColdTune stay alive at ~90% RAM and
  M1/M2 keep answering. Background apps may close sooner;
  extreme memory can still freeze the device or invoke the
  kernel OOM killer. Turn it off before a system update (OTA)
  or uninstalling ColdTune.
- Proven reversible on Kenjiro's Portal firmware first
  (2026-12-29): lmkd_native use_new_strategy=false,
  critical=201, kill_timeout_ms=101, readback exact, restore
  back to original nulls. ColdTune refuses foreign lmkd values,
  never writes oom_score_adj, never uses setprop, and restores
  only its own values (toggle off, boot leftover, force-stop,
  uninstall via the watchdog).
- Watchdog v5 adds a root memory watcher while the shield is
  on: cache drops below 512 MB available, then closes eligible
  background user apps (largest first) below 256/128 MB. Never
  the foreground game, never ColdTune; unknown foreground means
  cache only. Copy report gains a MEMORY_SHIELD section.
- Builds on the code68 RAM90 survival test (watchdog revival,
  M1/M2 wake-on-press, root cache guard), unchanged.

## Changelog — v1.0.2-ram90-survival-test (tester build, not published)

versionCode: 68

- Stronger survival at ~90% RAM (Kenjiro, 2026-12-29: Android
  still kills ColdTune). Honest limit: no background app can
  guarantee never being killed at 90% RAM without stealing
  priority from the game, and ColdTune still never writes a
  negative oom_score_adj. This makes kills rarer/shorter and
  the panel answer anyway.
- Watchdog v4: checks every 2 s, service heartbeat every 2 s,
  revive when process gone + heartbeat >3 s or heartbeat >8 s,
  revive cooldown 8 s, wedged-watchdog takeover >10 s.
- Root-side critical cache guard inside the watchdog, only
  while ColdTune is dead/stale and Cache Guard was on: drops
  clean file cache at most every 10 s when MemFree <160 MB and
  Cached >256 MB, or MemFree <96 MB and Cached >128 MB, so
  revival is not instantly re-killed. Never fights the in-app
  Cache Guard while the app is alive.
- M1/M2 wake-on-press: optional getevent watcher (BTN_Z/BTN_C,
  codes 0135/0132) starts ColdTune with OPEN_PANEL only while
  the app is absent/stale, debounced 3 s, no input grab, does
  nothing while the app is alive. Service waits up to 5 s for
  accessibility to bind and opens the panel once.
- Earlier self-trim also sheds FPS meter state; Copy report
  adds own pid/pssKb/rssKb/oomScoreAdj.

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
