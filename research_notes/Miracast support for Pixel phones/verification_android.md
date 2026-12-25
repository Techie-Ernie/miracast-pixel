# Verification of the Android claims (history, AOSP framework, app, root)

Checked 2026-12-25. Every source below was fetched again for this check; the quotes in the original notes were not reused. Nothing was run on a phone.

**Result:** 60 claims. 48 confirmed, 8 partly wrong, 4 could not be verified, 0 refuted. Several confirmed claims still need a limit before they are used in code; those are in section 1 too.

**What "confirmed" means here:** the source code, document or first-hand report says what the claim says. Rows marked *(report)* rest on other people's device tests, which I read but did not reproduce. "Code reading" means the conclusion follows from the source but was not observed.

**IDs:** H = `history_and_existing_solutions`, A = `aosp_framework_code`, B = `android_app_implementation`, R = `root_system_integration`, numbered in the order the claims were given.

**Versions:** "17 QPR2" = tag `android-17.0.0_r2` or branch `android17-qpr2-release`. "17" = tag `android-17.0.0_r1`. "16 QPR2" = `android-16.0.0_r4`. The difference between 17 and 17 QPR2 matters a lot below.

**URL prefixes**
- FB = `https://android.googlesource.com/platform/frameworks/base/+/refs/tags/`
- FA = `https://android.googlesource.com/platform/frameworks/av/+/refs/tags/`
- WI = `https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/`
- CN = `https://android.googlesource.com/platform/packages/modules/Connectivity/+/`
- SE = `https://android.googlesource.com/platform/system/sepolicy/+/refs/tags/`
- REL = `https://android.googlesource.com/platform/build/release/+/refs/tags/android-17.0.0_r2/aconfig/`

File names used often: `WifiDisplayController.java`, `WifiDisplayAdapter.java` and `DisplayManagerService.java` are in FB `services/core/java/com/android/server/display/`. `WifiP2pServiceImpl.java` is in WI `service/java/com/android/server/wifi/p2p/`. `WifiP2pManager.java` is in WI `framework/java/android/net/wifi/p2p/`.

## 1. Corrections first

### Partly wrong

