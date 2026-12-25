# Implementing a Miracast source in an ordinary Android app on Pixels (Android 13–17), unprivileged and with Shizuku/ADB shell

> Checked 2026-12-25. Nothing here was run on a device: it comes from reading source, docs and issue threads. AOSP links point at the branch named in the URL; unless stated, that is `android17-qpr2-release` (SDK 37.2, what Pixels have shipped since November 2026). Items under "Cited Findings" were read at the link. Items marked **UNCONFIRMED** or under "Inferences" were not.
>
> **Bottom line.** Capture, encode, Wi-Fi Direct connect, RTSP and RTP all work from an ordinary app. Advertising the phone as a Wi-Fi Display source (`setWfdInfo`) does not. It needs a signature permission that the ADB shell has held only since Android 14. A Shizuku UserService closes the gap; the open-source app Mirra does this on a Pixel 11 Pro XL with Android 17.

## 1. Screen capture: MediaProjection and VirtualDisplay rules, and direct output to MediaCodec

### Takeaway
On target SDK 34+ the order is fixed: consent, then a `mediaProjection` foreground service, then `getMediaProjection`, then `registerCallback`, then exactly one `createVirtualDisplay`. The VirtualDisplay can write straight into `MediaCodec.createInputSurface()`. 1080p60 is within the encoder limits, but frames arrive only when the screen changes.

### Cited Findings

**Required order (target SDK 34+)**

