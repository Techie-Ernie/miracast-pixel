# History and current status of Miracast (Wi-Fi Display) source on Nexus/Pixel, and existing community solutions

Researched 2026-12-25. Evidence labels used throughout:
- **[PRIMARY]** = I read the source file / commit / issue myself at the stated tag.
- **[SECONDARY]** = press, forum or third-party statement.
- **[SELF-REPORTED]** = claim by a project's author/contributor that I did not reproduce.
- **[INFERRED]** = my reasoning from primary sources. **UNCONFIRMED** = could not verify.

I had no device: nothing here was run on a Pixel. No downloaded code was executed.

## 1. When did Nexus devices have Miracast, when was it dropped, and did any Pixel ship it?

### Takeaway
The premise "Google removed Miracast support for Pixel phones" is only partly accurate. In the device trees I checked, Google opted in Nexus 4, 5 and 7 (2013) and did not opt in Nexus 6, 5X, 6P or the first Pixels. So no evidence was found that any Pixel officially had it. What Google did remove, for all of AOSP, is the native sender, starting with Android 9.

### Cited Findings
Device opt-in is the overlay boolean `config_enableWifiDisplay` in `overlay/frameworks/base/core/res/res/values/config.xml`. All rows **[PRIMARY]**:

| Device (tree) | Tag(s) read | `config_enableWifiDisplay` |
|---|---|---|
| Nexus 4 (`device/lge/mako`) | android-4.2_r1, android-5.1.1_r1 | `true` |
| Nexus 5 (`device/lge/hammerhead`) | android-4.4_r1, 5.1.1_r1, **6.0.0_r1, 6.0.1_r1** | `true` in all four |
| Nexus 7 2013 (`device/asus/flo`) | android-4.3_r1, **6.0.0_r1** | `true` in both |
| Nexus 6 (`device/moto/shamu`) | android-5.0.0_r1, 5.1.1_r1, 6.0.0_r1, 7.0.0_r1 | not set (framework default `false`) |
| Nexus 9 (`device/htc/flounder`) | android-6.0.0_r1 | not set |
| Nexus 5X (`device/lge/bullhead`) | android-7.1.2_r1 | not set |
| Nexus 6P (`device/huawei/angler`) | android-7.1.2_r1 | not set |
| Pixel / Pixel XL (`device/google/marlin`) | android-7.1.0_r1, android-9.0.0_r1 | not set |
| Pixel 2 / 2 XL (`device/google/wahoo`) | android-9.0.0_r1 | not set |

URL pattern: https://android.googlesource.com/device/lge/hammerhead/+/refs/tags/android-6.0.1_r1/overlay/frameworks/base/core/res/res/values/config.xml (line 218), and the same path for the other trees.

