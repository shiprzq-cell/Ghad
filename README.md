# Ghad

A minimal, privacy-focused Android app that blocks adult / NSFW / 18+ websites
across every browser on the device (Chrome, Firefox, Brave, Samsung Internet,
Edge, Tor-based browsers that use system DNS, in-app browsers, etc.) and, when a
blocked site is requested, immediately shows a calm full-screen reminder that
plays Surah Al-Isra (17:32).

Everything is on-device. There is no account, no telemetry, no remote
blocklist fetch at runtime, and no third-party libraries.

---

## 1. How the blocking works

```
 any browser  ──►  system DNS  ──►  Ghad local VPN (VpnService)
                                        │
                    ┌───────────────────┴──────────────────────┐
                    │  in cache?  → instant local answer       │
                    │  blocked?   → NXDOMAIN + verse reminder  │
                    │  else       → worker pool (4 threads)    │
                    │     family-safe upstream 1.1.1.3/1.0.0.3 │
                    │     failover 9.9.9.9 → 8.8.8.8           │
                    │     answer cached (TTL-aware, ≤60 s)     │
                    └──────────────────────────────────────────┘
```

* **Local VpnService DNS filter** (`GhadVpnService`) — no root required.
  The service advertises its own resolver inside the tunnel
  (`198.18.0.2` on the benchmark range `198.18.0.0/16`, chosen so it can
  never collide with a normal home LAN). UDP/53 packets are read straight
  from the TUN file descriptor, parsed on-device, and answered locally:
  * blocked domain → synthetic **NXDOMAIN** reply (answered immediately,
    without touching the network),
  * allowed domain → handed to a **small worker pool** (4 threads, bounded
    queue) that forwards to a **family-safe upstream**
    (Cloudflare Family `1.1.1.3` / `1.0.0.3`, which also filters malware and
    adult content — a second layer behind the local list), with fast failover
    to `9.9.9.9` then `8.8.8.8` (1.5 s timeout, circuit-breaker backoff) so
    one dead resolver can never stall or break connectivity,
  * answers are **cached briefly** (TTL-aware, 5–60 s, 30 s for negatives,
    bounded at 2048 entries) so repeat lookups are instant.

  The TUN reader itself never performs a network round trip: queries are
  queued to workers and replies are written back under a tiny lock, so a slow
  upstream can never freeze the tunnel.
* **Encrypted-DNS bypass protection** — known public DNS / DoH / DoT
  resolver addresses (Google, Cloudflare, Quad9, AdGuard, CleanBrowsing,
  Control D, OpenDNS, dns.sb, NextDNS, …) are routed into the tunnel:
  UDP/53 to them is parsed and filtered, everything else (DoH on 443/853,
  DoT, QUIC) is dropped so the browser falls back to the filtered resolver.
* **Only DNS travels through the tunnel.** Regular web traffic never enters
  the VPN, which keeps the battery cost near zero (the reader thread sleeps
  on a blocking read until a DNS packet arrives).
* **Optional display-over-other-apps permission** lets the reminder appear
  instantly on top of the browser. Without it, Ghad falls back to opening the
  full-screen reminder activity and posts a tappable notification, so a block
  is always visible.
* No AccessibilityService is needed — DNS-level filtering already covers
  every browser and webview.

### Blocklist

Bundled in `app/src/main/assets/blocklist.txt` (~162,700 unique domains,
merged and de-duplicated at build time):

| Source | License | Reference |
|---|---|---|
| **HaGeZi NSFW blocklist** | MPL-2.0 / see repo | github.com/hagezi/dns-blocklists |
| **StevenBlack hosts – porn extension** | MIT | github.com/StevenBlack/hosts |

