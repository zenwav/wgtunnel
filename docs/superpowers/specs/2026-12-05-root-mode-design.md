# Root mode: run WG Tunnel's VPN without Android's VPN slot

Date: 2026-12-05. Status: draft for approval.
Repos: app fork (this repo, fork of `wgtunnel/android`) and engine fork
[`zenwav/wgtunnel-core`](https://github.com/zenwav/wgtunnel-core) (fork of `wgtunnel/core`, currently identical to upstream 1.13.6, commit `f81adc4`).

## 1. Intent

The owner runs WG Tunnel in split-tunnel mode (an include list of apps, Proton WireGuard server, tunnel DNS `10.2.0.1`) and at the same time needs OpenVPN Connect (`net.openvpn.openvpn`) for a university VPN, used from a browser that is not in WG Tunnel's list. Android gives exactly one app the VPN slot (`VpnService`), so today the two cannot run together. Before 5.0.0, WG Tunnel's kernel mode (root, `wg-quick`) avoided the slot; it was removed in commit `82afe54b`.

Root mode brings that ability back while keeping WG Tunnel's own userspace engine, so engine features (encrypted DNS, Split DNS, peer DoH resolution, handshake monitoring, seamless recovery, DDNS, IPv4/IPv6 fallback, multihop, AmneziaWG, packet TTL, stats) keep working in root mode. With root we create the tunnel interface ourselves and register it with Android's network daemon (netd) as a VPN network for the selected apps, which is exactly what `wg-quick` for Android does for kernel WireGuard.

## 2. Goals, non-goals, anti-goals

Goals
- A fourth tunnel mode, **Root**, next to VPN, Proxy and Lockdown. In Root mode WG Tunnel never touches `VpnService`, so another VPN app can hold the slot at the same time.
- In Root mode: split tunneling (include, exclude, all), every Tunnel DNS mode (Default, Encrypted with DoH or DoT such as `https://dns.quad9.net/dns-query`, Split, System DNS only) and transit DNS policy, peer resolution via DoH, monitoring and seamless recovery, DDNS, IPv4/IPv6 fallback, multihop, AmneziaWG, packet TTL, scripts, stats, the persistent notification, auto-tunnel, quick-settings tiles, shortcuts, remote control and start on boot all behave as in VPN mode.
- Works next to another VPN app, including one that claims every app (like OpenVPN Connect), whichever VPN connected first. Routing and DNS for WG Tunnel's apps stay on WG Tunnel (6.5). One limit: if the other VPN is a non-bypassable full tunnel (default routes for both families), Android's per-uid ingress filter can drop replies for overlapping apps *and* for WG Tunnel's own WireGuard packets (6.5).
- Android 12 (SDK 31) and newer only. Older versions use a different netd syntax and rule priorities; Root mode is hidden there.
- The VPN, Proxy and Lockdown modes behave exactly as today.
- The fork can keep pulling upstream changes in both repos with small, predictable merge conflicts.
- Builds in the owner's GitHub Actions (`.github/workflows/build.yml`, manual dispatch).

Non-goals
- **Lockdown in Root mode.** Lockdown blocks all non-tunnel traffic for every app, which would also block the browser that uses OpenVPN. Lockdown stays its own mode (VPN-slot based).
- **Strict split tunneling in Root mode.** The engine asks Android which app owns each connection (`ConnectivityManager.getConnectionOwnerUid`, see core `StrictSplitBridge.kt:94`), and Android only answers that for the app holding the VPN slot.
- **Per-tunnel "metered" in Root mode.** `VpnService.Builder.setMetered` has no equivalent for a network ConnectivityService does not know about.
- **Android Always-on VPN in Root mode.** It is a VPN-slot feature; the owner does not use it.
- Proxy mode is unchanged (it already works without the VPN slot).
- Root managers other than KernelSU are not tested (Magisk/APatch should work the same way but are unverified).
- No changes to the Go engine code.
- No upstream PRs; this lives in the forks.

Anti-goals (failure even if it "works")
- Breaking or changing VPN, Proxy or Lockdown mode.
- Leaking a tunnelled app's traffic or DNS outside the tunnel while the tunnel is up or starting.
- Routing WG Tunnel's own encrypted WireGuard packets into OpenVPN or into its own tunnel.
- Crashing when an unsupported feature is used in Root mode; it must be greyed out or rejected with a message.
- A change footprint in upstream files so large that every upstream sync becomes painful.

## 3. Constraints and facts

Device (owner's phone, checked over adb on 2026-12-05): Xiaomi `2602BPC18I` (Dimensity 9500s), Android 16 (SDK 36), kernel 6.6.118 GKI, KernelSU-Next LKM, su domain `u:r:ksu:s0`, SELinux enforcing, `/system/bin/ndc` present, `/dev/tun` (`crw-rw---- system vpn 10,200`), mobile data on Reliance Jio is IPv6-only with 464XLAT (`v4-ccmni2`).

Engine facts (core fork, `codegraph` index of all 856 files):
- The engine (`libam-go.so`) takes any TUN file descriptor: `VpnBackend.turnOn(handle, ifName, tunFd, ...)` → Go `tun.CreateUnmonitoredTUNFromFD` (`backend/native/backend/vpn/start_android.go`).
- Where the fd comes from is behind the `VpnRuntime` interface (`backend/src/commonMain/.../service/VpnRuntime.kt`), chosen by `RuntimeManager` (`backend/src/androidMain/.../service/RuntimeManager.android.kt`). Desktop already plugs in a different runtime (`DesktopVpnRuntime`).
- The engine keeps its own sockets out of the tunnel by calling native `bypass_socket(fd)` → Kotlin `SocketProtector.bypass` → `VpnService.protect` (`bind/bind_android.go`, `bootstrap/bypass/dialer_android.go`, `BypassSocket.kt`). Used for the WireGuard UDP sockets, peer bootstrap DNS and the multihop outer hop.
- FakeDNS upstream sockets (Encrypted/Split DNS) are bound into the tunnel with `android_setsocknetwork(vpnNetworkHandle, fd)` (`bootstrap/bypass/tunnel_android.go`); the handle comes from `UnderlayDnsBridge.setVpnNetwork` (`dns/UnderlayDnsBridge.kt`). With no handle, FakeDNS answers SERVFAIL (fail closed).
- `VpnCompanionService` (the foreground service that shows the tunnel notification and restarts after process death) does not depend on `VpnService` and can be reused.
- Upstream churn, Aug–Dec 2026: 218 commits, 79 release tags. Commits per file in that window: `TunnelBackend.kt` 34, `VpnService.kt` 17, `WireGuardTunnelEngine.kt` 11, `RuntimeManager.android.kt` 6, `CMakeLists.txt` 6, `vpn_jni_android.c` 4. The design avoids editing the busy files.

Spike results (throwaway test app `RootSpike` + Go helper, run on the device, then fully removed; network state diffed identical before/after):
- T0: a TUN fd created by root (`ksu` domain) and passed over an abstract unix socket with `SCM_RIGHTS` is accepted and usable by a normal app (`untrusted_app`). PASS.
- T1/T2: after registering the TUN as a netd VPN network for the app's uid, the app's traffic is read from the fd, and packets written to the fd reach the app. PASS.
- T3: `ndc network protect allow <uid>` followed by `android.net.VpnService().protect(fd)` on a plain, never-started `VpnService` instance protects the socket (traffic stays out of the TUN). Without the grant, `protect` returns false. PASS.
- T4: `Network.fromNetworkHandle((netId shl 32) or 0xcafed00d).bindSocket(s)` is allowed when the app's uid is a user of that network, and the traffic enters the TUN. PASS. (Handle format confirmed: netId 100 → `0x64cafed00d`.)
- Earlier test with `wg-quick`: `ndc network create <id> vpn 1` works next to an active `VpnService`; netd's resolver sends a tunnelled app's DNS to the configured server; when two VPN networks claim the same uid, the one created first wins (both rules at priority 13000), and an extra `ip rule add pref 12999 fwmark 0x0/0x20000 iif lo uidrange A-B lookup <iface>` makes ours win; packets with mark `0x20000` (protected) skip both.
- DNS tagging test (2026-12-06, temporary TUN + packet printer, cleaned up and diffed identical): with `ip rule add pref 12998 fwmark 0x20000/0x20000 uidrange 10187-10187 lookup 6789` (and `ip -6`), every DNS query Android's resolver sent for Chrome (uid 10187) to Jio's DNS `[2405:200:800::11]:53` arrived in the test TUN, and none of Chrome's other traffic did. So resolver queries made for an app carry that app's uid and the protect bit, and a rule can capture exactly them. (The phone's `ip` cannot match `ipproto`/`dport`; it fails with "Failed to parse rule type", so port-based rules are not an option without writing netlink code.)
- The owner's OpenVPN: OpenVPN Connect (`net.openvpn.openvpn`) has no per-app setting, so it claims every app, but the profile has no `redirect-gateway` and no DNS lines; the university server pushes what it routes. The owner uses it from Chrome only, and Chrome is not in WG Tunnel's list.
- What that test did **not** cover: the app holding the VPN slot was WG Tunnel's own release build (`tun0`, full tunnel `0.0.0.0/0` + `::/0`, `bypassable=false`, 13 included apps), and the test app (Calculator, then RootSpike) was **not** one of its apps. The overlap case was tested only between two root-made networks, and only with `ip route get` / `ip rule`, never end to end (page load, DNS). So nothing has shown that a tunnelled app also claimed by a full-tunnel `VpnService` VPN works; see 6.5 for why it likely does not.

Tooling: JDK 21; Kotlin formatted with ktfmt (`./gradlew format`, `formatCheck` in app CI); core Kotlin also ktfmt (`./gradlew format` per core README); core native C compiles with `-Wall -Werror` (`backend/native/android/CMakeLists.txt`); commits use Conventional Commits. Core has no automated tests; the app has very few.

## 4. Approaches considered

1. **Kernel WireGuard managed by the app** (official `com.wireguard.android:tunnel` `wg`/`wg-quick` binaries, app-side DNS forwarder and recovery watcher). Lowest battery under load, one fork, no engine changes. Rejected by the owner: AmneziaWG, multihop and the engine's own DNS/recovery would be missing or reimplemented as simpler copies.
2. **Engine fork + root-made TUN (chosen).** The engine keeps running in the app; a new root `VpnRuntime` supplies the TUN and registers it with netd. All engine features except Lockdown and Strict split work. Costs: two forks to keep in sync; app CI builds the engine from source (NDK + the engine's own Go toolchain download); battery like today's VPN mode.
3. **Kernel WireGuard with Android's built-in DoT only.** Rejected by the owner: no DoH, no Split DNS.
4. **No-root alternative**: OpenVPN plus the browser in a work profile (each profile has its own VPN slot). Mentioned; the owner wants root mode.

## 5. Architecture

```
App fork                                   Engine fork (core)
--------                                   ------------------
TunnelMode.ROOT ──► TunnelCoordinator ──► Backend.start(BackendMode.Vpn)   (unchanged path)
  (settings, UI)          │                    │
                          │                    ▼
TunnelProvider.setRootVpnEnabled(true) ──► RuntimeManager.rootVpnEnabled
                                               │ getOrCreateVpnRuntime()
                                               ▼
                                        RootVpnRuntime (new)  ── implements VpnRuntime + SocketProtector
                                          ├─ RootHelper: run helper as root → TUN fd over unix socket
                                          ├─ RootNetwork: ndc/ip commands via libsu (ShellExecutor)
                                          ├─ helper "dns": netd DnsResolver binder call
                                          ├─ protect(fd) via VpnService().protect after "network protect allow"
                                          └─ UnderlayDnsBridge.setVpnNetwork(handle of our netId)
                                               │ detachVpnTunnelFd()
                                               ▼
                                        WireGuardTunnelEngine → VpnBackend.turnOn(tunFd)  (unchanged)
```

Everything from `TunnelBackend` down to the Go engine stays as is. Root mode only swaps the fd supplier and the socket protector.

## 6. Engine fork changes (`zenwav/wgtunnel-core`)

Work on branch `feat/root-vpn`. New Kotlin files live in `backend/src/androidMain/kotlin/com/wgtunnel/backend/root/`. Keep upstream code style (ktfmt, Kermit `Logger.withTag`, `internal` visibility, KDoc only where it adds information).

### 6.1 The switch (edit `RuntimeManager.android.kt`, the only edited Kotlin file)
- Add to the existing `companion object` (next to `alwaysOnCallback`): `@Volatile var rootVpnEnabled: Boolean = false`. Public, like `alwaysOnCallback`, so the app can set it.
- Add `private val rootRuntime by lazy { RootVpnRuntime(context) }`.
- `getOrCreateVpnRuntime()`: if `rootVpnEnabled`, call `getCompanionService()` (foreground notification), set `BypassSocket.setSocketProtector(rootRuntime)`, keep the existing `delay(JNI_PROP_DELAY_MILLIS)`, return `rootRuntime`. Never calls `getVpnService()`, so `VpnService.prepare` is never consulted.
- `destroyVpnRuntime(tunnelIds)`: if the root runtime has an active session, `rootRuntime.teardown()` and `BypassSocket.setSocketProtector(null)`; then run the existing `stopVpnService()` (no-op when no VpnService) and `stopCompanionService()`.
- `setKillSwitch(config)`: if `rootVpnEnabled` and `config != null`, throw `BackendException.InternalError("Lockdown is not supported in root mode")`. (The app never asks for it in Root mode; this is a guard.)
- `vpnUsesOsTunFd` stays `true` (the root TUN is a real OS fd), so `TunnelBackend` keeps the fd across bounces exactly like VPN mode.
- Protector races: `set(service: VpnService)` and `clearVpnService()` set the protector to the VpnService or to null. When `rootVpnEnabled`, they must leave the root protector alone, because `VpnService.onDestroy` can run up to 1.5 s after a VPN→Root switch, and a system Always-on start can create a VpnService while in Root mode.
- `cleanupRootVpn()` (companion, public, `suspend`): gets the context from `BackendRuntime.requireProvider()` (an `AndroidApplicationProvider`), returns immediately without touching root if no session file exists (so VPN-mode users never get a root prompt), otherwise runs the stale cleanup of 6.7. The app awaits it.
- `requestRootAccess()` (companion, public, `suspend`): builds or checks the root runtime's own shell (6.8) and returns whether it is root. The app uses it for its root checks (8.2, 8.3).

### 6.2 `RootVpnRuntime` (new, `internal class RootVpnRuntime(context: Context) : VpnRuntime, SocketProtector`)
Holds at most one session (the app runs one tunnel at a time; `TunnelCoordinator.startExclusive`). A session = `{ netId, ifName, tunPfd: ParcelFileDescriptor, uidRanges, addedRules }`.

`createTunInterface(tunnel, config, fakeDns, extraRoutes)` (mirrors `VpnService.createTunInterface`, `VpnService.kt:305-409`):
1. If a session exists (new start or recreate), tear it down first. Run stale cleanup (6.7) once per process.
2. Grant protect: `ndc network protect allow <myUid>`. Must happen before the engine bootstraps, because peer DoH resolution uses protected sockets.
3. `ifName = "wgtun${tunnel.id}"` (same prefix as `WireGuardTunnelEngine.WGT_INTERFACE_PREFIX`; ≤ 15 chars). If the link already exists (`ip link show`), delete it.
4. Create the TUN with the helper (6.8): `RootHelper.createTun(ifName)` returns a `ParcelFileDescriptor`. The same helper call starts the watchdog (6.7).
5. Pick a netId in [4096, 64511] (above anything ConnectivityService normally reaches, below IpSecService's reserved 64512–65535), skipping ids that already appear in `ip rule` (`fwmark 0x<hex>/0xffff`). `ndc network create <netId> vpn 1`; on failure, retry up to 5 times with a new number. **Write the session file now** (6.7) and update it as later steps add state, so a crash at any later step is cleaned up.
6. `ip link set dev <if> mtu <config.interface.mtu ?: RuntimeManager.DEFAULT_MTU> up`, then `ndc network interface add <netId> <if>`. If netd refuses because a stale network still holds that interface name (left by a crash), run the stale cleanup for it (6.7) and retry once.
7. IPv6 and addresses, from `config.interface.address` (comma-separated). Run `ndc interface ipv6 <if> enable` whenever the tunnel has an IPv6 address, any IPv6 route, or DNS capture is on (6.5): the kernel refuses IPv6 routes on a device with IPv6 disabled. First IPv4 address: `ndc interface setcfg <if> <addr> <prefix>`; further IPv4: `ip addr add <addr>/<prefix> dev <if>`; IPv6: `ip -6 addr add <addr>/<prefix> dev <if>`. This mirrors `wg-quick` (`android.c` `add_addr`).
8. Routes: peer `AllowedIPs` (`config.peers`, already narrowed by DisallowedIPs and MTU-balanced by `TunnelBackend.start`) plus `extraRoutes` (multihop entry) plus, when `fakeDns`, `TunnelDnsConfig.FAKE_DNS_V4/32` if the tunnel has IPv4 and `FAKE_DNS_V6/128` if it has IPv6. Each one: `ndc network route add <netId> <if> <prefix>`, deduplicated.
9. Family blocking, same rule as `VpnService` (a family is allowed when the tunnel has an address *or* a route in it): `isKillSwitchRouting = sawDefaultRoute && config.peers.size == 1`. When true, a family with neither an address nor a route is blocked with `ndc network route add <netId> <if> 0.0.0.0/0 unreachable` (IPv4) or `::/0 unreachable` (IPv6). When false, nothing extra (unrouted traffic falls through to the normal network). **Verify on device**: that `unreachable` is accepted as a nexthop and that fall-through works for split routes.
10. DNS (6.4). Configure it **before** any uid joins the network, so no app resolves through the network while it has no DNS servers (netd would fall back to the normal network's DNS).
11. Tunnel network handle: `UnderlayDnsBridge.setVpnNetwork(Network.fromNetworkHandle((netId.toLong() shl 32) or 0xcafed00dL))`.
12. DNS capture table (only when DNS capture is on, 6.5): a private routing table with a fixed number (`ROOT_DNS_TABLE = 31950`, stored in the session file) holding `default dev <if>` for both families (`ip route add default dev <if> table 31950`, `ip -6 route add default dev <if> table 31950`).
13. Priority rules 12999 and 12998 (6.5), **before** any uid joins the network, so overlapping apps never briefly use the other VPN during startup.
14. Users (6.3): `ndc network users add <netId> <range> <range> ...` (batch about 18 ranges per command, as `wg-quick` does).

If any step fails, undo the steps already done (same as teardown) and throw `BackendException.InternalError` with the failing command's stderr. Throwing here, not returning a missing fd, keeps the engine from reporting `BackendException.Unauthorized`, which the app would show as a VPN-permission problem.

`detachVpnTunnelFd()`: `session?.tunPfd?.dup()?.detachFd()` (same contract as `VpnService.detachVpnTunnelFd`: the engine owns the dup; the runtime keeps its copy so the TUN lives through bounces).

`startHevSocks5Bridge`/`stopHevSocks5Bridge`: Lockdown only. `start` throws `BackendException.InternalError`, `stop` is a no-op.

`bypass(fd)`: `protector.protect(fd)` with `private val protector = android.net.VpnService()` (never started; `protect` only calls netd, proven in T3). If it returns false, run `ndc network protect allow <myUid>` again on the calling thread and retry once. One thread grants while the others wait and then retry; a grant that did not help is not repeated for 10 s. Android takes the grant away on its own when another VPN app is prepared while WG Tunnel's uid is the previously prepared owner (`Vpn.prepareInternal` denies the old owner); without the re-grant, every later reconnect, roam, DDNS update or bootstrap lookup would fail. Local and System DNS lookups (`android_res_nsend`, `Network.getAllByName`) never pass through `bypass`, and without the grant netd silently sends them to another network (`getNetworkForDnsLocked`), so the runtime also renews the grant whenever a VPN network appears or goes away during a session (a `TRANSPORT_VPN` network callback that includes other uids' networks). Return 1/0; log failures once per session; return 0 on exception. Called on Go threads.

`teardown()` (also used by failure cleanup and by `destroyVpnRuntime`): idempotent, and session state is guarded by a lock (a failed start can call it twice: once from `WireGuardTunnelEngine.startVpnTunnel`, then from `TunnelBackend.cleanup`). In this order, each step best-effort and logged:
1. `UnderlayDnsBridge.setVpnNetwork(null)`.
2. Delete our rules. Priorities 12999 and 12998 are used only by WG Tunnel, so delete by priority, mark and uid range (`ip rule del pref 12999 fwmark 0x0/0x20000 iif lo uidrange <a>-<b>`, `ip rule del pref 12998 fwmark 0x20000/0x20000 iif lo uidrange <a>-<b>`, same with `ip -6`), repeating each until it fails, so stale duplicates go too. Not by table name: the name mapping can be gone after the interface disappears.
3. `ip route flush table 31950` and `ip -6 route flush table 31950`.
4. `ndc network destroy <netId>` (on the device this also removed the netId's resolver cache from `dumpsys dnsresolver`, so no separate cache call is needed).
5. Tell the watchdog the teardown is deliberate (6.7), so it exits without acting. This comes after the netd teardown so that, if the app dies mid-teardown, the watchdog still cleans up (its deletes are idempotent).
6. Close `tunPfd`; the kernel removes the TUN when the last fd closes. The engine closes its own dup in `turnOff`.
7. Delete the session file and this session's cleanup script.

The protect grant (`ndc network protect allow`) is **not** revoked at teardown. If WG Tunnel is also the app Android has prepared for VPN mode, Android granted it the same permission at prepare time and will not grant it again, so revoking it would break `VpnService.protect` in VPN mode later. The grant only lets WG Tunnel protect its own sockets.

### 6.3 Which uids go into the tunnel
Mirror `VpnService.Builder` (`VpnService.kt:331-339`) for the current Android user only (`userId = myUid / 100_000`; the user range is `[userId*100000, userId*100000+99999]`):
- Include list (`config.interface.includedApplications`, plus WG Tunnel's own package when `fakeDns`): each package → uid (`PackageManager.getPackageUid(pkg, 0)`; skip packages that are not installed, with a log). Also add each app's SDK-sandbox uid (`uid + 10000` when the app id is in 10000–19999, API 33+), because Android's VPN does that too (seen in `ip rule` on the device: `20308` next to `10308`).
- Exclude list (`config.interface.excludedApplications`, minus WG Tunnel's own package when `fakeDns`): the user range minus those uids and their SDK-sandbox uids, as contiguous ranges.
- Neither list: the whole user range. With `fakeDns` the app is already inside.
- Include and exclude lists both set: the parser does not allow it; treat it as an include list.

WG Tunnel's own uid is inside the tunnel in the "all" and exclude cases (unless the user excluded it), and in the include case only when `fakeDns`, exactly as in VPN mode. In Root mode FakeDNS is normally on (6.4), so in practice it is inside. That is what lets the engine's FakeDNS upstream bind into the tunnel (T4); all other engine sockets are protected (T3).

The **DNS capture ranges** (rule 12998, 6.5) are a narrower set computed from the same uids. They include only app uids (app id 10000–19999) and their SDK-sandbox uids. They exclude WG Tunnel's own uid. With "all" or an exclude list they also exclude the uid of every package that has a service handling `android.net.VpnService` (found with `PackageManager.queryIntentServices(Intent(VpnService.SERVICE_INTERFACE), …)`; the app already declares `QUERY_ALL_PACKAGES`). Without that narrowing, in the "all" and exclude cases the rule would capture the protected sockets of root, system, NetworkStack (network validation and captive-portal checks), the DNS resolver's own validation, and OpenVPN's transport, nesting OpenVPN inside WireGuard and making networks look offline. With an include list the user picked each app, so even one that ships a VPN of its own (a browser with a built-in VPN) is captured; in the other modes such an app's DNS follows the other VPN while it is connected.

Put the range math in a small pure Kotlin object (`UidRanges`) so it can be unit-tested (6.10).

### 6.4 DNS for the tunnel network
In Root mode the engine's FakeDNS is **always** on whenever the tunnel has any DNS, because the DNS capture rule in 6.5 sends overlapping apps' queries to whatever server Android picked (the other VPN's or the mobile network's), and only FakeDNS can redirect those to the right upstream. The app arranges this (8.3): in Tunnel DNS mode Default it passes `TunnelDnsConfig(defaultTransport = "plain", upstream = <config DNS servers with port 53>, foreignDnsPolicy = REDIRECT)` instead of `null`, the same shape the engine already uses for Lockdown (`WireGuardTunnelEngine.start`). Encrypted, Split and System-only keep their own config, **but the transit policy is forced to Redirect in Root mode** for every DNS mode: captured overlap queries are always "foreign" (not addressed to FakeDNS), and the engine drops them under Block and passes them on raw under Allow (`backend/native/backend/tunwrap/tun/wrapper.go`, `normalizeForeignDNSPolicy`), which would break DNS for overlapping apps. The DNS screen locks the policy to Redirect in Root mode, the way it already does for Proxy mode (8.5).
- `fakeDns`: servers = `FAKE_DNS_V4` if the tunnel has IPv4, plus `FAKE_DNS_V6` if it has IPv6. The engine's tunwrap answers them and forwards per the DNS settings (DoH/DoT through the tunnel via the handle in step 11).
- No DNS at all (Default mode and the config has no `DNS` line): no FakeDNS, no resolver config, no DNS capture rule. netd then uses the normal network's DNS for those apps, the same as a `VpnService` VPN without DNS.
- Applied by the helper's `dns` subcommand (6.8): DnsResolver `createNetworkCache(netId)`, then `setResolverConfiguration` with servers, domains, the same sampling parameters `wg-quick` uses (1800, 25, 8, 8, 5000, 2) and empty TLS fields. netd's `ndc resolver` commands no longer exist, so this needs the binder call.

### 6.5 Coexisting with the other VPN
For every uid range in the session, add `ip rule add pref 12999 fwmark 0x0/0x20000 iif lo uidrange <a>-<b> lookup <if>` and the same with `ip -6`. This one deliberately uses netd's table for the interface, so split routes keep falling through to the normal network. Remember the ranges for teardown. Priority 12999 is just before netd's secure-VPN rules (13000), so our network wins *routing* for our apps whichever VPN connected first. Protected sockets (`0x20000` set) skip the rule, so WG Tunnel's own WireGuard packets never enter either VPN.

**DNS when the other VPN overlaps.** netd picks which network's DNS an app uses by its own lookup (the first VPN that applies to the uid, in practice the lowest netId), not by ip rules. Ours (≥ 4096) loses to one ConnectivityService assigned (≥ 100; netd rejects netIds below 100, and taking a low one could collide with Android's own networks). If that VPN has no DNS servers, netd falls back to the normal network's DNS. Either way the overlapping app's lookups would bypass WG Tunnel. Resolver queries carry the protect bit, so rule 12999 does not catch them. Fix, proven on the device (section 3):
- For every **DNS capture range** (6.3: app uids only, without WG Tunnel's own uid or other VPN apps), add `ip rule add pref 12998 fwmark 0x20000/0x20000 iif lo uidrange <a>-<b> lookup 31950` and the same with `ip -6`. That catches exactly the DNS that Android sends on behalf of those apps. It does not catch Private DNS (DoT/DoH), which DnsResolver sends as uid 1051 (`AID_DNS`). Our own network never uses Private DNS, because the helper sets no TLS servers for it, but while another VPN applies to the app, netd picks that VPN's DNS or, if it has none, the default network's, and with Private DNS on Automatic or Strict those lookups leave outside WireGuard. So Private DNS must be off while another VPN overlaps.
- It looks up the private table 31950 (6.2 step 12), which sends everything into `wgtun<id>` for both families. It does **not** look up netd's table for the interface, because that table only has the tunnel's AllowedIPs. With split routes a query to Jio's DNS would find no route and leak. With an IPv4-only single-peer config it would hit `unreachable ::/0` and fail, which would break IPv6 DNS such as Jio's. The §3 test used exactly such a separate table.
- WG Tunnel's own uid must stay out of this rule. Its own protected sockets, the WireGuard UDP and the peer bootstrap DNS, have to leave through the normal network.
- Only when FakeDNS is on (6.4). The engine then redirects these queries (transit policy forced to Redirect) to the configured upstream through the tunnel.
- Teardown deletes these rules the same way as 12999 (6.2).
- **To verify on the device**:
  - `ip -6 route get 2405:200:800::11 uid <app> mark 0x20000` shows `wgtun<id>`;
  - an overlapping app's lookup works end to end with OpenVPN connected, including for an IPv6 DNS server when the tunnel has no IPv6 address (the query's source is then a non-tunnel address; check the FakeDNS answer gets back and is not dropped by IPv6 reverse-path filtering).

**Replies and WireGuard traffic when the other VPN is a full tunnel.** For a non-bypassable VPN whose link properties have a default route (or an unreachable default) for both IPv4 and IPv6, Android adds per-uid ingress filtering (`PermissionMonitor.onVpnUidRangesAdded`; only the VPN app itself and system-permission uids are exempt). Packets for the covered uids are only accepted on that VPN's interface. Since OpenVPN claims every app, this would drop:
- replies the engine writes into `wgtun<id>` for overlapping apps, and
- WG Tunnel's own WireGuard replies arriving on Wi-Fi or mobile, so no handshake.

An IPv4-only OpenVPN that does not allow IPv6 gets `::/0 unreachable`, which counts. This comes from reading AOSP and is unverified. The owner's university VPN routes only what the server pushes (no `redirect-gateway` in the profile), so it is most likely not affected. **To verify on the device** with OpenVPN connected:
- its `Routes`, `bypassable` and `Uids` in `dumpsys connectivity`;
- in `dumpsys connectivity trafficcontroller`, whether WG Tunnel's uid or an included app has an `IIF_MATCH` entry;
- a tunnelled app loads pages and the handshake stays up.

If OpenVPN turns out to be a full non-bypassable tunnel, Root mode cannot coexist with it as designed: a blocking issue to solve before release.

### 6.6 What root mode does not do
- `setKillSwitch` is guarded (6.1).
- `applyStrictSplit` still runs in `WireGuardTunnelEngine.startVpnTunnel`, on every start *and every bounce*, reading `tunnel.strictSplitTunnel` from the backend's current tunnel object (`TunnelBackend.kt:245-246`). The app must therefore report `strictSplitTunnel = false` in Root mode everywhere, including the live-update path (8.5, `TunnelConfig.kt`), not only at start. Otherwise a live settings update brings it back, and `StrictSplitBridge.allow()` returns false for every packet because it was never attached (`StrictSplitBridge.kt`: `appContext ?: return false`), which drops all traffic.
- No `StrictSplitBridge.attach` happens (that only runs in `VpnService.onCreate`).

### 6.7 Crash safety (stale sessions)
The TUN dies with the app process (its fd closes). The kernel then deletes the interface **and every route on it**, so for *routing* netd's rules and our rule 12999 point at an empty table and tunnelled apps' traffic falls through to the next match: the other VPN if it covers them, otherwise the normal network. **The owner chose this behaviour**, the same as VPN mode where a dead `VpnService` lets apps fall back.

**But DNS does not fall back on its own.** The netd network survives with its uid ranges and its resolver config (pointing at FakeDNS or `10.2.0.1`), so netd keeps choosing it as those apps' DNS network. The queries then go out over the normal network to addresses that only exist inside the tunnel: every lookup times out, and the hostnames leave in cleartext. A force-stop (no sticky restart; HyperOS "clear all" can do this), an uninstall, or a cold start with nothing to restore would leave this until reboot. The stale network also keeps the interface name `wgtun<id>`, so a new session's `ndc network interface add` is refused. So the root side must clean up even when the app cannot:
- **Watchdog.** The helper's `tun` call (6.8) also forks a small root watchdog. It holds no TUN fd, so the TUN still dies with the app. It keeps a second connection to the app's abstract socket. When that connection closes without a "done" message (the app died), it runs (`sh -c`) a command the app gave it at the start, held in memory: the cleanup script the app wrote for the session (`noBackupFilesDir/root_vpn_cleanup_<sessionId>.sh`, one per session, built from the same validated values as the session; see 6.8) while that file exists, otherwise its own cleanup (below). On "done" (a deliberate teardown), it exits without acting.
  - The script starts with a guard: it exits if the session file holds another session's id, and it deletes the session file only if it still holds its own. So a late script from a dead session can never act on a newer one. A missing session file means the app's storage was wiped, which is when it must clean up.
  - Uninstalling the app or clearing its storage deletes the script and the session file while the app is still being killed (Android kills asynchronously and deletes data right after), so the watchdog may find neither. Then its own cleanup runs, unless a newer session already owns the interface name: every rule at our two priorities, table 31950, and the networks in our netId range whose rules still look up that interface (`RootCommands.watchdogCommand`).
  - The watchdog detaches with `setsid` and moves itself out of the app's cgroup: writing its pid to the root cgroup's `cgroup.procs` (`/sys/fs/cgroup/cgroup.procs`). Android's force-stop kills the app's whole process cgroup, root children included, and the cached-app freezer would otherwise freeze it. **Verify on the device**: `am force-stop` leaves the watchdog alive and cleans up.
- **Session file**: `context.noBackupFilesDir/root_vpn_session.json` (`kotlinx.serialization`; fields `id` (a per-session UUID), `netId`, `ifName`, `uid`, `uidRanges`, `dnsCaptureRanges`, `dnsTable`, `bootId` from `/proc/sys/kernel/random/boot_id`). Written right after `network create` (6.2 step 5) and updated as state is added; deleted after teardown.
- **`cleanupStale()`** runs once per process before the first `createTunInterface`, from `cleanupRootVpn()`, and whenever `interface add` is refused (6.2 step 6). If the file exists:
  - If `bootId` differs, the device rebooted and netd state is gone: only delete the file.
  - Otherwise, before destroying the netId, confirm it is still ours: `ip rule` still shows the netId's fwmark mapped to `lookup <ifName>`. Then run teardown steps 2–4 and 7 with the stored values, and delete the stale link if it still exists. Then wait up to 5 s for the dead session's watchdog script to finish (it deletes its own script file), so it cannot overlap the new session.
- **Orphan sweep**: when no session is live, a start first deletes every pref 12999/12998 rule (v4 and v6), flushes table 31950, and destroys any netId whose rules look up a `wgtun*` table. Those priorities, that table and that name prefix are only ever WG Tunnel's.
- **Bootstrap**: the app calls `cleanupRootVpn()` at startup in every mode, Root included (8.2), and when leaving Root mode. Without a session file this is a no-op that never touches root.

### 6.8 Native root helper (new C program)
`backend/native/android/roothelper/roothelper.c`, MIT, written from scratch (do not copy GPL code from `wg-quick`). Built by `backend/native/android/CMakeLists.txt` as an executable named `libwgt-roothelper.so`, so Android packages it with the other native libraries, the same way the file already builds `libam-quick.so`: `add_executable`, `-std=gnu11`, link `-ldl`, POST_BUILD copy to `JNI_LIBS_DIR`. Add `"libwgt-roothelper.so"` to `targets(...)` in `backend-android-jni/build.gradle.kts`. It must compile cleanly with the existing `-Wall -Werror`.

Subcommands. Exit code 0 means success; errors go to stderr as one line each.
- `tun <ifname> <socket-name> <token> <cleanup-script>`:
  1. Open `/dev/tun` (fall back to `/dev/net/tun`) with `O_RDWR|O_CLOEXEC` and `ioctl(TUNSETIFF)` with `IFF_TUN|IFF_NO_PI`.
  2. Connect to the abstract unix socket `\0<socket-name>` and send `<token>` as data with the fd in `SCM_RIGHTS`. Close its own copy of the fd.
  3. Fork the watchdog (6.7): `setsid`, move to the root cgroup, open a second connection to the same socket, and send `<token>` + `"W"`. Then block reading; on EOF without a `"done"` message, run `/system/bin/sh <cleanup-script>`, then exit.
  4. The parent exits 0 once the fd is sent and the watchdog has started.
- `dns <netid> <servers-csv> <domains-csv>`: `dlopen("libbinder_ndk.so")`; resolve `AServiceManager_getService` and the `AIBinder_*`/`AParcel_*`/`AStatus_*` symbols; get `"dnsresolver"`. Call transaction `FIRST_CALL_TRANSACTION + 7` (`createNetworkCache(int netId)`; an "already exists" error is OK), then `FIRST_CALL_TRANSACTION + 2` (`setResolverConfiguration(ResolverParamsParcel)`). The parcelable is written as: non-null marker `1`, a size placeholder, then `netId, sampleValiditySeconds, successThreshold, minSamples, maxSamples, baseTimeoutMsec, retryCount` (int32 each), `servers` (string array), `domains` (string array), `tlsName` (string, empty), `tlsServers` (string array, empty), `tlsFingerprints` (string array, empty), then backfill the size. These transaction numbers and the field order are what `wg-quick` uses successfully on this device (we saw it set DNS on Android 16).

Fd delivery (`RootHelper.kt`, new):
- Creates `LocalServerSocket("wgtunnel.root.<uuid>")`, starts `accept()` on `Dispatchers.IO`, then runs the helper.
- Accepts only peers with `getPeerCredentials().uid == 0` that send the exact random 32-hex token. Anything else is closed and ignored. The first accepted connection carries the fd. The second (token + `"W"`) is the watchdog: keep it open for the session's lifetime, and write `"done"` to it in teardown step 5. The fd exchange times out after 5 s (close the server socket to unblock `accept`).
- Returns `ParcelFileDescriptor.dup(fd)` and closes the received `FileDescriptor`.
- The `uid == 0` check is the real protection. The token is defence in depth against another root process connecting. The helper is extracted from the app's own APK into its private directory, so no separate hash check is added: anything able to replace it there already controls the app.

Running root commands safely (`RootShell.kt`, new). This covers everything in 6.2, 6.5 and 6.7, plus the cleanup script:
- **`ndc` results.** `ndc` exits 0 even when netd refuses a command; the result is its reply line. An `ndc` command counts as successful only if the exit code is 0 and its last stdout line starts with `200 ` (wg-quick's Android code checks the same way).
- **Own root shell.** Use a dedicated libsu shell (`Shell.Builder.create().build()`), checking `isRoot` before each batch and rebuilding it if needed. Do not use `ShellExecutor` / `Shell.cmd`: that is libsu's shared main shell, also used by user PreUp/PostUp scripts, and libsu caches it as **non-root** for the whole process if root wasn't available when it was first created (for example at boot).
- **Every argument comes from typed, validated values, never raw config text.**
  - IP addresses and prefixes are re-serialised from parsed `InetAddress` and integer prefix lengths.
  - Interface names, netIds, uids, table numbers and priorities are generated or integers.
  - DNS search domains must match a strict hostname pattern (`^[A-Za-z0-9-]{1,63}(\.[A-Za-z0-9-]{1,63})*\.?$`); anything else is dropped with a log line.
  - Every argument is then single-quoted with `'` escaped as `'\''`.
  - Search domains and DNS servers come from imported files and QR codes, so without this a crafted config could run commands as root.

Helper binary location:
- If `applicationInfo.nativeLibraryDir/libwgt-roothelper.so` exists, use it.
- Otherwise extract it (WG Tunnel does not extract native libraries by default) from the installed APK or split APKs (`applicationInfo.sourceDir` and `splitSourceDirs`, entry `lib/<abi>/libwgt-roothelper.so`, trying `Build.SUPPORTED_ABIS` in order) to `codeCacheDir/wgt-roothelper`, then `setExecutable(true, false)`.
- Re-extract when the file is missing, or when the APK's `lastUpdateTime` changed (store it next to the binary). The binary is run by root, which can execute it from the app's private directory. **Verify on device** under KernelSU.

### 6.9 Logging
Kermit tag `RootVpnRuntime`. Log each command at debug level, without anything secret (no keys; the commands contain none), and each failure at warn/error level with stderr. Engine logs already reach the app's log viewer.

### 6.10 Checks for the engine fork
- `./gradlew format` (ktfmt) before every commit.
- `./gradlew :backend:compileReleaseKotlinAndroid` (or the module's equivalent compile task) must pass.
- The C helper must compile with the NDK clang for arm64 with `-Wall -Werror -std=gnu11`. The full CMake build runs in app CI.
- Unit tests for `UidRanges`: include, exclude, all, SDK-sandbox uids, own package with and without `fakeDns`, non-zero user id. Also test the DNS capture ranges: app uids only, own uid and VPN-app uids removed, in each mode. And test the argument validation and quoting in `RootShell` (hostname pattern, `'\''` escaping, hostile inputs dropped). Core has no test source set today. Add `androidUnitTest` (or `commonTest` if the code has no Android types) with the smallest Gradle change possible, or keep the tests in the app fork if that keeps the core diff smaller. The builder decides and records the choice.

## 7. Build and CI (app fork)

- Compiling the app fork needs the engine fork: the app calls `RuntimeManager.rootVpnEnabled` / `cleanupRootVpn()`, which upstream core does not have, so compiling against the Maven artifacts fails.
- `settings.gradle.kts`: leave upstream's commented `includeBuild("../core")` block untouched. After it, add a fork-only block: when the Gradle property `wgtunnel.coreDir=<path>` is set, `includeBuild(path)` with all five `dependencySubstitution`s. When it is not set, do nothing (Maven artifacts as today), so `formatCheck`, IDE sync and other non-compiling tasks keep working without the engine checkout. A "Kotlin-only" variant is not possible: inside the engine, `backend` depends on `project(":backend-android-jni")` (`backend/build.gradle.kts:44`), which the app cannot redirect to Maven.
- Root `build.gradle.kts`: add `"wgtunnel-core/**"` to the ktfmt `exclude(...)` list (it formats `fileTree(rootDir)`), so a checkout of the engine inside the repo is not formatted or checked by `format`/`formatCheck`.
- Workflows: update only `build.yml` (below). `pr.yml` runs only `formatCheck`, which no longer needs the engine. Leave `nightly.yml`, `publish*.yml`, `build-aab.yml` and the others untouched; they are not used in the fork (GitHub disables scheduled workflows in forks) and editing them only adds merge conflicts.
- Version skew: the app uses Kotlin 2.5.0 and the engine 2.4.21. A composite build keeps separate plugin classpaths, so this should work. If it fails, align the engine fork's Kotlin version.
- Local checks on Windows: `./gradlew formatCheck` without the property. To confirm which tasks a compile would run, use `./gradlew :app:compileFdroidDebugKotlin -Pwgtunnel.coreDir=<path> --dry-run`. If that needs no CMake/Go tasks, run it for real; otherwise compile in CI.
- `.github/workflows/build.yml`:
  - new `workflow_dispatch`/`workflow_call` string inputs `core_repository` (default `zenwav/wgtunnel-core`) and `core_ref` (default `feat/root-vpn` until it is merged, then `master`);
  - a second `actions/checkout@v7.0.1` step (already pinned in `actions.lock`) with `repository`, `ref`, `path: wgtunnel-core`, `submodules: recursive`, `persist-credentials: false`;
  - append `-Pwgtunnel.coreDir=wgtunnel-core` to each Gradle command.
  - The runner's Android SDK installs NDK `28.2.13676358` on demand; the engine's Makefile downloads and patches its own Go 1.27.0; `make`/`bash` come from the runner.
- `.gitignore`: add `/wgtunnel-core/`.
- Test builds use `build_type: debug`, `flavor: fdroid`. They install next to the owner's current WG Tunnel as `com.zaneschepke.wireguardautotunnel.debug` and need no signing key. Root must be granted to the debug app in KernelSU Manager.
- A release-signed build (to replace the installed app) needs the existing `KEYSTORE`, `SIGNING_*` secrets in the fork's GitHub settings; out of scope until root mode is proven.

## 8. App fork changes

Branch `feat/root-mode`. Follow `CLAUDE.md`: Orbit MVI, Koin, strings only in `values/strings.xml`, `./gradlew format` before finishing, Conventional Commits.

### 8.1 Mode and UI
- `domain/enums/TunnelMode.kt`: add `ROOT(3)`. Stored as an int, so no database migration. An older build reading 3 falls back to VPN (`fromValue`).
- `util/extensions/UiExtensions.kt`: `asString`/`asTitleString` → the existing string `root` ("Root", `strings.xml:230`); `asIcon` → `Icons.Outlined.AdminPanelSettings`.
- `ui/screens/settings/proxy/compoents/AppModeBottomSheet.kt`: description `root_mode_desc` ("Runs the VPN with root so another VPN app can stay connected"). Leave `ROOT` out of the list below Android 12 (`Build.VERSION.SDK_INT < Build.VERSION_CODES.S`).
- `ui/screens/settings/SettingsScreen.kt` mode row: Root behaves like VPN (the trailing expand icon; tapping opens the mode sheet; there is no Root settings screen).

### 8.2 Entering and leaving Root mode
- `TunnelProvider` gets `fun setRootVpnEnabled(enabled: Boolean)`; `TunnelBackendProvider` implements it as `RuntimeManager.rootVpnEnabled = enabled`, and when `enabled` is false also calls `RuntimeManager.cleanupRootVpn()`.
- Root checks use a new core API, `RuntimeManager.requestRootAccess(): Boolean` (companion, `suspend`, runs on the root runtime's own shell, 6.8). Not `ShellExecutor.requestPrivilegedAccess()`, which uses libsu's shared main shell.
- `SharedAppViewModel.setAppMode(ROOT)`: first `requestRootAccess()` through the provider. If it fails, post `GlobalSideEffect.Snackbar(StringResource(R.string.root_mode_root_required), ToastType.Error)` and stay in the current mode. No VPN permission request for Root.
- `TunnelBackendCoordinator`: `enterMode(ROOT)` → `tunnelProvider.setRootVpnEnabled(true)`; `exitMode(ROOT)` → `setRootVpnEnabled(false)`. Both run inside the existing `exclusively { }` after `stopActiveTunnels()`, so no tunnel is running while the flag changes.
- `AppBoostrapCoordinator.restoreBackendConfiguration()`: in every mode, first await `cleanupRootVpn()` (a no-op without a session file), then `setRootVpnEnabled(mode == ROOT)`, all before `isReady`, so boot, sticky and package-upgrade restores start the right runtime on a clean slate.
- `StartupCoordinator.handleAlwaysOnTrigger()`: in Root mode, ignore the trigger, stop the VpnService the system started, and show a notice telling the user to turn off Always-on VPN for WG Tunnel in Android settings. The owner doesn't use Always-on; this is a guard.

### 8.3 Starting tunnels
`TunnelCoordinator.startTunnelInternal`, new branch `TunnelMode.ROOT`. Keep the Root-specific logic in a new file (for example `core/orchestration/RootModeSupport.kt`), called from a few lines in `TunnelCoordinator`, so upstream merges stay small:
- Call `tunnelProvider.setRootVpnEnabled(settings.tunnelMode == TunnelMode.ROOT)` at the top of `startTunnelInternal` for every mode. It runs under the tunnel mutex, so the runtime always matches the mode branch taken. The settings snapshot can lag a mode change made through `changeMode`.
- Check root with `requestRootAccess()`. On failure emit `TunnelErrorEvent.RootAccessDenied(tunnelId)` and return.
- Use `BackendMode.Vpn(runConfig)`. Strict split is handled in `TunnelConfig.kt` (8.5), not here.
- DNS (6.4): `tunnelDnsConfig` is currently a `val` computed before the mode branch (`TunnelCoordinator.kt:313`). Restructure so Root mode can replace it:
  - If `dnsSettings.toTunnelDnsConfigOrNull(runConfig)` is null and `runConfig.parseDnsServersOnly()` is not empty, use `TunnelDnsConfig(defaultTransport = "plain", upstream = servers.map(DnsHostUtils::ensurePort53), foreignDnsPolicy = ForeignDnsPolicy.REDIRECT)` (core types).
  - Otherwise use the computed config with `foreignDnsPolicy = ForeignDnsPolicy.REDIRECT`.

Everything else (Amnezia normalising, global overrides, `StrictSplitDefaults`, which only acts in VPN mode, DNS config, multihop outer config) is unchanged. `SharedAppViewModel.startTunnel` and `AutoTunnelViewModel.toggleAutoTunnel` only ask for VPN permission in VPN mode, so Root needs no change there.

### 8.4 Errors
- `core/event/TunnelErrorEvent.kt`: add `RootAccessDenied(tunnelId)`.
- `TunnelEventDispatcher`: route it through `showOrNotify` to `tunnelNotificationService.showRootShellAccess()` (exists, string `error_root_denied`) in the background, and a snackbar with `root_mode_root_required` in the foreground.
- Engine failures in Root mode arrive as `BackendException`s through the existing `TunnelErrorEvent.from` path. The root runtime throws `InternalError` (6.2), never `Unauthorized`, because `TunnelErrorEvent.from` maps `Unauthorized` to `VpnPermissionDenied` (`TunnelErrorEvent.kt:18-20`) and the user would be told about a VPN permission.

### 8.5 Greyed out in Root mode (existing pattern: `unavailable_in_mode`, `Disabled` tint, as Proxy mode does)

> Changed by the merge of 2026-12-22 (upstream after 5.14.0, engine 1.17.1). Upstream replaced this pattern with an `inactiveReason` note on the row, and the Lockdown mode with a kill switch setting that works in every mode. Root mode now shows the note, and suspends the kill switch without clearing its setting. CLAUDE.md ("How it works", Guards) has the current behaviour.

- `domain/model/TunnelConfig.kt` (`BackendTunnel.strictSplitTunnel`, lines 72-73): `generalSettings.strictSplitTunnelEnabled && generalSettings.tunnelMode == TunnelMode.VPN`. This covers start, live updates and bounces (6.6). The stored setting stays untouched, so it comes back in VPN mode.
- `DnsSettingsScreen` (`transitPolicyLocked`, line 432): lock to Redirect for `PROXY` and `ROOT` (6.4).
- `TunnelSettingsScreen`: "Metered tunnel" disabled for `PROXY` and `ROOT`; split tunneling stays enabled for `ROOT`.
- `AdvancedScreen`: strict split already applies only to `VPN` (`strictApplies`); make sure Root shows it as unavailable, not as active.
- `AndroidIntegrationsScreen`: the Always-on VPN row disabled with `unavailable_in_mode` in Root.
- `SplitTunnelViewModel`: `needsRestart` and the strict flag treat `ROOT` like `VPN` for restart (the app lists apply at start); strict stays VPN-only.
- Lockdown and Proxy settings are only reachable from their own modes; nothing to change.
- Check every other `TunnelMode.VPN` comparison found by `grep "TunnelMode\."` and decide VPN-only or VPN+ROOT. The list is in the planning step.

### 8.6 Strings (`values/strings.xml` only)
New: `root_mode_desc`, `root_mode_root_required` ("Root access is required for Root mode. Allow WG Tunnel in your root manager."), and the Always-on notice from 8.2. Reuse `root`, `unavailable_in_mode`, `mode_disabled_template`, `error_root_denied`.

## 9. Keeping both forks current

Repos: app fork `zenwav/wgtunnel` (branch `feat/root-mode`, upstream `wgtunnel/android`), engine fork `zenwav/wgtunnel-core` (branch `feat/root-vpn`, upstream `wgtunnel/core`). CI (`build.yml`, run by hand only) checks out the engine fork next to the app and builds with `-Pwgtunnel.coreDir=wgtunnel-core`; its inputs `core_repository`/`core_ref` default to the fork and `feat/root-vpn`. Every build runs the debug unit tests first (AGP has no unit-test tasks for `nightly`/`release`), and unless `publish_release` is unticked a separate job with write access publishes the APKs as a GitHub release tagged `root-<build type>-<run number>` (a pre-release unless the type is `release`).

Merging upstream:
1. Engine first: `git fetch upstream`, then rebase `feat/root-vpn` onto (or merge) the upstream tag that the app's `gradle/libs.versions.toml` `core` version names. The two must move together: the app compiles against the engine source, not the Maven artifact of that version.
2. App: sync `master` from upstream, then rebase `feat/root-mode` onto it.
3. Resolve conflicts in the edited upstream files below, run `./gradlew format formatCheck`, `:app:testFdroidDebugUnitTest -Pwgtunnel.coreDir=../wgtunnel-core` (86 tests at the time of writing) and `:app:compileFdroidDebugKotlin -Pwgtunnel.coreDir=../wgtunnel-core`, then push both branches and run `build.yml` (owner: `nightly` + `fdroid` to test a merge or a risky change first, then `release` + `fdroid` for daily use; `release` has the official app's id, so the official app is not installed; both are signed with the owner's key from the `KEYSTORE`/`SIGNING_*` secrets; never run the release and nightly builds in Root mode at the same time).
4. Re-run the device checks in 10/13 that the merged upstream change could touch.
5. After installing an update, HyperOS resets the app's Autostart permission: turn it back on (App info → Autostart), or crash restarts and start-on-boot stop working.

Edited upstream files (keep each edit small and local; everything else is new files):
- Engine: `RuntimeManager.android.kt` (all changes gated on `rootVpnEnabled`), `UnderlayDnsBridge.kt` (root network handle takes precedence), `backend/native/android/CMakeLists.txt`, `backend-android-jni/build.gradle.kts`. New: `backend/src/{commonMain,androidMain}/kotlin/com/wgtunnel/backend/root/*`, `backend/native/android/roothelper/roothelper.c`. The fork changes no Go code.
- App: `TunnelMode.kt`, `TunnelConfig.kt`, `UiExtensions.kt`, `AppModeBottomSheet.kt`, `SettingsScreen.kt`, `TunnelSettingsScreen.kt`, `DnsSettingsScreen.kt`, `AndroidIntegrationsScreen.kt`, `SplitTunnelViewModel.kt`, `SharedAppViewModel.kt`, `MainActivity.kt` (finish a VPN-mode switch after the permission prompt), `TunnelCoordinator.kt` (a few lines; logic in `RootModeSupport.kt`), `TunnelBackendCoordinator.kt`, `AppBoostrapCoordinator.kt`, `StartupCoordinator.kt`, `TunnelProvider.kt`, `TunnelBackendProvider.kt`, `TunnelErrorEvent.kt`, `TunnelEventDispatcher.kt`, `strings.xml`, `app/build.gradle.kts` (`nightly` falls back to `release` for the engine's modules built from source), `settings.gradle.kts`, root `build.gradle.kts`, `build.yml`, `.gitignore`. `AdvancedScreen.kt` needed no change.

Conventions: Conventional Commits, GPG-signed; a fix to work already on the branch is folded into the commit that introduced the problem (`git commit --fixup` + autosquash rebase), then force-pushed with lease.

## 10. Verification

Before every push (both repos): `./gradlew format` and the compile checks above. App: `./gradlew formatCheck`, and `:app:compileFdroidDebugKotlin` with the engine checkout if the `--dry-run` check in section 7 shows it is practical on Windows. Otherwise do the compile check in CI and fix it before testing. Run the existing unit tests.

On the device (owner's phone over adb, debug build), checklist:
1. Switch to Root mode: root is requested, the mode changes, no VPN permission prompt; switching back to VPN works.
2. Start the include-list tunnel: `ip route get 1.1.1.1 uid <included uid>` shows `wgtun<id>`; a non-included uid uses the normal network; handshake shows Connected; traffic and stats update; the notification shows.
3. OpenVPN connected before *and* after the tunnel starts:
   - record its `Routes`, `bypassable` and `Uids`, and look for `IIF_MATCH` entries in `dumpsys connectivity trafficcontroller` (6.5);
   - `ip -6 route get 2405:200:800::11 uid <included uid> mark 0x20000` shows `wgtun<id>` (DNS capture table);
   - first-time OpenVPN connect while WG Tunnel (the same package) is the prepared VPN app: after it, toggle airplane mode and confirm the handshake comes back (protect re-grant, 6.2);
   - included apps still use `wgtun<id>` (rule 12999) and load pages;
   - their DNS goes through the tunnel (rule 12998), answered by the configured upstream, also for Jio's IPv6 DNS server;
   - Chrome reaches university sites through OpenVPN;
   - WG Tunnel's own UDP goes out the mobile or Wi-Fi network (`ss -uap`, or check the endpoint route with mark `0x20000`).
4. DNS: Default (`dumpsys dnsresolver` shows `10.2.0.1` for our netId; lookups work in an included app); Encrypted with `https://dns.quad9.net/dns-query` (servers show the FakeDNS address; lookups work; no plain DNS on the mobile network); Split; System only; transit policy.
5. Peer resolution via DoH with a hostname endpoint.
6. Recovery: airplane mode on/off, Wi-Fi ↔ mobile; seamless recovery bounce works and keeps the fd.
7. IPv6: an IPv4-only full-tunnel config blocks IPv6 for included apps (unreachable), and a split-route config falls through.
8. Exclude list and "tunnel all" ranges are correct (`ip rule`).
9. `am force-stop` the app while connected:
   - the watchdog survives and cleans up within seconds;
   - included apps fall back to the normal network **for DNS too** (lookups work);
   - no leftover rules, netIds or table 31950 routes.

   Then kill the process another way (`kill`) and confirm sticky restart reconnects cleanly. Then start again with the same tunnel (no `interface add` refusal).
10. Reboot with start-on-boot: the tunnel comes up in Root mode, with the companion foreground service starting from the background (no `ForegroundServiceStartNotAllowedException` in logcat); a session file from before the reboot is discarded by boot id.
11. Multihop and packet TTL in Root mode.
12. Turn off/leave Root mode: no leftover links, rules or netIds (diff `ip rule`, `ip -6 rule`, `ip -o link`, `iptables-save`); the protect grant intentionally stays (6.2).
13. VPN and Proxy modes still work as before, with and without the kill switch (smoke test).
14. Kill switch on in VPN mode, then switch to Root mode: the kill switch row is off and disabled, no VPN permission prompt, OpenVPN can connect. Switch back to VPN mode: the kill switch is on again.

## 11. Risks and open items

- `ndc network route add ... unreachable` nexthop syntax and the fall-through behaviour need confirming on the device (step 9 of 6.2, check 7).
- Executing the extracted helper from `codeCacheDir` as root under KernelSU needs confirming. The spike ran it from `/data/local/tmp`.
- netId collision with ConnectivityService is possible but unlikely: it allocates upward from 100 over uptime, and ours start at 4096 and skip ids in use. A failed `network create` retries.
- Tunnelled apps' existing TCP connections are not reset when the tunnel starts or stops (VpnService mode has Android destroy them). They may stall until the app reconnects. Acceptable for now; a later helper subcommand could use netd's socket destroy.
- A netd restart (rare) wipes our network and rules silently; the UI would still show Connected while apps go direct. Not handled now; a periodic check could be added later.
- WG Tunnel's own app-level DNS lookups (not engine sockets) go through OpenVPN or the normal network while OpenVPN is up, because its uid is outside the DNS capture rule.
- With Android's Private DNS on Automatic or Strict and another VPN overlapping, included apps' lookups leave outside WireGuard (6.5). The DNS settings screen shows the Private DNS warning in Root mode.
- The watchdog relies on moving itself out of the app's cgroup; if a future Android or KernelSU blocks that, a force-stop would again leave stale DNS until the next app start (check 9).
- Kotlin version skew between app and engine in one composite build (section 7). Both are on 2.5.0 since the 5.12.0 merge; check again whenever upstream bumps one of them.
- netd or Android updates could change `ndc` syntax or the DnsResolver transaction numbers. Both are also used by `wg-quick`, so breakage would be visible upstream there too.
- Overlap with OpenVPN (it claims every app): DNS is handled by rule 12998 and the private table 31950 (capture proven on the device). Still to verify end to end: the redirect answer path, and the ingress filter if OpenVPN turns out to be a non-bypassable full tunnel, which would block both replies and WG Tunnel's own WireGuard traffic (6.5, check 3).
- If the app process dies, tunnelled apps fall back to the normal network until WG Tunnel restarts (owner's choice, same as VPN mode). DNS falls back only because the watchdog cleans up (6.7).
- Apps cannot see the tunnel as a VPN (no `TRANSPORT_VPN`), and there is no VPN key icon from WG Tunnel. That is expected.
- CI build time grows: the engine builds 4 ABIs with Go and C.

Smaller items the reviews left open, each judged safe to leave for now (pick them up when touching the area):
- **`RootArgs`:**
  - the search-domain pattern lets a name over 253 characters, or a label starting or ending with `-`, through (netd validates it anyway);
  - `canonicalNetwork("/24")` reads a blank address as loopback (harmless, no injection);
  - rule add and delete selectors are built separately (could share one helper).
- **Native helper:**
  - the watchdog could close inherited fds above 2;
  - the TUN could be opened with `IFF_TUN_EXCL`;
  - also write `/acct/cgroup.procs` for Android 12 devices that keep process groups there;
  - fsync the extracted helper before the rename.
- **TUN handoff:**
  - a tiny fd-reuse race between `shutdownInput` and `closeServer`;
  - the one-time token appears in debug-level root-command logs (redact it);
  - the 5 s budget includes waiting for the `RootShell` lock.
- **`bypass()`** logs every failure instead of once per session.
- **`RuntimeManager`:**
  - `destroyVpnRuntime` creates the `RootVpnRuntime` object for VPN-only users (no side effects; a `peek()` would avoid it);
  - `clearVpnService` installs the root protector even with no root session (harmless);
  - `stopVpnServiceBeforeRoot` fails the start if a VpnService cannot be destroyed, for example a system Always-on one.
- **App:**
  - `runCatching` around the startup `cleanupRootVpn` and around `stopVpnService` in `handleAlwaysOnTrigger` also catches `CancellationException`;
  - `AppModeBottomSheet` shows no selection if ROOT is saved on Android below 12;
  - the `PROXY || ROOT` / `VPN || ROOT` checks repeat in three places (a `TunnelMode` helper would centralise them).
- **Tests missing:**
  - `UnderlayDnsBridge` handle precedence (needs a JNI seam);
  - the `handleAlwaysOnTrigger` ROOT branch;
  - `SplitTunnelViewModel.needsRestart`.

## 12. Decisions

Decided by the owner: root mode via the engine fork (approach 2); keep AmneziaWG, multihop etc. in non-root modes too; no Lockdown in Root mode; Encrypted DNS (DoH, e.g. Quad9) and Split DNS must work in Root mode; automatic reconnection and autostart must work; builds in GitHub Actions; test builds are debug builds installed side by side; if WG Tunnel's process dies, tunnelled apps fall back to the normal network, like VPN mode; the other VPN is OpenVPN Connect, which claims every app but is only used from Chrome for university sites.

My calls (please check):
- Mode name "Root" (existing string) with the admin-shield icon; no separate Root settings screen; Android 12+ only.
- Strict split and per-tunnel metered are greyed out in Root mode; Always-on VPN row greyed out; DNS transit policy locked to Redirect.
- WG Tunnel's own uid is in the tunnel as in VPN mode (always, in practice, since FakeDNS is on), but never in the DNS capture rule.
- Priority rules at 12999 so the tunnel always wins routing over the other VPN for the selected apps, and DNS capture rules at 12998 (app uids only, own uid and VPN apps excluded) through a private table 31950 so their lookups also stay in the tunnel.
- FakeDNS is always on in Root mode when the tunnel has DNS (Default mode uses the config's DNS servers through it), so captured lookups can be redirected.
- The helper is written in C (built by the engine's existing CMake), not Go, to avoid touching the engine's Go build. It also runs a root watchdog that cleans up if the app dies.
- CI builds the engine fork from source through a `wgtunnel.coreDir` Gradle property instead of publishing artifacts. Without the property, builds fall back to Maven, so `formatCheck` works but the app does not compile. Only `build.yml` changes.
- The protect grant is left in place after Root mode ends (so VPN mode keeps working), and re-granted automatically if Android withdraws it.
- Stale rules are deleted by WG Tunnel's private priorities, mark and uid range, not by table name; stale netIds only after checking the boot id and that the netId still maps to our interface.
- Root commands run on their own libsu root shell, built only from validated, quoted values.

## 13. Device results (2026-12-06)

Owner's phone: Xiaomi, Android 16 (SDK 36), KernelSU-Next (LKM), SELinux enforcing, IPv6-only mobile data with 464XLAT, plus an unvalidated Wi-Fi hotspot. Build: `nightly` + `fdroid` from CI, side by side with the official app. Tunnel: one Proton server (DNS `10.2.0.1`, AllowedIPs `0.0.0.0/0, ::/0`), global include list of 14 apps, seamless recovery on, restore-on-boot on. Other VPN: OpenVPN Connect 3.7.3, university profile (non-bypassable, split routes for private ranges, `::/0 unreachable`, pushes its own DNS servers, covers uids 0-99999).

All results below are PASS unless noted.

1. **Mode switch.** Root requested through its own `su` shell; no VPN permission prompt; Root → VPN tears the session down completely (needed the `MainActivity` fix, see Findings).
2. **Start, include list.** `wgtunN` up; 24 routing ranges (apps, their SDK-sandbox uids, own uid per 6.3) and 22 DNS-capture ranges (own uid excluded). Included uids route through `wgtunN` (v4+v6), other uids and root through the mobile network. Resolver for our netId = FakeDNS `198.18.0.2`, `2001:db8::53`, params 1800/25/8/8/5000/2 (helper `dns` binder path works). An included browser exits at the Proton server; Chrome exits via the carrier. The WireGuard socket carries mark `0x20000` and leaves via the mobile network. Every `ndc` step answered `200 …` on Android 16.
3. **With OpenVPN up.**
   - Included apps keep routing through `wgtunN`.
   - DNS: netd picks OpenVPN's resolver config for the included uids, but rule 12998 captures the queries (route with resolver mark `0x3006c` → table 31950 → `wgtunN`). Counters: `wgtunN` +6 packets for 3 lookups, OpenVPN's `tun0` +0.
   - Chrome (not included) resolves intranet names through OpenVPN's DNS and loads two intranet sites over `tun0`.
   - Android installs `IIF_MATCH` for app uids, but with allowed interface 0 (the wildcard), because the profile has no default route. So the ingress-filter risk in 6.5/11 does not bite this profile. A full-tunnel non-bypassable VPN would still be a risk.
   - OpenVPN connecting after the root session started → `networkSetProtectDeny(ourUid)`, as predicted.
   - A new root session re-grants protect at start.
   - Mid-session (simulated deny, then a bounce that creates a new socket) → "protect() was refused; granting it again" → Healthy.
4. **DNS modes.**
   - Default (config DNS through FakeDNS) works.
   - Encrypted (Quad9 DoH): the DoH connection runs inside the tunnel; `on.quad9.net` says "Yes, you ARE using quad9" once the browser's own secure DNS is off. With a browser's built-in secure DNS on (Cromite's default), the browser bypasses system DNS entirely, inside the tunnel. That is browser behaviour, not a leak.
   - Split DNS: suffix → system DNS, rest → DoH.
   - System only: works. The transit-policy row is locked to Redirect.
5. **Peer DoH.** The bootstrap DoH path (protected sockets) resolved the DoH host in Root mode. Not tested: a peer with a hostname endpoint (the owner's config uses an IP).
6. **Recovery.** Airplane on/off, Wi-Fi off/on and a 13-minute outdoor walk all keep the session. A 45–55 s endpoint block → seamless-recovery bounce, same root session and TUN. Not tested: a real Wi-Fi↔mobile handover (the hotspot Wi-Fi has no internet).
7. **IPv6.**
   - With `::/0` in AllowedIPs: included apps' IPv6 is routed into the tunnel (no leak). Proton gives no v6 address, so it gets no reply, as in VPN mode.
   - IPv4-only copy of the config: the v6 table gets `unreachable default`, which netd on Android 16 accepts. Included apps' IPv6 fails fast with "No route to host".
8. **Tunnel all apps** (global list off).
   - Routing covers `0-99999`.
   - DNS capture covers app uids only, minus our uid and every VpnService app (OpenVPN, the official WG Tunnel and two others).
   - System and root traffic go through the tunnel, and the mobile network stays VALIDATED.
   - Exclude-list mode was not run on the device; unit tests cover it.
9. **Crash safety.**
   - `am force-stop`: the watchdog (ppid 1, cgroup v2 `/`) cleans everything within 1 s. Included apps then resolve and connect over the normal network.
   - `kill -9` → sticky restart (`VpnCompanionService` START_STICKY) → stale cleanup → new session within 5 s, also with OpenVPN already up.
   - HyperOS blocks the restart and the boot start unless the app has **Autostart** (MIUI op 10008) and a battery-optimisation exemption. Set both, as for the official app.
10. **Reboot with restore-on-boot.** The session file from the earlier boot is discarded by boot id; Healthy about 16 s after boot; no foreground-service start error.
11. **Packet TTL 65.** Applied, tunnel healthy. Not tested: multihop (needs a second server).
12. **Leaving Root mode.** No `wgtun*`, 12998/12999 or 31950 entries remain. `ip rule` and `ip -6 rule` match the pre-test snapshot after normalising the carrier and Wi-Fi renumbering caused by the tests. The protect grant stays, by design.
13. **Other modes.**
    - VPN mode and Proxy mode (SOCKS5) work.
    - Lockdown works for TCP/UDP. ICMP gets no reply in Lockdown; that is upstream behaviour, because every fork change is gated on `rootVpnEnabled` and no Go code changed.

Findings, fixed in the branch:

- **Already-gone network.** When the restarted app and the dead session's cleanup script race, `ndc network destroy` answers `400 0 destroyNetwork() failed (Machine is not on the network)`. That now counts as destroyed (`RootCommands.isAlreadyDestroyed`).
- **VPN-mode switch** (upstream behaviour). Picking VPN mode without VPN permission showed the prompt and then did nothing. `MainActivity` now finishes the switch when the app was not already in VPN mode.

Follow-up on the fixed build (`nightly` from `70a3340a`, installed as an update):
- Package upgrade restore: "Restoring runtime state on package upgrade" → stale cleanup → Healthy about 4 s after install. netd logged the destroy race again (`networkDestroy(...)` then `... -> ServiceSpecificException(64, "Machine is not on the network")`), and the app logged no warning, so the already-gone fix works.
- dnscheck.tools with the app's DNS on Encrypted (Quad9 DoH):
  - In an included browser, the IP is the Proton server and every resolver is Quad9 (Singapore nodes); DNSSEC validation passes.
  - In Chrome (not included), the IP is the carrier's and the resolvers are the university's upstream.
- HyperOS resets the app's Autostart permission when the APK is updated (the battery exemption survives). Re-enable it after every update.
- The VPN-mode prompt fix is hard to trigger: Android remembers VPN consent per app (appop `ACTIVATE_VPN`), and `VpnService.prepare` silently makes a pre-consented app the VPN owner, disconnecting the other VPN without a dialog. The prompt, and so the fix, only matter for an app that has never been given consent.

Leak and cleanup checks on the release build (Root mode, 2026-12-07):
- **No IP leak from LibreTube or YTDLnis.**
  - **LibreTube.** During playback every socket had the tunnel address as its source, including the video stream, the other APIs and DNS (to FakeDNS).
  - **YTDLnis plugins.** They run as YTDLnis's own uid, so they use its routing. Each was run as that uid:
    - python (yt-dlp) reported the Proton exit IP, and its downloads used tunnel sockets only;
    - deno reported the Proton exit IP and solved YouTube's JS challenges;
    - aria2c reported the Proton exit IP;
    - ffmpeg, used as the downloader, fetched the video over a tunnel socket.
  - **Per-app accounting** (`dumpsys netstats`): these apps' uids gained 0 bytes on mobile and Wi-Fi, while WG Tunnel's uid gained about 27 MB on mobile (the encrypted traffic).
  - **Download Manager.** None of the included apps uses it, so the Root-mode Download Manager limitation does not affect this setup.
- **aria2c (YTDLnis plugin) fails HTTPS with or without the tunnel:** `SSL certificate OpenSSL verify result: unable to get local issuer certificate`. Its OpenSSL build has no CA store on Android. Passing `--ca-certificate=<YTDLnis's python cert.pem>` fixes it, and that run still showed the Proton IP. This is a YTDLnis setting, not a WG Tunnel issue.
- **Uninstall during a Root session.**
  - **The bug.** An earlier build left its rules and netd network behind until the next Root start or a reboot. The uninstaller kills the app asynchronously and deletes its files right after, so the watchdog lost the files it depended on.
  - **The fixed nightly (`3641d262`), with a throwaway tunnel:**
    - force-stop: the session's script cleaned everything within 1 s;
    - uninstall mid-session: every rule (both families and priorities), netd's rules and table 31950 were gone within 1 s, and netd logged `networkDestroy` for the session's network at the moment of the uninstall.
  - The release build was stopped for the test and restored afterwards.

### Android 17 and the 5.14 merge (2026-12-22)

Same phone after an upgrade to Android 17 (SDK 37) with HyperOS 4, kernel 6.6.118 unchanged, freshly reset. Build `root-nightly-13` (app `0c4d3c49`, engine `e036e5e7`), another VPN app with a split profile beside it.

- **Source comparison, `android-16.0.0_r1` to `android-17.0.0_r1`.**
  - Unchanged: the DnsResolver call numbers and `ResolverParamsParcel` fields the helper uses, the fwmark bits, the rule priorities around 12998 and 12999, and every `ndc` command Root mode runs.
  - Removed: legacy routes (`ndc network route legacy`), which Root mode never used.
  - Changed: netd no longer destroys the sockets of a removed address; ConnectivityService does.
    - This is Google's design, not HyperOS: netd commit `15a491b5253b` and Connectivity commit `fe1f5cbf3275`, behind `connectivity_service_destroy_socket`, which AOSP's own release config enables. It first ships in `android-16.0.0_r3`.
    - For an address of a network it did not create, it only closes sockets marked with a netId below `MIN_NET_ID` (100). netd marks an app's sockets on a secure VPN network with the default network's netId (`getNetworkForConnectLocked`), 101 on the phone, so they never match.
    - Seen on the phone, in Google's `com.google.android.tethering` module: `Destroyed 0 sockets`, then `Destroyed live tcp sockets for local address /10.2.0.2, netIdRanges[[0, 99]]`, with 5 connections left open. (`setprop log.tag.InetDiagMessage DEBUG` shows these lines.)
- **Restore.** A backup from an earlier build restored into the new one and migrated to schema 50 with the tunnels, Root mode and app list intact.
- **Passed:**
  - start, routing, DNS capture and FakeDNS (Default and DoH), alone and with the other VPN connected; an included app's lookups sent nothing to the other VPN;
  - the protect re-grant when the other VPN connects;
  - stop, `kill -9` (clean after 2 s, reconnected after 3 s) and force-stop (clean after 2 s);
  - mobile data off for 8 s: one seamless-recovery bounce, rules in place throughout;
  - start on boot: up 14 s after the first unlock, the earlier boot's session discarded;
  - VPN mode with and without the kill switch, and the permission prompt finishing a switch to VPN mode.
- **Kill switch.** Turned on in VPN mode and then switched to Root: the VPN slot was released without a prompt, the setting stayed saved, an app restart did not bring it back, and the other VPN could connect. Back in VPN mode it was on again.
- **Found: connections outlived the tunnel.** After a stop, an included app kept 6 connections on the tunnel's address and was still stuck on them more than 30 s later. `ss -K src <address>` closed only those, so teardown and the cleanup script now do that.
- **Found, not fixed:** connections an included app already has when the tunnel starts stall the same way (CLAUDE.md, deferred improvements).
- The phone's rules, links and iptables matched the baseline afterwards.

**The fix, on `root-release-14`** (app `8e1c0709`, engine `aaf9d2cf`), same day and phone:

- **Connections on the tunnel's address after it ended:** all closed.
  - stop: 10 open, none when the interface was gone (0.8 s); 6 open, 3 of them IPv6, the same;
  - `kill -9` and force-stop: 4 still open when the interface went, none within 0.9 s of the kill. That is the cleanup script's part;
  - the same for a stop and a `kill -9` with the other VPN connected.
- **Other connections were left alone:** 29 of 29 kept over three stops beside the other VPN. When counting them, use fresh connections: servers hang up on silent ones after about 10 s, and Android closes a browser's about 3 s after it goes to the background.
- **Switching directly between two tunnels with the same address,** both ways: the old connections were closed, the app reconnected, and the exit country changed.
- **Beside the other VPN:** exits, DNS capture and the split route were as on the nightly.
- **Not ours:** some free servers sometimes ignored a handshake, or accepted it and then stopped answering. The requests left on the mobile interface and no reply came back; 6 of 6 later starts of the same tunnel, three of them ended by a force-stop, got one.

Owner setup notes: grant the app Autostart and a battery-optimisation exemption in HyperOS; turn off a browser's built-in secure DNS if the app's DNS setting should apply to it.
