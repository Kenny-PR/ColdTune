# ColdTune

**Cooler. Quieter. Longer.**

![ColdTune promo](docs/assets/promo.png)

ColdTune was created because the AYN Odin2 Portal does not have a quick menu
like the Thor. It gives the Portal that missing in-game quick panel on
**M1/M2** (or both sticks **L3+R3**, or an optional floating button),
plus cold-first tuning that lowers CPU and GPU limits in
controlled steps so games can run cooler and quieter — without root.

One tap applies a mode, Stock restores your original limits exactly, and
every apply is verified by reading the values back from the device.

> **Compatibility:** ColdTune is made for the AYN Odin2 Portal only.
> Other devices are not confirmed to work, even if the app opens.
> On unknown chips, tuning modes are disabled.

## Screenshots

| Main screen | Quick panel |
|---|---|
| ![Main screen](docs/assets/main-screen.jpg) | ![Quick panel](docs/assets/quick-panel.jpg) |

## Features

### Modes

- **Cold** — the coolest manual mode, for light games and long sessions.
- **Balanced** — the everyday balance between smoothness and heat.
- **Performance** — the fastest manual mode, still capped below stock.
- **Auto** — pick a target of 30, 60 or 120 FPS and ColdTune walks an
  8-step ladder by itself, one step at a time, looking for the coldest
  step that still holds your target. It remembers the sweet step per game,
  uses the full stock GPU ceiling only at the top step, and holds still
  during menus and loading screens instead of chasing ghost frames.
- **Custom** — press Custom in the quick panel and move the CPU and GPU
  sliders to the speeds you want, never above Stock. After a restart
  ColdTune starts in Stock for safety; your Custom speeds stay saved.
- **Stock** — restores your Portal's original limits and permissions
  exactly as captured.

Mode changes apply directly, with no confirmation screen, and confirm fast
by readback. A background safety re-check makes sure the system does not
re-pin the limits.

### Quick panel

Press M1 or M2, or press both sticks **L3+R3** together, anywhere —
home screen or inside a game. A single stick click still reaches the
game. An optional floating button can open it too (off by default;
tap for the panel, drag to move, long-press turns it off). Each
trigger can be turned on or off in Settings:

- Live temperature, FPS and RAM usage at a glance.
- All six modes; Auto is shown as 8 step dots, so you can see what it is
  doing without reading text.
- **Fan** control: Quiet, Smart or Sport.
- **LED Sticks**: 24 colors, full RGB sliders and brightness.
- Brightness and volume pill sliders with drawn icons.
- Screenshot, Clear RAM, FPS HUD toggle and Open app actions.

### FPS

- The FPS meter reads real presentation timestamps from the game's surface.
- Optional small **FPS HUD** overlay: FPS, GPU %, CPU % and temperature;
  tap it for RAM and Auto. Drag it anywhere; it remembers the place.
  Toggle it from Settings or directly from the quick panel.

### Memory tools for the 8 GB Portal

- **Clear RAM** closes live background apps for real — everything except
  ColdTune itself, the app you are currently in, and essential system
  parts — then reports how many apps closed and how much memory was
  actually freed, measured, not promised.
- **Cache Guard** (off by default) watches available memory every 2 s and
  frees clean file cache gently and with spacing (no repeated chasing),
  before games run out of room or Android starts killing background apps.
  With Memory Shield on it backs off further, since the game and
  ColdTune are already protected.
- **Memory Shield** (experimental, Portal 2 only, off by default, tester
  builds): Android's low-memory killer can only close background apps,
  so your game and ColdTune stay alive when RAM is nearly full.
  Background apps may close sooner, and extreme memory can still freeze
  the device. Turn it off before a system update or uninstalling.

### Make it yours

- Five themes: Aurora, Ice Blue, Magenta Neon, Sunset and Mono Graphite.
- **Match LED color** syncs the app accent with your stick LED color.
- Everything is animated, with an Animations toggle.
- Premium drawn icons throughout, English interface, Cold Gauge launcher
  and status icons.
- Guided setup on first launch with live permission checks, replayable
  anytime from Settings.
- Quick Settings tile showing the real active mode; tap to cycle modes.
- Optional reapply on boot. Persistent notification with Restore Stock
  while a mode is active.
- Built-in updater: Settings, Check for updates (GitHub releases,
  Stable or Beta channel, daily auto-check). Downloads are verified
  and Android confirms every install.

Current stable release: **v1.0.4** (versionCode: 135), with the helper
script that brings ColdTune back if Android closes it, Custom mode,
a smaller movable numbers-only FPS HUD, animations, and GPU-stuck
and FPS fixes.

## Requirements

- AYN Odin2 Portal (QCS8550), Android 13. Other devices are not
  confirmed to work, even if the app opens.
- Permissions: display over other apps and accessibility (the quick panel
  listens only for enabled panel buttons and never reads your screen), modify system
  settings (brightness slider), notifications (active mode with Restore
  Stock).

## Safety

- No root required. ColdTune uses the Portal's built-in system service
  (PServer).
- Manual modes only lower limits. No overclocking, no voltage changes, no
  governor changes. Auto never goes above stock limits.
- Original values are captured from Stock, never recaptured mid-mode, and
  every apply is verified by readback. If verification fails, ColdTune
  restores Stock.
- Do not run another tuner at the same time as ColdTune.

## Build

Pure Java, no AndroidX/Compose/Kotlin/libraries. You need JDK 17 and the
Android SDK (platform 34, build-tools 34.0.0).

```sh
export ANDROID_HOME=/path/to/android-sdk
./build.sh
# APK: ~/workspace/your_files/coldtune/coldtune-npu-enable-test.apk
# Override the output path with OUT=/path/to/ColdTune.apk ./build.sh
```

`build.sh` signs with a local `debug.keystore` (generated on first run if
absent, never committed). Release builds published by the author are signed
with the same key as previous test builds so they install over them.

## Credits

- Created by Kenny-PR.
- NPU turn-on (Settings > Advanced): Portal 2 `npu_enable.ko`
  is by [The412Banner / O3P Tools](https://github.com/The412Banner/Odin3Portal-Tools);
  Portal 3 `enable_cdsp_own.ko` source is by yantalibal-null /
  Nexagon-sm8750, packaged/tested by The412Banner / O3P Tools.
  Both are GPL-2.0 and bundled separately in
  `third_party/o3p-npu/` and `third_party/o3p-npu-portal3/` with
  source and license; ColdTune's own code stays MIT. Portal 2
  firmware V1.0.0.338 and Portal 3 firmware V1.0.0.259 only,
  manual tap only, lasts until restart. Portal 3 NPU is
  experimental until confirmed through ColdTune on real hardware.
- The PServer protocol was studied from
  [ClusterTune](https://github.com/AurelioB/ClusterTune) (MIT). ColdTune's
  code is its own; no ClusterTune code was copied wholesale.
- Hardware mechanisms (fan mode, LED sticks, cache behaviour, FPS
  presentation timestamps) were studied by observing other projects and
  public Android documentation, then implemented independently.

## License

[MIT](LICENSE) © 2026 Kenny-PR.

ColdTune is an independent project and is not affiliated with AYN.