| # | Claim (short) | Correction | Evidence |
|---|---|---|---|
| B13 | Local network blocking does not apply to Wi-Fi Direct interfaces that have no registered Network; `p2p_gc_network_agent` may change this when the phone is group client | True only for an interface with no Network, and on 17 QPR2 a P2P group normally **has** one in both roles. **Group owner:** Tethering registers a local-network agent. **Group client:** the Wi-Fi service registers one, and its flag is on in the 17 QPR2 release config. Assume an app targeting 37 without `ACCESS_LOCAL_NETWORK` is blocked on P2P. Target 36, or request the permission. Shell, system and root are fine. | `IpServer.shouldEnableTetheringAndP2pGoLocalAgent()` returns true on V+ (CN `refs/tags/android-17.0.0_r2`, lines 273–287; the comment says apps targeting 37 "will see these networks"). `WifiP2pServiceImpl.registerNetworkAgent` adds `NET_CAPABILITY_LOCAL_NETWORK`. REL cp4a: `p2p_gc_network_agent` ENABLED, READ_ONLY. `ConnectivityService.updateLocalNetworkAddresses` (lines 11220–11232) skips only automotive and "app-specific" networks; a caller with `NETWORK_FACTORY` or `MAINLINE_NETWORK_STACK` is never app-specific (lines 10529–10537). Shipped Pixel modules: UNCONFIRMED |
| H12 | On Android 17 a Shizuku service must present `com.android.shell` before `WifiP2pManager.initialize()`, or `checkPackage` rejects it | The boundary is **17 QPR2**, not 17. The check compares `Context.getOpPackageName()` with the calling uid. For uid 0, use the package name `root`. Always set the identity; it does no harm on older versions. | `validateCallerPackage` does not occur in `WifiP2pServiceImpl.java` at 13 to 17.0.0_r1; at 17.0.0_r2 it is at lines 1142–1152. The flag is absent from `wifi_flags.aconfig` at 17.0.0_r1. REL cp4a: `validate_caller_package` ENABLED, READ_ONLY. [Mirra PR #1](https://github.com/BlueCartoonCat/mirra/pull/1) |
| B5 | Android 17 code can validate the caller's package in `getMessenger`; the check is behind a flag | Same boundary: 17 QPR2 only, and the flag is **enabled** there. Even with the flag off, 17 QPR2 rejects a wrong name that belongs to a system app. | Same as H12 |
| A9 | On 14+ the helper's Context must also override `createDeviceContext()` | Not needed for `initialize()` or `setWfdInfo()`. It is needed for `discoverPeers`, `connect`, `requestGroupInfo` and similar calls made **from the shell process**, because those check the package inside the `AttributionSource`. Mirra's reported-working wrapper has no such override and runs discover/connect in the app. | `WifiP2pManager.java` 17.0.0_r2 lines 2355 and 2366; `WifiPermissionsUtil.enforceNearbyDevicesPermission` calls `checkCallingUid()` and `checkPackage()` before the `NETWORK_SETTINGS` shortcut; [scrcpy FakeContext](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/FakeContext.java) has no override; Mirra `WfdShellService` at 34792bc |
| A10 | 17 QPR2 creates the P2P channel only while a scan is requested; 14 to 17.0.0_r1 share one controller file | The first half is right. The second is not exact: 14.0.0_r75, 15.0.0_r36, 16.0.0_r4 and 17.0.0_r1 are byte-identical, but **14.0.0_r1 differs slightly**. Also, connecting after the scan has stopped is probably not ignored: the channel is null and `WifiP2pManager` throws `IllegalArgumentException("Channel needs to be initialized")` on the display thread (code reading). | `WifiDisplayController.java` 17.0.0_r2 lines 204–243, 312–342, 843; `checkChannel` in `WifiP2pManager.java` line 2270 |
| B4 | `ShizukuBinderWrapper` is not enough for `setWfdInfo`; it must run in a UserService with uid 2000 | The first half is right: the call ends as a `Messenger` message, which the wrapper does not proxy. The second is too narrow: any process with uid 2000 or uid 0 works, including a plain `app_process` or root-started Shizuku. | `WifiP2pManager.setWFDInfo` line 3353: a binder permission check, then `sendMessage(SET_WFD_INFO, …)`; [ShizukuBinderWrapper.java](https://github.com/RikkaApps/Shizuku-API/blob/master/api/src/main/java/rikka/shizuku/ShizukuBinderWrapper.java) only forwards `transact()` |
| R1 | The only missing piece on stock 14–17 QPR2 is the mediaserver sender | The stub is real, but it is not the only gap. The adapter is also off by default (`config_enableWifiDisplay` false, property unset, `wifi_display_on` 0), and the 17 QPR2 controller has start-up and re-scan problems (section 4, items 1–3). | FA `android-17.0.0_r2/media/libmediaplayerservice/MediaPlayerService.cpp` lines 532–539; `DisplayManagerService.java`; `WifiDisplayController.java` |
| H13 | Google opted in Nexus 4, 5 and 7 (2013), but not Nexus 6, 9, 5X, 6P, Pixel 1 or Pixel 2 | The resource overlay facts are right, but the Pixel 1 part is not clean and the list is incomplete. The **Pixel 1 tree does contain `persist.debug.wfd.enable=1`** in `system.prop`, from 7.1.0 to 10. The public makefiles do not appear to pick that file up, so the effect on retail Pixel 1 builds is UNCONFIRMED. **Nexus 10** (`manta`) was also opted in. Do not state flatly that no Pixel was ever opted in. | [marlin system.prop, android-7.1.0_r1](https://android.googlesource.com/device/google/marlin/+/refs/tags/android-7.1.0_r1/system.prop) lines 130–133. The build reads `$(TARGET_DEVICE_DIR)/system.prop` = `marlin/marlin/`, where no such file exists, and no public file sets `TARGET_SYSTEM_PROP`; `BoardConfigVendor.mk` is not public. Overlays read: mako 5.1.1_r1 line 233, hammerhead 6.0.1_r1 line 218, flo 6.0.1_r1 line 202, manta 5.1.1_r1 line 192 = true |

### Could not verify

| # | Claim (short) | What is and is not known | Evidence |
|---|---|---|---|
| H6, A5 | Forcing the gate open and connecting to a sink crashes `system_server` (soft reboot) | The code path supports it: the exception is thrown on the display handler thread, nothing catches it, and the default handler kills the process. No crash log from a stock phone was found. On 17 QPR2 the connection may fail earlier for other reasons (section 4). Treat it as likely and guard against it. | `RemoteDisplay.startListening`; `WifiDisplayController.java` line 887; `DisplayManagerService.java` line 737; `RuntimeInit.KillApplicationHandler` ends with `Process.killProcess(Process.myPid())` (FB `android-17.0.0_r2/core/java/com/android/internal/os/RuntimeInit.java`) |
| A8 | A uid 2000 helper should be accepted for `setWfdInfo`, `discoverPeers`, `connect` and `requestGroupInfo` on 14 to 17 QPR2 | `setWfdInfo` from shell is supported by code and by one device report. For the other three, the code accepts shell only if the `AttributionSource` package is `com.android.shell` (see A9). Nobody was found doing those three from shell. | Shell manifest holds `NETWORK_SETTINGS` and `NEARBY_WIFI_DEVICES` at 14.0.0_r1 and 17.0.0_r2; `WifiPermissionsUtil.java`; Mirra PR #1 |
| R14 | Miracast streaming over Wi-Fi Direct works on current Pixel hardware | Self-reported only, by one project, and named for one phone and one sink: Pixel 11 Pro XL and Samsung UN65TU7000FXZA. Nothing was found for Pixel 6 to 10 by name. | [Mirra PR #2](https://github.com/BlueCartoonCat/mirra/pull/2); README line 82: "Compatibility has only been tested on Pixel devices running the latest Pixel update" |

### Confirmed, but with a limit that affects code

| # | Claim (short) | Limit or addition | Evidence |
|---|---|---|---|
| H5, A4 | `listen` throws `IllegalStateException`; the controller does not catch it | Confirmed. The only catches in the 17 QPR2 controller are around closing the channel and `NetworkInterface.getByName`. | `WifiDisplayController.java` lines 250, 1196 |
| H7, A7, B2 | Shell requests `CONFIGURE_WIFI_DISPLAY` from Android 14, not 13 | Confirmed. A **root**-started helper (uid 0) is not limited to API 34. | `packages/Shell/AndroidManifest.xml`: line 589 at 14.0.0_r1, 675 at 17.0.0_r2; absent at 9, 10, 12, 12.1 and 13.0.0_r84 |
| H8, B1 | A normal app cannot get `CONFIGURE_WIFI_DISPLAY` | Confirmed for AOSP. Pixel builds may fill the signer array; UNCONFIRMED. Check with `dumpsys package permission`. | FB `android-17.0.0_r2/core/res/AndroidManifest.xml` lines 7612–7614; `arrays.xml` lines 185–186 (empty) |
| H10, B7 | WFD info is dropped when P2P goes away or no client remains | Confirmed. *Any* other P2P client also keeps it alive. When the last client closes, the service also stops discovery, removes the group and disables P2P. | `WifiP2pServiceImpl.clearP2pInternalDataIfNecessary`, lines 2140–2150 at 17.0.0_r2 |
| A6, B3 | `SET_WFD_INFO` is authorised only by the sender's uid | Confirmed. But on 17 QPR2 you need a channel first, and that needs the package check (H12). Also, `onSuccess` is **not** proof that the IE is on air: with P2P inactive the service only caches the value and still reports success. | `getWfdPermission`; handlers at lines 2491, 3004, 3431 |
| H11, B6 | Mirra works on a Pixel 11 Pro XL, Android 17, `CP4A.261205.008.B2` *(report)* | Confirmed as a report, released in v2.5.0 on 24 December 2026. One contributor, one phone, one TV, LPCM audio. That build is 17 QPR2. | PR #1, PR #2, [releases](https://github.com/BlueCartoonCat/mirra/releases) |
| H14 | LineageOS carries the sender in 18.1 through 24.0; no opt-in in the Pixel common trees | Confirmed. It is also in 16.0 and 24.2, and absent in 17.1. **It is about to move:** open changes dated 22 December 2026 remove it from `frameworks/av` on 24.2 and put it in `hardware/lineage/wfd`. Another open change would inherit it for all mobile devices. No opt-in on 23.2, 24.0 or 24.2 for the five common trees; per-device trees were not checked. | HTTP 200/404 on `WifiDisplaySource.cpp` per branch; [Gerrit topic CP4A-wfd](https://review.lineageos.org/q/topic:CP4A-wfd), changes 523606 and 523598 |
| H15 | The property alone did not work on a rooted Pixel 9 Pro *(report)* | Confirmed as a report. It has no log and no Android version, so it does not show why it failed. | [enable_miracast #1](https://github.com/linusemr618/enable_miracast/issues/1) |
| A12 | `onDisplayConnected` takes `sp<MediaSurfaceType>` in 17; code 4 added | Confirmed. The flag `wb_media_migration` is on in the 17 QPR2 config, so 17 QPR2 proxies send code 4. This matters only if you replace the native binder side. | `IRemoteDisplayClient.cpp` at 16.0.0_r4 and 17.0.0_r1/r2; REL cp4a |
| A15 | wpa_supplicant is built with `CONFIG_WIFI_DISPLAY`; public Pixel trees use it | Confirmed for gs101, gs201, zuma and zumapro (Pixel 6 to 9) at `android15-qpr2-release`. Pixel 10 and 11 have no public tree that was checked. | `external/wpa_supplicant_8/wpa_supplicant/Android.bp` lines 186, 589, 862, 1008 and `android.config` line 479 at 17.0.0_r2; `device.mk` `PRODUCT_PACKAGES += wpa_supplicant` |
| B8 | A projection token is single use and expires after 5 minutes | Confirmed. The 5 minutes run from consent to `createVirtualDisplay()`. It is not a limit on session length. | `MediaProjectionManagerService.java`, `android17-qpr2-release`, line 1273 |
| B11 | Playback capture never mutes the phone; a loop-back policy from shell does | Confirmed. Capture is taken before volume, so turning the phone down does not change the stream. | `AudioPlaybackCaptureConfiguration.java`; `AudioMix.java` lines 146–148: "Effects and volume are not applied" |
| B14 | `KEY_PREPEND_HEADER_TO_SYNC_FRAMES` can make `configure()` fail | Confirmed, only when the value is non-zero. | `CCodec.cpp` lines 1920–1928, `android17-qpr2-release` |
| B15 | AGP 9.5.3, Gradle 9.6.0+, JDK 17, Kotlin 2.5.0; compileSdk 37.2 needs AGP 9.4.0+ | Confirmed today. AGP 9.6.0-rc01 and Kotlin 2.5.20-Beta1 exist but are previews. | [about-agp](https://developer.android.com/build/releases/about-agp), Google and Maven Central metadata; scrcpy v5.2 uses the same versions |
| R3 | The controller passes `<own P2P IPv4>:7236` and expects `onDisplayConnected` within 30 s | Confirmed. The limit is 120 s in certification mode, and sinks named `DIRECT-…Broadcom` get port 8554. Parse the port, do not hard-code it. | `WifiDisplayController.java` 17.0.0_r2, `getPortNumber` and line 881 |
| R5 | `persist.debug.wfd.enable=1` alone registers the adapter | Confirmed, outside safe mode. `wifi_display_on=1` is still needed for it to do anything. | `DisplayManagerService.registerWifiDisplayAdapterLocked` |
| R6 | SELinux lets `system_server` use port 7236 and Codec2 | Confirmed in AOSP policy. `system_server` may **not** map executable files from `/data`. | SE `android-17.0.0_r2/private/system_server.te`: `net_domain`, `hal_client_domain(system_server, hal_codec2)`, and `neverallow system_server data_file_type:file no_x_file_perms` (line 1596) |
| R7 | An in-`system_server` source with the same callbacks exists as open source | Confirmed. It loads as `WfdCommon.jar` through a helper that AOSP's controller does not contain, so stock Android will not load it by itself. It has SPDX Apache-2.0 headers but no LICENSE file. | [ExtendedRemoteDisplay.kt at 41ff1906](https://github.com/luk1337/android_hardware_lineage_wfd/blob/41ff1906a0f43dcc228d791fd0b070062b6a4c72/src/com/qualcomm/wfd/ExtendedRemoteDisplay.kt) |
| R8 | Zygisk can replace registered JNI methods | Confirmed. If a name or signature does not match, `fnPtr` is set to null. Check for null and do not enable the adapter. | [api.hpp, Magisk v31.1](https://github.com/topjohnwu/Magisk/blob/v31.1/native/src/core/zygisk/api.hpp) lines 262–268; `AndroidRuntime.cpp` line 1693 registers the class in zygote |
| R10 | On 17 QPR2 a second scan may run without the WFD IE | Confirmed by code reading, not tested. It happens only if no other P2P client is open. The workaround in the root note does not work (section 3, item 7). | `WifiDisplayController.java` lines 238, 328–342, 474–477; `WifiP2pServiceImpl.java` lines 2140–2150 |
| R11 | Apps targeting 37+ need `ACCESS_LOCAL_NETWORK` for RTSP/RTP; system and root are exempt | Confirmed, and it does cover P2P (see B13). | `netd.c` line 560: `if (is_system_or_root(uid)) return false; // allow` |
| R12 | Vector: API 101+ modern, `de.robv` legacy, API 100 rejected | Confirmed. An API-100 module that also has `assets/xposed_init` loads as legacy. | [FileSystem.kt at 7afa2b8](https://github.com/JingMatrix/Vector) lines 344–350 |

## 2. Confirmed without correction

| # | Claim (short) | Evidence |
|---|---|---|
| H1 | Sender removed by commit d0a98fa0, 2017-09-14, 29 files deleted | Commit data: author Thu Sep 14 17:43:10 2017 -0700; 29 deletes, 7 modifies. [Commit](https://android.googlesource.com/platform/frameworks/av/+/d0a98fa05f0f6719b93d000c4638230af06e0b99) |
| H2 | Last in 8.1, absent from 9.0.0_r1 and still in 17.0.0_r2 | `WifiDisplaySource.cpp`: 200 at 8.1.0_r1 and 8.1.0_r81; 404 at 9, 10, 12, 14, 16.0.0_r4, 17.0.0_r1, 17.0.0_r2 |
| H3, A1 | `listenForRemoteDisplay` is a stub that returns NULL, 14 to 17 QPR2 | Function body identical in 13.0.0_r84, 14.0.0_r1, 14.0.0_r75, 15.0.0_r36, 16.0.0_r4, 17.0.0_r1, 17.0.0_r2 |
| H4, A2 | The adapter gate: config or property, and not safe mode | `DisplayManagerService.java`, same condition in all seven tags |
| H9, A13 | `setWfdInfo` public from API 34, `setMiracastMode` still SystemApi, both need the permission | SystemApi at 11.0.0_r1, 12.0.0_r1, 13.0.0_r84; `current.txt` at 14.0.0_r1 (1366) and 17.0.0_r2 (1554); `system-current.txt` 17.0.0_r2 (1885). Permission is `signature` at 13.0.0_r84 and `signature\|knownSigner` at 14.0.0_r1 |
| A3 | adb shell cannot set the property on user builds | SE `android-17.0.0_r2/private/shell.te` line 253: ``userdebug_or_eng(`set_prop(shell, persist_debug_prop)')`` |
| A11 | `RemoteDisplay` Java API, Listener and JNI signatures unchanged, 13 to 17 QPR2 | `RemoteDisplay.java` and `gMethods` compared across tags; only a `@hide` annotation style changed |
| A14 | `cmd wifip2p` is root-only; has `set-miracast-mode`, nothing for WFD info | `WifiP2pShellCommand.java` at 14.0.0_r75 and 17.0.0_r2 |
| B9 | `PROJECT_MEDIA` allowed exempts from stop-on-lock | `MediaProjectionStopController.isExempt`, `android17-qpr2-release` |
| B10 | A VirtualDisplay can feed a MediaCodec surface; the frame rate varies | [scrcpy v5.2 SurfaceEncoder](https://github.com/Genymobile/scrcpy/blob/v5.2/server/src/main/java/com/genymobile/scrcpy/video/SurfaceEncoder.java) lines 132–137, 320–321 |
| B12 | Target ≤ 36 gets `ACCESS_LOCAL_NETWORK` through `INTERNET`; target 37+ must ask | `data/etc/platform.xml` lines 367–371, `android17-qpr2-release`; [guide](https://developer.android.com/privacy-and-security/local-network-permission) |
| R2 | Four private natives; `listen` throws on 0; `dispose` does nothing when `mPtr` is 0 | `RemoteDisplay.java` and `android_media_RemoteDisplay.cpp` at 17.0.0_r2 |
| R4 | Any valid Surface works; adapter creates the display and releases the Surface | `WifiDisplayAdapter.java` 17.0.0_r2 lines 395–422, 649–667: no check on the Surface's origin (code reading) |
| R9 | A priv-app allowlist cannot grant the permission | No `privileged` in the protection level, 17.0.0_r2 line 7613 |
| R13 | KernelSU needs a metamodule for `system/`; props, scripts and sepolicy still work | KernelSU `website/docs/guide/metamodule.md` line 47 and `module.md` line 12 |
| R15 | An unlocked phone does not meet `MEETS_DEVICE_INTEGRITY` on Android 13+ | [Play Integrity verdicts](https://developer.android.com/google/play/integrity/verdicts) |

## 3. Contradictions between the notes

1. **Does the local network permission cover Wi-Fi Direct?** `android_app_implementation.md` §3 infers no for a group owner. `root_system_integration.md` §2 says target-37 apps need it for RTSP and RTP. The code supports the root note (B13).
2. **When did the package check start?** `history` says Android 17. `android_app_implementation.md` says "Android 17 code", absent in 16. `aosp_framework_code.md` says new in 17 QPR2. **17 QPR2 is right.**
3. **Is a `createDeviceContext()` override needed?** `aosp_framework_code.md` says yes. The pattern in `android_app_implementation.md`, taken from Mirra, leaves it out. Both work for their own case: it is needed only for discover, connect and group info from the shell process.
4. **How good is the Mirra evidence?** `root_system_integration.md` says no models or receivers are listed. `history` and `android_app_implementation.md` cite a Pixel 11 Pro XL and a Samsung TV. The second is right.
5. **Where does LineageOS keep the sender?** The history claim says 18.1 to 24.0 in `frameworks/av`; its own table also lists 16.0. The root note says it is moving to a separate project. Both are true today: the move is under review, not merged.
6. **When did 17 QPR2 reach Pixels?** `android_app_implementation.md` says November 2026, from a search summary. The other notes point to December 2026 (tag dated 2026-12-01, build `CP4A.261205`). Use December.
7. **The re-scan workaround.** `root_system_integration.md` suggests toggling `wifi_display_on` 0→1 *before* each scan. `aosp_framework_code.md` says the channel exists only while a scan is requested. By the code, toggling before the scan makes it worse: the manager is set to null and the enable step gives up. Toggle **while** the scan is active, or hook the controller.
8. **"The only missing piece is the sender."** The root note says this and also lists 17 QPR2 lifecycle problems and default-off settings. The longer list is right.
9. **Does consent set the `PROJECT_MEDIA` appop?** One table in `android_app_implementation.md` says normal consent sets it. The code sets it only for a permanent grant (`if (isPermanentGrant)`, `MediaProjectionManagerService.createProjectionInternal`). Normal consent therefore does not exempt an app from stop-on-lock.

## 4. Missing points that would break an implementation

Items 1–3 are code readings of `WifiDisplayController.java` at 17.0.0_r2. Test them first on a real 17 QPR2 phone.

1. **Cold start looks dead on 17 QPR2.** `mWifiP2pManager` is assigned only inside `retrieveWifiP2pManagerAndChannel()`, after the "no scan requested" early return (line 212). At boot with `wifi_display_on=1`, `updateWfdEnableState()` finds it null (line 373), logs "Failed to enable WFD, Invalid mWifiP2pManager" and returns without setting `mWfdInfoSetOnChannelReady`. A later scan then does nothing (lines 476–477). So the root note's `service.sh`, which sets the value after boot, would not be enough. **Fix:** make `updateWfdEnableState()` run while a scan is requested, either by toggling `wifi_display_on` or Wi-Fi with the Cast screen open, or by hooking `requestStartScan()` to call it when `mWfdEnabled` is false.
2. **Re-scan without the WFD IE** (R10). The same hook must also force `setWfdInfo` again after the channel is recreated, because `mWfdEnabled` stays true.
3. **Connecting to a remembered sink after the scan stopped** probably throws on the display thread with a null channel. Keep a scan active until the connection starts.
4. **A leftover P2P group can swallow the first connect.** `handlePreExistingConnection()` removes a non-matching group and returns true without starting the new connection. A second attempt may be needed.
5. **Local network permission applies to P2P** (B13). Use targetSdk 36, or request `ACCESS_LOCAL_NETWORK` before opening port 7236.
6. **Do not hard-code 192.168.49.1.** The stock controller asks for the lowest group-owner intent, so the phone is often the group *client* with a DHCP address. Mirra uses a high intent and is often the owner. Read the address of the group interface each time.
7. **Do not trust `setWfdInfo` success.** Check that P2P is enabled first, and set it again after every P2P state change.
8. **Handle PAUSE.** [Mirra PR #3](https://github.com/BlueCartoonCat/mirra/pulls) (open, 25 December 2026) reports sinks that send PAUSE right after PLAY. Keep the projection, encoder and sockets alive, then resume with a new key frame. The projection token cannot be reused. In the root design, do not report a disconnect on PAUSE.
9. **Fail closed in the root module.** If any `hookJniNativeMethods` entry comes back null, the stock stub is still active. Remove the property and do not register the adapter.
10. **Native code for `system_server` cannot be loaded from `/data`** under the stock policy. Load it through Zygisk or from a mounted system path, or keep the source in a separate app.
11. **Flag values are now known for AOSP**, which the notes left open. In the `cp4a` release config: `validate_caller_package`, `p2p_gc_network_agent` and `wb_media_migration` are ENABLED and READ_ONLY. `access_local_network_permission_enabled` is ENABLED from `cp2a`. Pixels receive Wi-Fi and Tethering as Google-built modules, so the values on a phone are UNCONFIRMED; Mirra's stack trace matches the first one. The same modules may bring this behaviour to older releases.

## 5. Not checked

- No Pixel factory image was opened: `services.jar`, `framework-res`, the signer array, module versions and the supplicant binary are all UNCONFIRMED.
- No behaviour was tested on hardware.
- Public Pixel device trees newer than Android 15 QPR2 were not found.
