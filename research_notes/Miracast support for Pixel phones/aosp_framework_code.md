# AOSP Wi-Fi Display SOURCE path: what exists, what is gone (Android 13 to 17 QPR2)

## Key Question 0: Which releases and branches were read, and which is "current"?

### Takeaway
Android 17 is public. The newest public code is `android-17.0.0_r2`, which matches `android17-qpr2-release` for every display file compared. AOSP `main` is stale (frozen March 2025), so do not treat it as current.

### Cited Findings
- `android-latest-release` manifest has `<default revision="android17-qpr2-release"`, commit message "Update android-latest-release to android17-qpr2-release", 2026-11-24 — [manifest](https://android.googlesource.com/platform/manifest/+/refs/heads/android-latest-release/default.xml)
- `android-17.0.0_r1` manifest is dated 2026-06-16, `android-17.0.0_r2` 2026-12-01, `android-16.0.0_r4` 2025-12-02 — [manifest refs](https://android.googlesource.com/platform/manifest/+refs)
- frameworks/base heads: `android-17.0.0_r1` = `android17-release` (94b4c163b7df), `android-16.0.0_r4` = `android16-qpr2-release` (45034f0663f9), `android-16.0.0_r3` = `android16-qpr1-release` (33b96ce8a122) — [frameworks/base refs](https://android.googlesource.com/platform/frameworks/base/+refs)
- frameworks/base `main` head is dated 2025-03-26 (1cdfff555f4a) — [main log](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main)

Tags read, and the labels used below:

| Label | Tag |
|---|---|
| 13 | `android-13.0.0_r84` |
| 14 | `android-14.0.0_r75` (plus `_r1` for Shell and core/res) |
| 15 | `android-15.0.0_r36` (plus `_r1`, `_r20` for Shell) |
| 16 / 16 QPR2 | `android-16.0.0_r4` (plus `_r1`, `_r3` for Shell) |
| 17 | `android-17.0.0_r1` |
| 17 QPR2 | `android-17.0.0_r2` |

### Inferences
- `android-17.0.0_r2` is the 17 QPR2 release: the display-service files downloaded from the tag and from `android17-qpr2-release` are byte-identical.

### Gaps
- Googlesource `+log` pages for files returned "403: Please sign in to view the history pages", so the commits, bug numbers and authors behind the 17 QPR2 controller rewrite are UNCONFIRMED. The changes themselves were read by diffing tags.

## Key Question 1: How is WifiDisplayAdapter gated, and which permission does each binder call need?

### Takeaway
The gate is the same from 13 to 17 QPR2: `config_enableWifiDisplay` (AOSP default `false`) OR `persist.debug.wfd.enable == 1`, and not safe mode. There is no aconfig flag. Every control call needs `CONFIGURE_WIFI_DISPLAY`, except disconnect and get-status. On user builds adb shell cannot set the property.

### Cited Findings
- Gate, 17 QPR2, `DisplayManagerService.java` line 2872 — [DisplayManagerService.java, android-17.0.0_r2](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/DisplayManagerService.java)
```java
private void registerWifiDisplayAdapterLocked() {
    if (mContext.getResources().getBoolean(
            com.android.internal.R.bool.config_enableWifiDisplay)
            || SystemProperties.getInt(FORCE_WIFI_DISPLAY_ENABLE, -1) == 1) {
        mWifiDisplayAdapter = new WifiDisplayAdapter(
                mSyncRoot, mContext, mHandler, mDisplayDeviceRepo,
                mPersistentDataStore);
        registerDisplayAdapterLocked(mWifiDisplayAdapter);
    }
}
```
- Property name and comment, line 326: "When this system property is set to 0, WFD is forcibly disabled on boot. When this system property is set to 1, WFD is forcibly enabled on boot. Otherwise WFD is enabled according to the value of config_enableWifiDisplay." `FORCE_WIFI_DISPLAY_ENABLE = "persist.debug.wfd.enable"` — [same file](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/DisplayManagerService.java)
- The condition is the same in 13, 14, 15, 16 QPR2 and 17. Only the constructor arguments differ (`mFlags` passed in 14 to 17.0.0_r1) — [13](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-13.0.0_r84/services/core/java/com/android/server/display/DisplayManagerService.java), [16 QPR2](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r4/services/core/java/com/android/server/display/DisplayManagerService.java)
- Outer gate: `shouldRegisterNonEssentialDisplayAdaptersLocked()` returns `!mSafeMode` — [same file](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/DisplayManagerService.java)
- AOSP default: `<bool name="config_enableWifiDisplay">false</bool>` (config.xml line 3629), and `config_wifiDisplaySupportsProtectedBuffers` is `false` (line 3704) — [config.xml, android-17.0.0_r2](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/res/res/values/config.xml)
- The adapter constructor throws `RuntimeException("WiFi display was requested, but there is no WiFi Direct feature")` if `FEATURE_WIFI_DIRECT` is missing — [WifiDisplayAdapter.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/WifiDisplayAdapter.java)
- A second, runtime gate: `Settings.Global.WIFI_DISPLAY_ON` = `"wifi_display_on"`, default false (`def_wifi_display_on`) — [Settings.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/java/android/provider/Settings.java), [defaults.xml](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/packages/SettingsProvider/res/values/defaults.xml)
- **SELinux:** `persist.debug.` is labelled `persist_debug_prop`, and shell may only set it on debug builds: ``userdebug_or_eng(`set_prop(shell, persist_debug_prop)')`` (shell.te line 253 in 17 QPR2, 239 in 16 QPR2) — [shell.te](https://android.googlesource.com/platform/system/sepolicy/+/refs/tags/android-17.0.0_r2/private/shell.te), [property_contexts](https://android.googlesource.com/platform/system/sepolicy/+/refs/tags/android-17.0.0_r2/private/property_contexts)
- If the adapter is not registered, connect/scan/disconnect are silent no-ops (`if (mWifiDisplayAdapter != null)`) and `getWifiDisplayStatusInternal` returns `new WifiDisplayStatus()` (feature state UNAVAILABLE) — [DisplayManagerService.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/DisplayManagerService.java), [WifiDisplayStatus.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/java/android/hardware/display/WifiDisplayStatus.java)

Binder permissions, 17 QPR2 — [DisplayManagerService.java lines 6301-6440](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/DisplayManagerService.java), [IDisplayManager.aidl](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/java/android/hardware/display/IDisplayManager.aidl):

| `IDisplayManager` call | Check |
|---|---|
| `startWifiDisplayScan()` | `CONFIGURE_WIFI_DISPLAY`; the AIDL comment adds "The process must have previously registered a callback" |
| `stopWifiDisplayScan()` | `CONFIGURE_WIFI_DISPLAY` |
| `connectWifiDisplay(String address)` | `CONFIGURE_WIFI_DISPLAY`; null address throws `IllegalArgumentException` |
| `disconnectWifiDisplay()` | none ("Any app can request disconnection") |
| `renameWifiDisplay(String, String)` | `CONFIGURE_WIFI_DISPLAY` |
| `forgetWifiDisplay(String)` | `CONFIGURE_WIFI_DISPLAY` |
| `pauseWifiDisplay()`, `resumeWifiDisplay()` | `CONFIGURE_WIFI_DISPLAY` |
| `getWifiDisplayStatus()` | none, but device addresses are hidden from some callers. 16 QPR2: visible only with `ACCESS_FINE_LOCATION`. 17 and later: visible to SYSTEM_UID or holders of `CONFIGURE_WIFI_DISPLAY` or `ACCESS_FINE_LOCATION`. 15 and earlier: not hidden |

- 13 used `enforceCallingOrSelfPermission(CONFIGURE_WIFI_DISPLAY)` for all of these; 14 and 15 mix that with `@EnforcePermission`; 16 and later use `@EnforcePermission` throughout — [13](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-13.0.0_r84/services/core/java/com/android/server/display/DisplayManagerService.java), [15](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-15.0.0_r36/services/core/java/com/android/server/display/DisplayManagerService.java), [16 QPR2](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r4/services/core/java/com/android/server/display/DisplayManagerService.java)

### Inferences
- The property is read when adapters are registered at boot, so changing it needs root plus a reboot (or framework restart).
- `settings put global wifi_display_on 1` should work from adb shell, since Shell holds `WRITE_SECURE_SETTINGS`. It does nothing while the adapter is unregistered.

### Gaps
- Whether a shipped Pixel image overrides `config_enableWifiDisplay` in a closed vendor overlay is UNCONFIRMED (see Key Question 6 for public evidence).

## Key Question 2: What is the full WifiDisplayController connect flow, and what does it expect from RemoteDisplay?

### Takeaway
The whole Java control path still exists. It ends in `RemoteDisplay.listen("<p2p-ip>:7236", ...)`, which today always throws. The controller was unchanged from 14 to 17.0.0_r1, but **17 QPR2 rewrote its P2P channel lifecycle**, so hooks must handle both variants.

### Cited Findings
Constants — [WifiDisplayController.java, android-17.0.0_r2](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/WifiDisplayController.java):
```java
private static final int DEFAULT_CONTROL_PORT = 7236;
private static final int MAX_THROUGHPUT = 50;
private static final int CONNECTION_TIMEOUT_SECONDS = 30;
private static final int RTSP_TIMEOUT_SECONDS = 30;
private static final int RTSP_TIMEOUT_SECONDS_CERT_MODE = 120;
private static final int DISCOVER_PEERS_INTERVAL_MILLIS = 10000;
private static final int CONNECT_MAX_RETRIES = 3;
private static final int CONNECT_RETRY_DELAY_MILLIS = 500;
```
Flow (all from the same file, 17 QPR2 line numbers):

1. **WFD info**, `updateWfdEnableState()` line 367, when `mWifiDisplayOnSetting && mWifiP2pEnabled`:
```java
WifiP2pWfdInfo wfdInfo = new WifiP2pWfdInfo();
wfdInfo.setEnabled(true);
wfdInfo.setDeviceType(WifiP2pWfdInfo.DEVICE_TYPE_WFD_SOURCE);
wfdInfo.setSessionAvailable(true);
wfdInfo.setControlPort(DEFAULT_CONTROL_PORT);
wfdInfo.setMaxThroughput(MAX_THROUGHPUT);
mWifiP2pManager.setWfdInfo(mWifiP2pChannel, wfdInfo, new ActionListener() {...
```
   Success sets `mWfdEnabled = true`.
2. **Discovery**: `discoverPeers()`, then `requestPeers()`, repeated every 10 s. A peer counts only if `wfdInfo != null && wfdInfo.isEnabled() && isPrimarySinkDeviceType(...)`, i.e. `DEVICE_TYPE_PRIMARY_SINK` or `DEVICE_TYPE_SOURCE_OR_PRIMARY_SINK`.
3. **Connect**: `requestConnect(address)` only matches devices already in `mAvailableWifiDisplayPeers`. `connect()` (line 647) returns early if `!mWfdEnabled` ("Ignoring request to connect to Wifi display because the  feature is currently disabled").
4. **Group formation**, `updateConnection()` step 5: WPS is the `WIFI_DISPLAY_WPS_CONFIG` override if set, else PBC if the peer supports it, else KEYPAD if the peer supports display, else DISPLAY. Then:
```java
config.deviceAddress = mConnectingDevice.deviceAddress;
// Helps with STA & P2P concurrency
config.groupOwnerIntent = WifiP2pConfig.GROUP_OWNER_INTENT_MIN;
```
   `connect()` success only starts the 30 s `mConnectionTimeout`; the real signal is `WIFI_P2P_CONNECTION_CHANGED_ACTION`, then `requestGroupInfo()`. The group must contain the target device or the attempt is aborted.
5. **Interface address**, `getInterfaceAddress(WifiP2pGroup)` line 1192: first `Inet4Address` of `NetworkInterface.getByName(info.getInterface())`. IPv4 only.
6. **Port**, `getPortNumber()` line 1215: 7236, except device names matching `DIRECT-*Broadcom`, which get 8554 ("These dongles ignore the port we broadcast in our WFD IE").
7. **Listen**, step 6:
```java
mWifiP2pManager.setMiracastMode(WifiP2pManager.MIRACAST_SOURCE);
final String iface = addr.getHostAddress() + ":" + port;
mRemoteDisplay = RemoteDisplay.listen(iface, new RemoteDisplay.Listener() {
    onDisplayConnected(Surface surface, int width, int height, int flags, int session)
    onDisplayDisconnected()
    onDisplayError(int error)
}, mHandler, mContext.getOpPackageName());
mHandler.postDelayed(mRtspTimeout, rtspTimeout * 1000);
```
8. **Connected**: `onDisplayConnected` leads to `advertiseDisplay()`, then `WifiDisplayAdapter.addDisplayDeviceLocked()`, which calls `DisplayControl.createVirtualDisplay(name, secure)` and renders into the supplied Surface at a fixed 60 Hz, with `FLAG_PRESENTATION` and `FLAG_TRUSTED`, plus `FLAG_SECURE` if `DISPLAY_FLAG_SECURE` was passed — [WifiDisplayAdapter.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/WifiDisplayAdapter.java)
9. **Failure**: up to 3 retries (500 ms delay, or immediately after a timeout), then `disconnect()`.

Version differences:
- 14 to 17.0.0_r1: `WifiDisplayController.java` is unchanged. 13 to 14 only added debug logging, a null check on `getWfdInfo()`, and typed `getParcelableExtra` — [14](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-14.0.0_r75/services/core/java/com/android/server/display/WifiDisplayController.java), [17](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r1/services/core/java/com/android/server/display/WifiDisplayController.java)
- **17 QPR2** (1135 to 1312 lines) — [WifiDisplayController.java, android-17.0.0_r2](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/WifiDisplayController.java):
  - The P2P channel is created lazily: `if (!mWifiDisplayOnSetting) return;` and `if (!mScanRequested || mWifiP2pChannel != null) return;`
  - New field `mWfdInfoSetOnChannelReady`: WFD info is deferred until the channel exists.
  - New `destroyWifiP2pChannel()`, called after disconnect, on stop-scan when idle, and when the setting is turned off.
  - New `handlePreExistingConnection()`, which reuses or removes an already connected group.

`android.media.RemoteDisplay` (`@hide`), identical in 13, 14, 15, 16 QPR2 and 17; 17 QPR2 only swaps the `@hide` javadoc for an `@Hide` annotation — [RemoteDisplay.java, android-17.0.0_r2](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/media/java/android/media/RemoteDisplay.java):
```java
public static final int DISPLAY_FLAG_SECURE = 1 << 0;
public static final int DISPLAY_ERROR_UNKOWN = 1;              // sic
public static final int DISPLAY_ERROR_CONNECTION_DROPPED = 2;

public static RemoteDisplay listen(String iface, Listener listener, Handler handler, String opPackageName)
public void dispose()
public void pause()
public void resume()

private native long nativeListen(String iface, String opPackageName);
private native void nativeDispose(long ptr);
private native void nativePause(long ptr);
private native void nativeResume(long ptr);

// Called from native.
private void notifyDisplayConnected(final Surface surface, final int width, final int height, final int flags, final int session)
private void notifyDisplayDisconnected()
private void notifyDisplayError(final int error)

public interface Listener {
    void onDisplayConnected(Surface surface, int width, int height, int flags, int session);
    void onDisplayDisconnected();
    void onDisplayError(int error);
}
```
- JNI signatures: `nativeListen` `(Ljava/lang/String;Ljava/lang/String;)J`; `notifyDisplayConnected` `(Landroid/view/Surface;IIII)V`; `notifyDisplayDisconnected` `()V`; `notifyDisplayError` `(I)V` — [android_media_RemoteDisplay.cpp](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/jni/android_media_RemoteDisplay.cpp)

### Inferences
- **On 17 QPR2, a scan must be active before connecting.** Without `startWifiDisplayScan()` there is no channel, so `mWfdEnabled` stays false and `connect()` is ignored. On 14 to 17.0.0_r1 the channel was created when P2P became enabled.
- With GO intent 0 the sink normally becomes group owner and the phone gets its IP by DHCP. The sink then opens the TCP connection to the phone on the port advertised in the WFD IE.

### Gaps
- None of this flow was run on a device.

## Key Question 3: What is left in frameworks/av, and what happens when listenForRemoteDisplay returns NULL?

### Takeaway
The binder interfaces survive, but the implementation is a stub that logs and returns NULL in every version from 14 to 17 QPR2. Java turns that into an `IllegalStateException` that `WifiDisplayController` does not catch.

### Cited Findings
- Complete current body (`MediaPlayerService.cpp` line 532), same in 14, 15, 16 QPR2, 17 and 17 QPR2 — [17 QPR2](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-17.0.0_r2/media/libmediaplayerservice/MediaPlayerService.cpp), [16 QPR2](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-16.0.0_r4/media/libmediaplayerservice/MediaPlayerService.cpp), [14](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-14.0.0_r75/media/libmediaplayerservice/MediaPlayerService.cpp)
```cpp
sp<IRemoteDisplay> MediaPlayerService::listenForRemoteDisplay(
        const String16 &/*opPackageName*/,
        const sp<IRemoteDisplayClient>& /*client*/,
        const String8& /*iface*/) {
    ALOGE("listenForRemoteDisplay is no longer supported!");

    return NULL;
}
```
- JNI on NULL logs "Media player service rejected request to listen for remote display '%s'." and returns 0 — [android_media_RemoteDisplay.cpp](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/jni/android_media_RemoteDisplay.cpp)
- Java then throws (`startListening`) — [RemoteDisplay.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/media/java/android/media/RemoteDisplay.java)
```java
mPtr = nativeListen(iface, mOpPackageName);
if (mPtr == 0) {
    throw new IllegalStateException("Could not start listening for "
            + "remote display connection on \"" + iface + "\"");
}
```
- The call site has no try/catch, and the controller runs on `new DisplayManagerHandler(DisplayThread.get().getLooper())` inside system_server — [WifiDisplayController.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/WifiDisplayController.java), [DisplayManagerService.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/DisplayManagerService.java)
- The default handler logs `*** FATAL EXCEPTION IN SYSTEM PROCESS: <thread>` for uncaught exceptions in system_server, then `KillApplicationHandler` ends the process — [RuntimeInit.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/java/com/android/internal/os/RuntimeInit.java)

Interfaces that still exist:

| Interface | Descriptor | Transaction codes (FIRST_CALL = 1) |
|---|---|---|
| `IMediaPlayerService` (service `media.player`) | `android.media.IMediaPlayerService` | `LISTEN_FOR_REMOTE_DISPLAY` = 6; data is token, String16 opPackageName, strong binder client, String8 iface; reply is a strong binder |
| `IRemoteDisplay` | `android.media.IRemoteDisplay` | `DISPOSE`=1, `PAUSE`=2, `RESUME`=3; reply int32 |
| `IRemoteDisplayClient` | `android.media.IRemoteDisplayClient` | `ON_DISPLAY_CONNECTED`=1, `ON_DISPLAY_DISCONNECTED`=2, `ON_DISPLAY_ERROR`=3, and from 17 `ON_DISPLAY_CONNECTED_SURFACE`=4; all oneway |

- Sources: [IMediaPlayerService.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-17.0.0_r2/media/libmedia/IMediaPlayerService.cpp), [IRemoteDisplay.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-17.0.0_r2/media/libmedia/IRemoteDisplay.cpp), [IRemoteDisplayClient.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-17.0.0_r2/media/libmedia/IRemoteDisplayClient.cpp)
- **ABI break in 17:** through 16 QPR2 the client method is `onDisplayConnected(const sp<IGraphicBufferProducer>& bufferProducer, uint32_t width, uint32_t height, uint32_t flags, uint32_t session)`. In 17 the first argument is `const sp<MediaSurfaceType>& surface`. With `COM_ANDROID_GRAPHICS_LIBGUI_FLAGS(WB_MEDIA_MIGRATION)` the proxy sends a `view::Surface` parcelable with code 4, otherwise an IGBP binder with code 1. The receiver accepts both — [16 QPR2 header](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-16.0.0_r4/media/libmedia/include/media/IRemoteDisplayClient.h), [17 QPR2 header](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-17.0.0_r2/media/libmedia/include/media/IRemoteDisplayClient.h), [17 QPR2 cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-17.0.0_r2/media/libmedia/IRemoteDisplayClient.cpp)
- `libmediaplayerservice` has no `RemoteDisplay.cpp` or `HDCP.cpp`, and `libstagefright` has no `wifi-display` directory in 17 QPR2 — [libmediaplayerservice](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-17.0.0_r2/media/libmediaplayerservice/), [libstagefright](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-17.0.0_r2/media/libstagefright/)

### Inferences
- **Forcing `persist.debug.wfd.enable=1` and connecting to a sink on an unmodified build should crash system_server** (soft reboot) as soon as the P2P group forms. This follows from the code; it was not tested.
- Missing pieces a compatibility layer must supply: the RTSP/WFD capability negotiation, the encoder and MPEG-TS/RTP sender, audio capture, HDCP, and the Surface handed to `onDisplayConnected`.

### Gaps
- Whether `WB_MEDIA_MIGRATION` is enabled in shipped Pixel 17 builds is UNCONFIRMED.
- When the implementation was deleted was not researched here (older history).

## Key Question 4: Wi-Fi module APIs, and would uid 2000 (shell) or root be accepted for SET_WFD_INFO?

### Takeaway
Yes by code, on Android 14 and later. `SET_WFD_INFO` is authorised only by whether the sending uid holds `CONFIGURE_WIFI_DISPLAY`; no package name or attribution is checked for that message. Shell holds the permission from Android 14, and root passes every permission check. Discovery and connect also need a valid package name and AttributionSource.

### Cited Findings
API status:

| API | Status | Permission |
|---|---|---|
| `WifiP2pManager.setWfdInfo(Channel, WifiP2pWfdInfo, ActionListener)` | `@SystemApi` in API 30 and still in Android 13; **public from API 34** | `CONFIGURE_WIFI_DISPLAY` |
| `WifiP2pManager.setWFDInfo(...)` (old spelling) | `@Hide`, `@UnsupportedAppUsage(maxTargetSdk = R)` | same |
| `WifiP2pManager.setMiracastMode(int)` | `@SystemApi` (API 30 to 17 QPR2); `MIRACAST_DISABLED`=0, `MIRACAST_SOURCE`=1, `MIRACAST_SINK`=2 | `CONFIGURE_WIFI_DISPLAY` |
| `WifiP2pWfdInfo` (class) | public from API 30 | none |
| `WifiP2pDevice.getWfdInfo()` | public from API 30, `@Nullable` | none itself; peers come from `requestPeers()` |

- Sources: [WifiP2pManager.java, android11-release](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android11-release/wifi/java/android/net/wifi/p2p/WifiP2pManager.java), [Wi-Fi module system-current.txt, 13](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-13.0.0_r84/framework/api/system-current.txt), [Wi-Fi module current.txt, 14](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-14.0.0_r75/framework/api/current.txt), [current.txt, 17 QPR2](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/framework/api/current.txt), [API 30 public](https://android.googlesource.com/platform/prebuilts/sdk/+/refs/heads/main/30/public/api/android.txt), [API 34 public](https://android.googlesource.com/platform/prebuilts/sdk/+/refs/heads/main/34/public/api/android.txt)

Authorisation, unchanged from 14 to 17 QPR2 — [WifiP2pServiceImpl.java, 17 QPR2](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/service/java/com/android/server/wifi/p2p/WifiP2pServiceImpl.java), [14](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-14.0.0_r75/service/java/com/android/server/wifi/p2p/WifiP2pServiceImpl.java):
```java
private boolean getWfdPermission(int uid) {
    WifiPermissionsWrapper wifiPermissionsWrapper = mWifiInjector.getWifiPermissionsWrapper();
    return wifiPermissionsWrapper.getUidPermission(
            android.Manifest.permission.CONFIGURE_WIFI_DISPLAY, uid)
            != PackageManager.PERMISSION_DENIED;
}
...
case WifiP2pManager.SET_WFD_INFO:
{
    WifiP2pWfdInfo d = (WifiP2pWfdInfo) message.obj;
    if (!getWfdPermission(message.sendingUid)) {
        loge("No WFD permission, uid = " + message.sendingUid);
        replyToMessage(message, WifiP2pManager.SET_WFD_INFO_FAILED, WifiP2pManager.ERROR);
    } else if (d != null && setWfdInfo(d)) {
        replyToMessage(message, WifiP2pManager.SET_WFD_INFO_SUCCEEDED);
```
- `SET_WFD_INFO = BASE + 59`, failed `+60`, succeeded `+61`. The client also calls `mService.checkConfigureWifiDisplayPermission()` first, which throws `SecurityException("Wifi Display Permission denied for uid = ...")` — [WifiP2pManager.java](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/framework/java/android/net/wifi/p2p/WifiP2pManager.java), [WifiP2pServiceImpl.java](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/service/java/com/android/server/wifi/p2p/WifiP2pServiceImpl.java)
- `getUidPermission()` is `mContext.checkPermission(permission, -1, uid)` — [WifiPermissionsWrapper.java](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/service/java/com/android/server/wifi/util/WifiPermissionsWrapper.java)
- Root and system pass everything: "Root, system server get to do everything." with `appId == Process.ROOT_UID || appId == Process.SYSTEM_UID` — [ActivityManager.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/java/android/app/ActivityManager.java)
- Shell's `CONFIGURE_WIFI_DISPLAY` was added for exactly this call: `<!-- Permission needed for CTS test - ConcurrencyTest#testP2pSetWfdInfo -->` — [Shell AndroidManifest.xml, 14.0.0_r1](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-14.0.0_r1/packages/Shell/AndroidManifest.xml)

Getting a channel, then discover/connect:
- `getMessenger()` enforces `ACCESS_WIFI_STATE` and `CHANGE_WIFI_STATE`. New in 17 QPR2: flag `validate_caller_package` (bug 501372486) makes it throw if the package does not belong to the uid. Without the flag, a mismatching package is now recorded as null — [WifiP2pServiceImpl.java](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/service/java/com/android/server/wifi/p2p/WifiP2pServiceImpl.java), [wifi_flags.aconfig](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/flags/wifi_flags.aconfig)
- `DISCOVER_PEERS`, `CONNECT` and `REQUEST_GROUP_INFO` fail or return null if no package was registered for the channel. Registration happens in `UPDATE_CHANNEL_INFO`, which calls `checkPackage(message.sendingUid, pkgName)` — [WifiP2pServiceImpl.java](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/service/java/com/android/server/wifi/p2p/WifiP2pServiceImpl.java)
- For apps targeting T or later they then call `enforceNearbyDevicesPermission()`, which returns early for holders of `NETWORK_SETTINGS` (Shell holds it), so neither `NEARBY_WIFI_DEVICES` nor location is evaluated — [WifiPermissionsUtil.java](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/service/java/com/android/server/wifi/util/WifiPermissionsUtil.java)
- For uid 0, `AppOpsService.checkPackage` accepts any existing package ("For backwards compatibility, don't check package name for root UID"). `"com.android.shell"` is special-cased to uid 2000 — [AppOpsService.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/appop/AppOpsService.java)
- On Android 14 and later the client sends `context.createDeviceContext(Context.DEVICE_ID_DEFAULT).getAttributionSource()`, not `context.getAttributionSource()` — [WifiP2pManager.java](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/framework/java/android/net/wifi/p2p/WifiP2pManager.java)
- An unparcelled `AttributionSource` must match the calling uid unless the caller is root or system — [AttributionSource.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/java/android/content/AttributionSource.java)

What the service does with it:
- `setWfdInfo()` calls `mWifiNative.setWfdEnable(enabled)`, then `setWfdDeviceInfo(wfdInfo.getDeviceInfoHex())`, then R2 info if set — [WifiP2pServiceImpl.java](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/service/java/com/android/server/wifi/p2p/WifiP2pServiceImpl.java)
- Byte layout: `String.format(Locale.US, "%04x%04x%04x", mDeviceInfo, mCtrlPort, mMaxThroughput)`. `setSessionAvailable(true)` sets bit 4 and clears bit 5 — [WifiP2pWfdInfo.java](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/framework/java/android/net/wifi/p2p/WifiP2pWfdInfo.java)
- WFD info is dropped when P2P shuts down with no clients: `if (isWifiP2pAvailable() && !mDeathDataByBinder.isEmpty()) return; mThisDevice.wfdInfo = null;`. Otherwise it is re-applied when P2P starts again. P2P idle shutdown is `P2P_INTERFACE_IDLE_SHUTDOWN_TIMEOUT_MS = 150_000` — [WifiP2pServiceImpl.java](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/service/java/com/android/server/wifi/p2p/WifiP2pServiceImpl.java)

### Inferences
- **An `app_process` helper started from adb (uid 2000) should be able to call `setWfdInfo`, `setMiracastMode`, `discoverPeers`, `connect` and `requestGroupInfo` on Android 14 to 17 QPR2** without DisplayManagerService. On Android 13 shell lacks `CONFIGURE_WIFI_DISPLAY`, so root is needed there.
- The helper's Context must return `"com.android.shell"` from `getOpPackageName()` **and** override `createDeviceContext()` to return itself. scrcpy's FakeContext overrides `getAttributionSource()` but not `createDeviceContext()` on `master` ([FakeContext.java](https://raw.githubusercontent.com/Genymobile/scrcpy/master/server/src/main/java/com/genymobile/scrcpy/FakeContext.java)), so copied as is it would probably send package `"android"` with uid 2000 and fail `checkPackage`.
- The helper must keep its `Channel` (and binder) alive for the whole session, or the WFD IE is removed.
- For the stock source values (type 0, session available, port 7236, 50 Mbps) the hex string works out as `00101c440032`.

### Gaps
- Not executed on a device. SELinux or OEM differences could still interfere: UNCONFIRMED.
- The Wi-Fi module on Pixels updates through Google Play and can differ from the AOSP tag. The server-side state of `validate_caller_package` is UNCONFIRMED.

## Key Question 5: Which permissions does com.android.shell request by version, and what is CONFIGURE_WIFI_DISPLAY's protection level?

### Takeaway
Shell requests `CONFIGURE_WIFI_DISPLAY` and `CAPTURE_VIDEO_OUTPUT` from Android 14 onwards. `ADD_TRUSTED_DISPLAY` is missing in some Android 15 tags. `CONFIGURE_WIFI_DISPLAY` is `signature|knownSigner` from 14, so ordinary apps cannot get it.

### Cited Findings
Sources: Shell manifests for [13](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-13.0.0_r84/packages/Shell/AndroidManifest.xml), [14](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-14.0.0_r75/packages/Shell/AndroidManifest.xml), [15](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-15.0.0_r36/packages/Shell/AndroidManifest.xml), [16 QPR2](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r4/packages/Shell/AndroidManifest.xml), [17](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r1/packages/Shell/AndroidManifest.xml), [17 QPR2](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/packages/Shell/AndroidManifest.xml).

| Permission | 13 | 14 | 15 | 16 QPR2 | 17 | 17 QPR2 |
|---|---|---|---|---|---|---|
| `CONFIGURE_WIFI_DISPLAY` | no | yes | yes | yes | yes | yes |
| `CONTROL_WIFI_DISPLAY` | no | no | no | no | no | no |
| `NETWORK_SETTINGS` | yes | yes | yes | yes | yes | yes |
| `OVERRIDE_WIFI_CONFIG` | yes | yes | yes | yes | yes | yes |
| `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE` | yes | yes | yes | yes | yes | yes |
| `ACCESS_FINE_LOCATION` | yes | yes | yes | yes | yes | yes |
| `NEARBY_WIFI_DEVICES` | yes | yes | yes | yes | yes | yes |
| `CAPTURE_VIDEO_OUTPUT` | no | yes | yes | yes | yes | yes |
| `CAPTURE_SECURE_VIDEO_OUTPUT` | no | no | no | no | no | no |
| `CAPTURE_AUDIO_OUTPUT` | yes | yes | yes | yes | yes | yes |
| `CAPTURE_MEDIA_OUTPUT` | no | yes | yes | yes | yes | yes |
| `ADD_TRUSTED_DISPLAY`, `ADD_ALWAYS_UNLOCKED_DISPLAY` | yes | yes | **no** (see below) | yes | yes | yes |
| `CREATE_VIRTUAL_DEVICE` | yes | yes | **no** (see below) | yes | yes | yes |
| `READ_FRAME_BUFFER` | yes | yes | yes | yes | yes | yes |
| `MANAGE_MEDIA_PROJECTION` | no | no | no | yes | yes | yes |
| `MODIFY_AUDIO_ROUTING` | yes | yes | yes | yes | yes | yes |
| `WRITE_SECURE_SETTINGS` | yes | yes | yes | yes | yes | yes |
| `ACCESS_LOCAL_NETWORK` (flagged) | no | no | no | no | yes | yes |
| `REMOTE_DISPLAY_PROVIDER` (flagged) | no | no | no | no | no | yes |
| `NETWORK_STACK` | no | no | no | no | no | no |

- "Flagged" means the manifest entry has an `android:featureFlag`. `REMOTE_DISPLAY_PROVIDER` depends on `com.android.media.flags.enable_mirroring_in_media_router_2` or `com.android.media.projection.flags.recording_overlay_stop_at_layer`; `ACCESS_LOCAL_NETWORK` on `android.permission.flags.access_local_network_permission_enabled` — [Shell AndroidManifest.xml, 17 QPR2](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/packages/Shell/AndroidManifest.xml)
- Within Android 15, `ADD_TRUSTED_DISPLAY`, `ADD_ALWAYS_UNLOCKED_DISPLAY` and `CREATE_VIRTUAL_DEVICE` are present in `android-15.0.0_r1` but absent in `_r20` and `_r36` — [r1](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-15.0.0_r1/packages/Shell/AndroidManifest.xml), [r20](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-15.0.0_r20/packages/Shell/AndroidManifest.xml)
- `MANAGE_MEDIA_PROJECTION` is absent in `android-16.0.0_r1` and present from `_r3` (16 QPR1) — [r1](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/packages/Shell/AndroidManifest.xml), [r3](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r3/packages/Shell/AndroidManifest.xml)
- Protection level, 14 to 17 QPR2 — [core/res AndroidManifest.xml, 17 QPR2](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/res/AndroidManifest.xml), [14.0.0_r1](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-14.0.0_r1/core/res/AndroidManifest.xml)
```xml
<permission android:name="android.permission.CONFIGURE_WIFI_DISPLAY"
    android:protectionLevel="signature|knownSigner"
    android:knownCerts="@array/wifi_known_signers" />
```
- In 13 it was plain `signature` and `@SystemApi @hide` — [13](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-13.0.0_r84/core/res/AndroidManifest.xml)
- `CONTROL_WIFI_DISPLAY` is `signature`: "This permission should only be used by the display manager" — [core/res AndroidManifest.xml](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/res/AndroidManifest.xml)

### Inferences
- Shell gets these signature permissions because it is platform-signed (`sharedUserId="android.uid.shell"`).

### Gaps
- These are AOSP manifests. The Shell APK in Pixel builds was not inspected: check with `dumpsys package com.android.shell`.

## Key Question 6: Is Wi-Fi Display compiled into wpa_supplicant, and does the HAL still carry it?

### Takeaway
Yes in AOSP: `CONFIG_WIFI_DISPLAY` is on for every supplicant target, and the AIDL HAL still defines and implements all WFD calls. Public Pixel trees (through Android 15 QPR2) build that stock module and do not turn on the framework feature. No public tree covers later builds or Pixel 10 and newer.

### Cited Findings
- `CONFIG_WIFI_DISPLAY=y` in `android.config` line 479 (16 QPR2 and 17 QPR2) — [android.config](https://android.googlesource.com/platform/external/wpa_supplicant_8/+/refs/tags/android-17.0.0_r2/wpa_supplicant/android.config)
- `"-DCONFIG_WIFI_DISPLAY"` and `wifi_display.c` are in the Soong cflags and sources for the vendor `wpa_supplicant` and the new `wpa_supplicant_mainline` (17) — [Android.bp, 17 QPR2](https://android.googlesource.com/platform/external/wpa_supplicant_8/+/refs/tags/android-17.0.0_r2/wpa_supplicant/Android.bp)
- AIDL — [ISupplicantP2pIface.aidl, 17 QPR2](https://android.googlesource.com/platform/hardware/interfaces/+/refs/tags/android-17.0.0_r2/wifi/supplicant/aidl/android/hardware/wifi/supplicant/ISupplicantP2pIface.aidl)
```java
void enableWfd(in boolean enable);
void setWfdDeviceInfo(in byte[] info);      // WFD spec v1.0.0 section 5.1.2
void setWfdR2DeviceInfo(in byte[] info);    // WFD spec v2.1 section 5.1.12
void setMiracastMode(in MiracastMode mode);
```
- Implementation: `enableWfdInternal` calls `wifi_display_enable()`. `setWfdDeviceInfoInternal` prepends subelement id 0 and length `0006` and calls `wifi_display_subelem_set()`. R2 uses subelement id 11. `setMiracastModeInternal` sends the driver command `"MIRACAST <n>"` — [aidl/p2p_iface.cpp, 17 QPR2](https://android.googlesource.com/platform/external/wpa_supplicant_8/+/refs/tags/android-17.0.0_r2/wpa_supplicant/aidl/p2p_iface.cpp), [aidl/vendor/p2p_iface.cpp, 16 QPR2](https://android.googlesource.com/platform/external/wpa_supplicant_8/+/refs/tags/android-16.0.0_r4/wpa_supplicant/aidl/vendor/p2p_iface.cpp)
- `wifi_display.c` puts the WFD IE into beacon, probe request/response, association, GO negotiation, provision discovery and invitation frames — [wifi_display.c](https://android.googlesource.com/platform/external/wpa_supplicant_8/+/refs/tags/android-17.0.0_r2/wpa_supplicant/wifi_display.c)
- In 17 the Java side prefers a **mainline** supplicant if its service is available, then vendor AIDL, then HIDL — [SupplicantP2pIfaceHal.java](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/service/java/com/android/server/wifi/p2p/SupplicantP2pIfaceHal.java)

Pixel device trees (`android15-qpr2-release`):
- `PRODUCT_PACKAGES += wpa_supplicant` in the SoC trees — [gs101 device.mk](https://android.googlesource.com/device/google/gs101/+/refs/heads/android15-qpr2-release/device.mk), [gs201](https://android.googlesource.com/device/google/gs201/+/refs/heads/android15-qpr2-release/device.mk), [zuma](https://android.googlesource.com/device/google/zuma/+/refs/heads/android15-qpr2-release/device.mk), [zumapro](https://android.googlesource.com/device/google/zumapro/+/refs/heads/android15-qpr2-release/device.mk)
- `BOARD_WLAN_DEVICE := bcmdhd`, `BOARD_WPA_SUPPLICANT_DRIVER := NL80211` (Pixel 6 example) — [gs101 BoardConfig-wifi.mk](https://android.googlesource.com/device/google/gs101/+/refs/heads/android15-qpr2-release/wifi/BoardConfig-wifi.mk)
- The hardware composer option is commented out: `# BOARD_USES_WIFI_DISPLAY:= true` — [gs101 BoardConfig-common.mk](https://android.googlesource.com/device/google/gs101/+/refs/heads/android15-qpr2-release/BoardConfig-common.mk)
- No match for `config_enableWifiDisplay` in any file of gs101, gs201, zuma, zumapro, raviole, bluejay, pantah, lynx, felix, shusky or akita, nor in the comet overlay — [device/google repositories](https://android.googlesource.com/?format=HTML)

### Inferences
- Pixel vendor supplicants most likely include Wi-Fi Display, because they build the stock module with that flag. A quick on-device test is whether `setWfdInfo` reports success **and** the sink sees a WFD IE.

### Gaps
- No direct evidence from a shipped Pixel vendor image was found (two web searches): UNCONFIRMED.
- The caimito (Pixel 9) and tegu (Pixel 9a) archives downloaded incompletely, so their own overlays were not checked. Only their shared zumapro base was.
- No public device tree was found for Pixel 10 or newer, and none for any Pixel after Android 15.
- Whether the `bcmdhd` driver honours `MIRACAST` was not checked.

## Key Question 7: What gates the "wireless display" UI in Settings and SystemUI?

### Takeaway
The UI is not gated on Wi-Fi Display being enabled. Settings only needs Wi-Fi Direct, and the Cast tile lists any `ROUTE_TYPE_REMOTE_DISPLAY` route. Wi-Fi Display items show up only when DisplayManager reports a feature state other than UNAVAILABLE.

### Cited Findings
- `WifiDisplaySettings.isAvailable()`: display service present, `FEATURE_WIFI_DIRECT`, and Wi-Fi P2P service present. `config_enableWifiDisplay` is not consulted — [WifiDisplaySettings.java, 17 QPR2](https://android.googlesource.com/platform/packages/apps/Settings/+/refs/tags/android-17.0.0_r2/src/com/android/settings/wfd/WifiDisplaySettings.java)
- The "Enable wireless display" menu item needs `R.bool.config_show_wifi_display_enable_menu` (AOSP `true`) and feature state not `FEATURE_STATE_UNAVAILABLE`. It writes `Settings.Global.WIFI_DISPLAY_ON` — [WifiDisplaySettings.java](https://android.googlesource.com/platform/packages/apps/Settings/+/refs/tags/android-17.0.0_r2/src/com/android/settings/wfd/WifiDisplaySettings.java), [config.xml](https://android.googlesource.com/platform/packages/apps/Settings/+/refs/tags/android-17.0.0_r2/res/values/config.xml)
- Unpaired Wi-Fi displays are listed only when the state is `FEATURE_STATE_ON` — [WifiDisplaySettings.java](https://android.googlesource.com/platform/packages/apps/Settings/+/refs/tags/android-17.0.0_r2/src/com/android/settings/wfd/WifiDisplaySettings.java)
- The screen is exported: `Settings$WifiDisplaySettingsActivity`, action `android.settings.CAST_SETTINGS` — [Settings AndroidManifest.xml](https://android.googlesource.com/platform/packages/apps/Settings/+/refs/tags/android-17.0.0_r2/AndroidManifest.xml)
- SystemUI `CastTile` opens a `MediaRouteDialogPresenter` dialog for `ROUTE_TYPE_REMOTE_DISPLAY`; it depends on network state (Wi-Fi, Ethernet or hotspot, unless `Flags.qsCastTileSkipWifiCheck()`), not on Wi-Fi Display — [CastTile.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/packages/SystemUI/src/com/android/systemui/qs/tiles/CastTile.java)
- `android.media.MediaRouter` bridges Wi-Fi displays to routes: it calls `startWifiDisplayScan()`/`connectWifiDisplay()` only if the process holds `CONFIGURE_WIFI_DISPLAY`, and creates routes only for `FEATURE_STATE_ON` — [MediaRouter.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/media/java/android/media/MediaRouter.java)

### Inferences
- A compatibility layer that makes the WifiDisplayAdapter work gets the stock UI for free. One that bypasses it needs its own UI or a remote-display route provider.

### Gaps
- Pixel ships Google's own Settings and SystemUI builds, which can differ from AOSP: UNCONFIRMED.

## Key Question 8: Are there shell commands that touch Wi-Fi Display?

### Takeaway
Only one: `cmd wifip2p set-miracast-mode`, and all of `cmd wifip2p` is **root-only**. No command sets WFD info, and `cmd wifi` and `cmd display` have nothing for Wi-Fi Display.

### Cited Findings
- `WifiP2pShellCommand.onCommand()` starts with `checkRootPermission()`: any uid other than 0 gets `SecurityException("Uid " + uid + " does not have access to wifip2p commands")`. Same in 14 and 17 QPR2 — [17 QPR2](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/service/java/com/android/server/wifi/p2p/WifiP2pShellCommand.java), [14](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-14.0.0_r75/service/java/com/android/server/wifi/p2p/WifiP2pShellCommand.java)
- Useful root commands: `init` (required first), `start-peer-discovery`, `list-peers`, `connect <mac> [-i <goIntent>] [-m <ipMode>]`, `get-group-info`, `get-connection-info`, `remove-group`, `set-miracast-mode (0|1|2)`, `deinit` — [WifiP2pShellCommand.java](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/service/java/com/android/server/wifi/p2p/WifiP2pShellCommand.java)
- `list-peers` prints name, address, capabilities and status, not WFD info — [same file](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/service/java/com/android/server/wifi/p2p/WifiP2pShellCommand.java)
- `WifiShellCommand` has no wfd/miracast command; its only P2P items are the `launch-dialog-p2p-invitation-*` dialogs and `query-interface ... DIRECT` — [WifiShellCommand.java](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/service/java/com/android/server/wifi/WifiShellCommand.java)
- `DisplayManagerShellCommand` has no Wi-Fi Display command; `WIFI` appears only as a `get-displays --type` filter — [DisplayManagerShellCommand.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/DisplayManagerShellCommand.java)
- For debugging: the WifiDisplayAdapter and controller state is in the display service dump (`dumpLocked`), and logs are enabled with `setprop persist.log.tag.WifiDisplayController DEBUG` plus a reboot — [WifiDisplayAdapter.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/WifiDisplayAdapter.java), [WifiDisplayController.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/WifiDisplayController.java)

### Inferences
Hook points, compared (design inferences from the code above, not tested):

| Option | Needs | Pros | Cons |
|---|---|---|---|
| A. `app_process` helper calling `WifiP2pManager` directly, with its own RTSP/encoder | adb shell on 14+, or root | No system changes; independent of the adapter gate and of the 17 QPR2 controller rewrite | No stock UI; must do its own screen and audio capture |
| B. Hook `RemoteDisplay.listen` / `nativeListen` in system_server | root with a hooking framework | Signature unchanged from 13 to 17 QPR2; stock UI and trusted display | Needs the adapter gate opened; a bug crashes system_server |
| C. Reimplement `listenForRemoteDisplay` in mediaserver | root, native code | Matches the original design | C++ ABI and transaction change in 17 (`MediaSurfaceType`, code 4) |

### Gaps
- None for the commands themselves. Vendor-added commands on Pixels were not checked.
