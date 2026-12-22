# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this repo is

WG Tunnel: an Android client for WireGuard and AmneziaWG, written in Kotlin with Jetpack Compose. This repo holds only the Android app. The tunnel engine lives in the separate [wgtunnel/core](https://github.com/wgtunnel/core) repo: the Go/native backend, JNI, the config parser and hev-socks5-tunnel. The app consumes it as Maven artifacts `com.wgtunnel:{backend,backend-android-jni,parser,hevtunnel}`, versioned by `core` in `gradle/libs.versions.toml`. Classes under `com.wgtunnel.*` (`Backend`, `Tunnel`, `Config`, `AutoTunnelReconciler`, `AmneziaConfigNormalizer`, …) come from those artifacts and are not in this tree. The `.gitmodules` entries (`hevtunnel/`, `tunnel/tools/amneziawg-tools`) are stale, and those directories do not exist here.

## Commands

JDK 21 (`jdk` in `gradle/libs.versions.toml`). On Windows use `gradlew.bat`.

```sh
./gradlew :app:assembleFdroidDebug          # one variant; plain assembleDebug builds all three flavors
./gradlew assembleFdroidDebug -PnoSplits    # skip ABI splits (default: armeabi-v7a + arm64-v8a + universal)

./gradlew format                            # ktfmt, kotlinlang style, over all *.kt / *.kts
./gradlew formatCheck                       # what PR CI runs; fails if `format` would change anything

./gradlew :app:testFdroidDebugUnitTest
./gradlew :app:testFdroidDebugUnitTest --tests "com.zaneschepke.wireguardautotunnel.ui.common.functions.FileImportChooserTest"
./gradlew :app:connectedFdroidDebugAndroidTest   # needs a device/emulator; includes Room MigrationTest
```

Run `./gradlew format` before finishing any Kotlin change. Upstream has very few tests (`FileImportChooserTest` and the Room `MigrationTest`); this fork adds unit tests for the root logic (see "Where the tests live" below). Outside the root code, you mostly have to compile a change to check it.

Upstream builds against a local core checkout by uncommenting the `includeBuild("../core")` block in `settings.gradle.kts`. **This fork always builds the engine from source instead** (see "Root mode fork" below): pass `-Pwgtunnel.coreDir=../wgtunnel-core` to every compile, test or assemble command. Without the property Gradle uses the Maven artifacts, which lack the root code, so `formatCheck` works but the app does not compile.

## Build variants

- **Flavors** (dimension `type`): `fdroid`, `google`, `standalone`. Runtime code checks `BuildConfig.FLAVOR` against `Constants.GOOGLE_PLAY_FLAVOR` / `STANDALONE_FLAVOR`:
  - `google` hides the packet TTL setting and some donation options, and points updates and reviews to the Play Store.
  - Only `standalone` has the self-updater (`UpdateCheckWorker`, GitHub release download). `REQUEST_INSTALL_PACKAGES` is declared only in `app/src/standalone/AndroidManifest.xml`.
- **Build types**:
  - `debug` adds the `.debug` suffix and LeakCanary.
  - `release` is minified, with `proguard-rules.pro`.
  - `nightly` is release plus the `.nightly` suffix. Its version is bumped to the next patch with `-nightly+git.<sha>`; see `buildSrc/.../Extensions.kt`.
- **Licensee** fails the build on any dependency whose license is not in `allowedLicenses()` / `allowedLicenseUrls()` (`buildSrc`). Explicit exceptions go in `app/build.gradle.kts`.

## Modules

- `app`: the whole application.
- `networkmonitor`: an Android library for connectivity state and Wi-Fi/SSID detection (location, Shizuku and root methods). Its `StableNetworkEngine` debounces network snapshots.
- `logcatter`: captures logcat to files for the in-app log viewer and export.

## App architecture (`com.zaneschepke.wireguardautotunnel`)

The flow runs `ui/screens` (Compose) → `viewmodel` (Orbit MVI) → `core/orchestration` (coordinators) → `domain/repository` interfaces → `data/repository` (Room implementations). `core/tunnel` wraps the native backend.

### DI (Koin)

Koin starts in `WireGuardAutoTunnel.onCreate` with the modules in `di/`:

- New ViewModels are registered in `AppModule`. Use `viewModelOf(::X)`, or `viewModel { (id: Int) -> X(..., id) }` when the ViewModel takes nav arguments.
- Repositories go in `DatabaseModule`, coordinators in `CoordinatorModule`, and the backend/network/notification singletons in `TunnelModule`.
- Inject the app-wide scope with `named(Scope.APPLICATION)` and dispatchers with `named(Dispatcher.IO)`.

### Tunnel lifecycle

- **All starts and stops go through `TunnelCoordinator`.** It serializes them with a `tunnelMutex`, waits for `AppBoostrapCoordinator.isReady`, and allows only one active tunnel (`startExclusive` stops the others first).
- The mutex is not reentrant. When you need to check state and then act atomically, use `tunnelCoordinator.exclusively { ex -> ex.start/stop(...) }` (see `TunnelBackendCoordinator.changeMode`). Calling `startTunnel`/`stopTunnel` inside `exclusively` would deadlock.
- A `TunnelActionSource.USER` action calls `markUserOverride()`, which synchronously invokes the `userOverrideListener` that `AutoTunnelService` installs, so the auto-tunnel reconciler does not undo the user's action. Starts and stops emit `TunnelActionEvent`s on `actions`. `TunnelOriginHolder` uses them to record which source started each active tunnel, because the backend doesn't track that.
- `startTunnelInternal` builds the run config in this order:
  1. read a cached `RuntimeSettingsSnapshot` of the general, DNS, monitoring, proxy and lockdown settings
  2. parse `quickConfig`
  3. normalize it for AmneziaWG (`AmneziaConfigNormalizer`)
  4. merge in global overrides from the global config via `ConfigReconciler`, when DNS, split-tunnel or Amnezia overrides are on
  5. run `StrictSplitDefaults.beforeStart`, which may enable strict split tunneling for users detected as being in Russia
  6. build the DNS config
  7. resolve the multihop outer config from `entryTunnelId`
  8. map `TunnelMode` to a `BackendMode` (`Vpn` or `Proxy`). The engine then picks an `EnginePath` from the mode and the kill switch

  `TunnelConfig.toBackendTunnel()` adapts the domain model to the backend's `Tunnel` interface: features such as stats polling and recovery, and the IP strategy.
- **Live updates:** `TunnelCoordinator` watches monitoring settings and per-tunnel flags and pushes changes to running tunnels with `TunnelProvider.updateTunnel`, without a restart. Changes to other settings (DNS, split tunneling, global Amnezia, proxy, …) take effect when the ViewModel's `save()` calls `tunnelCoordinator.restartActiveTunnels()`. Follow that pattern for new settings that change the run config. Bootstrap DNS, used to resolve endpoints, is a global backend setting applied by `DnsSettingsCoordinator`, both at startup and when it is saved.
- `TunnelProvider` / `TunnelBackendProvider` are a thin adapter over `com.wgtunnel.backend.Backend`. `TunnelModule` builds the backend (`TunnelBackend`) and gives it the network state mapped from `networkmonitor`.
- `TunnelMode` has three values: `VPN`, `PROXY` (local SOCKS5/HTTP) and this fork's `ROOT` (see "Root mode fork"). `TunnelBackendCoordinator` switches between them.
- The **kill switch** (`LockdownSettings.enabled`, once the Lockdown mode) is a separate setting that works in VPN and Proxy mode. Every change goes through `TunnelProvider.applyKillSwitch`, and the engine moves running tunnels behind it or out from it. With it on, Android's VPN interface belongs to the kill switch, so per-app and per-tunnel VPN settings don't apply (`GlobalAppUiState.nativeVpn`).
- `TunnelEventDispatcher` routes backend events and coordinator errors through `showOrNotify`: a snackbar via `GlobalEffectRepository` when the app is in the foreground, a system notification when it is in the background.
- **Process restarts:** `StartupCoordinator` decides what runs after boot, a package upgrade, a sticky restart or an Always-on trigger. If auto-tunnel is enabled it takes precedence. Otherwise the default tunnel starts on boot (`startTunnelIfIdle`), and package-upgrade and sticky restarts bring back `lastActiveTunnelIds` (stored in DataStore). Revoking the VPN clears that list so nothing auto-restores.

### Auto-tunnel

`AutoTunnelService` is a foreground `LifecycleService`. It combines settings, tunnels and network state into an `AutoTunnelState` and passes it to the core library's `AutoTunnelReconciler`, which decides when to start and stop tunnels. `AutoTunnelCoordinator` enables and disables it, persisting the setting and starting or stopping the service. `AutoTunnelStateHolder` tracks whether the service is running.

### Non-UI entry points

Several entry points route into the coordinators without going through the UI:

- Quick Settings tiles (`service/tile`)
- shortcuts (`core/shortcut/ShortcutsActivity`)
- Tasker-style intents (`core/broadcast/RemoteControlReceiver`)
- notification actions
- boot/restart receivers
- the Always-on VPN callback in `WireGuardAutoTunnel`

When app lock is enabled, these go through `core/lock/PinGateActivity` first. The PIN is required again once the app has been in the background for 60 seconds (`AppLockManager`).

Receivers are `KoinComponent`s. They call `goAsync()`, do their work in the injected application scope, and call `pendingResult.finish()` in a `finally` block. `RemoteControlReceiver` does nothing unless remote control is enabled and the intent's `key` extra matches the stored key (checked with a constant-time compare).

### UI

- **Navigation:** single activity (`MainActivity`) using Navigation 3. `NavDisplay` and `entryProvider` are set up in `MainActivity`. Routes are a `@Serializable @Keep sealed class Route : NavKey` in `ui/navigation/Route.kt`, and routes that implement `SecureRoute` require the PIN.
- **ViewModels:** Orbit MVI, `OrbitContainerHost` + `orbitContainer(initialState) { /* collect repo flows */ }` and `intent { reduce { state.copy(...) } }`. UI state classes live in `ui/state`. `SharedAppViewModel` is the activity-level ViewModel.
- **One-shot effects:** snackbars and toasts (sonner), back navigation and file exports are posted as `GlobalSideEffect` to the app-wide `GlobalEffectRepository` and collected in `MainActivity`. Most ViewModels do not use Orbit's own side-effect type (they declare it as `Nothing`).

### Data

- **Room `AppDatabase`.** Each settings group (general, auto-tunnel, DNS, lockdown, proxy, monitoring, display, notification, security, integration) is its own single-row table, with these pieces:
  - an entity in `data/entity` and a DAO
  - a `Room*Repository` implementing an interface in `domain/repository`
  - `toDomain()` / `toEntity()` mappers in `data/mapper`
  - a domain model in `domain/model`

  Repositories return the entity's defaults when its row is missing, and `DatabaseCallback.onCreate` inserts the default rows on a fresh install. Screens that need every settings group collect `SettingsStore.flow`, one combined `AppSettings` snapshot, instead of combining the repositories themselves.
- **Tunnels:** the `tunnel_config` table stores each tunnel's config as wg-quick text in `quickConfig`. `TunnelConfig.getConfig()` parses it with the core parser every time it's called. `name` is unique, and `entry_tunnel_id` is a self-referencing foreign key (on delete: set null) that defines a multihop entry tunnel.
- **Global config:** a hidden `tunnel_config` row named `GLOBAL_CONFIG_NAME` (a fixed UUID) holds the global DNS, split-tunnel and Amnezia overrides. Startup bootstrap creates it with `ensureGlobalConfigExists()`. Anything that lists tunnels for the user should use `userTunnelsFlow` or skip `isGlobalConfig`, not `flow` / `getAll()`.
- **`DisallowedIPs`** is a WG Tunnel-only peer key. `exportQuickConfig()` rewrites configs that use it into a form other WireGuard apps can read, and import converts it back.
- **Schema changes:**
  1. Bump `version` in `AppDatabase.kt`.
  2. Add an `AutoMigration` (with a spec class for renames and deletes) or a manual `Migration` in `data/migrations/Migrations.kt`, then register the manual one in `DatabaseModule.addMigrations(...)`.
  3. Commit the new `app/schemas/.../<version>.json` that KSP exports.

  The builder uses `fallbackToDestructiveMigration(true)`, so a missing migration silently wipes user data instead of failing.
  If you add a new settings table, also add its default-row insert to `DatabaseCallback`.
- **DataStore** (`DataStoreManager` / `DataStoreAppStateRepository`) holds runtime app state, not user settings: last-active tunnel IDs, the strict-split notice, whether to show the donation snackbar.
- **Backup/restore** is in `data/backup`. A backup is a WAL-checkpointed copy of the SQLite file in a zip, with optional encryption. A restore rejects backups from a newer schema, stops tunnels, auto-tunnel and the kill switch, then stages the file as `<db>.restore`. `DatabaseBackup.applyPendingRestore` swaps it in at the top of `Application.onCreate`, before Koin opens the database.

## Strings and translations

Only edit `app/src/main/res/values/strings.xml` and the `fastlane/metadata/android/en-US/` files. The `values-*` folders and the other fastlane locales are synced from Crowdin (`crowdin.yml`). The language picker list is generated at build time from the `values-*` folders into `BuildConfig.LANGUAGES`.

## Conventions

- **Commit messages** follow Conventional Commits with an optional scope: `feat:`, `fix(dns):`, `refactor(settings):`, `chore(deps):`, `ci:`, `docs:`.
- **Releases** (`chore: release X.Y.Z`):
  - bump `versionName` and `versionCode` in `libs.versions.toml`. `versionCode` encodes the version: 5.10.1 → `51001`.
  - add `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`.
- **GitHub Actions** are pinned in `.github/workflows/actions.lock`, and PR CI verifies it with `gh actions-lock --verify`. If you change a workflow's `uses:`, update the lock too.

## Root mode fork (zenwav)

This checkout is a fork (`zenwav/wgtunnel`, branch `feat/root-mode`) of upstream `wgtunnel/android`, paired with an engine fork (`zenwav/wgtunnel-core`, branch `feat/root-vpn`, cloned next to this repo as `../wgtunnel-core`) of upstream `wgtunnel/core`. It adds a fourth tunnel mode, **Root**. Upstream keeps developing both the app and the engine, and the job of this fork is to keep merging their releases while keeping Root mode working. Everything below describes intent and where to look. **When this file and the code disagree, the code wins: verify, then fix this file.**

### Why Root mode exists

Android has one VpnService slot per user. The owner keeps another VPN app (OpenVPN Connect, a university profile used only from Chrome) in that slot and still wants WG Tunnel's split tunnel for a list of apps. Root mode creates the TUN with root and registers it with netd as a VPN network for the chosen apps (what `wg-quick` does on Android), while keeping WG Tunnel's userspace engine so engine features keep working (encrypted/split DNS, peer DoH resolution, seamless recovery, DDNS, stats).

Owner decisions that shape the design:
- Approach: fork the engine (userspace engine on a root-made TUN), not kernel WireGuard.
- Keep every feature in the non-root modes. In Root mode, features that cannot work are greyed out, never crash.
- No kill switch (formerly Lockdown) in Root mode: it would block all apps, not just the tunnelled ones.
- In Root mode these must work: encrypted DNS (Quad9 DoH) and Split DNS, automatic recovery, start on boot.
- If the app dies, tunnelled apps fall back to the normal network, as in VPN mode.

### Source of truth

- Design: `docs/superpowers/specs/2026-12-05-root-mode-design.md`.
  - §6 engine, §8 app, §9 how to merge upstream, §10 device checklist, §11 risks, §12 decisions, §13 device results.
  - The decision log at the end of this file says why things are the way they are.
- Plan: `docs/superpowers/plans/2026-12-06-root-mode.md`. It is historical; the code has moved on since.
- Fork-only code, listed with `git diff --name-status $(git merge-base upstream/master HEAD) HEAD` (app) and the same against the engine's upstream:
  - status `M` means an edited upstream file, so conflicts can appear there;
  - status `A` means fork-only, so no conflicts.

### How it works (map, not a spec)

**Engine fork**, package `com.wgtunnel.backend.root`. Pure logic is in `commonMain`; Android code is in `androidMain`.
- **`RuntimeManager.android.kt`** (upstream file)
  - The companion flag `rootVpnEnabled` makes `getOrCreateVpnRuntime` return `RootVpnRuntime` instead of the VpnService.
  - `cleanupRootVpn()` and `requestRootAccess()` are the app's entry points.
  - Every fork change in this file is gated on the flag.
- **`RootVpnRuntime`** owns at most one session. Setup does, in order:
  1. a netd VPN network (`ndc network create … vpn`);
  2. the TUN from the native helper;
  3. routes;
  4. uid rules at two private `ip rule` priorities, one for routing and one for capturing the included apps' DNS queries into a private table;
  5. resolver config through the helper;
  6. the protect grant;
  7. a session file plus a per-session cleanup script.

  Teardown also closes the TCP connections still open from the tunnel's addresses (`RootCommands.closeConnections`), because Android no longer does. Since `android-16.0.0_r3`, ConnectivityService closes them instead of netd, and for an address it does not manage it only closes sockets marked with a netId below 100. Included apps' sockets carry the default network's netId, which is never that low.

  It also cleans up sessions left by a dead process, sweeps orphans, and in `bypass()` protects engine sockets (re-granting protect when Android withdraws it).
- **Supporting classes**
  - `RootShell`: its own libsu shell. Never use the app's shared `Shell`.
  - `RootArgs`: validation and shell quoting.
  - `RootCommands`: pure command builders, the constants for priorities/table/netId range, and `ndc` reply parsing.
  - `RootRules`: `ip rule` parsing.
  - `UidRanges`: which uids go into the tunnel or the DNS capture.
  - `RootSession` / `RootSessionStore`.
  - `RootTunFactory` plus the native `backend/native/android/roothelper/roothelper.c`. The helper hands over the TUN fd through an abstract unix socket with `SCM_RIGHTS`, configures the DnsResolver over binder, and forks a watchdog. If the app dies, the watchdog runs the session's cleanup script.
- **`UnderlayDnsBridge`** (upstream file): a root network handle that takes precedence over the VpnService one.

**App fork:**
- **`TunnelMode.ROOT`.** The mode is stored as an int in `general_settings.app_mode`. If upstream ever adds a mode with the same value, renumber ours and add a migration.
- **`core/orchestration/RootModeSupport.kt`:** DNS config for Root mode and `RootAccessDeniedException`.
- **`TunnelCoordinator.startTunnelInternal`:**
  - sets the engine flag from the mode;
  - checks root;
  - forces DNS through FakeDNS with REDIRECT;
  - uses `BackendMode.Vpn`.
- **`TunnelBackendCoordinator.changeMode`:**
  - asks for root before taking the lock;
  - enters and leaves Root;
  - suspends the kill switch on the way into Root and turns it back on, before the new mode is saved, on the way out. If that fails, the app stays in Root mode;
  - waits for the settings snapshot to show the new mode, so queued starts don't use the old one.
- **Startup:**
  - `AppBoostrapCoordinator` cleans up stale sessions and sets the flag, before it restores the kill switch.
  - The `StartupCoordinator` Always-on guard stops the VpnService that Always-on started, and its companion service when no tunnel runs, and shows a notice.
- **Guards:**
  - `TunnelConfig` reports strict split only in VPN mode.
  - `TunnelBackendProvider.applyKillSwitch` keeps the kill switch off while the engine flag is set. The saved setting is kept, but `GlobalAppUiState.killSwitchEnabled` is false in Root mode.
  - Strict split, metered, the DNS transit policy and Always-on show upstream's `inactiveReason` note in Root mode. The kill switch row is disabled, because turning it on would call `VpnService.prepare` (invariant 2).
  - App split tunneling does apply: use `GlobalAppUiState.splitsApps` for it and `nativeVpn` for VPN-only settings.
  - `RootAccessDenied` error event.
- **`MainActivity`:** finishes a mode switch after the VPN permission prompt.

### Invariants (check before changing, re-check after every upstream merge)

1. **Non-root modes behave exactly as upstream.** Engine changes are gated on `rootVpnEnabled`, and the fork changes no Go code. A difference in VPN or Proxy mode, with or without the kill switch, is a fork bug.
2. **Root mode never calls `VpnService.prepare` or `hasVpnPermission`.** For an app the user has already consented to, `prepare` silently takes the VPN slot from the other VPN app.
3. **Every root command goes through `RootShell`, built from validated, quoted values (`RootArgs`).** Configs come from imports and QR codes, so anything else is root shell injection.
4. **`ndc` exits 0 whatever happens.** Success is its reply line (`200 …`). For a destroy, "Machine is not on the network" means the network is already gone. Keep that logic in `RootCommands` / `RootShellResult.isSuccess`.
5. **DNS in Root mode always goes through the engine's FakeDNS, with foreign DNS forced to REDIRECT.** There is no VpnService to hand DNS servers to apps.
   - The DNS-capture rule catches the included apps' resolver queries, which carry the protect mark, even when another VPN pushes its own DNS.
   - The capture leaves out WG Tunnel's own uid. With all apps or an exclude list it also leaves out every app that declares a VpnService, or system, NetworkStack or OpenVPN traffic gets pulled into WireGuard; such an app's DNS then follows another VPN while one is connected. With an include list every picked app is captured, even one that ships its own VPN.
   - Private DNS (DoT/DoH) is never captured, because DnsResolver sends it as uid 1051. Our own network never uses Private DNS (the helper sets no TLS servers), but while another VPN overlaps, an included app's DNS goes through that VPN or the default network, and with Private DNS on Automatic or Strict it leaves outside WireGuard. Private DNS has to be off then; the DNS screen warns in Root mode.
6. **Strict split stays off in Root mode everywhere, including the live-update path.** `StrictSplitBridge` needs a VpnService, and without one it drops every packet.
7. **Crash safety must hold:**
   - the watchdog leaves the app's cgroup;
   - when the app dies, it runs a command it was given at the start, held in memory: the session's cleanup script while that file exists, otherwise its own cleanup unless a newer session owns the interface name. Uninstalling the app or clearing its storage deletes the app's files while it is still being killed, so the watchdog must never depend on them;
   - it is told "done" only after netd has forgotten the network;
   - cleanup scripts are per session. Each one skips only if the session file holds another session's id; a missing session file means wiped storage, so it cleans up;
   - a new session waits for a dead session's script;
   - while no session is live, everything at our priorities, in our table and on `wgtun*` interfaces is swept.
8. **The `wgtun` interface prefix, the private priorities and the private table are assumed to be ours alone** (the orphan sweep relies on it). Never run two builds of this fork in Root mode at the same time, for example release and nightly.
9. **The protect grant is not revoked at teardown,** because VPN mode needs it. During a session it is renewed whenever a VPN network appears or goes away, because Local and System DNS lookups never go through `bypass()` and netd silently sends them elsewhere without the grant. It is also renewed when Android refuses `protect()`: one thread grants while the others wait, and a grant that did not help is not repeated for 10 s.

### Build, CI, releases

- **Local:** JDK 21. On the owner's Windows machine:
  - pass `--max-workers=1`;
  - after a "paging file" or out-of-memory JVM crash, run `./gradlew --stop`, retry with a smaller heap (`-Dorg.gradle.jvmargs=-Xmx5g`), and delete any `hs_err_pid*.log` it left.
- **Checks before committing:**
  - `./gradlew format formatCheck`;
  - `:app:testFdroidDebugUnitTest -Pwgtunnel.coreDir=../wgtunnel-core`;
  - `:app:compileFdroidDebugKotlin -Pwgtunnel.coreDir=../wgtunnel-core`;
  - run `./gradlew format` in `../wgtunnel-core` too.
- **Where the tests live:**
  - The engine's JVM tests cannot build on Windows (its JVM target needs make and Go), so tests for the engine's pure root logic live here in `app/src/test/.../root/`.
  - App-side tests: `RootModeSupportTest`, `TunnelConfigRootTest`.
  - AGP only has unit-test tasks for the debug build type.
- **CI** is `.github/workflows/build.yml`, run by hand only.
  - It checks out the engine fork into `wgtunnel-core/` (inputs `core_repository` / `core_ref`).
  - It always runs the debug unit tests first.
  - Unless `publish_release` is unticked, a separate job with write access publishes the APKs as a GitHub release `root-<build type>-<run number>`. The tag is deliberately not version-shaped, so upstream's `publish.yml` ignores it.
- **Build types the owner uses:**
  - `release` + `fdroid` for daily use. It has the official app's id, so the official app is uninstalled.
  - `nightly` + `fdroid` only to test an upstream merge or a risky change first. It installs beside the release build, but stop the release build's tunnel first (invariant 8).
  - Signing uses the repo secrets `KEYSTORE`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD` and `SIGNING_STORE_PASSWORD`.
- **Actions** are pinned in `.github/workflows/actions.lock`.
  - Before adding or bumping an action, check its latest release.
  - To regenerate the lock, install `github/gh-actions-lock` at the version `pr.yml` pins and run `gh actions-lock`.
  - The tool also rewrites upstream workflows and their entries. Keep only the lines for workflows this fork changed.

### Merging upstream (details in spec §9)

1. **Engine first.** In `../wgtunnel-core`, `git fetch upstream`, then rebase `feat/root-vpn` onto the upstream tag that this repo's `gradle/libs.versions.toml` `core` version names. The app compiles against the engine source, so the two must match.
2. **Then the app.** `git fetch upstream` (remote `upstream` = `wgtunnel/android`), then rebase `feat/root-mode` onto `upstream/master`. Sync the fork's `master` too.
3. **Resolve conflicts** in the `M` files from the diff above. Most likely spots:
   - `RuntimeManager.android.kt`, `UnderlayDnsBridge.kt`;
   - `TunnelCoordinator`, `TunnelBackendCoordinator`;
   - `settings.gradle.kts`, `build.yml`.

   Watch for upstream changes that break an assumption:
   - the `VpnRuntime` / `SocketProtector` / `BypassSocket` seams;
   - FakeDNS addresses (`TunnelDnsConfig`);
   - how strict split is applied;
   - new `TunnelMode` values (exhaustive `when`s and the stored int);
   - DB schema changes.
4. **Verify:** the local checks, then a `nightly` CI build, then on the phone the §10 checks the merge could affect. Only then a `release` build.
5. **Push** both branches (force-with-lease after a rebase), with the owner's OK.

### Testing on the owner's phone

- **Ask first.** Run nothing on the phone without the owner's OK, and keep every change temporary.
- **Snapshot before, diff after.** Save `ip rule`, `ip -6 rule`, `ip -o link`, `iptables-save` and `ip6tables-save` first, and diff after. Normalise interface renumbering caused by your own tests.
- **Useful probes:**
  - **Act as an app:** `su <uid> -G 3003 -c '…'` tests networking as that app's uid. The app must be in the foreground, and the group gives the inet permission.
  - **Per-network resolver stats:** `dumpsys dnsresolver` (as root).
  - **netd history:** `dumpsys netd`, for protect allow/deny and network destroy.
  - **Ingress filters:** `dumpsys connectivity trafficcontroller`, for `IIF_MATCH`.
  - **Socket marks:** `ss -tanpe` / `ss -uanpe`.
  - **Which path traffic took:** interface packet counters.
  - **DNS in a browser:** dnscheck.tools in an included browser. Turn off the browser's own secure DNS first, or it bypasses the app's DNS setting.
  - **Per-app leak check:** run `dumpsys netstats --poll` then `dumpsys netstats --uid` before and after using an app. An included app must gain no bytes on mobile (`type=0`) or Wi-Fi (`type=1`). Traffic inside our TUN is not counted there, while WG Tunnel's own uid gains the encrypted traffic (use that as the control).
  - **Helper binaries of an app** (for example YTDLnis's python, deno, ffmpeg and aria2c plugins) run under the host app's uid, so the routing rules cover them. Test them as that uid. The binaries are in each plugin's `lib/arm64` (`pm path <plugin>`), and their libraries are in the host app's private data.
- **The owner's phone** runs Android 17 (SDK 37) on HyperOS 4 since December 2026, with the same 6.6.118 GKI kernel and KernelSU-Next as before. Root mode was tested on Android 16 first and again on 17 (spec §13).
- **Driving the app from adb:**
  - Root over adb needs **Shell** allowed in the KernelSU manager; a factory reset clears that.
  - The screen locks after a minute. `settings put global stay_on_while_plugged_in 3` keeps it on; put it back to `0` afterwards.
  - The widget receiver starts and stops a tunnel without the screen: as root, `am broadcast -n <app id>/com.zaneschepke.wireguardautotunnel.service.widget.TunnelWidgetActionReceiver -a com.zaneschepke.wireguardautotunnel.widget.CONNECT:<tunnel id> --ei widget_tunnel_id <tunnel id>` (`DISCONNECT` to stop).
  - Don't judge connectivity by pinging `1.1.1.1` alone. The owner's carrier sometimes drops it while everything else works.
- **After an Android upgrade,** compare the new release's source with the old one on `android.googlesource.com` before testing: `IDnsResolver.aidl` and `ResolverParamsParcel.aidl` (the helper hard-codes their call numbers and field order), netd's `NdcDispatcher.cpp`, `NetworkController.cpp`, `RouteController.h` and `Fwmark.h`, and `ConnectivityService.java`, where netd's jobs are moving. Compare release tags: AOSP's `main` stopped in March 2025. Between `16.0.0_r1` and `17.0.0_r1` only the socket change mattered.
- **HyperOS (owner's phone):**
  - The app needs Autostart (appop `MIUIOP(10008)`) and a battery-optimisation exemption, or crash restarts and start-on-boot silently fail.
  - Installing an update resets Autostart.
- **Logs:** release and nightly builds log Info and above only.

### Known gaps and deferred work

- **Not verified on the device:**
  - multihop;
  - exclude-list mode (unit-tested);
  - a peer with a hostname endpoint;
  - a full-tunnel non-bypassable "other VPN". That one would make Android's ingress filter (`IIF_MATCH` with a real interface) drop replies arriving on our TUN. The owner's split profile gets a wildcard filter, which is harmless.
- **Root-mode limitation, by design:** downloads an included app hands to Android's system Download Manager run in the system's process. In Root mode they use the normal network, because only VPN mode lets Android route them through the app's VPN. To see which apps use it, run `content query --uri content://downloads/all_downloads --projection uid:notificationpackage` as root.
- **Deferred improvements:**
  - **connections an included app already has when a Root tunnel starts are not closed.** The owner chose to leave this until apps are seen hanging after a start.
    - Symptom: an app in use when the tunnel starts hangs until it gives up on its old connections. Those still carry the mobile or Wi-Fi address, which the WireGuard server drops. New connections work and nothing leaks. Workaround: reopen the app, or start the tunnel first.
    - Cause: ours, not Android's or HyperOS's, and on every Android version. For a VpnService VPN that is not bypassable, `ConnectivityService.updateVpnUidRanges` closes the TCP connections of the VPN's uids; it knows nothing about a network made with `ndc`.
    - Fix to try first (not tested): `ss` cannot filter by uid, but `ss -tne` prints each connection's uid, so list them, keep those in the tunnel's uid ranges, and close each one with `ss -K` by its exact addresses and ports. If that does not work, call netd's `socketDestroy` through the helper.
    - Do it after the uid rules are in place, or an app can reconnect outside the tunnel first. Best effort: a failure must not stop the tunnel from starting.
    - Never close by local address alone: every other app shares it. Skip loopback connections, WG Tunnel's own uid and, with all apps or an exclude list, other VPN apps.
    - UDP (QUIC) stays uncovered, as in Android.
    - Test on a nightly: an included app reconnects at once, while connections of an app outside the list and of the other VPN survive;
  - root commands have no timeout, so a hung `su` or `ndc` blocks tunnel controls;
  - each start and stop runs one `su` job per command (batch them per phase);
  - `RootVpnRuntime.plan()` has no unit tests (move its pure parts to `commonMain`);
  - parity with VPN mode: Root mode drops an unparseable `Address` entry with a log line, and VPN mode's behaviour there was never compared. Both modes skip included apps that aren't installed (seen on the device).
- **Accepted:**
  - ICMP gets no reply with the kill switch on (upstream behaviour);
  - after root is revoked, the watchdog can still run the app-written cleanup script once;
  - a VPN app that is prepared but never connects takes the protect grant back unnoticed until something renews it: a VPN network appearing or going away, a new protected socket (a seamless-recovery bounce, a custom bootstrap or DDNS lookup), or a tunnel restart. Existing WireGuard sockets keep their protect mark across network changes, so tunnel traffic carries on, but Local and System DNS lookups go elsewhere until then.

### Decision log (short; reasons in spec §12 and the commit messages)

- **netId parsing.** The netId of a rule is the low 16 bits of its fwmark, because netd writes marks with extra bits set.
- **What cleanup always does.** Our private rules and table are always deleted, even when a stale network's ownership check fails. Only WG Tunnel uses them.
- **Refused `interface add`.** When netd refuses it because a dead network still holds the name, that network is destroyed and the add is retried once.
- **Failed destroy.** If a destroy fails, the session file is kept so a later cleanup can retry. "Already gone" counts as destroyed.
- **DNS handle.** `UnderlayDnsBridge` gets a root handle, because VpnService's late callbacks would otherwise null the shared one.
- **Leftover VpnService.** A VpnService still alive at a Root start is stopped and awaited, and VpnService teardown re-installs the root socket protector.
- **`ndc` replies.** Success is read from the reply line, as wg-quick does on Android.
- **Cleanup scripts.** They are per session and check the session id. A new session waits for a dead session's script and sweeps orphans.
- **Mode switches.** `changeMode` waits for the settings snapshot rather than re-reading the mode in `startTunnelInternal`, so one start never mixes settings from two modes.
- **Kill switch.** Upstream 5.14+ made it a setting instead of a mode. Root mode suspends it rather than clearing it, so leaving Root mode never leaves the user without the kill switch they turned on.
- **Open connections.** They are closed after the network is destroyed, not before, or the apps would reconnect into the tunnel that is going away.
- **Watchdog "done".** It comes after the netd teardown, so dying mid-teardown still gets cleaned up.

### Conventions for this fork

- Conventional Commits, GPG-signed. Never bypass signing; if it fails, stop.
- A fix to work already on the branch goes into the commit that introduced the problem (`git commit --fixup` plus an autosquash rebase), then a force-push with lease. New work gets new commits.
- Ask the owner before pushing, before running CI, and before touching the phone.
- Both forks are public: no personal data (names, IDs, profile names, university hostnames or internal addresses) in commits, docs or test fixtures.