- The framework default is `<bool name="config_enableWifiDisplay">false</bool>` in every tag I read from 8.1.0_r1 to 17.0.0_r2 — [config.xml, android-17.0.0_r2](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/res/res/values/config.xml) **[PRIMARY]**
- A user in Nov 2015: "On the Nexus 5 I can 'enable wireless display' and setup the Roku, on the Nexus 6P this option isn't available"; both phones were on Marshmallow — [Android Central](https://forums.androidcentral.com/threads/does-the-6p-support-wireless-display.607773/) **[SECONDARY]**. This matches the device trees.
- The common claim that Android 6.0 dropped Miracast ("Google dropped support for Miracast in Android 6.0" — [miracast-enabler README](https://github.com/Magisk-Modules-Repo/miracast-enabler); similarly [Wikipedia](https://en.wikipedia.org/wiki/Miracast)) is **contradicted** for Nexus 5 and Nexus 7 (2013) by the 6.0.x trees above.
- "the Nexus 5 was the last Google device to officially support Miracast", so "no Pixel device officially supports it" — [Android Authority, 18 Mar 2026](https://www.androidauthority.com/google-pixel-rear-screens-not-compatible-3650053/) **[SECONDARY]**; the article quotes no Google statement.
- A Google support page, as quoted by a third party, listed "Nexus 4, Nexus 7 (2013), and Nexus 10(4.3)" as Miracast compatible — [kensuke/How-to-Miracast-on-AOSP](https://github.com/kensuke/How-to-Miracast-on-AOSP) **[SECONDARY]**.
- GrapheneOS account, 2024-09-16: "There's no Miracast support in AOSP anymore and the removed legacy code was very outdated with major unaddressed security issues. The security issues were a major factor in it being removed from AOSP and from Pixels, since it wasn't being actively developed or maintained anymore." — [GrapheneOS forum, post 8](https://discuss.grapheneos.org/d/15739-do-i-understand-correctly-miracast-is-not-supported-by-gos/15) **[SECONDARY]**. The commit message (section 2) gives a different reason: avoiding a new HDCP HAL. It does not mention security.

### Inferences
- The accurate wording is: "Google stopped enabling Miracast on new devices with the Nexus 6 (Android 5.0 tree), then deleted the native sender from AOSP in Android 9. Pixels never had it enabled." **[INFERRED]**
- On 7.1/8.x Pixels the native sender still existed in AOSP but was not opted in. **[INFERRED]**

### Gaps
- No official Google explanation found. Internal bug 62213914 (cited in the commit) is not public as far as I could tell.
- No Google Issue Tracker entry about Miracast on Pixel found. The tracker needs sign-in, so my search was limited. Issue 295057116 appeared in search results but its content was not readable. A [Pixel community thread](https://support.google.com/pixelphone/thread/15607335) requesting Miracast on Pixel 3a exists; replies were not retrievable.
- Overlays only cover the AOSP trees. Proprietary product overlays in factory images were not inspected. Pixel 3 (`crosshatch`) had no file at that path (404), and Pixel 3a and later trees were not checked in AOSP. Nexus 10 was read only at 4.2 (not set), not 4.3.

## 2. When was the native sender removed from AOSP?

### Takeaway
Commit `d0a98fa05f0f6719b93d000c4638230af06e0b99`, authored 2017-09-14, removed it. The last release with it is Android 8.1; the first without is Android 9.0.0_r1. Only a stub that returns NULL remains, and it is still there in Android 17 QPR2.

### Cited Findings
**Removal commit [PRIMARY]** — https://android.googlesource.com/platform/frameworks/av/+/d0a98fa05f0f6719b93d000c4638230af06e0b99
- Author Chong Zhang, `Thu Sep 14 17:43:10 2017 -0700`; committed `Mon Sep 18 18:34:59 2017 +0000`; `Change-Id: I3560b60fe83a01c51df0f2e715a8f2c760e57bf8`.
- Full message: "stagefright: remove Miracast sender code / This has been deprecated for some time. Remove this from codebase to avoid introducing new HAL for HDCP. Log warning and return NULL when remote display is requested. / bug: 62213914"
- Files deleted include `media/libmedia/IHDCP.cpp`, `media/libmediaplayerservice/HDCP.{cpp,h}`, `media/libmediaplayerservice/RemoteDisplay.{cpp,h}`, and the contents of `media/libstagefright/wifi-display/`.

**Version boundary [PRIMARY]** (HTTP status of the path, with the parent directory as a control returning 200):
- `media/libstagefright/wifi-display/source/WifiDisplaySource.cpp`: 200 at android-8.1.0_r1 and 8.1.0_r81; 404 at android-9.0.0_r1.
- `media/libstagefright/wifi-display/` and `RemoteDisplay.cpp`: 404 at 9.0.0_r1, 14.0.0_r1, 16.0.0_r4, 17.0.0_r1 and 17.0.0_r2.
- The binder interface `media/libmedia/IRemoteDisplay.cpp` is still present at all of those tags.

**The remaining stub [PRIMARY]**, `media/libmediaplayerservice/MediaPlayerService.cpp`, android-17.0.0_r2 lines 532-539 (same body in 9.0.0_r1, 16.0.0_r1, 16.0.0_r4, 17.0.0_r1):
```cpp
sp<IRemoteDisplay> MediaPlayerService::listenForRemoteDisplay(
        const String16 &/*opPackageName*/,
        const sp<IRemoteDisplayClient>& /*client*/,
        const String8& /*iface*/) {
    ALOGE("listenForRemoteDisplay is no longer supported!");

    return NULL;
}
```
https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-17.0.0_r2/media/libmediaplayerservice/MediaPlayerService.cpp

At android-8.1.0_r1 the same method checked `android.permission.CONTROL_WIFI_DISPLAY` and returned `new RemoteDisplay(opPackageName, client, iface.string())`.

**Related older history [PRIMARY]**
- First check-in "Initial checkin of support for acting as a wifi display source": `d7bee3a9d2ad`, 2012-08-29 — [LineageOS mirror history](https://github.com/LineageOS/android_frameworks_av/commits/lineage-23.2/media/libmediaplayerservice/RemoteDisplay.cpp)
- *Sink* code removed 2013-04-23: ["Remove all traces of wifi display sink implementation and supporting code."](https://android.googlesource.com/platform/frameworks/av/+/c4bd06130e4c3068ab58a0be88a4f765c2267563)
- `wfd` command-line tool removed 2013-10-03: [a306ee6b](https://android.googlesource.com/platform/frameworks/av/+/a306ee6bc1aef463f8984be26b8a4214490b6c55)

### Inferences
- Everything above the native layer survives: `WifiDisplayAdapter`, `WifiDisplayController`, `android.media.RemoteDisplay`, the Settings `wfd` package, and P2P WFD IE support. Only the RTSP/RTP/encoder/HDCP engine is missing. **[INFERRED]**

### Gaps
- None material.

## 3. What changed in 2025-2026 (Android 16, 17, QPRs, Pixel 9/10/11)?

### Takeaway
Google has not restored a sender. It has also not removed the Java control plane: Android 17 QPR2 (`android-17.0.0_r2`) actually reworked `WifiDisplayController`. Google's own alternatives are wired DisplayPort (Pixel 8 and later) and Google Cast.

### Cited Findings
**Tags:** `android-17.0.0_r1` is the same commit as `android17-release` (94b4c163), and `android-17.0.0_r2` the same as `android17-qpr2-release` (008444ab) — [frameworks/base refs](https://android.googlesource.com/platform/frameworks/base/+refs) **[PRIMARY]**

**`WifiDisplayController.java` [PRIMARY]** — [android-17.0.0_r2](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/WifiDisplayController.java)
- Byte-identical in 16.0.0_r1, 16.0.0_r4 and 17.0.0_r1 (46,376 bytes); 54,314 bytes in 17.0.0_r2.
- New in 17.0.0_r2:
  - The P2P channel is created lazily. `retrieveWifiP2pManagerAndChannel()` returns early unless `mWifiDisplayOnSetting` is true **and** `mScanRequested` is true.
  - New field `mWfdInfoSetOnChannelReady` defers `setWfdInfo` until the channel exists. New log: `Skip setting WFDinfo in P2P IE, channel not yet created.`
  - `destroyWifiP2pChannel()` closes the channel on stop-scan (when idle), on disconnect, and when the setting is turned off.
  - `handlePreExistingConnection(device)` reuses or removes an existing P2P group. LineageOS already carried a change with the same purpose ("handle preexisting p2p connection status", `CRs-Fixed: 2293770`) — [Lineage history](https://github.com/LineageOS/android_frameworks_base/commits/lineage-23.2/services/core/java/com/android/server/display/WifiDisplayController.java)
- It still ends in `RemoteDisplay.listen(...)`, i.e. the NULL stub.

**Gate in `DisplayManagerService` [PRIMARY]** (unchanged in effect, 17.0.0_r2 line 2872):
```java
private void registerWifiDisplayAdapterLocked() {
    if (mContext.getResources().getBoolean(
            com.android.internal.R.bool.config_enableWifiDisplay)
            || SystemProperties.getInt(FORCE_WIFI_DISPLAY_ENABLE, -1) == 1) {
```
with `FORCE_WIFI_DISPLAY_ENABLE = "persist.debug.wfd.enable"` — [DisplayManagerService.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/DisplayManagerService.java)

**Supplicant [PRIMARY]:** AOSP `wpa_supplicant/android.config` has `CONFIG_P2P=y` and `CONFIG_WIFI_DISPLAY=y` at 16.0.0_r4 and 17.0.0_r2 — [android.config](https://android.googlesource.com/platform/external/wpa_supplicant_8/+/refs/tags/android-17.0.0_r2/wpa_supplicant/android.config)

**Permissions: the key enabler for a no-root design [PRIMARY]**

| | ≤ 13 | 14 and later |
|---|---|---|
| `com.android.shell` requests `android.permission.CONFIGURE_WIFI_DISPLAY` | **No** (absent at 9, 10, 12.0, 12.1, 13.0.0_r1, 13.0.0_r83) | **Yes** (14.0.0_r1, r29, r50; 15.0.0_r1, r20; 16.0.0_r1, r4; 17.0.0_r2) |
| Protection level | `signature` (9, 10, 12, 13) | `signature\|knownSigner`, `knownCerts="@array/wifi_known_signers"` (14, 15, 16, 17) |
| `WifiP2pManager.setWfdInfo` | `@SystemApi` (system-current.txt at 11, 12, 13) | Public API (current.txt at 14 and 17) |

- Shell manifest comment: `<!-- Permission needed for CTS test - ConcurrencyTest#testP2pSetWfdInfo -->` — [Shell manifest, android-14.0.0_r1 line 588](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-14.0.0_r1/packages/Shell/AndroidManifest.xml)
- `wifi_known_signers` is an **empty** array in AOSP at 14.0.0_r1 and 17.0.0_r2 — [arrays.xml](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/res/res/values/arrays.xml). A normal app cannot use this route unless the build's array lists its certificate.
- `WifiP2pManager.setMiracastMode(int)` is still `@SystemApi` and needs the same permission; the service throws `SecurityException("Wifi Display Permission denied for uid = ...")` otherwise — [WifiP2pServiceImpl.java](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/service/java/com/android/server/wifi/p2p/WifiP2pServiceImpl.java)
- `android.permission.CONTROL_WIFI_DISPLAY` remains `signature` and is **not** in the shell manifest (16.0.0_r4, 17.0.0_r2).
- Shell at 16.0.0_r4 and 17.0.0_r2 also requests `CAPTURE_VIDEO_OUTPUT`, `CAPTURE_AUDIO_OUTPUT`, `ADD_TRUSTED_DISPLAY`, `NETWORK_SETTINGS` and `OVERRIDE_WIFI_CONFIG`.

**WFD info lifetime [PRIMARY]** (`WifiP2pServiceImpl.java`, 17.0.0_r2):
- `SET_WFD_INFO` checks the permission against `message.sendingUid`; failure logs `No WFD permission, uid = <uid>` and replies `SET_WFD_INFO_FAILED` / `ERROR`.
- `clearP2pInternalDataIfNecessary()` sets `mThisDevice.wfdInfo = null` when Wi-Fi P2P becomes unavailable or no P2P clients remain. It is restored after an idle shutdown if clients still exist.

**Google's alternatives**
- Android 16 QPR3 Beta 1 lets users cast an external display's contents to a "Cast-enabled device" (tested on a Pixel 9 Pro) — [Android Authority, 17 Dec 2025](https://www.androidauthority.com/android-16-qpr3-cast-external-displays-3626239/). This is Google Cast; the parts I read do not mention Miracast.
- "connected display support has reached general availability with the Android 16 QPR3 release", on "Pixel 8, 9, 10 series" — [Android Developers Blog, 3 Mar 2026](https://android-developers.googleblog.com/2026/03/android-devices-extend-seamlessly-to.html)
- DisplayPort alternate mode works on "the Pixel 8 and later" — [GrapheneOS forum, post 8](https://discuss.grapheneos.org/d/15739-do-i-understand-correctly-miracast-is-not-supported-by-gos/15) **[SECONDARY]**

### Inferences
- A no-root app must hold its WFD-advertising P2P channel in a shell-UID process for the whole session, because WFD info is dropped when the last P2P client goes away. **[INFERRED]**
- The practical minimum for a shell-UID (Shizuku/ADB) design is **Android 14 (API 34)**. **[INFERRED from the manifests]**

### Gaps
- Author and commit of the 17 QPR2 controller rework: gitiles history needs sign-in, and no GitHub mirror I tried had it.
- Pixel factory images may differ from AOSP; not inspected. AOSP does not contain Pixel 9/10/11 device configuration that I checked.
- `android-latest-release` exists in some projects but returned 404 for the frameworks/av directory I queried; not investigated.

## 4. What happens when users only set `persist.debug.wfd.enable=1` or overlay `config_enableWifiDisplay`?

### Takeaway
The flag brings back the UI, scanning and P2P pairing, but the session cannot start because the native engine is gone. By code reading, the connection attempt throws an uncaught `IllegalStateException` in `system_server`. One Pixel 9 Pro report matches "pairs, then drops".

### Cited Findings
**Code path at android-17.0.0_r2 [PRIMARY]**
1. `registerWifiDisplayAdapterLocked()` creates `WifiDisplayAdapter`, so the feature state is no longer "unavailable". It throws `RuntimeException("WiFi display was requested, but there is no WiFi Direct feature")` if the device lacks `FEATURE_WIFI_DIRECT`.
2. Settings adds the "Enable wireless display" menu item only when the state is not `WifiDisplayStatus.FEATURE_STATE_UNAVAILABLE` — [WifiDisplaySettings.java](https://android.googlesource.com/platform/packages/apps/Settings/+/refs/tags/android-17.0.0_r2/src/com/android/settings/wfd/WifiDisplaySettings.java). That toggle is `Settings.Global.WIFI_DISPLAY_ON`.
3. After P2P connects, the controller calls `setMiracastMode(MIRACAST_SOURCE)`, logs `Listening for RTSP connection on <ip>:<port> from Wifi display: <name>`, then calls `RemoteDisplay.listen(...)`. Defaults: `DEFAULT_CONTROL_PORT = 7236`, `MAX_THROUGHPUT = 50`, `CONNECTION_TIMEOUT_SECONDS = 30`, `RTSP_TIMEOUT_SECONDS = 30`.
4. mediaserver logs `listenForRemoteDisplay is no longer supported!` and returns NULL.
5. JNI logs `Media player service rejected request to listen for remote display '<iface>'.` and returns 0 — [android_media_RemoteDisplay.cpp](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/jni/android_media_RemoteDisplay.cpp)
6. Java throws — [RemoteDisplay.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/media/java/android/media/RemoteDisplay.java) line 121:
```java
private void startListening(String iface) {
    mPtr = nativeListen(iface, mOpPackageName);
    if (mPtr == 0) {
        throw new IllegalStateException("Could not start listening for "
                + "remote display connection on \"" + iface + "\"");
    }
```
7. `WifiDisplayController` has no `catch` around that call. Its only two catch blocks are in the channel-close code and for `SocketException`.

**User reports [SECONDARY]**
- Rooted Pixel 9 Pro with the property-only module, 2025-01-13: "My TV detects my pixel and I manage to connect ... but then the TV disappears in android and no connect." Module author's reply: "my module just changes a single system property ... I did not implement the Miracast protocol myself" — [linusemr618/enable_miracast #1](https://github.com/linusemr618/enable_miracast/issues/1). No logs attached.
- Pixel 3 / 3 XL on /e/OS, March 2022: after adding the property to build.prop, "e hangs at the bouncing dot"; later "I gave up on Miracast with the Pixel" — [/e/ community](https://community.e.foundation/t/miracast-and-buildprop/39570)

### Inferences
- Step 6 runs on the display handler inside `system_server`, so an uncaught exception should crash it (soft reboot). **[INFERRED]**

### Gaps
- **UNCONFIRMED:** I found no published logcat from a Pixel showing these messages. The Pixel 9 Pro report does not mention a reboot, so the crash prediction needs a device test.
- The cause of the /e/OS boot hang is unknown (it may be the build.prop edit itself).

## 5. Existing modules, ROMs and apps claiming Miracast source on Pixels

### Takeaway
Property/overlay/Xposed modules only re-enable the shell of the feature. Replacing system libraries worked only for exact Android 9 builds and causes bootloops elsewhere. The one approach with reports of working on current Pixels is **Mirra**, a user-space sender that uses Shizuku (no root), first published in November 2026.

### Cited Findings
| Project | Technique | Devices / versions | Reported result | Licence | Maintained? |
|---|---|---|---|---|---|
| [BlueCartoonCat/mirra](https://github.com/BlueCartoonCat/mirra) | App plus Shizuku user service: `setWfdInfo` as shell UID; own RTSP server, MPEG-TS/RTP and MediaCodec in Java; MediaProjection or bundled scrcpy 5.0.1 | README: "only been tested on Pixel devices running the latest Pixel update" | Works, see below | Apache-2.0 | Yes: created 2026-11-01, v2.5.0 on 2026-12-24 |
| [wswangz/pixel-miracast](https://github.com/wswangz/pixel-miracast) | Fork of Mirra; description claims "supporting Pixel 11 Pro" | – | No commits beyond Mirra's November history seen | Apache-2.0 | Last push 2026-11-04 |
| [DigijEth/miracast-enabler](https://github.com/DigijEth/miracast-enabler) | Xposed hooks: forces `config_enableWifiDisplay`, `WifiDisplayStatus.getFeatureState()` = 3, `hasSystemFeature`, WFD permissions; QS tile | "KernelSU module ... on Pixel phones" | App crashes at launch on Pixel 10 / Android 16: `MODE_WORLD_READABLE no longer supported` ([#1](https://github.com/DigijEth/miracast-enabler/issues/1)) | None shown | GitHub push 2026-04-03; README points to another host |
| [linusemr618/enable_miracast](https://github.com/linusemr618/enable_miracast) | Magisk `system.prop`: `persist.debug.wfd.enable=1` only | "Pixel devices" | Fails on Pixel 9 Pro ([#1](https://github.com/linusemr618/enable_miracast/issues/1)) | AGPL-3.0 | No (one day of commits, 2024-07-21) |
| [Magisk-Modules-Repo/miracast-enabler](https://github.com/Magisk-Modules-Repo/miracast-enabler) | Replaces 8 system libraries (`libmediaplayerservice`, `libstagefright`, `libstagefright_wfd`, `libmedia`, `libaudioflinger`, `libandroid_runtime`, `libserviceutility`, `libwilhelm`) and sets the property | Android 9; built for sailfish `PQ1A.190105.004` | README: "Pixel devices should work", with bootloops on Pixel 2/3 XL/3a XL from July 2019. Issues report bootloops on [Pixel 4a](https://github.com/Magisk-Modules-Repo/miracast-enabler/issues/13) and [Pixel 7 on Android 14](https://github.com/Magisk-Modules-Repo/miracast-enabler/issues/14) | MIT | No (July 2019) |
| [sbjbs/android-wfd-patch](https://github.com/sbjbs/android-wfd-patch) | Source patches reverting the removal, plus prebuilts | Base `android-9.0.0_r20`; prebuilts for Pixel 2, 2 XL, 3, 3 XL at PQ1A.190105.004 | Basis of the module above | Apache-2.0 | No (Jan 2019) |

**Mirra details [PRIMARY for code, SELF-REPORTED for results]**
- `WfdShellService.java` requires UID 2000 or 0, checks `CONFIGURE_WIFI_DISPLAY`, creates its own P2P channel, then calls `setWfdInfo` with device type 0 (source), session available, control port 7236, max throughput 50.
- Connection uses `WifiP2pManager.connect()` with `WpsInfo.PBC` and `groupOwnerIntent` 7 ("Shared") or 15 ("Forced host").
- **README/AOSP conflict:** the README and `minSdk 28` say Android 9 or later. Shell only has the permission from Android 14, so on 9-13 the Shizuku-as-shell path should fail with `Shell lacks CONFIGURE_WIFI_DISPLAY`. **[INFERRED]**
- **Android 17 breakage and fix** ([PR #1](https://github.com/BlueCartoonCat/mirra/pull/1)): `WifiP2pManager.initialize()` failed in `AppOpsManager.checkPackage` because the context kept the app's identity. Fix: a `ContextWrapper` overriding `getOpPackageName()`, `getPackageName()`, `getAttributionTag()`, `getAttributionSource()` and `getApplicationContext()` to report `com.android.shell`.
- **Black screen and no audio on a Samsung TV, and fix** ([PR #2](https://github.com/BlueCartoonCat/mirra/pull/2)): bind RTP/RTCP to the P2P interface address; use PIDs PMT `0x0100`, PCR `0x1000`, video `0x1011`, audio `0x1100`; add AVC (`0x28`), AVC timing/HRD (`0x2A`) and LPCM (`0x83`) descriptors; repeat PAT/PMT at least every 80 ms; LPCM PES header `0xA0, numAUs, 0x00, 0x11`.
- Tested by that contributor: Pixel 11 Pro XL, Android 17 build `CP4A.261205.008.B2`, Samsung `UN65TU7000FXZA`, 1080p60 with audio for 11+ minutes. The author tested Windows and Finlux (Vestel) TVs — [comment](https://github.com/BlueCartoonCat/mirra/pull/2#issuecomment-8025360638).
- **Open problem** ([PR #3](https://github.com/BlueCartoonCat/mirra/pull/3), 2026-12-25): some sinks send PAUSE right after PLAY, which ends the session.
- It answers `wfd_content_protection: none` and `wfd_uibc_capability: none`, so no HDCP and no input back channel.

**Custom ROMs**
- **LineageOS** restored the native sender. "Wi-Fi display is available for all devices which choose to opt-in, via either the Qualcomm proprietary interface or the newly restored legacy Miracast interface!" — [Changelog 26](https://lineageos.org/Changelog-26/)
  - `WifiDisplaySource.cpp` and `RemoteDisplay.cpp` present in lineage-16.0, 18.1, 19.1, 20.0, 21.0, 22.0-22.2, 23.0-23.2 and **24.0**; absent in 17.1 **[PRIMARY]**
  - Revert commits: `562c08b4ef6a` (18.1), `9977f10df2e9` (23.2), `0c17803183dc` (24.0, 2026-07-09) — [history](https://github.com/LineageOS/android_frameworks_av/commits/lineage-24.0/media/libmediaplayerservice/RemoteDisplay.cpp)
  - Pixel common trees `android_device_google_{gs101,gs201,zuma,zumapro,laguna}` on lineage-23.2 contain no match for `enableWifiDisplay`, `persist.debug.wfd` or `libstagefright_wfd` **[PRIMARY]**
- **GrapheneOS:** not supported (quote in section 1).

**Not Miracast, or not for Pixels:** [ajn2004/pixel-stream](https://github.com/ajn2004/pixel-stream) (Roku channel with JPEG/HLS, despite the "miracast" description); [casimir-engineering/sz-cast](https://github.com/casimir-engineering/sz-cast) (uses the phone's own Miracast; "Google Pixel phones cannot"); [Petittux1/Mirafix](https://github.com/Petittux1/Mirafix) (Xiaomi/HyperOS).

### Inferences
- The LineageOS Pixel trees I searched do not opt in, so Miracast is probably off by default there. Setting `persist.debug.wfd.enable=1` on such a build might work because the native engine exists. **UNCONFIRMED**; no report found.

### Gaps
- The XDA guide thread returned 403, so its success reports and SELinux notes were not read.
- CalyxOS: nothing found. LineageOS device-specific Pixel repos were not checked (my clone attempts for two failed on the branches tried; the rest were not reached).
- DigijEth's newer version on `repo.seteclabs.io` was not reviewed. The GitHub tree I listed contains no RTSP or streaming code.
- Mirra is under two months old with 2 GitHub stars when checked. I found no independent reviews, and its results are self-reported.

## 6. Reusable open-source Miracast SOURCE implementations

### Takeaway
For an Android app, Mirra (Apache-2.0) is the closest fit and AOSP's `libstagefright_wfd` (Apache-2.0) is the best reference for behaviour. The Linux senders are useful for protocol comparison; several are GPL.

### Cited Findings
| Implementation | Language | Licence | Notes |
|---|---|---|---|
| [Mirra](https://github.com/BlueCartoonCat/mirra) | Java, Android | Apache-2.0 | `RTSPServer`, `RTPStreamer`, `VideoNegotiator`, `WfdShellService`. Bundles scrcpy (Apache-2.0) |
| [AOSP `wifi-display` at android-8.1.0_r1](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/) | C++ | Apache-2.0 | Original sender |
| [LineageOS `wifi-display`, lineage-23.2](https://github.com/LineageOS/android_frameworks_av/tree/lineage-23.2/media/libstagefright/wifi-display) | C++ | Apache-2.0 | Ported to current Android. Links private platform libraries (`libstagefright`, `libmedia_omx`, `libgui`), so not usable from an app as is |
| [intel/wds](https://github.com/intel/wds) | C++ | LGPL-2.1 | RTSP dialect and negotiation for source and sink, "not tied to any specific connection manager, media framework"; discontinued by Intel |
| [forkline/swaybeam](https://github.com/forkline/swaybeam) | Rust, Linux | MIT | Active (Dec 2026) |
| [papacasper/rokast](https://github.com/papacasper/rokast) | Rust, Linux | MIT | Native Miracast to Roku; active (Dec 2026) |
| [IlyaP358/fluxcast](https://github.com/IlyaP358/fluxcast) | Python, Linux | GPL-3.0 | Active (Dec 2026) |
| [benzea/gnome-network-displays](https://github.com/benzea/gnome-network-displays) | C, Linux | GPL-3.0 | This copy was last updated in 2020 |
| [albfan/miraclecast](https://github.com/albfan/miraclecast) | C, Linux | GPL-2.0 / LGPL-2.1 shown | README says of the source side: "This is not implemented yet", so sink only |

### Inferences
- Apache-2.0 and MIT code can go into an app under most licences with notices kept. GPL-3.0 code would require the combined app to be GPL-compatible. **[INFERRED; not legal advice]**

### Gaps
- Licences of the Linux projects were read from GitHub repository pages, not file by file. I did not review their code quality or sink compatibility.
