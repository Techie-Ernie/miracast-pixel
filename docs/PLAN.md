# Plan

## The problem

Pixel phones cannot mirror their screen to a Miracast receiver. What is missing is smaller than it looks.

| Layer | State in Android 14 to 17 |
|---|---|
| Wi-Fi Direct, including the Wi-Fi Display information element | Present |
| `WifiDisplayController`, `WifiDisplayAdapter`, the `RemoteDisplay` Java class | Present, switched off by `config_enableWifiDisplay` |
| Cast settings page for wireless displays | Present in AOSP |
| **The sender: RTSP session, H.264 encoder, MPEG-TS and RTP** | **Deleted in 2017, for Android 9** ([commit](https://android.googlesource.com/platform/frameworks/av/+/d0a98fa05f0f6719b93d000c4638230af06e0b99)) |

`MediaPlayerService::listenForRemoteDisplay` now logs "no longer supported" and returns `NULL`. So switching the
feature flag back on, as some modules do, brings back the menu but not the function.

Strictly speaking, Google removed Miracast from Android rather than from Pixels. We found no evidence that any Pixel
officially offered it; the Nexus 5 was the last Google phone that did. One loose end: the source tree of the original
Pixel contains a setting for it that the public build files do not use. Sources are in the
[research report](<../reports/Miracast support for Pixel phones.md>).

## The approach

Write the missing sender as an ordinary app, and use the public parts of Android for the rest.

| Need | Solution |
|---|---|
| Capture the screen | `MediaProjection`, with the user's consent each time |
| Capture the sound | `AudioPlaybackCapture` |
| Encode | `MediaCodec` |
| Session, multiplexing, transport | Written from scratch in `core/` |
| Reach a receiver on the network | Miracast over Infrastructure (MS-MICE), no privileges needed |
| Reach a receiver over Wi-Fi Direct | `WifiP2pManager`, plus **one** privileged call |

The privileged call is `WifiP2pManager.setWfdInfo`. It marks the phone as a Miracast source, and receivers ignore
phones without that mark. It needs `CONFIGURE_WIFI_DISPLAY`, which apps cannot get, but which Android's own shell
user has held since Android 14. A helper makes that single call through Shizuku, `adb` or root, then exits.

## Alternatives considered

| Option | Why not |
|---|---|
| Set `persist.debug.wfd.enable=1` or overlay `config_enableWifiDisplay` | Shows the menu, but the sender behind it is still gone |
| Replace `mediaserver` with a build that has the old sender | Root only, tied to the exact system build, and can break all media playback |
| Hook `RemoteDisplay` in `system_server` and bring back the built-in Cast menu | Root only, and a bug there can stop the phone from starting. Possible later on top of `core/`, see below |
| Qualcomm or Samsung Miracast components | Need vendor parts that Tensor phones do not have |
| A custom ROM | LineageOS keeps the old sender. Good, but not a layer on top of stock Android |

## Steps

1. **Research**: what was removed, what is left, the protocols, existing projects. The claims that shaped the design were
   checked against AOSP source, a specification or first-hand reports. Some could not be verified, notably that receivers accept a
   source without HDCP; see the verification notes.
2. **Protocol core** in plain Kotlin, without Android, so that it can be tested on a PC.
3. **Independent test receiver** in Python, written from the specifications rather than from the core.
4. **Android app**: discovery, connection, capture, encoding, user interface.
5. **Privileged helper** for Wi-Fi Direct.
6. **Test on an emulator**, then review.
7. **Test on a real Pixel with real receivers.** Not done yet. See [TESTING.md](TESTING.md).

## Possible next steps

- **Built-in Cast menu for rooted phones.** Four native methods of `android.media.RemoteDisplay` have kept the same
  signatures from Android 14 to 17. A Zygisk module could route them to `core/`. The notes are in
  [root integration notes](<../research_notes/Miracast support for Pixel phones/root_system_integration.md>).
- **PIN pairing for Miracast over Infrastructure**, for receivers that insist on it. This needs DTLS.
- **HEVC and 4K** from Wi-Fi Display R2.

HDCP is not planned: it needs licensed keys. Protected video stays black on the receiver.
