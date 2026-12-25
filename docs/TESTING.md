# Testing

## What has been tested

On Android 17 QPR2 emulators (`CE4A.260930.018`), casting to `tools/fake_sink.py`, which shares no code with the app. For Wi-Fi Direct,
a second emulator played the TV over the emulators' simulated radio.

| Test | Result |
|---|---|
| Cast over the network, picture and sound | Works, no lost packets |
| Cast over Wi-Fi Direct, with the TV or the phone owning the group | Works, no lost packets |
| Finding receivers on the network and over Wi-Fi Direct | Works |
| Turning on Wi-Fi Direct source mode with the `adb` command | Works, and lasts after the helper exits |
| Sound as AAC and as LPCM | Correct, timestamps even apart from corrections in the first second and at a skip |
| Lip sync, casts of 40 s at 720p and 1080p | Median offsets of 5 and 18 ms, no flash more than 37 ms off |
| Frame rate at 720p, 30 fps | 1188 of 1200 frames |
| Frame rate at 1080p, 30 fps | 1186 of 1199 frames. Only about 20 per second when the PC is busy, because the emulator encodes in software |
| Receivers with AAC, with LPCM only, without sound, and with High profile only | All negotiate and stream |
| PAUSE right after PLAY, then PLAY again | Resumes |
| Rotation, also while Android asks for permission; app in the background | Works |
| Ending on either side, screen off, receiver vanishing or missing, TV declining | App cleans up and says what happened |
| Another app on the phone connecting before the TV does | Rejected |
| VPN that takes all traffic, on either route | The app says that the VPN is in the way |
| VPN that leaves the local network alone | Works |

If the person at an Android-based TV declines, the first time the TV does not tell the phone. The app then waits for its time limit.

Not tested:

- **Any Pixel, and any real receiver**
- Android versions other than 17
- Shizuku and root
- 60 fps, and any hardware encoder

## Unit tests

```sh
./gradlew :core:test
```

They compare the protocol code with byte sequences from the specifications.

## The test receiver

`tools/fake_sink.py` needs only Python 3. It behaves like a TV on the network, checks every packet and saves the stream.

```sh
tools/fake_sink.py --out cast.ts --seconds 20
ffplay cast.ts
```

On a phone in the same network, choose *Enter an address* and type the computer's IP address. `--profile` imitates different receivers, `--pause`
sends PAUSE after PLAY.

### With an emulator

```sh
adb emu redir add tcp:17236:7236
tools/fake_sink.py --bind 127.0.0.1 --rtsp 127.0.0.1:17236
```

Then connect the app to `10.0.2.2`.

### Over Wi-Fi Direct, with two emulators

Emulators that run at the same time can reach each other over Wi-Fi Direct. The debug build contains a stand-in for the TV: it announces a display and passes
everything on to the test receiver on the PC. With the app installed on both and `emulator-5556` as the TV:

```sh
adb -s emulator-5556 shell
CLASSPATH=$(pm path org.miracastbridge | cut -d: -f2) app_process / org.miracastbridge.debug.WifiDirectSink
```

On the other emulator, turn on source mode as described in the [README](../README.md), pick the TV in the app, and accept on the TV's screen. Then, on the PC:

```sh
adb -s emulator-5556 forward tcp:27236 tcp:17236
tools/fake_sink.py --bind 127.0.0.1 --no-mice --rtsp 127.0.0.1:27236 --rtp-port 19000 --out cast.ts
```

## Without a phone

This casts a raw H.264 file with the app's own protocol code. The file needs access unit delimiters:

```sh
ffmpeg -f lavfi -i testsrc2=s=1920x1080:r=30 -t 20 -c:v libx264 -profile:v baseline -bf 0 -g 60 -x264-params aud=1 test.h264
./gradlew :core:demoSource --args="127.0.0.1 $PWD/test.h264 30"
```

## Lip sync on a real TV

The debug build has a screen that flashes and beeps once a second. Start it during a cast:

```sh
adb shell am start -n org.miracastbridge/.debug.SyncTestActivity
```

## Reporting a receiver

Useful to know: phone, Android version, receiver model, which of the two ways was used, and the text from *Copy log*. The log contains
the names and network addresses of your devices.