1. `createScreenCaptureIntent()` and user consent. The docs say the user "must grant the permission before you can create the service" ([FGS types](https://developer.android.com/about/versions/14/changes/fgs-types-required)).
2. `startForeground(..., FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)` with manifest permission `FOREGROUND_SERVICE_MEDIA_PROJECTION` ([FGS types](https://developer.android.com/about/versions/14/changes/fgs-types-required)).
3. `MediaProjectionManager.getMediaProjection()`, only after the service exists ([FGS types](https://developer.android.com/about/versions/14/changes/fgs-types-required)).
4. `MediaProjection.registerCallback()`.
5. `createVirtualDisplay()`, once per projection.

**What enforces it**

| Rule | Enforcement | Source |
|---|---|---|
| FGS must be running (target ≥ 29) | `SecurityException`: "Media projections require a foreground service of type ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION". The projection also stops if the FGS of that type stops | [MediaProjectionManagerService](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/services/core/java/com/android/server/media/projection/MediaProjectionManagerService.java) |
| FGS type needs `FOREGROUND_SERVICE_MEDIA_PROJECTION` plus any of `CAPTURE_VIDEO_OUTPUT` or appop `OP_PROJECT_MEDIA` (which consent sets) | FGS type policy | [ForegroundServiceTypePolicy](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/core/java/android/app/ForegroundServiceTypePolicy.java) |
| Token is single use | Change ID `MEDIA_PROJECTION_PREVENTS_REUSING_CONSENT = 266201607L` (target ≥ 34) → `SecurityException` | [MediaProjectionManagerService](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/services/core/java/com/android/server/media/projection/MediaProjectionManagerService.java) |
| Token expires | `mDefaultTimeoutMillis = Duration.ofMinutes(5).toMillis()`, compared with `uptimeMillis` since creation | [MediaProjectionManagerService lines 1273, 1606](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/services/core/java/com/android/server/media/projection/MediaProjectionManagerService.java) |
| Callback required | Change ID `MEDIA_PROJECTION_REQUIRES_CALLBACK = 269849258L` (target ≥ 34) → `IllegalStateException` "Must register a callback before starting capture…" | [MediaProjection](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/media/java/android/media/projection/MediaProjection.java) |

The reuse check, quoted:

```java
final boolean isValid = !hasTimedOut && (mCountStarts <= 1) && !virtualDisplayCreated;
...
throw new SecurityException("Don't re-use the resultData to retrieve the same projection instance, and don't use a token that has timed out. Don't take multiple captures by invoking MediaProjection#createVirtualDisplay multiple times on the same instance.");
```
([MediaProjectionManagerService](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/services/core/java/com/android/server/media/projection/MediaProjectionManagerService.java))

- To change size or restart the encoder, call `VirtualDisplay.resize()` and `setSurface()` on the existing display; do not create a second one ([media projection guide](https://developer.android.com/media/grow/media-projection)).

**Single-app ("partial") sharing**

- Android 14+ offers single-app sharing in the consent dialog by default. The app then gets `onCapturedContentResize(w, h)` and `onCapturedContentVisibilityChanged(visible)` ([media projection guide](https://developer.android.com/media/grow/media-projection)).
- To ask for the whole display only, use `createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())` ([MediaProjectionConfig line 192](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/media/java/android/media/projection/MediaProjectionConfig.java)).

**Stop on lock and the status-bar chip**

- Devices with Android 15 QPR1+ show a large status-bar chip that can stop the projection, and projection stops when the screen locks. Handle `onStop()` ([media projection guide](https://developer.android.com/media/grow/media-projection)).
- Android 17 stop reasons are `STOP_REASON_KEYGUARD = 1`, `STOP_REASON_CALL_END = 2`, `STOP_REASON_DISPLAY_REMOVED = 3` ([MediaProjectionStopController](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/services/core/java/com/android/server/media/projection/MediaProjectionStopController.java)).
- An app is exempt if any of these holds ([MediaProjectionStopController lines 146–200](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/services/core/java/com/android/server/media/projection/MediaProjectionStopController.java)):
  - the "Disable screen share protections" developer option is on (`Settings.Global` key behind `DISABLE_SCREEN_SHARE_PROTECTIONS_FOR_APPS_AND_NOTIFICATIONS`)
  - it holds `RECORD_SENSITIVE_CONTENT`
  - its `OP_PROJECT_MEDIA` appop is allowed. The code comment reads "Some tools use media projection by granting the OP_PROJECT_MEDIA app op via a shell command."
  - it has the app-streaming companion role, or is bugreport-allowlisted
  - the projection has no active VirtualDisplay
- The same appop skips the consent dialog: SystemUI's activity creates the projection immediately when the package already has projection permission ([MediaProjectionPermissionActivity](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/packages/SystemUI/src/com/android/systemui/mediaprojection/permission/MediaProjectionPermissionActivity.java)).

**Direct output to the encoder**

- scrcpy v5.2 mirrors into the encoder's own surface: configure, `createInputSurface()`, attach the VirtualDisplay to that surface, `start()` ([SurfaceEncoder.java, v5.2](https://github.com/Genymobile/scrcpy/blob/v5.2/server/src/main/java/com/genymobile/scrcpy/video/SurfaceEncoder.java)).
- Its comment on `KEY_FRAME_RATE = 60`: "must be present to configure the encoder, but does not impact the actual frame rate, which is variable" ([same file](https://github.com/Genymobile/scrcpy/blob/v5.2/server/src/main/java/com/genymobile/scrcpy/video/SurfaceEncoder.java)).
- Mirra does **not** go direct. It inserts VirtualDisplay → `SurfaceTexture` → OpenGL ES → encoder surface, commented "Render continuously, including when projection has no new frame" ([RTPStreamer.java](https://github.com/BlueCartoonCat/mirra/blob/34792bcaea7b3397462162fa47efca98a1c90232/app/src/main/java/io/github/bluecartooncat/mirra/RTPStreamer.java), [ProjectionRenderer.java](https://github.com/BlueCartoonCat/mirra/blob/34792bcaea7b3397462162fa47efca98a1c90232/app/src/main/java/io/github/bluecartooncat/mirra/ProjectionRenderer.java)).
- A virtual display reports 60 Hz unless a refresh rate is requested: `REFRESH_RATE = 60.0f` ([VirtualDisplayAdapter lines 345, 724](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/services/core/java/com/android/server/display/VirtualDisplayAdapter.java)).

**Shell alternative without MediaProjection**

- scrcpy calls this hidden static method by reflection from uid 2000 ([DisplayManager wrapper, v5.2](https://github.com/Genymobile/scrcpy/blob/v5.2/server/src/main/java/com/genymobile/scrcpy/wrappers/DisplayManager.java)):

```java
android.hardware.display.DisplayManager.class
    .getMethod("createVirtualDisplay", String.class, int.class, int.class, int.class, Surface.class);
// invoke(null, name, width, height, displayIdToMirror, surface)
```

- `DisplayManagerService` accepts mirroring from a caller with a valid projection **or** `CAPTURE_VIDEO_OUTPUT` ([DisplayManagerService](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/services/core/java/com/android/server/display/DisplayManagerService.java)). Shell holds `CAPTURE_VIDEO_OUTPUT` from Android 14 ([Shell manifest 14](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android14-release/packages/Shell/AndroidManifest.xml)), not on 13 ([Shell manifest 13](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android13-release/packages/Shell/AndroidManifest.xml)).
- `CAPTURE_SECURE_VIDEO_OUTPUT` appears in none of the Shell manifests checked (13–16, 17 QPR2) ([17 QPR2](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/packages/Shell/AndroidManifest.xml)).
- For a separate "second screen", scrcpy builds a `DisplayManager` with a fake shell context and calls `createVirtualDisplay(name, w, h, dpi, surface, flags)` ([NewDisplayCapture.java, v5.2](https://github.com/Genymobile/scrcpy/blob/v5.2/server/src/main/java/com/genymobile/scrcpy/video/NewDisplayCapture.java)).

### Inferences
- 1080p60 direct from VirtualDisplay to encoder is feasible. The encoder limits allow it (section 6) and scrcpy uses the same path. No direct-path 1080p60 measurement on a Pixel was found.
- A static screen produces almost no frames on the direct path. For a sink that expects a constant rate, either redraw through GL as Mirra does, or use `KEY_REPEAT_PREVIOUS_FRAME_AFTER` and send PCR/PSI on a timer.
- Allocate the VirtualDisplay at the negotiated WFD size (for example 1920x1080) and let the system letterbox. Then phone rotation needs no encoder restart or RTSP renegotiation.
- With shell access, `appops set <package> PROJECT_MEDIA allow` should remove both the consent dialog and the stop-on-lock. The code paths were read; the command was not run.
- `FLAG_SECURE` windows will be black on every route here, because neither an app nor shell holds `CAPTURE_SECURE_VIDEO_OUTPUT`.
- The shell mirror route involves no projection object, so it should have no consent dialog, chip or stop-on-lock.

### Gaps
- No Pixel measurement of end-to-end capture latency or sustained 1080p60 on the direct path.
- Whether secure lock-screen content is shown or blanked during an exempted projection: **UNCONFIRMED**.

## 2. Audio capture, and whether the phone goes silent

### Takeaway
An ordinary app can capture media and game audio but cannot mute the phone. From shell, `REMOTE_SUBMIX` or a loopback-only `AudioPolicy` captures and silences the phone together, which is normal Miracast behaviour.

### Cited Findings

| Route | Who | Phone speaker | What is captured |
|---|---|---|---|
| `AudioPlaybackCaptureConfiguration` | App with `RECORD_AUDIO` and a projection | Keeps playing | `USAGE_MEDIA`, `USAGE_GAME`, `USAGE_UNKNOWN`, from apps that allow capture |
| `AudioRecord` with `REMOTE_SUBMIX` (8) | Shell (`CAPTURE_AUDIO_OUTPUT`) | Muted | All except ring, alarm and notification streams |
| `AudioPolicy` with `ROUTE_FLAG_LOOP_BACK` | Shell (`MODIFY_AUDIO_ROUTING`) | Muted | Usages you list |
| `AudioPolicy` with `ROUTE_FLAG_LOOP_BACK_RENDER` | Shell | Keeps playing | Usages you list |

**Unprivileged capture**

- It needs `RECORD_AUDIO`, projection consent, and the same user profile. The playing app must allow capture, which is the default when it targets API 29+ ([capture guide](https://developer.android.com/media/platform/av-capture)).
- It does not mute, because the framework hard-codes loopback plus render: `.setRouteFlags(AudioMix.ROUTE_FLAG_LOOP_BACK | AudioMix.ROUTE_FLAG_RENDER)` ([AudioPlaybackCaptureConfiguration line 134](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/media/java/android/media/AudioPlaybackCaptureConfiguration.java)).

**Shell: REMOTE_SUBMIX**

- Javadoc: "While recording is active, these audio streams are redirected to the remote submix instead of being played on the device speaker or headset". It excludes `STREAM_RING`, `STREAM_ALARM` and `STREAM_NOTIFICATION`, and requires `CAPTURE_AUDIO_OUTPUT` ([MediaRecorder.java](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/media/java/android/media/MediaRecorder.java)).
- scrcpy builds `AudioRecord.Builder().setContext(FakeContext.get())` (API 31+) with `setAudioSource(REMOTE_SUBMIX)`, 48 kHz stereo 16-bit. Android 11 needs a foreground-activity workaround; 12+ does not ([AudioDirectCapture.java, v5.2](https://github.com/Genymobile/scrcpy/blob/v5.2/server/src/main/java/com/genymobile/scrcpy/audio/AudioDirectCapture.java), [audio.md](https://github.com/Genymobile/scrcpy/blob/v5.2/doc/audio.md)).

**Shell: AudioPolicy loopback (API 33+ in scrcpy)**

- All by reflection ([AudioPlaybackCapture.java, v5.2](https://github.com/Genymobile/scrcpy/blob/v5.2/server/src/main/java/com/genymobile/scrcpy/audio/AudioPlaybackCapture.java)):

```text
AudioMixingRule.Builder.setTargetMixRole(AudioMixingRule.MIX_ROLE_PLAYERS)
  .addMixRule(RULE_MATCH_ATTRIBUTE_USAGE, new AudioAttributes.Builder().setUsage(u).build())   // per usage
  .voiceCommunicationCaptureAllowed(true)                                                      // API 34+ only
AudioMix.Builder(rule).setFormat(fmt).setRouteFlags(ROUTE_FLAG_LOOP_BACK | or _RENDER variant)
AudioPolicy.Builder(FakeContext.get()).addMix(mix).build()
AudioManager.registerAudioPolicyStatic(policy)     // hidden static, returns 0 on success
policy.createAudioRecordSink(mix)                  // returns AudioRecord
```

- scrcpy's usage list covers alarm, notification, ringtone, assistant, navigation, sonification, game, media, unknown and voice-communication signalling. `USAGE_VOICE_COMMUNICATION` is added on 34+, because shell gained that permission in Android 14 ([same file](https://github.com/Genymobile/scrcpy/blob/v5.2/server/src/main/java/com/genymobile/scrcpy/audio/AudioPlaybackCapture.java)).

**Shell identity needed by both**

- `FakeContext` is a `ContextWrapper` that reports package `com.android.shell`, an `AttributionSource` for the shell uid, and device ID 0 ([FakeContext.java, v5.2](https://github.com/Genymobile/scrcpy/blob/v5.2/server/src/main/java/com/genymobile/scrcpy/FakeContext.java)).
- `Workarounds` builds an `ActivityThread` by reflection, because a bare `app_process` has none ([Workarounds.java, v5.2](https://github.com/Genymobile/scrcpy/blob/v5.2/server/src/main/java/com/genymobile/scrcpy/Workarounds.java)).

**Android 17**

- Background audio hardening restricts playback, audio focus and volume calls made from the background. Recording is not in the affected list ([bg-audio](https://developer.android.com/about/versions/17/changes/bg-audio)).

**Sending it**

- Mirra sends LPCM, 48 kHz stereo 16-bit, byte-swapped from `AudioRecord`'s little-endian. PES stream ID `0xBD`, sub-header `A0 <numAUs> 00 11`, 80 frames (320 bytes) per access unit ([Mirra PR #2](https://github.com/BlueCartoonCat/mirra/pull/2)).

### Inferences
- In a Shizuku UserService, Shizuku has already created an `ActivityThread` (section 5), so most of scrcpy's `Workarounds` should be unnecessary; the shell-identity context is still needed.
- Prefer the `AudioPolicy` route with `ROUTE_FLAG_LOOP_BACK` on Android 13+. It mutes the phone and lets you choose usages. Use `REMOTE_SUBMIX` as the fallback.
- Unprivileged builds should tell the user to turn the phone volume down. Whether captured samples are taken before stream volume is applied: **UNCONFIRMED**.

### Gaps
- Behaviour of either shell route with Bluetooth or USB audio connected: **UNCONFIRMED**.
- No Pixel-specific audio latency figures found.

## 3. Wi-Fi Direct from an app, and the local network permission

### Takeaway
Discovery and connection need only `NEARBY_WIFI_DEVICES` at target SDK 33+. Android 17's `ACCESS_LOCAL_NETWORK` is enforced only for apps targeting 37+. Per AOSP comments it does not apply to a Wi-Fi Direct interface with no registered Network. Target 36, or target 37 and request it.

### Cited Findings

**Wi-Fi Direct permissions**

- Target ≥ 33: `NEARBY_WIFI_DEVICES` with `android:usesPermissionFlags="neverForLocation"`. Without that flag, `ACCESS_FINE_LOCATION` is needed too. Lower targets need `ACCESS_FINE_LOCATION` ([WifiP2pManager `discoverPeers`/`connect` javadoc](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/heads/android17-qpr2-release/framework/java/android/net/wifi/p2p/WifiP2pManager.java)).
- Older targets also need location mode switched on; the service calls `checkCanAccessWifiDirect` there and `checkNearbyDevicesPermission` on the newer path ([WifiP2pServiceImpl](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/heads/android17-qpr2-release/service/java/com/android/server/wifi/p2p/WifiP2pServiceImpl.java)).
- `getMessenger` enforces `ACCESS_WIFI_STATE` and `CHANGE_WIFI_STATE` ([WifiP2pServiceImpl](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/heads/android17-qpr2-release/service/java/com/android/server/wifi/p2p/WifiP2pServiceImpl.java)).
- An ordinary app can read each peer's WFD capabilities with the public method `WifiP2pDevice.getWfdInfo()` ([WifiP2pDevice line 312](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/heads/android17-qpr2-release/framework/java/android/net/wifi/p2p/WifiP2pDevice.java)).

**Mirra's connect settings, all from the ordinary app process** ([CastingService.java](https://github.com/BlueCartoonCat/mirra/blob/34792bcaea7b3397462162fa47efca98a1c90232/app/src/main/java/io/github/bluecartooncat/mirra/CastingService.java))

- `WifiP2pConfig.Builder().setDeviceAddress(...).enablePersistentMode(false)`
- `wps.setup = WpsInfo.PBC`
- `groupOwnerIntent` 7 by default, or 15 to force the phone to be group owner
- It checks `requestGroupInfo` first and leaves unrelated groups alone

**Local network protection by version**

| Android | State | Source |
|---|---|---|
| 13–15 | None (the guide describes only 16 and 17) | [guide](https://developer.android.com/privacy-and-security/local-network-permission) |
| 16 | Opt-in test only: `adb shell am compat enable RESTRICT_LOCAL_NETWORK <package>`, gated on `NEARBY_WIFI_DEVICES` | [guide](https://developer.android.com/privacy-and-security/local-network-permission) |
| 17, target ≤ 36 | `ACCESS_LOCAL_NETWORK` granted implicitly through `INTERNET` | [platform.xml split-permission](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/data/etc/platform.xml) |
| 17, target ≥ 37 | Runtime permission required, in the Nearby devices group | [guide](https://developer.android.com/privacy-and-security/local-network-permission) |

The implicit grant, quoted from [platform.xml](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/data/etc/platform.xml):

```xml
<split-permission name="android.permission.INTERNET"
                  featureFlag="android.permission.flags.access_local_network_permission_enabled"
                  targetSdk="37">
    <new-permission name="android.permission.ACCESS_LOCAL_NETWORK" />
</split-permission>
```

- It covers outgoing TCP, **accepting incoming TCP**, and UDP unicast, multicast and broadcast in both directions. Blocked TCP usually times out; blocked UDP returns `EPERM` ([guide](https://developer.android.com/privacy-and-security/local-network-permission)).
- If the user has already granted another permission in the Nearby devices group, there is no second prompt ([guide](https://developer.android.com/privacy-and-security/local-network-permission)).
- Enforcement is an eBPF filter, `should_block_local_network_packets`. System and root uids are exempt, and uids with `PERMISSION_BIT_ACCESS_LOCAL_NETWORK` pass ([netd.c lines 529–566](https://android.googlesource.com/platform/packages/modules/Connectivity/+/refs/heads/android17-qpr2-release/bpf/progs/netd.c)).
- Shell (uid 2000) is assigned both `INTERNET` and `ACCESS_LOCAL_NETWORK` ([platform.xml lines 179, 252](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/data/etc/platform.xml)).

**Wi-Fi Direct interfaces**

- Blocking is set up per interface of a registered Network. A comment covers interfaces that never had one, "such as Wi-Fi P2P interfaces": "local network is not blocked on such interfaces" ([ConnectivityService lines 11572–11583](https://android.googlesource.com/platform/packages/modules/Connectivity/+/refs/heads/android17-qpr2-release/service/src/com/android/server/ConnectivityService.java)).
- Android 17 adds the flag `p2p_gc_network_agent`: "Register a NetworkAgent for P2P Group Client connections." It is checked together with `SdkLevel.isAtLeastC()` ([wifi_flags.aconfig](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/heads/android17-qpr2-release/flags/wifi_flags.aconfig), [WifiP2pServiceImpl line 498](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/heads/android17-qpr2-release/service/java/com/android/server/wifi/p2p/WifiP2pServiceImpl.java)).

**Socket binding**

- Mirra fixed a black screen on a Samsung TV (UN65TU7000FXZA) by binding the RTP and RTCP sockets to the phone's P2P address (192.168.49.1) instead of `0.0.0.0`, together with MPEG-TS table fixes ([Mirra PR #2](https://github.com/BlueCartoonCat/mirra/pull/2)).

### Inferences
- As group owner, the phone has no Network on `p2p-*`, so port 7236 and RTP are not filtered. As group client with `p2p_gc_network_agent` on, the P2P link becomes a tracked Network and the permission would start to matter for target-37 apps.
- Miracast over an existing LAN (MS-MICE) uses `wlan0`, so a target-37 app does need `ACCESS_LOCAL_NETWORK` there.
- Simplest safe choice: target 36 for a sideloaded build. If targeting 37, request `NEARBY_WIFI_DEVICES` and `ACCESS_LOCAL_NETWORK` together.
- The Miracast source is the RTSP **server**. Open the `ServerSocket` on 7236 before calling `connect()`, and always bind media sockets to the P2P interface address.

### Gaps
- Whether `p2p_gc_network_agent` is on in shipping Pixel builds: **UNCONFIRMED**.

## 4. `WifiP2pManager.setWfdInfo`: ordinary app versus shell through Shizuku

### Takeaway
An ordinary app cannot call it. Shell can, from Android 14 onward, because the Shell package has declared `CONFIGURE_WIFI_DISPLAY` since that release. The call must be made from a process running as uid 2000. On Android 17 that process must also identify itself as `com.android.shell`.

### Cited Findings

**Who holds the permission**

- `CONFIGURE_WIFI_DISPLAY` is `signature|knownSigner` in 17 QPR2 ([core manifest](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/core/res/AndroidManifest.xml)) and plain `signature` in 13 ([core manifest 13](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android13-release/core/res/AndroidManifest.xml)). An ordinary app cannot be granted it.

| Release | Shell declares `CONFIGURE_WIFI_DISPLAY`? |
|---|---|
| Android 13 | **No** ([manifest](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android13-release/packages/Shell/AndroidManifest.xml)) |
| Android 14 | Yes, line 589 ([manifest](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android14-release/packages/Shell/AndroidManifest.xml)) |
| Android 15 | Yes, line 609 ([manifest](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android15-release/packages/Shell/AndroidManifest.xml)) |
| Android 16 | Yes, line 620 ([manifest](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/packages/Shell/AndroidManifest.xml)) |
| Android 17 QPR2 | Yes, line 675 ([manifest](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/packages/Shell/AndroidManifest.xml)) |

- The manifest comment gives the reason: `<!-- Permission needed for CTS test - ConcurrencyTest#testP2pSetWfdInfo -->` ([Shell manifest 17](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/packages/Shell/AndroidManifest.xml)).

**What the service checks**

- The manager first makes a binder call, `mService.checkConfigureWifiDisplayPermission()`, then sends `SET_WFD_INFO` over an `AsyncChannel` ([WifiP2pManager](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/heads/android17-qpr2-release/framework/java/android/net/wifi/p2p/WifiP2pManager.java)).
- The state machine checks the uid of the message sender, not a package name or signature ([WifiP2pServiceImpl lines 1539, 2491, 3004, 3431](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/heads/android17-qpr2-release/service/java/com/android/server/wifi/p2p/WifiP2pServiceImpl.java)):

```java
if (!getWfdPermission(message.sendingUid)) {
    loge("No WFD permission, uid = " + message.sendingUid);
    replyToMessage(message, WifiP2pManager.SET_WFD_INFO_FAILED, WifiP2pManager.ERROR);
```

- In 17 QPR2, `getMessenger` also validates the caller's package when the flag `validate_caller_package` is on ([WifiP2pServiceImpl line 1142](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/heads/android17-qpr2-release/service/java/com/android/server/wifi/p2p/WifiP2pServiceImpl.java), [flag](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/heads/android17-qpr2-release/flags/wifi_flags.aconfig)). The Android 16 version has no such check ([android16-release](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/heads/android16-release/service/java/com/android/server/wifi/p2p/WifiP2pServiceImpl.java)):

```java
if (mFeatureFlags.validateCallerPackage()) {
    mWifiPermissionsUtil.checkPackage(uidToUse, packageNameToUse);
}
```

- Mirra hit this as an `AppOpsManager.checkPackage` `SecurityException` on Android 17, and fixed it by wrapping the context identity ([Mirra PR #1](https://github.com/BlueCartoonCat/mirra/pull/1)).

**State lifetime**

- WFD info is stored on the device-wide `mThisDevice.wfdInfo`. It is cleared when Wi-Fi goes off or the last P2P client disconnects ([WifiP2pServiceImpl lines 2140–2150](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/heads/android17-qpr2-release/service/java/com/android/server/wifi/p2p/WifiP2pServiceImpl.java)):

```java
if (isWifiP2pAvailable() && !mDeathDataByBinder.isEmpty()) return;
mThisDevice.wfdInfo = null;
```

**WFD device information value** ([WifiP2pWfdInfo](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/heads/android17-qpr2-release/framework/java/android/net/wifi/p2p/WifiP2pWfdInfo.java))

- `getDeviceInfoHex()` is `String.format(Locale.US, "%04x%04x%04x", mDeviceInfo, mCtrlPort, mMaxThroughput)`.
- `mDeviceInfo` bits: 0–1 device type (0 source, 1 primary sink, 2 secondary sink, 3 source or primary sink); 4–5 session available; 6 service discovery; 7 preferred connectivity; 8 content protection; 9 time sync.
- Source, session available, port 7236, 50 Mbps gives `0010 1c44 0032`.

**Below the framework**

- The AOSP supplicant config has `CONFIG_WIFI_DISPLAY=y` ([android.config line 479](https://android.googlesource.com/platform/external/wpa_supplicant_8/+/refs/heads/android17-qpr2-release/wpa_supplicant/android.config)). The AIDL layer calls `wifi_display_enable` and `wifi_display_subelem_set` ([p2p_iface.cpp](https://android.googlesource.com/platform/external/wpa_supplicant_8/+/refs/heads/android17-qpr2-release/wpa_supplicant/aidl/p2p_iface.cpp)).

**Existing projects that do this through Shizuku**

| Project | Role | Reported working on |
|---|---|---|
| [Mirra](https://github.com/BlueCartoonCat/mirra) (Apache-2.0, v2.5.0, 2026-12-24) | **Source** | Pixel 11 Pro XL, Android 17, build CP4A.261205.008.B2 ([PR #1](https://github.com/BlueCartoonCat/mirra/pull/1)). 1080p60 with audio for 11+ minutes to a Samsung TV ([PR #2](https://github.com/BlueCartoonCat/mirra/pull/2)) |
| [mira-sink](https://github.com/danish9661/mira-sink/issues/1) | Sink | Galaxy Z Fold 8, Android 17 |
| [universal-miracast-sink](https://github.com/FoxLost/universal-miracast-sink/issues/1) | Sink | Android 14, 15 and 16 devices; reported failing on 12 and 13, consistent with the manifest history above |

**Working pattern**, condensed from [WfdShellService.java](https://github.com/BlueCartoonCat/mirra/blob/34792bcaea7b3397462162fa47efca98a1c90232/app/src/main/java/io/github/bluecartooncat/mirra/WfdShellService.java) (runs inside a Shizuku UserService):

```java
Context base = context.createPackageContext("com.android.shell", Context.CONTEXT_IGNORE_SECURITY);
Context shell = new ContextWrapper(base) {
    @Override public Context getApplicationContext() { return this; }
    @Override public String getOpPackageName() { return "com.android.shell"; }   // "root" if uid 0
    @Override public String getPackageName()   { return "com.android.shell"; }
    @Override public String getAttributionTag() { return null; }
    @Override public AttributionSource getAttributionSource() {
        return new AttributionSource.Builder(Process.myUid())
            .setPackageName("com.android.shell").setPid(Process.myPid()).build();  // setPid: API 34+
    }
};
WifiP2pManager m = (WifiP2pManager) shell.getSystemService(Context.WIFI_P2P_SERVICE);
WifiP2pManager.Channel ch = m.initialize(shell, Looper.getMainLooper(), null);
Class<?> t = Class.forName("android.net.wifi.p2p.WifiP2pWfdInfo");
Object info = t.getConstructor().newInstance();
t.getMethod("setEnabled", boolean.class).invoke(info, true);
t.getMethod("setDeviceType", int.class).invoke(info, 0);           // DEVICE_TYPE_WFD_SOURCE
t.getMethod("setSessionAvailable", boolean.class).invoke(info, true);
t.getMethod("setControlPort", int.class).invoke(info, 7236);
t.getMethod("setMaxThroughput", int.class).invoke(info, 50);
WifiP2pManager.class.getMethod("setWfdInfo", WifiP2pManager.Channel.class, t,
    WifiP2pManager.ActionListener.class).invoke(m, ch, info, listener);
```

**Possible alternative**

- `setVendorElements` (API 33+) accepts only elements with ID 221 and applies them during `p2pFind` ([WifiP2pServiceImpl lines 9008–9054](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/heads/android17-qpr2-release/service/java/com/android/server/wifi/p2p/WifiP2pServiceImpl.java)). It needs `OVERRIDE_WIFI_CONFIG`, which is `signature|privileged|knownSigner` ([core manifest](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/core/res/AndroidManifest.xml)), so it is also shell-only.

### Inferences
- `ShizukuBinderWrapper` around `IWifiP2pManager` is not enough. It relays only the binder call, while `SET_WFD_INFO` travels over a separate Messenger whose sender uid would still be the app's. Use a UserService.
- Because WFD info is device-wide, only this one call has to run as shell. Discovery, connection, RTSP and streaming can stay in the app, as Mirra does.
- Keep the UserService and its channel alive for the whole session, and set WFD info again after Wi-Fi is toggled.
- On Android 13 the only route is root or a system-signed app.
- Without WFD info the phone looks like a plain Wi-Fi Direct device. Many sinks probably ignore or refuse it, but no test was found: **UNCONFIRMED**.

### Gaps
- Reports of a working source on Pixel 6–10 were not found. Only the Pixel 11 Pro XL is documented.
- Whether each Pixel's shipped supplicant matches the AOSP config: **UNCONFIRMED** beyond that report.
- Sending the WFD element through `setVendorElements`: untested, **UNCONFIRMED**.

## 5. Shizuku: version, API, hidden APIs, Android 16/17, starting without a PC

### Takeaway
Use API 13.1.5 and a UserService. The library is stable, but the official manager app has had no release since May 2025 and has open Android 17 problems. Test against a maintained fork as well.

### Cited Findings

**Versions**

- `dev.rikka.shizuku:api` and `:provider` latest is **13.1.5** ([Maven Central](https://repo1.maven.org/maven2/dev/rikka/shizuku/api/maven-metadata.xml)).
- Official manager latest is v13.6.0, 2025-05-25 ([releases](https://github.com/RikkaApps/Shizuku/releases)).
- Fork [thedjchi/Shizuku](https://github.com/thedjchi/Shizuku/releases) v13.7.0-thedjchi, 2026-07-02, lists Android 17 support. Mirra's Android 17 test used [Shizuku-Next](https://github.com/jyotidwi/Shizuku-Nxt) 14.0.47-next ([Mirra PR #1](https://github.com/BlueCartoonCat/mirra/pull/1)).

**Setup** ([Shizuku-API README](https://github.com/RikkaApps/Shizuku-API/blob/master/README.md))

```xml
<provider android:name="rikka.shizuku.ShizukuProvider"
    android:authorities="${applicationId}.shizuku"
    android:enabled="true" android:exported="true" android:multiprocess="false"
    android:permission="android.permission.INTERACT_ACROSS_USERS_FULL" />
```

- Permission: `Shizuku.checkSelfPermission()`, `Shizuku.requestPermission(code)`, `Shizuku.addRequestPermissionResultListener(...)`. `Shizuku.getUid()` returns 2000 for ADB or 0 for root.
- UserService: `Shizuku.bindUserService(new UserServiceArgs(componentName).daemon(false).tag(...).version(n).processNameSuffix(...), connection)`. The class must implement `IBinder`. The destroy transaction code is 16777115 (written as 16777114 in AIDL).
- README: "There are no restrictions on non-SDK APIs in the user service process. However, the User Service process is not a valid Android application process", so calls such as `registerReceiver` and `getContentResolver` will not work there.
- `unbindUserService` does not kill the process; exit from the destroy transaction. Bump `version` to replace a running service after an update. Set `tag`, because the class name is unstable after R8.

**UserService or ShizukuBinderWrapper**

- The UserService process calls `ActivityThread.systemMain().getSystemContext()`, loads your APK's class, and passes a `Context` if the class has a `Context` constructor ([UserService.java](https://github.com/RikkaApps/Shizuku-API/blob/master/server-shared/src/main/java/rikka/shizuku/server/UserService.java)).
- `ShizukuBinderWrapper` only forwards `transact()` calls to the Shizuku server ([ShizukuBinderWrapper.java](https://github.com/RikkaApps/Shizuku-API/blob/master/api/src/main/java/rikka/shizuku/ShizukuBinderWrapper.java)).
- For hidden APIs in the app process, `org.lsposed.hiddenapibypass:hiddenapibypass` 6.2 is current ([Maven Central](https://repo1.maven.org/maven2/org/lsposed/hiddenapibypass/hiddenapibypass/maven-metadata.xml)), and its README claims support through Android 17 ([repo](https://github.com/LSPosed/AndroidHiddenApiBypass)).

**Starting without a PC**

- Android 11+ can start Shizuku through on-device wireless debugging. It must be started again after each reboot ([Shizuku setup guide](https://shizuku.rikka.app/guide/setup/)).

**Android 17 problems**

- Crash when opening the wireless-debugging dialog: writing the ADB settings now needs `MANAGE_DEBUGGING`. Reported on a Pixel 9 Pro beta. Workaround given: `adb shell pm revoke moe.shizuku.privileged.api android.permission.WRITE_SECURE_SETTINGS` ([issue #2869](https://github.com/RikkaApps/Shizuku/issues/2869), [PR #2872](https://github.com/RikkaApps/Shizuku/pull/2872)).
- Broader Android 17 support is an open pull request ([PR #2843](https://github.com/RikkaApps/Shizuku/pull/2843)).
- A "Choose a device to connect" picker appears repeatedly on wireless start, because `ACCESS_LOCAL_NETWORK` is not requested ([thedjchi issue #302](https://github.com/thedjchi/Shizuku/issues/302), Samsung S24 Ultra).
- Google has discussed limiting on-device ADB connections; this is a discussion, not a shipped change ([Android Authority](https://www.androidauthority.com/google-android-on-device-adb-changes-discussion-3691371/)).

**Changes affecting reflection at target 37**

- `static final` fields can no longer be modified by reflection, and native libraries loaded with `System.load()` must be read-only ([behavior changes, target 17](https://developer.android.com/about/versions/17/behavior-changes-17)).

### Inferences
- Move data between the app and the UserService with binder calls and `ParcelFileDescriptor` pipes or socket pairs. Avoid TCP on loopback, given Android 17's loopback permission work.
- Put only `setWfdInfo` and optional muted audio or direct capture in the UserService. If Shizuku is missing, the app can still offer LAN-based modes.

### Gaps
- Whether official v13.6.0 starts reliably on stable Android 17 on Pixels: **UNCONFIRMED**.
- The on-device ADB change could remove the no-PC route later; no date found.

## 6. MediaCodec low-latency H.264 on Google Tensor

### Takeaway
Pixel 6–9 use `c2.exynos.h264.encoder`; Pixel 10 reports `c2.google.avc.encoder`. Choose through `MediaCodecList`, never by name. 1080p60 is well within declared limits. Treat latency, header-prepend and intra-refresh keys as optional.

### Cited Findings

**Encoder by device**

| Pixel | Encoder | Declared limits | Source type |
|---|---|---|---|
| 6 (gs101) | `c2.exynos.h264.encoder` | 3840x2160, 120 Mbps, 2x2 alignment, 4K120 performance point; VBR, CBR, CBR-FD | [AOSP XML](https://android.googlesource.com/device/google/gs101/+/refs/heads/android15-release/media_codecs_aosp_c2.xml) |
| 9 (zumapro) | `c2.exynos.h264.encoder` | 7680x4320, 240 Mbps | [AOSP XML](https://android.googlesource.com/device/google/zumapro/+/refs/heads/android15-qpr2-release/media_codecs_aosp_c2.xml) |
| 10 (Tensor G5) | `c2.google.avc.encoder` | 1080p60 WebRTC ran at 55–59 fps with a 21–32 ms pipeline on a Pixel 10 Pro Fold | Third-party report: [ScreenCast PR #9](https://github.com/bearyjd/ScreenCast/pull/9) |
| 11 (Tensor G6) | **UNCONFIRMED** | Mirra works on a Pixel 11 Pro XL | [Mirra PR #1](https://github.com/BlueCartoonCat/mirra/pull/1) |

- The performance XML lists 58–99 fps at 1080p for `c2.exynos.h264.encoder` on [gs101](https://android.googlesource.com/device/google/gs101/+/refs/heads/android15-release/media_codecs_performance_c2.xml) and [zuma](https://android.googlesource.com/device/google/zuma/+/refs/heads/android15-release/media_codecs_performance_c2.xml).
- The AVC entry for gs101 lists no `intra-refresh` feature ([AOSP XML lines 144–158](https://android.googlesource.com/device/google/gs101/+/refs/heads/android15-release/media_codecs_aosp_c2.xml)).
- One Android Auto project reported a head unit that failed with `c2.google.avc.encoder` output but worked with the software encoder ([AARE PR #439](https://github.com/prototux/AARE/pull/439)).

**What each key does (Android 17 QPR2)**

| Key | Behaviour | Source |
|---|---|---|
| `KEY_LATENCY` | Encoder latency in frames; ignored if unsupported. Read the output format to see the real value | [MediaFormat](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/media/java/android/media/MediaFormat.java) |
| `KEY_LOW_LATENCY` | Decoder only | [CCodecConfig](https://android.googlesource.com/platform/frameworks/av/+/refs/heads/android17-qpr2-release/media/codec2/sfplugin/CCodecConfig.cpp) |
| `KEY_PRIORITY` | 0 is real time | [MediaFormat](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/media/java/android/media/MediaFormat.java) |
| `KEY_REPEAT_PREVIOUS_FRAME_AFTER` | Microseconds, `long`; repeats the last frame once | [MediaFormat](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/media/java/android/media/MediaFormat.java) |
| `KEY_MAX_FPS_TO_ENCODER` | `float`; drops frames above the rate | [MediaFormat](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/media/java/android/media/MediaFormat.java) |
| `KEY_PREPEND_HEADER_TO_SYNC_FRAMES` | Unsupported → `configure()` fails: `ALOGE("Failed to set KEY_PREPEND_HEADER_TO_SYNC_FRAMES"); return BAD_VALUE;` | [CCodec.cpp line 1926](https://android.googlesource.com/platform/frameworks/av/+/refs/heads/android17-qpr2-release/media/codec2/sfplugin/CCodec.cpp) |
| `KEY_MAX_B_FRAMES` | Default 0 | [MediaFormat](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/media/java/android/media/MediaFormat.java) |
| `KEY_INTRA_REFRESH_PERIOD` | Ignored unless the codec has `FEATURE_IntraRefresh` | [MediaFormat](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/media/java/android/media/MediaFormat.java) |
| `PARAMETER_KEY_VIDEO_BITRATE` (`"video-bitrate"`) | Runtime bitrate, via `setParameters()`; `KEY_BIT_RATE` applies only at configure | [CCodecConfig](https://android.googlesource.com/platform/frameworks/av/+/refs/heads/android17-qpr2-release/media/codec2/sfplugin/CCodecConfig.cpp) |
| `PARAMETER_KEY_REQUEST_SYNC_FRAME` (`"request-sync"`) | Requests a sync frame at runtime | [CCodecConfig](https://android.googlesource.com/platform/frameworks/av/+/refs/heads/android17-qpr2-release/media/codec2/sfplugin/CCodecConfig.cpp) |

**What shipping code sets**

- scrcpy v5.2: bitrate, frame rate 60, `COLOR_FormatSurface`, limited range, I-frame interval 10 s, repeat after 100,000 µs, priority 0, latency 1, optional `max-fps-to-encoder` ([SurfaceEncoder.java lines 316–354](https://github.com/Genymobile/scrcpy/blob/v5.2/server/src/main/java/com/genymobile/scrcpy/video/SurfaceEncoder.java)).
- Mirra: 12 Mbps for 1080p clamped to the codec's range, I-frame interval 1 s, and explicit `KEY_PROFILE` and `KEY_LEVEL` from negotiation. It sets none of the latency, priority or repeat keys ([RTPStreamer.java](https://github.com/BlueCartoonCat/mirra/blob/34792bcaea7b3397462162fa47efca98a1c90232/app/src/main/java/io/github/bluecartooncat/mirra/RTPStreamer.java)).
- Mirra picks an encoder by looping over `MediaCodecList.REGULAR_CODECS` and checking `areSizeAndRateSupported()` plus `profileLevels` ([VideoNegotiator.java](https://github.com/BlueCartoonCat/mirra/blob/34792bcaea7b3397462162fa47efca98a1c90232/app/src/main/java/io/github/bluecartooncat/mirra/VideoNegotiator.java)).

**Known problems**

- The Exynos encoder can stop producing frames in standby ([scrcpy #5218](https://github.com/Genymobile/scrcpy/issues/5218)).
- Mirroring stalls on a Pixel 6a with Android 17: open ([scrcpy #7164](https://github.com/Genymobile/scrcpy/issues/7164)).

### Inferences
- Suggested start: `COLOR_FormatSurface`, 1920x1080, 60 fps, CBR 10–15 Mbps, I-frame interval 1–2 s, latency 1, priority 0, max B-frames 0, repeat-previous 100,000 µs, max-fps-to-encoder 60.0f.
- Try `KEY_PREPEND_HEADER_TO_SYNC_FRAMES = 1`. If `configure()` throws, retry without it and prepend the `BUFFER_FLAG_CODEC_CONFIG` bytes (SPS/PPS) to each key frame yourself.
- WFD's Constrained Baseline maps to `AVCProfileConstrainedBaseline`, Constrained High to `AVCProfileConstrainedHigh`. If a codec lists only plain Baseline or High, request that and check the SPS constraint flags in the output.
- On `wfd_idr_request`, call `setParameters` with `"request-sync" = 0`.
- Hold a wake lock and keep the display on, given the standby issue.

### Gaps
- Actual `profileLevels` lists, and which optional keys each Tensor encoder honours: **UNCONFIRMED**. Dump `MediaCodecInfo` on each target phone.
- Device XML for Pixel 7 and 8 AVC limits was not read; only the Pixel 8 performance file was.

## 7. Toolchain versions, December 2026

### Takeaway
AGP 9.5.3, Gradle 9.6.0 or newer, Kotlin 2.5.0, JDK 17, compileSdk 37 (minor 2 if you need 37.2 APIs). Use targetSdk 36 for a sideloaded app that wants to avoid the local network prompt.

### Cited Findings

| Tool | Stable | Notes | Source |
|---|---|---|---|
| Android Gradle Plugin | 9.5.3 | 9.6.0-rc01 and 9.7.0-alpha01 are previews | [Google Maven](https://dl.google.com/dl/android/maven2/com/android/tools/build/gradle/maven-metadata.xml) |
| Gradle | 9.9.4 current | AGP 9.5 minimum is 9.6.0 | [Gradle](https://services.gradle.org/versions/current), [AGP table](https://developer.android.com/build/releases/about-agp) |
| Kotlin | 2.5.0 | 2.5.20-Beta1 is a preview | [Maven Central](https://repo1.maven.org/maven2/org/jetbrains/kotlin/kotlin-gradle-plugin/maven-metadata.xml) |
| JDK | 17 | Minimum and default for AGP 9.5 | [AGP release notes](https://developer.android.com/build/releases/gradle-plugin) |
| SDK platform | 37.0, 37.1, 37.2 | 38.0 is in beta | [SDK repository](https://dl.google.com/android/repository/repository2-3.xml) |
| Build tools | 37.0.0 | AGP 9.5 defaults to 36.0.0 | [SDK repository](https://dl.google.com/android/repository/repository2-3.xml), [AGP release notes](https://developer.android.com/build/releases/gradle-plugin) |

- Minimum AGP per API level: 37.2 needs 9.4.0, 37.1 needs 9.3.1, 37.0 needs 9.1.1, 36 needs 8.9.1 ([AGP table](https://developer.android.com/build/releases/about-agp)).
- Reference build: scrcpy v5.2 uses compileSdk 37 with minor 2, targetSdk 37, AGP 9.5.3, Gradle 9.6.0, build tools 37.0.0 ([scrcpy v5.2](https://github.com/Genymobile/scrcpy/tree/v5.2)).
- Mirra uses targetSdk 36 and minSdk 28 ([app build file](https://github.com/BlueCartoonCat/mirra/tree/34792bcaea7b3397462162fa47efca98a1c90232/app)).
- Android 17 QPR2 is a minor SDK release (37.2) with "no planned behavior changes" ([QPR2 notes](https://developer.android.com/about/versions/17/qpr2/release-notes)). It reached Pixels in November 2026 ([9to5Google](https://9to5google.com/2026/11/10/android-17-qpr2-pixel/)); that date comes from a search summary, not a full read of the article.

### Inferences
- Use minSdk 34 if the Shizuku WFD path is mandatory, since shell lacks the permission on 13. Use minSdk 33 if Android 13 should still get LAN modes.
- Pin Gradle 9.6.0 to match AGP's tested default unless a newer version is needed.

### Gaps
- A complete build with this exact set was not run.
