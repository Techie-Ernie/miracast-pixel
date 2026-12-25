# Architecture

```
                 app/ (Android)                                     core/ (plain Kotlin, tested on a PC)
 ┌───────────────────────────────────────────────┐    ┌──────────────────────────────────────────────────┐
 │ discovery/LanDiscovery      mDNS              │    │ mice/MiceClient       announce over TCP 7250     │
 │ discovery/P2pLink           Wi-Fi Direct      │    │ rtsp/SourceController session thread and socket  │
 │ privileged/WfdSourceMode    one shell call    │    │ rtsp/WfdSourceSession the M1 to M16 exchange     │
 │                                               │    │ wfd/                  formats and capabilities   │
 │ cast/CastService            foreground service│    │ ts/                   MPEG-TS, ADTS, LPCM        │
 │ cast/CastSession            one cast ─────────┼───►│ rtp/MediaStreamer     pacing, clock, UDP         │
 │ media/ScreenRenderer        constant fps      │    │ h264/AnnexB           parameter sets, AUD        │
 │ media/VideoEncoder          MediaCodec        │    └──────────────────────────────────────────────────┘
 │ media/AudioStreamer         playback capture  │
 └───────────────────────────────────────────────┘
```

## One cast

1. **Reach the receiver.**
   - Network: open TCP 7250 on the receiver and send `SOURCE_READY` with the phone's name and RTSP port.
   - Wi-Fi Direct: join a group with the receiver. It already knows the port from the phone's Wi-Fi Display
     information element.
2. **The receiver connects back** to the phone's RTSP port, normally 7236. The phone is the server, and it speaks first.
3. **Negotiate.** The phone asks for the receiver's formats, picks one, and tells the receiver to start (`SETUP`, `PLAY`).
4. **Stream.** H.264 and AAC or LPCM, in MPEG-TS, in RTP, over UDP.
5. **Keep alive** every 10 seconds, until either side sends `TEARDOWN` or stops answering.

## Decisions worth knowing

**The picture is sent at a constant rate.** Android delivers a frame only when the screen changes. Receivers take a
pause for a fault, so `ScreenRenderer` redraws the last picture on every tick.

**Constrained Baseline only.** Every Miracast receiver must support it, and it cannot contain B-frames, which add delay.

**Formats step down in a fixed order.** The best mode that both sides support comes first, and the list always ends with
640x480 at 60 fps, which the specification makes mandatory. High profile is never offered.

**Audio starts with the stream and never stops.** Some receivers end a session in which negotiated audio does not arrive.
If capture fails, the phone sends silence.

**The Wi-Fi Direct channel stays open while the app runs.** The Wi-Fi service forgets that the phone is a Miracast source
when the last Wi-Fi Direct user goes away. Keeping the channel open lets the privileged helper exit right after its call.

**One privileged call, one short-lived helper.** The helper takes no parameters and only turns source mode on. The app never
runs with more privileges than any other app.

## Security

- The RTSP connection decides who sees the screen. On a network, it is accepted only from the address of the receiver
  the user picked. Over Wi-Fi Direct, it is accepted only on the group's own address. Everything else is dropped.
- Android asks for consent before every cast, and shows its own indicator while the screen is captured.
- **Over a normal network the stream is not encrypted**, as in Miracast over Infrastructure without a PIN. Anyone who can
  read traffic on that network can watch. Over Wi-Fi Direct, the link itself is encrypted with WPA2.
- `FLAG_SECURE` windows and protected video are black on the receiver. That is Android's rule, and the app does not
  try to get around it.
