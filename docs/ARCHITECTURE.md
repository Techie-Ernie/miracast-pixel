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

**Formats step down in a fixed order.** The best mode that both sides support comes first. Stepping down ends at 640x480 at
60 fps, which the specification makes mandatory. A receiver that lists only High profile is offered High profile, but still gets
Constrained Baseline, which its decoder can play as well.

**Audio starts with the stream and never stops.** Some receivers end a session in which negotiated audio does not arrive.
If capture fails, at the start or later, the phone sends silence.

**Picture and sound share one delay.** Each sample is due 100 ms after its capture. If something would arrive late, the delay goes up for both,
because receivers expect audio timestamps to be exactly as far apart as the audio. When the delay is no longer needed, the stream skips
ahead once at a key frame.

**The Wi-Fi Direct channel stays open while the app runs.** The Wi-Fi service forgets that the phone is a Miracast source
when the last Wi-Fi Direct user goes away. Keeping the channel open lets the privileged helper exit right after its call.

**One privileged call, one short-lived helper.** The helper takes no parameters and only turns source mode on. The app itself runs
as an ordinary app. Allowing Shizuku or root is a lasting grant to the whole app, though; it can be revoked in Shizuku or the root manager. The
`adb` command leaves no grant behind.

## Security

- The RTSP connection decides who sees the screen. It is accepted only from the address of the receiver the user picked, and
  everything else is dropped. Over Wi-Fi Direct, that is the group owner's address, or the one that Android gave to the receiver. Before
  Android 15, a phone that owns the group cannot ask for it, and accepts any other member of the group.
- **Names are not proof.** Neither mDNS nor Wi-Fi Direct with a button press shows who a device really is. The list shows the address
  of receivers on the network; the user has to check that the picture appears on the right screen.
- Android asks for consent before every cast, and shows its own indicator while the screen is captured.
- **Over a normal network the stream is not encrypted**, as in Miracast over Infrastructure without a PIN. Anyone who can
  read traffic on that network can watch. Over Wi-Fi Direct, the link itself is encrypted with WPA2.
- `FLAG_SECURE` windows and protected video are black on the receiver. That is Android's rule, and the app does not
  try to get around it.