Both are reputable, actively maintained, open-source lists, chosen after
reviewing the Adblocking/Privacy and DNS sections of **fmhy.net**
(https://fmhy.net/privacy), which recommends HaGeZi, OISD, CleanBrowsing and
family-safe DNS providers. Matching is exact-domain plus all subdomains, done
in memory with a hash set — no regex, no per-query I/O.

---

## 2. The reminder screen (Surah Al-Isra 17:32)

When a blocked domain is requested:

* Pure black (`#000000`) full screen, minimal centered white Arabic script
  with white sans-serif English subtitles underneath, slow fade-in/fade-out.
* The recitation audio is **extracted from the reference video**
  (`MOV_20261219_173755_913.mp4`) and bundled offline in
  `app/src/main/assets/al_isra_audio.mp3` (13.5 s) — no streaming:

  1. وَلَا تَقْرَبُوا الزِّنَىٰ — "Do not go near adultery."
  2. إِنَّهُ كَانَ فَاحِشَةً — "It is truly a shameful deed"
  3. وَسَاءَ سَبِيلًا ﴿٣٢﴾ — "and an evil way."

* One subtle, low-alpha **Return** control fades in at the bottom after a
  moment. Nothing else on screen: no banners, no extra quotes, no counters.

---

## 3. Screens & permissions

**Home screen** is deliberately plain (black background, white text, no
gradients, no emoji, no decorative cards):

* protection status dot + text,
* one on/off toggle,
* a setup checklist:
  * **VPN permission** — the Android consent dialog for the local filter,
  * **Display over other apps** — so the reminder can cover the browser
    instantly (optional but recommended),
  * **Notifications** — for the low-priority "protection running"
    foreground-service notice and the block reminder fallback (Android 13+),
  * **Prevent removal (device admin)** — optional. Enabling device admin
    stops the app from being uninstalled while protection is on; it must be
    deactivated in Settings first. **No device policies are enforced** — no
    lock-screen changes, no password rules, nothing. It exists so the
    protection cannot be removed by accident (and for the educational
    demonstration of how blocker apps protect themselves). The explanation is
    shown in the system consent dialog,
  * **Private DNS (network setting)** — shows the device's Private DNS mode.
    *Strict* Private DNS bypasses/breaks any DNS filter (Android reports "no
    internet" when the DoT server is unreachable), so the row jumps to that
    setting and recommends **Off** or **Automatic**.
* **Preview verse screen** button — plays the reminder on demand.
* Privacy note: "Filtering happens on this device. No browsing data leaves
  your phone."

If the user left protection on and the phone reboots, `BootReceiver`
restores the filter automatically.

---

## 4. Building the APK

Requirements: JDK 17+, Android SDK (platform 34, build-tools 34.0.0).

```bash
cd Ghad
# point Gradle at your SDK (or set ANDROID_HOME)
echo "sdk.dir=/path/to/android-sdk" > local.properties

./gradlew assembleDebug
# output: app/build/outputs/apk/debug/app-debug.apk
```

The project has **zero third-party dependencies** — only platform APIs — so
the build downloads nothing except the Android Gradle Plugin itself.

This repository also ships ready-built copies of the debug APK:

* `.build-outputs/app-debug.apk`
* `APK_DOWNLOAD/app-debug.apk`

Install either copy on a device (`adb install -r APK_DOWNLOAD/app-debug.apk`
or sideload it). It is signed with the standard Android debug keystore.

---

## 5. Design constraints honored

Pure black background, white text only, sans-serif typography, plain
rows/buttons, slow fades. No purple-blue gradients, no gradient hero text,
no emoji headings, no glassmorphism, no colored border cards, no badge above
the headline, no icon grids, no fade-in-on-scroll, no cursor effects, no
grain overlays, no buzzword copy — none of it appears anywhere in the app.

---

## 6. Educational disclaimer

Ghad is an educational project demonstrating on-device DNS filtering with
`VpnService`, local blocklists, and a minimal reminder UI. Use it
responsibly and in line with your own intentions and local laws. The device
admin feature is opt-in, explained in plain language, and enforces no
policies.

---

## 7. Settings, schedule & friction (what's on the single settings page)

The home screen stays minimal (status, toggle, Settings, Preview). Everything
else lives on one calm, scrollable Settings page:

**Protection**
* **Strict SafeSearch** — the local DNS filter answers `www.google.com` /
  `www.bing.com` / `duckduckgo.com` (and Google country domains) with a
  CNAME to their documented enforcement hosts (`forcesafesearch.google.com`,
  `strict.bing.com`, `safe.duckduckgo.com`), which locks SafeSearch on at the
  network level for every browser. Other record types (HTTPS/SVCB/TXT) for
  those hosts get an empty answer so nothing leaks around it.
* **Auto-start on boot** — restore filtering after a reboot (schedule-aware).
* **Pause cooldown** — Off / 30 s / 60 s: turning protection off shows a
  calm countdown with a single "Keep protection on" escape; it cannot be
  disabled by one impulsive tap.
* **Custom block & allow list** — a plain text screen, one domain per line;
  allowed domains always win over blocked ones.
* **Update blocklist** — one tap re-fetches HaGeZi NSFW + StevenBlack porn
  hosts (the same sources the app bundles) and shows the last-updated date;
  optional automatic weekly refresh also runs when the filter starts.
* **Lock settings while on** — while protection is on, opening Settings,
  app info, or the device-admin screen shows a calm notice until protection
  is turned off (event-driven AccessibilityService; it never reads screen
  content, and permission rows grant a short grace window so the user can
  still complete setup).
* **Schedule** — e.g. 9:00 AM → 11:00 PM: protection auto-starts at the
  start time, auto-stops at the end, and manual-off is refused inside the
  window ("keeps protection on until 11:00 PM"). Handles windows that wrap
  past midnight. Transitions use exact alarms (Android 12+ asks once for the
  *Alarms & reminders* grant — the settings page prompts for it) so they fire
  on the minute and allow the filter to start from the background; if the
  grant is refused it degrades to a user-visible alarm, then to an inexact
  one.

**Verse Reminder**
* **Recitation audio** — on by default; off = silent text-only discreet mode.
* **Reciter** — Default (extracted from the reference video), plus Mishary
  Alafasy and Mahmoud Al-Husary (downloaded once from everyayah.com, cached
  on-device, falls back to the default if offline).
* **Preview reminder screen** — test how the reminder looks and sounds.
* **Full-volume reminder** — showing the verse screen raises the music volume
  to maximum and keeps it there (hardware volume keys are ignored while the
  screen is up), restoring your previous level the moment you leave.

**System**
* **Permissions status** — VPN, display-over-other-apps, notifications,
  unrestricted battery, app-lock accessibility, device admin: live status
  with one tap to fix any that are missing.
* **About & privacy** — version, the on-device/no-tracking statement, and
  credits (HaGeZi, StevenBlack, fmhy.net, everyayah.com, the reference video).

### Animations
The reminder now uses slow staggered rises (Arabic first, English trailing
450 ms) with decelerating fades; the settings and preview screens cross-fade;
the home status dot breathes gently while protection is on (and stops when
the screen is not visible). Everything stays linear, quiet, and short — no
flourishes.

### Battery design
Only DNS enters the tunnel (blocking read, sleeps between packets), the
resolver pool idles when there is no traffic, the schedule check is one
handler post per minute inside the already-running foreground service, the
app-lock listens for window-change events instead of polling, the status dot
animation only runs while the activity is visible, and no wake locks are
held by the app.

### v1.1 fixes (review pass)
* **Verse words now actually render** — the stacked verse groups started at
  alpha 0 and nothing ever raised them; the controller now owns visibility
  end-to-end. The reminder also **auto-closes** when the recitation ends
  (600 ms whole-screen fade) instead of waiting for a tap, and closing from
  the Return button cross-fades too.
* **Settings notice hardening** — the notice self-heals if the system ever
  detaches its window, matches vendor class names as well as package names,
  clears the moment protection turns off, and (the important one) appears
  immediately when protection turns on *while you are already in Settings*
  (e.g. the schedule started) instead of waiting for the next window event.
* **Settings screen glitch** — opening the Settings page used to re-fire the
  AppLock switch listener, which granted a grace window and force-jumped to
  Accessibility; switches now ignore programmatic updates.
* **Schedule vs manual toggle** — turning protection ON outside the
  scheduled window is now refused with the start time (previously the
  service would silently stop itself within a minute); self-heal restarts
  respect the window too.
* **Service robustness** — double-start race guarded; if the TUN reader
  dies unexpectedly the filter tears down cleanly (notification clears, app
  self-heals) instead of black-holing DNS.

### v1.2 — NSFW penalty flow + lock timing
* **Block consequence chain** (real blocks only — the Preview button is
  exempt): the verse reminder plays, then the user is sent to the home
  screen (out of the browser), and a calm full-screen notice locks the
  device for **15 minutes**. The countdown is visible; the Unlock control
  only re-asserts the lock, and any window change re-shows the notice if the
  system ever detached it. The end time is persisted, so the lock survives
  app/process restarts, and a new block inside the window renews it.
* **Settings notice timing** — the cover now waits 250 ms after the window
  event and re-checks that Settings is still in the foreground before
  appearing: no more too-early flash while the app is still opening, and a
  clean cancel if you have already navigated away.
* **Performance trims** — silent/discreet mode no longer touches the volume
  stream at all (no per-second re-assert when there is no audio); the
  penalty notice uses one expiry timer plus a 1 Hz countdown only while it
  is on screen; the settings cover only adds its window after validation.

### v1.3 — Settings-lock reliability pass 2 (verified by simulation)

The lock behavior is now covered by automated device-flow tests (Robolectric,
`./gradlew testDebugUnitTest`): 19 tests drive the exact chain a phone runs —
window event → guards → 250 ms settle → foreground re-check → notice window —
including the reported glitch cases (leave-before-delay, grace, VPN off, pref
off, ordinary apps, vendor class-name-only windows, protection toggled while
Settings is open, repeated events, stray keyboard/dialog events, and the app's
own windows).

Two real-device holes found and fixed by this pass:

1. **Stray-event cancellation** — vendors fire extra `TYPE_WINDOW_STATE_CHANGED`
   events (keyboard, dialogs) right after Settings opens; they overwrote the
   tracked foreground package and cancelled the delayed show. The re-check now
   consults the live active accessibility window before cancelling.
2. **Status row honesty** — the Settings row claimed "On" even when the
   display-over-other-apps grant was missing (the lock could never appear).
   It now reports "Needs display-over-other-apps" and the tap target opens
   the exact screen to fix it.

Diagnostic logcat tag: `adb logcat -s GhadLock GhadPenalty` shows every
guard decision (skip reasons, delayed show/cancel, notice add).

### v1.4 — Realme UI pass + one-tap lock test

- Protected windows now also cover Realme/Oplus app-manager and security
  packages (`com.oplus.safecenter`, `com.heytap.appmanager`, …), the package
  installer (uninstall confirmation) and the permission controller
  (special app access).
- Tapping the **Settings lock** row in Protection now runs a live diagnosis:
  if every prerequisite is really on, it runs the actual lock chain on the
  spot (the screen covers within ~250 ms); otherwise it toasts the exact
  blocker — protection off, lock switch off, setup grace still active,
  display-over-other-apps missing, or accessibility service not running —
  and opens the screen that fixes it.

### v1.5 — 2.5 s opening wait + all-device settings coverage

- The settings lock now waits **2.5 seconds after the protected app opens**
  before covering it (the app opens and is usable, then the calm notice fades
  in). Repeated window events restart one single timer — no stacked shows;
  leaving within the window cancels cleanly.
- Protected windows now cover **every major Android OEM**: Samsung
  (`safecenter`, device care, package installer), Xiaomi (`securitycenter`,
  package installer), OPPO/Realme/OnePlus (ColorOS, HeyTap and Oplus
  packages), Huawei/Honor, vivo, Transsion (Tecno/Infinix/itel), plus the
  AOSP permission controller and package installer used for special app
  access and uninstall confirmation on all modern devices.
