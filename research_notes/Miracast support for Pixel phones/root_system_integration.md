# Rooted, system-integrated Miracast on Pixel phones (hooking `RemoteDisplay` in system_server)

## 1. If RemoteDisplay.listen() is replaced by our own RTSP source, does the rest of the framework work unmodified?

### Takeaway
Yes. In Android 14 through 17 QPR2 the whole Java path (P2P, WFD IE, display creation, mirroring, Cast settings) is still present; the only missing piece is the mediaserver sender behind the native method `RemoteDisplay.nativeListen`. The cleanest hook replaces the four private native methods, keeps the Java class intact, and calls the existing private `notifyDisplay*` methods on the instance.

### Cited Findings

**Versions read**
- Read: tags `android-14.0.0_r1`, `android-15.0.0_r1`, `android-16.0.0_r4`, `android-17.0.0_r1`, `android-17.0.0_r2`, and branches `android16-qpr1-release`, `android16-qpr2-release`, `android17-release`, `android17-qpr2-release`, `main`. `android-17.0.0_r1` is BUILD_ID `CP2A.260605.016`; `android-17.0.0_r2` and `android17-qpr2-release` are `CP4A.261205.010` (Android 17 QPR2, December 2026). [build_id.mk r1](https://android.googlesource.com/platform/build/+/refs/tags/android-17.0.0_r1/core/build_id.mk) / [build_id.mk r2](https://android.googlesource.com/platform/build/+/refs/tags/android-17.0.0_r2/core/build_id.mk)

**What Google removed**
- Commit `d0a98fa05f0f` "stagefright: remove Miracast sender code" (authored 2017-09-14, committed 2017-09-18): "This has been deprecated for some time. Remove this from codebase to avoid introducing new HAL for HDCP. Log warning and return NULL when remote display is requested." It deletes `media/libstagefright/wifi-display/**`, `RemoteDisplay.cpp/.h`, `HDCP.cpp/.h`, `IHDCP`. [AOSP commit](https://android.googlesource.com/platform/frameworks/av/+/d0a98fa05f0f6719b93d000c4638230af06e0b99)
- Current stub, `MediaPlayerService.cpp:532-539` at `android-17.0.0_r2` [source](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-17.0.0_r2/media/libmediaplayerservice/MediaPlayerService.cpp):
```cpp
sp<IRemoteDisplay> MediaPlayerService::listenForRemoteDisplay(
        const String16 &/*opPackageName*/,
        const sp<IRemoteDisplayClient>& /*client*/,
        const String8& /*iface*/) {
    ALOGE("listenForRemoteDisplay is no longer supported!");

    return NULL;
}
```

**`android.media.RemoteDisplay` (functionally identical 14 to 17 QPR2)** [RemoteDisplay.java @ android-17.0.0_r2](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/media/java/android/media/RemoteDisplay.java)
```java
private long mPtr;
private native long nativeListen(String iface, String opPackageName);
private native void nativeDispose(long ptr);
private native void nativePause(long ptr);
private native void nativeResume(long ptr);
private RemoteDisplay(Listener listener, Handler handler, String opPackageName)

public static RemoteDisplay listen(String iface, Listener listener, Handler handler, String opPackageName) {
    ... // null checks -> IllegalArgumentException
    RemoteDisplay display = new RemoteDisplay(listener, handler, opPackageName);
    display.startListening(iface);
    return display;
}
public void pause()  { nativePause(mPtr); }     // no zero check
public void resume() { nativeResume(mPtr); }    // no zero check
private void dispose(boolean finalized) {
    if (mPtr != 0) {
        if (mGuard != null) { if (finalized) mGuard.warnIfOpen(); else mGuard.close(); }
        nativeDispose(mPtr);
        mPtr = 0;
    }
}
private void startListening(String iface) {
    mPtr = nativeListen(iface, mOpPackageName);
    if (mPtr == 0) {
        throw new IllegalStateException("Could not start listening for "
                + "remote display connection on \"" + iface + "\"");
    }
    mGuard.open("dispose");
}
// Called from native. Each posts the matching mListener call on mHandler:
private void notifyDisplayConnected(final Surface surface, final int width, final int height, final int flags, final int session)
private void notifyDisplayDisconnected()
private void notifyDisplayError(final int error)

public interface Listener {
    void onDisplayConnected(Surface surface, int width, int height, int flags, int session);
    void onDisplayDisconnected();
    void onDisplayError(int error);
}
```
- Constants: `DISPLAY_FLAG_SECURE = 1 << 0`, `DISPLAY_ERROR_UNKOWN = 1` (sic), `DISPLAY_ERROR_CONNECTION_DROPPED = 2`. [same file](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/media/java/android/media/RemoteDisplay.java)
- JNI signatures: `nativeListen` = `(Ljava/lang/String;Ljava/lang/String;)J`, `nativeDispose` / `nativePause` / `nativeResume` = `(J)V`. Native pause/resume dereference the pointer. [android_media_RemoteDisplay.cpp](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/jni/android_media_RemoteDisplay.cpp)

**The one call site** [WifiDisplayController.java:867-933 @ android-17.0.0_r2](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/WifiDisplayController.java)
```java
// Step 6. Listen for incoming RTSP connection.
if (mConnectedDevice != null && mRemoteDisplay == null) {
    Inet4Address addr = getInterfaceAddress(mConnectedDeviceGroupInfo);
    ...
    mWifiP2pManager.setMiracastMode(WifiP2pManager.MIRACAST_SOURCE);
    final int port = getPortNumber(mConnectedDevice);
    final String iface = addr.getHostAddress() + ":" + port;
    mRemoteDisplay = RemoteDisplay.listen(iface, new RemoteDisplay.Listener() {
        public void onDisplayConnected(Surface surface, int width, int height, int flags, int session) {
            if (mConnectedDevice == oldDevice && !mRemoteDisplayConnected) {
                mRemoteDisplayConnected = true;
                mHandler.removeCallbacks(mRtspTimeout);
                ...
                advertiseDisplay(display, surface, width, height, flags);
            }
        }
        public void onDisplayDisconnected() { ... removeCallbacks(mRtspTimeout); disconnect(); }
        public void onDisplayError(int error) { ... removeCallbacks(mRtspTimeout); handleConnectionFailure(false); }
    }, mHandler, mContext.getOpPackageName());
    int rtspTimeout = mWifiDisplayCertMode ? RTSP_TIMEOUT_SECONDS_CERT_MODE : RTSP_TIMEOUT_SECONDS;
    mHandler.postDelayed(mRtspTimeout, rtspTimeout * 1000);
}
```
- So the phone is the RTSP TCP **server** on its own P2P IPv4 address. `iface` is `"<ip>:<port>"`, not an interface name. `onDisplayConnected` must arrive within 30 s of `listen()`. [same file](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/WifiDisplayController.java)
- Constants: `DEFAULT_CONTROL_PORT = 7236`, `MAX_THROUGHPUT = 50`, `CONNECTION_TIMEOUT_SECONDS = 30`, `RTSP_TIMEOUT_SECONDS = 30`, `RTSP_TIMEOUT_SECONDS_CERT_MODE = 120`, `CONNECT_MAX_RETRIES = 3`, `CONNECT_RETRY_DELAY_MILLIS = 500`, `DISCOVER_PEERS_INTERVAL_MILLIS = 10000`. Port becomes 8554 if the device name starts with `DIRECT-` and ends with `Broadcom`. [same file](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/WifiDisplayController.java)
- `session` is used only for certification-mode session info. Teardown calls `mRemoteDisplay.dispose()` then `setMiracastMode(MIRACAST_DISABLED)`. [same file](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/WifiDisplayController.java)
- The framework sets the WFD IE itself: `setEnabled(true)`, `DEVICE_TYPE_WFD_SOURCE`, `setSessionAvailable(true)`, `setControlPort(7236)`, `setMaxThroughput(50)`. [same file, lines 390-396](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/WifiDisplayController.java)
- It works only when `Settings.Global.WIFI_DISPLAY_ON` (`"wifi_display_on"`) is non-zero; the default when unset is 0. [updateSettings()](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/WifiDisplayController.java)

**Any valid Surface is accepted** [WifiDisplayAdapter.java:395-422, 649-667](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/WifiDisplayAdapter.java)
```java
boolean secure = (flags & RemoteDisplay.DISPLAY_FLAG_SECURE) != 0;
int deviceFlags = DisplayDeviceInfo.FLAG_PRESENTATION;
if (secure) { deviceFlags |= DisplayDeviceInfo.FLAG_SECURE; if (mSupportsProtectedBuffers) ... }
float refreshRate = 60.0f; // TODO: get this for real
IBinder displayToken = DisplayControl.createVirtualDisplay(name, secure);
mDisplayDevice = new WifiDisplayDevice(displayToken, name, width, height, refreshRate, deviceFlags, address, surface);
...
public void destroyLocked() { if (mSurface != null) { mSurface.release(); mSurface = null; } DisplayControl.destroyVirtualDisplay(getDisplayTokenLocked()); }
public void configureSurfaceLocked(SurfaceControl.Transaction t) { if (mSurface != null) setSurfaceLocked(t, mSurface); }
```
- The adapter **releases the Surface object** on teardown, so the hook must hand over its own Surface instance and tolerate the consumer side being released first. [same file](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/WifiDisplayAdapter.java)

**Enabling the adapter** [DisplayManagerService.registerWifiDisplayAdapterLocked](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/DisplayManagerService.java)
- Condition: `getBoolean(R.bool.config_enableWifiDisplay) || SystemProperties.getInt("persist.debug.wfd.enable", -1) == 1`. The adapter is skipped in safe mode.
- AOSP default is `<bool name="config_enableWifiDisplay">false</bool>`. [core/res/res/values/config.xml](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/res/res/values/config.xml)

**Mirroring (Android 14 to 17)**
- Mirroring is done by WindowManager, not by a layer-stack fallback in DisplayManager: `DisplayContent.updateRecording()` → `setDisplayMirroring()` → `getDisplayIdToMirror()` → `ContentRecordingSession.createDisplaySession` → `ContentRecorder`. [DisplayContent.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/wm/DisplayContent.java) / [ContentRecorder.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/wm/ContentRecorder.java)
- The "confirm external display" gate does not block Wi-Fi displays: `ContentRecorder.isDisplayReadyForMirroring()` returns true when `getDisplayInfo().type != Display.TYPE_EXTERNAL`, and these displays are `TYPE_WIFI`. [ContentRecorder.java:388-390](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/wm/ContentRecorder.java) / [WifiDisplayAdapter.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/WifiDisplayAdapter.java)

**Settings UI**
- `WifiDisplaySettings` (`android.settings.CAST_SETTINGS`) needs only a display service, `FEATURE_WIFI_DIRECT` and the P2P service. The "Enable wireless display" menu item is gated by `config_show_wifi_display_enable_menu`, which is `true` in AOSP Settings, plus a feature state other than UNAVAILABLE. It writes `wifi_display_on`. [WifiDisplaySettings.java](https://android.googlesource.com/platform/packages/apps/Settings/+/refs/tags/android-17.0.0_r2/src/com/android/settings/wfd/WifiDisplaySettings.java) / [Settings config.xml:883](https://android.googlesource.com/platform/packages/apps/Settings/+/refs/tags/android-17.0.0_r2/res/values/config.xml)

**Change in Android 17 QPR2**
- The controller is 1135 lines in every ref read up to and including `android-17.0.0_r1`, and 1312 lines in `android-17.0.0_r2` / `android17-qpr2-release`. The P2P channel is now created lazily (only while a scan is requested) and closed when a scan stops or after a disconnect. The `RemoteDisplay.listen` call is unchanged. [r1](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r1/services/core/java/com/android/server/display/WifiDisplayController.java) / [r2](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/WifiDisplayController.java)
- `updateWfdEnableState()` sets the WFD IE only `if (!mWfdEnabled && !mWfdEnabling)`, and `destroyWifiP2pChannel()` does not reset `mWfdEnabled`. [r2, lines 245-256 and 367-417](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/WifiDisplayController.java)
- When the last P2P client closes, WifiP2pServiceImpl sends `DISABLE_P2P`; entering the disabled state calls `clearP2pInternalDataIfNecessary()`, which sets `mThisDevice.wfdInfo = null`. [WifiP2pServiceImpl.java:1257-1266, 2140-2150, 3134-3138](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/service/java/com/android/server/wifi/p2p/WifiP2pServiceImpl.java)

**Proof that an in-process replacement works with these callbacks**
- LineageOS's `ExtendedRemoteDisplayHelper` loads `com.qualcomm.wfd.ExtendedRemoteDisplay` and calls `listen(iface, RemoteDisplay.Listener, Handler, Context)` in place of `RemoteDisplay.listen`. [LineageOS change 491373, lineage-24.0](https://review.lineageos.org/491373)
- A December 2026 open-source implementation of that class runs the whole source inside system_server ("In-process WFD source, loaded by ExtendedRemoteDisplayHelper from WfdCommon.jar") and reports with `handler.post { listener.onDisplayConnected(surface, width, height, flags, session) }`. The surface comes from `mEncoder->createInputSurface(&inputSurface)`. [luk1337/android_hardware_lineage_wfd @ 41ff190, branch lineage-24.2](https://github.com/luk1337/android_hardware_lineage_wfd/tree/41ff1906a0f43dcc228d791fd0b070062b6a4c72)

### Inferences
- **Recommended hook contract**
  1. `nativeListen(iface, pkg)`: parse `iface`, start listening asynchronously, store the `RemoteDisplay` instance under a non-zero token, return the token at once. Do not block: this is the display handler thread. Return 0 only if you want the stock `IllegalStateException`, which nothing at the call site catches and which would probably crash system_server.
  2. When RTSP reaches PLAY: call `notifyDisplayConnected(surface, w, h, 0, session)` by reflection on that instance.
  3. Sink teardown or socket loss: `notifyDisplayDisconnected()` (leads to `disconnect()`). Setup failure: `notifyDisplayError(1 or 2)` (leads to a retry).
  4. `nativeDispose(token)`: idempotent stop of RTSP, encoder and audio. `nativePause/Resume`: pause or resume sending; they must accept token 0.
- **If you hook `listen()` instead**, you must return a `RemoteDisplay` built through the private constructor. With `mPtr == 0`, `dispose()` silently does nothing (your source is never told to stop) and `pause()/resume()` would pass 0 to native code. You would then also have to hook `dispose()`, `pause()` and `resume()`. Hooking the natives avoids this and avoids problems with ART inlining `listen()`.
- Pass `flags = 0` unless HDCP is really implemented. Secure windows and DRM video then render black, which is the correct behaviour.
- `persist.debug.wfd.enable=1` alone is enough to register the adapter, but on a stock Pixel it then exposes a path that throws when a sink connects. Never ship the property without the hook.
- **Possible Android 17 QPR2 bug to test first:** after the first scan stops, the channel closes, the P2P service clears the WFD IE, but `mWfdEnabled` stays true, so a second scan would run without a WFD IE. If confirmed on a device, a workaround is to hook `destroyWifiP2pChannel()` (skip it) or toggle `wifi_display_on` 0→1 before each scan. This comes from reading code, not from a test.
- A Wi-Fi display mirrors by default. It cannot use desktop/extended mode without further hooks; apps using `Presentation` can supply their own content.

### Gaps
- Nothing was run on a device. Pixel builds are not AOSP builds: whether Pixel's `services.jar`, `framework.jar` and `SettingsGoogle` match these files is UNCONFIRMED. Verify with `dexdump` on the target build.
- The uncaught-exception crash on stock builds is inferred, not observed.
- Whether SettingsGoogle keeps `config_show_wifi_display_enable_menu = true` is UNCONFIRMED. `adb shell settings put global wifi_display_on 1` bypasses the menu.

## 2. SELinux: can system_server do the sockets and codec itself, or should a separate process do it?

### Takeaway
Policy allows system_server to open, bind and accept TCP/UDP sockets on port 7236 and to use Codec2, so no extra `sepolicy.rule` appears necessary. For stability it is still better to run RTSP, encoding and audio in a companion app process that system_server binds to, and pass only the `Surface` across Binder.

### Cited Findings
- `net_domain(system_server)` is at line 124, `hal_client_domain(system_server, hal_codec2)` at line 366, `allow system_server mediaserver_service:service_manager find;` at line 1129, `binder_call(system_server, appdomain)` at line 331. [system_server.te @ android-17.0.0_r2](https://android.googlesource.com/platform/system/sepolicy/+/refs/tags/android-17.0.0_r2/private/system_server.te)
- What `netdomain` grants [net.te](https://android.googlesource.com/platform/system/sepolicy/+/refs/tags/android-17.0.0_r2/private/net.te):
```
allow { netdomain -pcc_component } self:tcp_socket create_stream_socket_perms;
allow { netdomain ... } self:{ icmp_socket udp_socket rawip_socket } create_socket_perms;
allow {netdomain -ephemeral_app -pcc_component -sdk_sandbox_all} node_type:{ ... tcp_socket udp_socket } node_bind;
allow {netdomain ...} port_type:udp_socket name_bind;
allow {netdomain ...} port_type:tcp_socket name_bind;
```
- Port 7236 has no specific label in `port_contexts`, so the generic port rules apply. [port_contexts](https://android.googlesource.com/platform/system/sepolicy/+/refs/tags/android-17.0.0_r2/private/port_contexts)
- `priv_app` and `platform_app` are also `net_domain`. [priv_app.te](https://android.googlesource.com/platform/system/sepolicy/+/refs/tags/android-17.0.0_r2/private/priv_app.te) / [platform_app.te](https://android.googlesource.com/platform/system/sepolicy/+/refs/tags/android-17.0.0_r2/private/platform_app.te)
- `neverallow system_server data_file_type:file no_x_file_perms;` means system_server cannot map a `.so` from `/data` as executable. [system_server.te](https://android.googlesource.com/platform/system/sepolicy/+/refs/tags/android-17.0.0_r2/private/system_server.te)
- SurfaceFlinger may call Binder objects in apps (`binder_call(surfaceflinger, appdomain)`), so a Surface created in an app process is usable as a display output. [surfaceflinger.te](https://android.googlesource.com/platform/system/sepolicy/+/refs/tags/android-17.0.0_r2/private/surfaceflinger.te)
- Magisk's own rules make its domain permissive and allow Binder calls between every domain and Magisk's domain. [Magisk v31.1 rules.rs](https://github.com/topjohnwu/Magisk/blob/v31.1/native/src/sepolicy/rules.rs) KernelSU does the same for its domain. [KernelSU rules.c](https://github.com/tiann/KernelSU/blob/main/kernel/selinux/rules.c)
- The P2P interface is added to netd's local network: `mNetdWrapper.addInterfaceToLocalNetwork(...)`. [WifiP2pServiceImpl.java](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/service/java/com/android/server/wifi/p2p/WifiP2pServiceImpl.java)
- Android 17's Local Network Protection covers apps targeting SDK 37+: they need the runtime permission `ACCESS_LOCAL_NETWORK`, including for accepting incoming TCP connections and for UDP to local addresses. [Android developer docs](https://developer.android.com/privacy-and-security/local-network-permission)
- The BPF enforcement exempts system and root UIDs: `if (is_system_or_root(uid)) return false; // allow`. [netd.c, should_block_local_network_packets](https://android.googlesource.com/platform/packages/modules/Connectivity/+/refs/tags/android-17.0.0_r2/bpf/progs/netd.c)
- The LineageOS-derived source runs networking, `MediaCodec` and `AUDIO_SOURCE_REMOTE_SUBMIX` capture (48 kHz, 2 channels) inside system_server. [PlaybackSession.cpp:984-989 and Converter.cpp:140,240](https://github.com/luk1337/android_hardware_lineage_wfd/tree/41ff1906a0f43dcc228d791fd0b070062b6a4c72/libwfd/source)

### Inferences
- **Comparison of placements**

| Placement | For | Against |
|---|---|---|
| All in system_server | Fewest parts; system UID (codec, audio, no local-network prompt); proven by the LineageOS-derived code | Any bug, leak or native crash restarts the whole UI; no `.so` from `/data` |
| Companion app + small hook (recommended) | Crash isolation; normal app updates; pure Kotlin/Java; can also serve a rootless mode | Needs a Binder protocol, foreground/priority handling, `ACCESS_LOCAL_NETWORK` if targeting 37 |
| Root daemon | No app limits | Hard to use framework media APIs; must register a Binder service; larger attack surface |

- **How system_server finds the companion:** the hook calls `Context.bindServiceAsUser(intent, conn, BIND_AUTO_CREATE | BIND_IMPORTANT, UserHandle.SYSTEM)` on an explicit component. This needs no `service_contexts` entry and no `ServiceManager` registration, which would need policy. The service must check `Binder.getCallingUid() == 1000`; the hook must check the companion's signing certificate before binding.
- **Suggested AIDL:** `start(String ip, int port, String peerMac, ICallback cb)`, `stop()`, `pause()`, `resume()`; callback `onConnected(in Surface surface, int w, int h, int session)`, `onDisconnected()`, `onError(int)`. Use `linkToDeath` and translate death into `notifyDisplayDisconnected()`.
- Bind before the P2P connection finishes (for example on scan start), because the process start counts against the 30 s RTSP timer.

### Gaps
- No runtime AVC check was made. Pixel's vendor or system_ext policy may add rules; UNCONFIRMED.
- Netd firewall or tethering rules for inbound TCP on the P2P interface for app UIDs were not traced beyond the BPF check. Mirra (section 7) is indirect evidence that they permit it.

## 3. Which Xposed framework works in late 2026, and which API should the module use?

### Takeaway
Two frameworks are current: LSPosed (revived, v2.x, closed-source core) and JingMatrix/Vector (open source). Both implement libxposed API 102 and still load legacy `de.robv` modules. A Zygisk module that calls `hookJniNativeMethods` avoids Xposed completely and suits this hook better.

### Cited Findings
- **LSPosed**: v2.2.2 (2026-12-16), v2.2.3 (2026-12-18). [Releases](https://github.com/LSPosed/LSPosed/releases) README: "Android 9 – 18 Beta 2 (API 28–38)", Magisk/KernelSU/APatch with Zygisk, legacy API plus "`libxposed` API 102"; the v2.x core is "maintained in a private repository"; telemetry opt-out file `/data/adb/lspd/skip_telemetry`. [README, docs branch](https://raw.githubusercontent.com/LSPosed/LSPosed/docs/README.md)
- **Vector** (JingMatrix's former LSPosed fork): v2.1 (2 Aug 2026, first on API 101), v2.2 (4 Aug 2026, "brings libxposed API 102"); README claims Android 8.1 through Android 17 Beta. [Vector](https://github.com/JingMatrix/Vector) / [v2.2](https://github.com/JingMatrix/Vector/releases/tag/v2.2)
- Vector picks the loader in this order: `targetApi >= 101 -> "MODERN"`, `hasLegacyFile -> "LEGACY"`, `targetApi == 100 -> "UNSUPPORTED" // API 100 is dropped`. [FileSystem.kt @ 7afa2b8](https://github.com/JingMatrix/Vector/blob/7afa2b83a37c53403fb06b95045e5875344dd52c/daemon/src/main/kotlin/org/matrix/vector/daemon/data/FileSystem.kt)
- **Scope name trap**: modern modules and the daemon call system_server `system`; legacy modules call it `android`, and the manager swaps the two for legacy modules. [ScopeNames.kt](https://github.com/JingMatrix/Vector/blob/7afa2b83a37c53403fb06b95045e5875344dd52c/manager-ui/src/main/kotlin/org/matrix/vector/ui/store/ScopeNames.kt)
- **Modern API artifacts** on Maven Central: `io.github.libxposed:api` 101.0.0, 101.0.1, 102.0.0. [Maven Central](https://repo1.maven.org/maven2/io/github/libxposed/api/maven-metadata.xml)
- **Modern module layout**: `META-INF/xposed/java_init.list`, `scope.list`, `module.prop` (`minApiVersion`, `targetApiVersion`, `staticScope`), optional `native_init.list`. The entry class extends `io.github.libxposed.api.XposedModule`; system_server callback is `onSystemServerStarting(SystemServerStartingParam)`; hooks use `hook(executable).intercept(chain -> ...)`; `deoptimize(executable)` handles inlined callers. [LSPosed wiki](https://github.com/LSPosed/LSPosed/wiki/Develop-Xposed-Modules-Using-Modern-Xposed-API) / [libxposed/api](https://github.com/libxposed/api)
- **Legacy API jar**: `de.robv.android.xposed:api:82` is still served from `https://api.xposed.info/`. [POM](https://api.xposed.info/de/robv/android/xposed/api/82/api-82.pom)
- **LSPlant** (the hook engine) README: Android 5.0–17. It offers `GetNativeFunction` for hooking native methods "by backing up the native function pointer ... and env->registerNatives another native function pointer". [lsplant.hpp @ 40cb194](https://github.com/LSPosed/LSPlant/blob/40cb19489f4bc2fae19907d7f924d6f58869e0a1/lsplant/src/main/jni/include/lsplant.hpp)
- **Zygisk alternative**: `hookJniNativeMethods(JNIEnv*, const char *className, JNINativeMethod *methods, int numMethods)`: "Lookup all registered JNI native methods and replace it with your own methods. The original function pointer will be saved in each JNINativeMethod's fnPtr." [Magisk v31.1 api.hpp](https://github.com/topjohnwu/Magisk/blob/v31.1/native/src/core/zygisk/api.hpp)
- `connectCompanion()` "only works in the pre[XXX]Specialize methods due to SELinux restrictions". [same header](https://github.com/topjohnwu/Magisk/blob/v31.1/native/src/core/zygisk/api.hpp)

### Inferences
- **Zygisk design:** in `preServerSpecialize`, get the dex bytes from the companion; in `postServerSpecialize`, load them with `InMemoryDexClassLoader`, call `hookJniNativeMethods(env, "android/media/RemoteDisplay", methods, 4)`, and forward each native call to a static Java method. Native code stays tiny and nothing is loaded from `/data`.
- **Xposed design:** hooking `startListening(String)` (set `mPtr` to a token, skip the original), `nativeDispose`, `nativePause` and `nativeResume` is equivalent. Also `deoptimize` `RemoteDisplay.listen` and `WifiDisplayController.updateConnection`.
- Target API 101 or 102 with `compileOnly("io.github.libxposed:api:102.0.0")`. Do not target 100.

### Gaps
- No LSPlant or Vector test for hooking *native* methods through the Xposed API was found; UNCONFIRMED. Hooking the Java methods is the safer Xposed route.
- Whether `RemoteDisplay`'s natives are already registered at `postServerSpecialize` time is expected (framework JNI is registered in zygote) but UNCONFIRMED by test.
- Vector on final Android 17 QPR2 is UNCONFIRMED; its README names "Android 17 Beta".

## 4. What should the Magisk / KernelSU / APatch module contain?

### Takeaway
Use a mountless module: `module.prop`, `system.prop`, `zygisk/arm64-v8a.so`, plus an APK installed normally. It works on all three root managers without a metamodule. Overlays and `/system/priv-app` files are optional and need a mount implementation on KernelSU.

### Cited Findings
- Magisk layout: `module.prop`, `system/`, `zygisk/<abi>.so`, `system.prop`, `sepolicy.rule`, `post-fs-data.sh`, `service.sh`, `customize.sh`, `action.sh`, `skip_mount`. `module.prop` keys: `id`, `name`, `version`, `versionCode`, `author`, `description`, `updateJson`; `id` must match `^[a-zA-Z][a-zA-Z0-9._-]+$`. [Magisk v31.1 guides.md](https://github.com/topjohnwu/Magisk/blob/v31.1/docs/guides.md)
- Files for other partitions go under `system/product`, `system/vendor`, `system/system_ext`. `META-INF/com/google/android/update-binary` is the stock `module_installer.sh`, `updater-script` contains `#MAGISK`, and both are only needed for flashing in recovery. In `post-fs-data`, `setprop` deadlocks; use `resetprop -n`. [guides.md](https://github.com/topjohnwu/Magisk/blob/v31.1/docs/guides.md)
- Magisk v31.1 was released 2026-10-25. [Releases](https://github.com/topjohnwu/Magisk/releases)
- KernelSU: "Without a metamodule installed, modules will **NOT** be mounted"; scripts, sepolicy rules and `system.prop` work without one. [KernelSU metamodule docs](https://github.com/tiann/KernelSU/blob/main/website/docs/guide/metamodule.md)
- KernelSU has no built-in Zygisk; a separate Zygisk implementation is required. [KernelSU module docs](https://github.com/tiann/KernelSU/blob/main/website/docs/guide/module.md)
- Privileged-app allowlist: XML in `<partition>/etc/permissions/`, on the same partition as the app. With `ro.control_privapp_permissions=enforce`, "If privileged permissions are not granted, the device won't boot." [AOSP docs](https://source.android.com/docs/core/permissions/perms-allowlist)
- RRO: idmap2 accepts an overlay on a target with no `<overlayable>` if it is preinstalled on a system-type partition or signed with the target's key. [idmap2 ResourceMapping.cpp](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/cmds/idmap2/libidmap2/ResourceMapping.cpp)
- Working overlay example: `WfdFrameworksResOverlay`, installed to system_ext, together with `persist.debug.wfd.enable=1`. [wfd.mk and overlay](https://github.com/luk1337/android_hardware_lineage_wfd/tree/41ff1906a0f43dcc228d791fd0b070062b6a4c72)

### Inferences
- **Suggested tree**
```
module.prop
system.prop              # persist.debug.wfd.enable=1
zygisk/arm64-v8a.so      # JNI hook + dex loader
service.sh               # after sys.boot_completed: settings put global wifi_display_on 1 (first run only)
customize.sh             # check API 34+, arch arm64, Zygisk present; pm install companion.apk
uninstall.sh             # settings put global wifi_display_on 0; resetprop -p --delete persist.debug.wfd.enable
META-INF/com/google/android/{update-binary,updater-script}
```
- The RRO is unnecessary: the property satisfies the same condition as `config_enableWifiDisplay` in DisplayManagerService.
- Set the property only when the hook can load. If Zygisk is off, the adapter would register and hit the stock exception. Have `post-fs-data.sh` delete the property when Zygisk is absent, or add a boot-loop guard that disables the module after repeated failed boots.
- A priv-app install is needed only for permissions such as `CAPTURE_AUDIO_OUTPUT` (section 5). A missing allowlist entry can stop the phone booting, which is a strong reason to avoid it by default.

### Gaps
- APatch's current module mounting behaviour (release 11307, 2026-12-09) was not confirmed from a primary source. The mountless layout avoids the question.
- `resetprop` delete syntax above is from memory; check `resetprop --help` on v31.1. UNCONFIRMED.
- Whether Pixel's own `framework-res` declares `<overlayable>` is UNCONFIRMED (AOSP's does not).

## 5. What protects CONFIGURE_WIFI_DISPLAY, and who can hold it?

### Takeaway
It is `signature|knownSigner`, not `privileged`, so a priv-app with an allowlist XML cannot get it. system_server, uid 0 and the shell uid can use it, so WFD calls should be made from the hook (or through a root/Shizuku shell process), not from the app.

### Cited Findings
- `CONFIGURE_WIFI_DISPLAY`: `protectionLevel="signature|knownSigner"`, `knownCerts="@array/wifi_known_signers"`. `CONTROL_WIFI_DISPLAY`: `signature`. Same in Android 14 to 17. [core/res/AndroidManifest.xml](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/res/AndroidManifest.xml)
- `wifi_known_signers` is empty in AOSP. [arrays.xml:185](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/res/res/values/arrays.xml)
- `com.android.shell` requests and holds it. [packages/Shell/AndroidManifest.xml:675](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/packages/Shell/AndroidManifest.xml)
- DisplayManagerService enforces it for `startWifiDisplayScan`, `stopWifiDisplayScan`, `connectWifiDisplay`, `renameWifiDisplay`, `forgetWifiDisplay`, `pauseWifiDisplay`, `resumeWifiDisplay`. `disconnectWifiDisplay` and `getWifiDisplayStatus` do not require it. [DisplayManagerService.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/DisplayManagerService.java)
- `WifiP2pManager.setWfdInfo` and `setMiracastMode` require it. [WifiP2pManager.java:3344, 3540](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/framework/java/android/net/wifi/p2p/WifiP2pManager.java)
- SystemUI requests it (AndroidManifest.xml:171). [SystemUI manifest](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/packages/SystemUI/AndroidManifest.xml)
- Other permissions in Android 17: `CAPTURE_VIDEO_OUTPUT` = `signature`; `CAPTURE_SECURE_VIDEO_OUTPUT` = `signature|role`; `CAPTURE_AUDIO_OUTPUT` and `MODIFY_AUDIO_ROUTING` = `signature|privileged|role`. [core/res/AndroidManifest.xml](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/core/res/AndroidManifest.xml)

### Inferences
- The companion app needs no WFD permission: Settings and SystemUI drive scan/connect, and system_server holds everything else.
- Audio is the one permission problem for an app-process sender. Options: (a) priv-app plus allowlist for `CAPTURE_AUDIO_OUTPUT`; (b) open the `REMOTE_SUBMIX` `AudioRecord` in system_server and pass PCM over a pipe or shared memory; (c) MediaProjection playback capture, which needs user consent and skips apps that opt out. Option (b) keeps the module mountless.

### Gaps
- Overriding `wifi_known_signers` with an RRO to grant the app the permission is untested; UNCONFIRMED.
- Whether every Pixel audio policy declares the remote-submix device is UNCONFIRMED. LineageOS's gs101 tree copies `r_submix_audio_policy_configuration.xml`; the same grep found nothing in its zuma, zumapro and laguna trees, which may only mean it is configured elsewhere. [gs101 common.mk](https://github.com/LineageOS/android_device_google_gs101/blob/lineage-24.0/common.mk)

## 6. Alternatives: restore libstagefright_wfd, replace mediaserver, or use vendor stacks

### Takeaway
LineageOS shows the AOSP sender still builds and runs on Android 17, but as part of a ROM build. For a stock Pixel, swapping `mediaserver` or shipping platform-linked C++ libraries is fragile across monthly updates. Qualcomm and Samsung stacks depend on vendor parts Pixels do not have.

### Cited Findings
- LineageOS carries `media/libstagefright/wifi-display` on `lineage-24.0`, and its `listenForRemoteDisplay` returns `new RemoteDisplay(opPackageName, client, iface.c_str())` after checking `CONTROL_WIFI_DISPLAY`. [lineage-24.0 frameworks/av](https://github.com/LineageOS/android_frameworks_av/tree/lineage-24.0/media/libstagefright/wifi-display) / [change 490627, merged 2026-08-27](https://review.lineageos.org/490627)
- In December 2026 LineageOS developers were moving it out of mediaserver. Change 523606 says the source "now lives in hardware/lineage/wfd and is hooked up through ExtendedRemoteDisplay instead of IMediaPlayerService"; topic `CP4A-wfd` was unmerged when read (2026-12-24). [523606](https://review.lineageos.org/523606) / [topic](https://review.lineageos.org/q/topic:CP4A-wfd)
- That code: 1080p60 H.264, optional HEVC (WFD R2) with `media.wfd.use-hevc` / `media.wfd.allow-4k` / `media.wfd.video-bitrate`, UIBC input, IDR on PLAY and every 5 s. Apache-2.0. [luk1337/android_hardware_lineage_wfd](https://github.com/luk1337/android_hardware_lineage_wfd/tree/41ff1906a0f43dcc228d791fd0b070062b6a4c72)
- `linusemr618/enable_miracast` (2024) sets only `persist.debug.wfd.enable=1`. [repo](https://github.com/linusemr618/enable_miracast)
- Rootless comparison: Mirra (Apache-2.0, last commit 2026-12-24) uses Shizuku's shell uid to call `setWfdInfo` and runs its own RTSP/RTP sender in an app. [Mirra](https://github.com/BlueCartoonCat/mirra)
- Older history (Android 9): `miracast-enabler`. [Magisk-Modules-Repo](https://github.com/Magisk-Modules-Repo/miracast-enabler)

### Inferences

| Option | Works on stock Pixel? | Assessment |
|---|---|---|
| Hook `RemoteDisplay` natives + own Kotlin/Java sender | Yes, by design | **Recommended.** Depends on 4 native signatures unchanged since at least Android 14 |
| Port the LineageOS-derived C++ into the module | Only if rebuilt per platform release | Links private libs (libstagefright, libgui, libmedia); ABI may change monthly. Best used as a reference |
| Replace `/system/bin/mediaserver` + libmediaplayerservice | Risky | Same ABI problem, needs mounting, breaks all media playback if wrong |
| Property-only modules | No | The native stub still returns NULL |
| Qualcomm `WfdCommon` blobs | No | Needs Qualcomm vendor HALs absent on Tensor |
| Samsung/Exynos WFD | No | Needs Samsung framework and HAL parts |
| Custom ROM with WFD | Yes, not stock | Good for testing the radio and a known-good reference |

- On a LineageOS-based ROM that already has `ExtendedRemoteDisplayHelper`, a module could supply `WfdCommon.jar` with a compatible class and need no hook. Stock Pixel has no such helper.

### Gaps
- No build of the `CP4A-wfd` topic was tested or seen running on a Tensor Pixel.
- The Qualcomm and Samsung conclusions are inferred from platform differences, not from a documented attempt.
- XDA threads could not be read (HTTP 403), so community reports of proprietary-blob ports are missing.

## 7. Does Pixel Wi-Fi hardware and firmware support P2P and the WFD IE?

### Takeaway
The software side does: supplicant, framework and the Broadcom drivers for BCM4389/4390/4398 all handle P2P and WFD IEs. The best evidence of real streaming is Mirra's README, which says it was tested on current Pixels. No per-model test matrix was found.

### Cited Findings
- `CONFIG_P2P=y` (line 471) and `CONFIG_WIFI_DISPLAY=y` (line 479). [wpa_supplicant android.config](https://android.googlesource.com/platform/external/wpa_supplicant_8/+/refs/tags/android-17.0.0_r2/wpa_supplicant/android.config)
- `setWfdInfo` reaches the supplicant through `setWfdEnable`, `setWfdDeviceInfo` and `setWfdR2DeviceInfo`. [WifiP2pServiceImpl.java](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-17.0.0_r2/service/java/com/android/server/wifi/p2p/WifiP2pServiceImpl.java)
- The BCM4389, BCM4390 and BCM4398 drivers define `WFA_OUI_TYPE_WFD 0x0a` and `wl_cfgp2p_find_wfdie()` (branch `android-gs-tegu-6.1-android16`). [bcm4389](https://android.googlesource.com/kernel/google-modules/wlan/bcmdhd/bcm4389/+/refs/heads/android-gs-tegu-6.1-android16/wl_cfgp2p.c) / [bcm4390](https://android.googlesource.com/kernel/google-modules/wlan/bcmdhd/bcm4390/+/refs/heads/android-gs-tegu-6.1-android16/wl_cfgp2p.c) / [bcm4398](https://android.googlesource.com/kernel/google-modules/wlan/bcmdhd/bcm4398/+/refs/heads/android-gs-tegu-6.1-android16/wl_cfgp2p.c)
- LineageOS trees declare `android.hardware.wifi.direct.xml` for gs101 (Pixel 6), zuma (Pixel 8), zumapro (Pixel 9) and laguna (Pixel 10). [gs101](https://github.com/LineageOS/android_device_google_gs101/blob/lineage-24.0/common.mk) / [zuma](https://github.com/LineageOS/android_device_google_zuma/blob/lineage-24.0/common.mk) / [zumapro](https://github.com/LineageOS/android_device_google_zumapro/blob/lineage-24.0/common.mk) / [laguna](https://github.com/LineageOS/android_device_google_laguna/blob/lineage-24.0/common.mk)
- The gs101 tree labels `/module/bcmdhd4389`, tying BCM4389 to that generation. [genfs_contexts](https://github.com/LineageOS/android_device_google_gs101/blob/lineage-24.0/sepolicy/vendor/genfs_contexts)
- Mirra calls itself "an experimental screen-casting app for devices that lack built-in Miracast support, such as Google Pixel phones". Its README says: "Compatibility has only been tested on Pixel devices running the latest Pixel update". [Mirra](https://github.com/BlueCartoonCat/mirra)
- LineageOS change 516728 (merged 2026-12-04) reports a Pixel 4 seeing a Roku sink in Cast after a P2P DFS fix. Pixel 4 is older, Qualcomm-based hardware, and only discovery is described. [516728](https://review.lineageos.org/516728)

### Inferences
- Discovery, group formation and the WFD IE should work on Pixel 6 to 10 without driver changes; the hook adds nothing below the framework.
- Expect trouble when the phone is on a DFS or 6 GHz infrastructure channel while forming the P2P group. Test with Wi-Fi on but unassociated first.

### Gaps
- The Tensor-platform-to-Pixel-model mapping above (zuma, zumapro, laguna) is from memory, not from a fetched source.
- Wi-Fi chip per model for Pixel 7 to 11 is UNCONFIRMED, as are any Pixel 11 driver sources. Teardown searches named no part.
- Mirra lists no tested models, receivers or results, and its issue tracker is empty. Treat its claim as a developer statement.
- No report was found of LineageOS's own Miracast streaming on a Tensor Pixel.

## 8. Play Integrity, OTA and safety: what must users be told?

### Takeaway
Root needs an unlocked bootloader, so on Android 13+ the phone no longer meets `MEETS_DEVICE_INTEGRITY`, and some banking, payment and DRM apps may refuse to run. The module itself does not modify partitions if kept mountless, so OTAs work with the usual Magisk procedure.

### Cited Findings
- `MEETS_DEVICE_INTEGRITY`: "On Android 13 and higher, there is hardware-backed proof that the device bootloader is locked and the loaded Android OS is a certified device manufacturer image." [Play Integrity verdicts](https://developer.android.com/google/play/integrity/verdicts)
- `MEETS_BASIC_INTEGRITY`: "The device bootloader can be locked or unlocked, and the boot state can be verified or unverified." `MEETS_STRONG_INTEGRITY` additionally requires device integrity and security updates within the last year. An empty verdict can mean "signs of attack (such as API hooking) or system compromise (such as being rooted)". [same page](https://developer.android.com/google/play/integrity/verdicts)
- Magisk OTA steps: disable automatic system updates; install the OTA but do not restart; Magisk app → Install → "Install to Inactive Slot (After OTA)"; then restart. Restoring images first "is unnecessary for Pixel devices". Never remount or modify read-only partitions, because that breaks block verification. [Magisk v31.1 ota.md](https://github.com/topjohnwu/Magisk/blob/v31.1/docs/ota.md)
- Anti-rollback: Google's May 2026 Pixel 10 update raises the bootloader anti-rollback version, so older builds can no longer be flashed, and an old bootloader in the inactive slot is a risk. [Android Authority](https://androidauthority.com/google-pixel-10-may-update-anti-rollback-3663965/) / [Droid Life](https://www.droid-life.com/2026/05/05/google-issues-warning-for-may-2026-pixel-10-update/) Pixel 6 and 8 series had a similar update in May 2025. [Droid Life 2025](https://www.droid-life.com/2025/05/06/pixel-6-and-pixel-8-devices-get-new-bootloader-in-may-update-that-wont-allow-rolling-back/)
- The Wi-Fi display adapter is not registered in safe mode. [DisplayManagerService.java](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r2/services/core/java/com/android/server/display/DisplayManagerService.java)

### Inferences
- **Disclose to users:** unlocking the bootloader wipes the phone and weakens theft and tamper protection; apps that require device integrity may stop working; a faulty system_server hook can cause a boot loop; protected video shows black; anyone in Wi-Fi range may see the phone advertising as a Miracast source while scanning; the stream is protected only by the P2P link's WPA2 encryption, not by HDCP.
- **Safety features to build:** fail closed if class, method or signature checks do not match; wrap every hook body in a catch-all; count failed boots and disable after two; an on/off switch in the companion app; accept only the peer that the controller connected to.
- The module should not include Play Integrity bypasses. That is a separate matter and outside its purpose.

### Gaps
- The anti-rollback articles were seen only as search-result summaries; the pages refused automated fetching (HTTP 403). Check Google's factory image page before advising users.
- No list of affected apps was compiled.
- That unlocking wipes data and that the P2P link uses WPA2 are general knowledge, not fetched for these notes.
- Whether Pixel's Rescue Party resets settings or disables modules after repeated system_server crashes was not checked.
