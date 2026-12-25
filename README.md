# Miracast Bridge

Mirrors the screen of a Pixel phone to Miracast receivers: TVs, Windows PCs, projectors and dongles. No root needed.

Google deleted Android's Miracast sender in 2017, so Pixel phones only cast to Chromecast devices. Most of the parts
around it are still in Android 17. This app supplies the missing sender. [How that works](docs/PLAN.md).

> **Status: early.** Both ways to connect work between Android 17 emulators and a test receiver, with picture and sound. It has
> **not been tried on a real Pixel or a real TV yet**. If you do, please keep the log (*Copy log* in the app).

## Two ways to connect

| | On your network | Wi-Fi Direct |
|---|---|---|
| Works with | Receivers that support Miracast over Infrastructure, such as Windows PCs and some LG and Roku TVs | Most other Miracast receivers, including Samsung TVs and dongles |
| Android version | 13 or newer | 14 or newer, or 13 with root |
| Setup | None | One step, see below |

## Install

There is no ready-made download. Build it with JDK 21 and the Android SDK (platform 37):

```sh
./gradlew :app:assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

## Use

1. Open screen mirroring on the TV. On Windows, open the *Wireless Display* app.
2. Open Miracast Bridge, tap the screen's name and allow the capture. If the name does not appear but both devices are on
   the same network, use *Enter an address* with the TV's IP address.

### Turning on Wi-Fi Direct

TVs ignore phones that do not announce themselves as a Miracast source, and Android reserves that setting. The app needs help with
this once each time Wi-Fi or the app restarts. Use one of these:

- **Shizuku**: with [Shizuku](https://shizuku.rikka.app) running, tap *Turn on with Shizuku*. After that it happens by itself.
- **A computer**: with USB debugging on and the app open, run `adb shell`, then enter this (*Turn on from a computer* shows it too):

  ```sh
  CLASSPATH=$(pm path org.miracastbridge | cut -d: -f2) app_process / org.miracastbridge.privileged.WfdCommand
  ```

- **Root**: tap *Turn on with root*.

The helper makes one call and exits. It changes nothing permanently. Allowing the app in Shizuku or in a root manager does last, until you
revoke it there.

## Limits

- **Protected video stays black.** Netflix and similar apps need HDCP, which requires licensed keys.
- **Some apps are silent.** Apps can forbid others to record their sound.
- **Sound also plays on the phone.** Turning down the phone's volume does not affect the TV.
- **Turning the screen off or locking the phone ends the cast.** The app keeps the screen from turning off by itself.
- **A VPN can block casting.** Most VPNs do not let other apps reach nearby devices. The app says so; pause the VPN or exclude the app from it.
- **On your network, the picture is not encrypted.** Use Wi-Fi Direct on networks you do not trust.
- **Names can be faked.** Any device nearby can call itself "Living Room TV". Check that the picture appears on the right screen.
- Receivers that require a PIN over the network are not supported.
- H.264 up to 1080p at 60 fps, no 4K.

## Other projects

This app was written from the specifications. Two projects got there first and are worth a look:

- [Mirra](https://github.com/BlueCartoonCat/mirra): Miracast over Wi-Fi Direct with Shizuku. A contributor reports it working from a
  Pixel 11 Pro XL to a Samsung TV.
- [Corpeti Cast](https://github.com/joan-mp/corpeti-cast): Miracast over the network. Its author reports it working from a Pixel 10 Pro to an
  LG TV.

## Documents

- [Plan](docs/PLAN.md): what is missing in Android, and the options considered
- [Architecture](docs/ARCHITECTURE.md): how the app is built, and its security
- [Testing](docs/TESTING.md): what has been tested, and how to repeat it
- [Research report](<reports/Miracast support for Pixel phones.md>), with [notes](<research_notes/Miracast support for Pixel phones>)
