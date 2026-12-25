# Testing

## What has been tested

On an Android 17 QPR2 emulator (`CE4A.260930.018`), casting to `tools/fake_sink.py`, which shares no code with the app:

| Test | Result |
|---|---|
| Cast over the network with picture and sound | Works, no lost packets |
| Lip sync, three casts at 720p | Median offsets of 16, 32 and 44 ms. Single flashes vary by up to 230 ms on the emulator |
| Frame rate at 720p, 30 fps | 442 of 450 frames |
| Frame rate at 1080p, 30 fps | About 20 fps. The emulator encodes in software; a phone has a hardware encoder |
| Receivers with AAC, with LPCM only, without sound, and with High profile only | All negotiate and stream |
| PAUSE right after PLAY, then PLAY again | Resumes |
| Rotation, app in the background | Works |
| Disconnecting on either side, receiver vanishing, no receiver at all | App cleans up and says what happened |
| Connection from a device other than the chosen receiver | Rejected |
| Turning on Wi-Fi Direct source mode with the `adb` command | Works, and lasts after the helper exits |

Not tested:

- Any Pixel, and any real receiver
- Casting over Wi-Fi Direct
- Shizuku and root
- The LPCM sound itself, beyond its packet format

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

With an emulator:

```sh
adb emu redir add tcp:17236:7236
tools/fake_sink.py --bind 127.0.0.1 --rtsp 127.0.0.1:17236
```

Then connect the app to `10.0.2.2`.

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
