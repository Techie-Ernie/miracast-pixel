# Wi-Fi Display (Miracast) R1/R2 wire protocol — implementer's reference for a SOURCE

## 1. WFD Information Element: layout, bit fields, and how Android encodes it

### Takeaway
A plain P2P source that accepts sessions is one 9-byte subelement, `00 0006 0010 1C44 0032` (Device Info: source + session available, port 7236, 50 Mbps). It is wrapped in a vendor IE `DD len 50 6F 9A 0A`. Android's `WifiP2pWfdInfo` produces exactly the 6-byte body, and `setWfdInfo` is gated on `CONFIGURE_WIFI_DISPLAY`.

### Cited Findings

**How to read this file (currency of the sources)**
- *Spec*: Wi-Fi Display Technical Specification **v2.1** (© 2017 Wi-Fi Alliance, covers R1 + R2), read from a copy hosted publicly by Barco. [WFD v2.1 whole document](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- *History*: AOSP's own native source stack (`libstagefright/wifi-display`), read at tag `android-8.1.0_r1`. It is not in current Android. The same path returned an HTTP error for `android-9.0.0_r1`. [AOSP 8.1 WifiDisplaySource.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/WifiDisplaySource.cpp)
- *Current (Android 16 / main)*: `WifiP2pWfdInfo`, `WifiP2pServiceImpl`, `WifiDisplayController`. The `android-16.0.0_r1` and `main` copies of `WifiDisplayController.java` that I fetched were byte-identical. [WifiDisplayController.java, android-16.0.0_r1](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/services/core/java/com/android/server/display/WifiDisplayController.java)
- *Current (Nov 2026)*: GNOME Network Displays (GND), a maintained open-source source implementation, commit `4c362f3d`. [GND README.md](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/blob/4c362f3d2c020686ee46ea7275f4f0448d04ece0/README.md)
- *Older*: Intel WDS (last commit 2022-08) has a real source↔TV RTSP capture from 2014. [WDS rtsp-capture-win8.txt](https://github.com/intel/wds/blob/2d7db6cd406ed59ac9c88c58904aab294d3fc35d/datadumps/rtsp-capture-win8.txt)
- *Sinks used for cross-checks*: MiracleCast (2026-03) and lazycast (2025-04). [MiracleCast ctl-sink.c](https://github.com/albfan/miraclecast/blob/0b7f1f1f6586dc65ff480f3cda5c2170a70aa020/src/ctl/ctl-sink.c) [lazycast d2.py](https://github.com/homeworkc/lazycast/blob/a089e1dde9faf14252b3da37477c64821ea7890b/d2.py)

**IE framing** (all multi-octet fields are big-endian)
- `DD | Length(1) | OUI 50 6F 9A | OUI-Type 0A | subelements…`. Length = 4 + total subelement bytes. Each subelement is `ID(1) | Length(2, BE) | body`. Unknown IDs are ignored. If the content exceeds one IE, several WFD IEs are sent and their bodies concatenated. [WFD v2.1 §5.1](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)

| ID | Subelement | Body length |
|---|---|---|
| 0 | WFD Device Information | 6 |
| 1 | Associated BSSID | 6 |
| 2–5 | Reserved | – |
| 6 | Coupled Sink Information | 7 |
| 7 | WFD Extended Capability | 2 |
| 8 | Local IP Address (version=1 + IPv4) | 5 |
| 9 | WFD Session Information (24-byte descriptors, sent by a GO) | 24·n |
| 10 | Alternative MAC Address | 6 |
| 11 | WFD R2 Device Information | 2 |
| 12–255 | Reserved | – |

Table source: [WFD v2.1 §5.1](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)

**Device Information body (ID 0, 6 bytes)**
- `bitmap(2) | session mgmt control port(2) | max throughput in Mbps(2)`. The port defaults to 7236; any other choice should be in 49152–65535. [WFD v2.1 §5.1.2](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)

| Bits | Meaning |
|---|---|
| 1:0 | 00 source, 01 primary sink, 10 secondary sink, 11 dual role (source or primary sink) |
| 2 | Coupled-sink operation supported at source |
| 3 | Coupled-sink operation supported at sink |
| 5:4 | Session availability: 00 not available, 01 available, 10/11 reserved |
| 6 | WFD Service Discovery supported |
| 7 | Preferred connectivity: 0 P2P, 1 TDLS |
| 8 | HDCP 2.x content protection supported |
| 9 | 802.1AS time sync supported |
| 10 | Audio **un**supported at primary sink |
| 11 | Audio-only session supported at source |
| 12 | TDLS persistent group |
| 13 | TDLS persistent group re-invoke |
| 15:14 | Reserved |

Table source: [WFD v2.1 §5.1.2](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)

- Extended Capability (ID 7) bits: 0 UIBC, 1 I2C, 2 preferred display mode, 3 standby/resume, 4 TDLS persistent, 5 TDLS persistent BSSID. [WFD v2.1 §5.1](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- R2 Device Information (ID 11), 2 bytes: bits 1:0 give the role (00 source, 01 primary sink, 11 dual role, 10 reserved). [WFD v2.1 §5.1](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)

**Android encoding (current)**
- `getDeviceInfoHex()` is `String.format(Locale.US, "%04x%04x%04x", mDeviceInfo, mCtrlPort, mMaxThroughput)`. It is the 6-byte body only, with no subelement ID or length. `getR2DeviceInfoHex()` is `"%04x%04x", 2, mR2DeviceInfo` and *does* carry a length. [WifiP2pWfdInfo.java, android-16.0.0_r1](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-16.0.0_r1/framework/java/android/net/wifi/p2p/WifiP2pWfdInfo.java)
- `setSessionAvailable(true)` sets bit 4 and clears bit 5. `DEVICE_TYPE_WFD_SOURCE=0`, `_PRIMARY_SINK=1`, `_SECONDARY_SINK=2`, `_SOURCE_OR_PRIMARY_SINK=3`. `setR2DeviceType` needs API S, and R2 info requires `WifiManager#isWifiDisplayR2Supported()`. [WifiP2pWfdInfo.java, android-16.0.0_r1](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-16.0.0_r1/framework/java/android/net/wifi/p2p/WifiP2pWfdInfo.java)
- The platform's own source config is `setEnabled(true); setDeviceType(DEVICE_TYPE_WFD_SOURCE); setSessionAvailable(true); setControlPort(7236); setMaxThroughput(50)` (`DEFAULT_CONTROL_PORT = 7236`, `MAX_THROUGHPUT = 50`). [WifiDisplayController.java, android-16.0.0_r1](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/services/core/java/com/android/server/display/WifiDisplayController.java)
- `WifiP2pManager.SET_WFD_INFO` is rejected with `SET_WFD_INFO_FAILED` unless the *sending uid* holds `android.Manifest.permission.CONFIGURE_WIFI_DISPLAY`. The log line is `No WFD permission, uid = `. The service then calls `setWfdEnable`, `setWfdDeviceInfo(getDeviceInfoHex())` and, on S+ with R2 info present, `setWfdR2DeviceInfo(...)`. [WifiP2pServiceImpl.java, android-16.0.0_r1](https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/tags/android-16.0.0_r1/service/java/com/android/server/wifi/p2p/WifiP2pServiceImpl.java)
- wpa_supplicant (main) puts Device Info, R2 Device Info, Associated BSSID and Coupled Sink into Beacon, (Re)Assoc Req, GO Negotiation and Provision Discovery Req. Probe Req adds Extended Capability. Probe Resp adds Extended Capability and Session Info. Invitation and PD Resp add Session Info but not Extended Capability. [wpa_supplicant wifi_display.c, main](https://android.googlesource.com/platform/external/wpa_supplicant_8/+/refs/heads/main/wpa_supplicant/wifi_display.c)

**Second implementation**
- GND's static IE body is `"\x00\x00\x06\x00\x90\x1c\x44\x00\xc8"`: ID 0, length 6, bitmap `0x0090`, port `0x1C44` = 7236, 200 Mbps. `0x0090` is session-available plus bit 7. [GND nd-wfd-p2p-sink.c](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/blob/4c362f3d2c020686ee46ea7275f4f0448d04ece0/src/nd-wfd-p2p-sink.c)

### Inferences
- The full IE for Android's configuration is `DD 0D 50 6F 9A 0A 00 00 06 00 10 1C 44 00 32`. I assembled this from the framing and `getDeviceInfoHex()` = `00101c440032`; I did not capture it over the air.
- GND's bit 7 means "TDLS preferred" by the spec table, although GND connects over P2P. It works in practice, so sinks appear not to act on it. Use `0x0010`.
- If the source will not do HDCP, leave bit 8 clear.

### Gaps
- UNCONFIRMED: which commit removed `wifi-display` from AOSP. I only know it is present in 8.1.0_r1 and that the 9.0.0_r1 path did not resolve.
- UNCONFIRMED: whether any sink filters sources by the max-throughput value.

## 2. RTSP control plane: connection, rules, and M1–M16

### Takeaway
The source is the TCP **server** (port 7236) and the sink dials in, yet the source speaks first (M1). M1–M5 run source→sink except M2; SETUP, PLAY, PAUSE and TEARDOWN always come *from the sink*, with the source prompting them through `wfd_trigger_method`. The source must send M16 keep-alives itself: use `timeout=30` and send every 25 s.

### Cited Findings

**Connection**
- "The TCP connection shall be initiated by the WFD Sink. The WFD Source plays the TCP server role and the WFD Sink plays the TCP client role." [WFD v2.1 §4.5.4](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- Sink implementations agree: lazycast connects to `(sourceip, 7236)`. [lazycast d2.py](https://github.com/homeworkc/lazycast/blob/a089e1dde9faf14252b3da37477c64821ea7890b/d2.py)
- With P2P, TCP should be up within 90 s of the end of the WPA2 4-way handshake; the sink retries. [WFD v2.1 §6.5.2](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- Android's controller allows 30 s for the P2P connection and 30 s for RTSP (`CONNECTION_TIMEOUT_SECONDS`, `RTSP_TIMEOUT_SECONDS`), with `CONNECT_MAX_RETRIES = 3`. [WifiDisplayController.java, android-16.0.0_r1](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/services/core/java/com/android/server/display/WifiDisplayController.java)
- **R2 over infrastructure**: the sink advertises mDNS `_display._tcp.local`. The source first opens TCP *to the sink's* SRV port and sends a WFD R2 Command carrying the source's control port; the sink then connects back to the source's RTSP port. [WFD v2.1 §4.8.1](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- **Microsoft's variant (MS-MICE)** does the same on sink TCP port **7250**. The message is `Size(2 BE) | Version 01 | Command | TLVs`, with SOURCE_READY=0x01 and STOP_PROJECTION=0x02. TLVs are `Type(1) | Length(2) | Value`: 0x00 friendly name (UTF-16, ≤520 bytes), 0x02 RTSP port, 0x03 source ID (16 bytes). [MS-MICE §2.2](https://winprotocoldoc.z19.web.core.windows.net/MS-MICE/%5bMS-MICE%5d.pdf) GND implements it. [GND nd-wfd-mice-sink.c](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/blob/4c362f3d2c020686ee46ea7275f4f0448d04ece0/src/nd-wfd-mice-sink.c)

**General rules**
- CSeq: each side keeps its **own** counter for the requests it sends, incrementing by 1; the two start values are independent. A response echoes the request's CSeq. [WFD v2.1 §6.6.1](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- `Require: org.wfa.wfd1.0` goes in M1 and M2 requests. `org.wfa.wfd1.0` is also the first token of `Public`. [WFD v2.1 §6.2.1](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- Request URI for source→sink messages is `rtsp://localhost/wfd1.0`. Sink→source messages use the presentation URL given in M4. [WFD v2.1 §6.2](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- Header syntax is name, one colon, one space, value. Names are case-insensitive; methods are case-sensitive. A body needs `Content-Type: text/parameters` and `Content-Length`; every parameter line ends in CRLF and the count includes it. [WFD v2.1 §6.6](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- Timers: M1 within 6 s of TCP connect; 5 s to answer a request; 6 s gap allowed to the next request until the session is up; 9 s M6→M7 when HDCP is in use. [WFD v2.1 §6.5](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- Keep-alive: the interval between M16 requests "shall be smaller than the timeout value set by the RTSP M6 Response message minus 5 seconds". The timeout is ≥10 s, default 60 s when absent. Any M16 response counts as alive "independent on the RTSP status code". If the sink gets no M16 in the timeout period it "shall abort the RTSP session". [WFD v2.1 §6.5.1](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- AOSP: `timeout=30`, M16 every 25 s (`kPlaybackSessionTimeoutUs - 5000000ll`), 1 s reaper. [AOSP 8.1 WifiDisplaySource.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/WifiDisplaySource.cpp) GND: 30 s / 25 s. [GND wfd-client.c](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/blob/4c362f3d2c020686ee46ea7275f4f0448d04ece0/src/wfd/wfd-client.c) WDS: 60 s / 55 s. [WDS source.cpp](https://github.com/intel/wds/blob/2d7db6cd406ed59ac9c88c58904aab294d3fc35d/libwds/source/source.cpp)
- Errors: a sink refusing a parameter answers `303 See Other` with a body such as `wfd_video_formats: 415, 457`. PLAY while playing → 406 `in-play-state`; PAUSE while paused → 406 `in-pause-state`. PLAY/PAUSE must not carry `Range`. [WFD v2.1 §6.2–6.4](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)

**Message map**

| Msg | Direction | Method | Purpose |
|---|---|---|---|
| M1 | source→sink | OPTIONS | Methods supported by sink |
| M2 | sink→source | OPTIONS | Methods supported by source |
| M3 | source→sink | GET_PARAMETER | Query sink capabilities |
| M4 | source→sink | SET_PARAMETER | Set the one chosen format (repeatable mid-session) |
| M5 | source→sink | SET_PARAMETER | `wfd_trigger_method: SETUP / PLAY / PAUSE / TEARDOWN` |
| M6 | sink→source | SETUP | Transport, Session ID, timeout |
| M7 | sink→source | PLAY | Start (or resume) streaming |
| M8 | sink→source | TEARDOWN | End session |
| M9 | sink→source | PAUSE | Pause |
| M10 | sink→source | SET_PARAMETER | `wfd_route` (coupled sink audio route) |
| M11 | sink→source | SET_PARAMETER | `wfd_connector_type` changed |
| M12 | either | SET_PARAMETER | `wfd_standby` |
| M13 | sink→source | SET_PARAMETER | `wfd_idr_request` |
| M14 | either | SET_PARAMETER | `wfd_uibc_capability` |
| M15 | either | SET_PARAMETER | `wfd_uibc_setting` |
| M16 | source→sink | GET_PARAMETER, no body | Keep-alive |

Table source: [WFD v2.1 §6.4](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)

**Example exchange.** Built from the spec's Table 122 example and AOSP's message builders. Content-Length values were computed by script. S = source, K = sink; every line ends in CRLF. [WFD v2.1 App. E, Table 122](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf) [AOSP 8.1 WifiDisplaySource.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/WifiDisplaySource.cpp)

```
--- M1 request  S→K
OPTIONS * RTSP/1.0
CSeq: 1
Require: org.wfa.wfd1.0

--- M1 response  K→S
RTSP/1.0 200 OK
CSeq: 1
Public: org.wfa.wfd1.0, SET_PARAMETER, GET_PARAMETER

--- M2 request  K→S
OPTIONS * RTSP/1.0
CSeq: 1
Require: org.wfa.wfd1.0

--- M2 response  S→K
RTSP/1.0 200 OK
CSeq: 1
Public: org.wfa.wfd1.0, SETUP, TEARDOWN, PLAY, PAUSE, GET_PARAMETER, SET_PARAMETER

--- M3 request  S→K
GET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0
CSeq: 2
Content-Type: text/parameters
Content-Length: 59

wfd_video_formats
wfd_audio_codecs
wfd_client_rtp_ports
--- M3 response  K→S
RTSP/1.0 200 OK
CSeq: 2
Content-Type: text/parameters
Content-Length: 259

wfd_video_formats: 40 00 01 10 0001FFFF 053C7FFF 00000FFF 00 0000 0000 11 none none, 02 10 0001FFFF 053C7FFF 00000FFF 00 0000 0000 11 none none
wfd_audio_codecs: LPCM 00000003 00, AAC 00000001 00
wfd_client_rtp_ports: RTP/AVP/UDP;unicast 19000 0 mode=play
--- M4 request (1080p30, CBP, level 4.0, AAC stereo)  S→K
SET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0
CSeq: 3
Content-Type: text/parameters
Content-Length: 247

wfd_video_formats: 00 00 01 04 00000080 00000000 00000000 00 0000 0000 00 none none
wfd_audio_codecs: AAC 00000001 00
wfd_presentation_URL: rtsp://192.168.49.1/wfd1.0/streamid=0 none
wfd_client_rtp_ports: RTP/AVP/UDP;unicast 19000 0 mode=play
--- M4 response  K→S
RTSP/1.0 200 OK
CSeq: 3

--- M5 request  S→K
SET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0
CSeq: 4
Content-Type: text/parameters
Content-Length: 27

wfd_trigger_method: SETUP
--- M5 response  K→S
RTSP/1.0 200 OK
CSeq: 4

--- M6 request  K→S
SETUP rtsp://192.168.49.1/wfd1.0/streamid=0 RTSP/1.0
CSeq: 2
Transport: RTP/AVP/UDP;unicast;client_port=19000

--- M6 response  S→K
RTSP/1.0 200 OK
CSeq: 2
Session: 6B8B4567;timeout=30
Transport: RTP/AVP/UDP;unicast;client_port=19000;server_port=50000

--- M7 request  K→S
PLAY rtsp://192.168.49.1/wfd1.0/streamid=0 RTSP/1.0
CSeq: 3
Session: 6B8B4567

--- M7 response (then start RTP with SPS+PPS+IDR)  S→K
RTSP/1.0 200 OK
CSeq: 3
Session: 6B8B4567

--- M16 request (every 25 s; no body)  S→K
GET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0
CSeq: 5
Session: 6B8B4567

--- M16 response  K→S
RTSP/1.0 200 OK
CSeq: 5

--- M13 request (IDR)  K→S
SET_PARAMETER rtsp://192.168.49.1/wfd1.0/streamid=0 RTSP/1.0
CSeq: 4
Session: 6B8B4567
Content-Type: text/parameters
Content-Length: 17

wfd_idr_request
--- M13 response  S→K
RTSP/1.0 200 OK
CSeq: 4
Session: 6B8B4567

--- M9 request  K→S
PAUSE rtsp://192.168.49.1/wfd1.0/streamid=0 RTSP/1.0
CSeq: 5
Session: 6B8B4567

--- M9 response  S→K
RTSP/1.0 200 OK
CSeq: 5
Session: 6B8B4567

--- M5 variants (same shape; sink follows with PLAY / PAUSE / TEARDOWN)  S→K
SET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0
CSeq: 6
Content-Type: text/parameters
Content-Length: 30

wfd_trigger_method: TEARDOWN
--- M8 request  K→S
TEARDOWN rtsp://192.168.49.1/wfd1.0/streamid=0 RTSP/1.0
CSeq: 6
Session: 6B8B4567

--- M8 response (then close TCP and UDP)  S→K
RTSP/1.0 200 OK
CSeq: 6
Session: 6B8B4567

```

Rarely used requests, same framing; each is answered with `RTSP/1.0 200 OK` and the matching CSeq. [WFD v2.1 §6.4.10–6.4.15](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
```
--- M10 request (coupled sink only)  K→S
SET_PARAMETER rtsp://192.168.49.1/wfd1.0/streamid=0 RTSP/1.0
CSeq: 7
Session: 6B8B4567
Content-Type: text/parameters
Content-Length: 20

wfd_route: primary
--- M11 request  K→S
SET_PARAMETER rtsp://192.168.49.1/wfd1.0/streamid=0 RTSP/1.0
CSeq: 8
Session: 6B8B4567
Content-Type: text/parameters
Content-Length: 24

wfd_connector_type: 05
--- M12 request  either
SET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0
CSeq: 7
Session: 6B8B4567
Content-Type: text/parameters
Content-Length: 13

wfd_standby
--- M14 request  S→K
SET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0
CSeq: 8
Session: 6B8B4567
Content-Type: text/parameters
Content-Length: 116

wfd_uibc_capability: input_category_list=GENERIC;generic_cap_list=Mouse, SingleTouch;hidc_cap_list=none;port=50010
--- M15 request  S→K
SET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0
CSeq: 9
Session: 6B8B4567
Content-Type: text/parameters
Content-Length: 26

wfd_uibc_setting: enable
```

**Behaviour attached to each message**
- **M1/M2**: M2 can arrive before or after the M1 response, because the sink sends it independently. AOSP sends M3 straight after answering M2. [AOSP 8.1 WifiDisplaySource.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/WifiDisplaySource.cpp) GND waits 500 ms after connect before M1. [GND wfd-client.c](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/blob/4c362f3d2c020686ee46ea7275f4f0448d04ece0/src/wfd/wfd-client.c)
- **M3**: video formats, audio codecs and client RTP ports must be asked for (as applicable); `wfd_content_protection` only "if the WFD Device supports HDCP system 2.x". Asking for an optional parameter implies the source supports that feature. A sink should answer only what was asked. [WFD v2.1 §6.3–6.4.3](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf) AOSP asks for `wfd_content_protection, wfd_video_formats, wfd_audio_codecs, wfd_client_rtp_ports`. [AOSP 8.1 WifiDisplaySource.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/WifiDisplaySource.cpp) WDS asks for video, audio and ports. [WDS cap_negotiation_state.cpp](https://github.com/intel/wds/blob/2d7db6cd406ed59ac9c88c58904aab294d3fc35d/libwds/source/cap_negotiation_state.cpp) GND asks for ports, audio, video, `wfd_display_edid`, `wfd_idr_request_capability` and `microsoft_cursor`. [GND wfd-params.c](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/blob/4c362f3d2c020686ee46ea7275f4f0448d04ece0/src/wfd/wfd-params.c)
- **M4**: exactly one video tuple and one audio tuple, plus `wfd_presentation_URL` and `wfd_client_rtp_ports`. AOSP echoes the sink's `wfd_client_rtp_ports` value verbatim. [AOSP 8.1 WifiDisplaySource.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/WifiDisplaySource.cpp) For a change during a session, M4 must include `wfd_av_format_change_timing`; the first M4 must not. [WFD v2.1 §6.1, §4.10.3.2](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- **M6**: `client_port=P` for RTP only, `client_port=P-P+1` if the sink wants RTCP. The source answers with `server_port`, with a second port only if it accepts RTCP. [WFD v2.1 §6.2.4](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- **M7**: the first video frame must be an IDR preceded by SPS and PPS. [WFD v2.1 §6.4.7](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- **M8**: the source never sends TEARDOWN itself; it sends the trigger and waits for M8. AOSP waits 2 s, then drops the connection: "We're willing to wait up to 2 secs for this message to arrive, after that we'll force a disconnect". [AOSP 8.1 WifiDisplaySource.h](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/WifiDisplaySource.h)
- **M13**: optional for a sink to send, mandatory for a source to honour: the source "shall send an IDR picture with SPS and PPS in the bit stream and send a Response message with a status code of RTSP OK". [WFD v2.1 §4.10.5](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf) AOSP simply does `strstr(data->getContent(), "wfd_idr_request\r\n")`. [AOSP 8.1 WifiDisplaySource.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/WifiDisplaySource.cpp) lazycast sends M13 to `rtsp://localhost/wfd1.0` with **no Session header**. [lazycast d2.py](https://github.com/homeworkc/lazycast/blob/a089e1dde9faf14252b3da37477c64821ea7890b/d2.py)
- **Session header on source requests** is optional. AOSP sends `Session: <id>` in M16 without the timeout. [AOSP 8.1 WifiDisplaySource.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/WifiDisplaySource.cpp) The spec example does too. [WFD v2.1 App. E, Table 122](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- AOSP's PLAY response adds `Range: npt=now-` and its TEARDOWN response adds `Connection: close`. Wrong session → `454 Session Not Found`; PLAY in the wrong state → `455`; unknown transport → `461 Unsupported Transport`. [AOSP 8.1 WifiDisplaySource.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/WifiDisplaySource.cpp)

**A real capture (2014, Windows 8 WiDi source ↔ Samsung TV `SEC-WDH/ME29`)** [WDS rtsp-capture-win8.txt](https://github.com/intel/wds/blob/2d7db6cd406ed59ac9c88c58904aab294d3fc35d/datadumps/rtsp-capture-win8.txt)
- Sink's M3 answer: `wfd_audio_codecs: LPCM 00000003 00, AAC 00000001 00`; `wfd_video_formats: 40 00 02 04 0001DEFF 053C7FFF 00000FFF 00 0000 0000 11 none none, 01 04 0001DEFF 053C7FFF 00000FFF 00 0000 0000 11 none none`; `wfd_content_protection: HDCP2.1 port=1189`; `wfd_client_rtp_ports: RTP/AVP/UDP;unicast 19000 0 mode=play`; `wfd_uibc_capability: none`; `wfd_connector_type: 05`.
- Source's M4: `wfd_audio_codecs: AAC 00000001 00` and `wfd_video_formats: 00 00 02 04 00000020 00000000 00000000 00 0000 0000 11 none none` (720p30, CHP, level 4.0).
- **SETUP and PLAY used `rtsp://localhost/wfd1.0`, not the presentation URL**, while later M13 requests used the presentation URL.
- SETUP response: `Session: VaMkltjy;timeout=60` and `Transport: RTP/AVP/UDP;unicast;client_port=19000;server_port=53151-53153`.
- Mid-session M4: `wfd_video_formats: 00 00 02 04 00000000 00001000 00000000 …` (VESA bit 12 = 1366x768p30) with `wfd_av_format_change_timing: 00000bb800 000005dc00`.

### Inferences
- Parse leniently and emit strictly. Accept any SETUP/PLAY URI for the single session: AOSP's rule (404 unless the URI ends in `/wfd1.0/streamid=0`) would have rejected the captured Samsung TV.
- Read RTSP from a byte buffer using Content-Length. Requests and responses in both directions interleave and coalesce; lazycast itself splits coalesced messages.
- Suggested state machine: LISTEN → CONNECTED (send M1) → M1 200 and M2 answered → M3 → M4 → M5 SETUP → M6 (open UDP) → M7 (IDR, start M16 timer) → STREAMING → trigger TEARDOWN → M8 or 2 s timeout → close.

### Gaps
- UNCONFIRMED: how strictly real sinks enforce the 6 s and 5 s timers.
- The example exchange below M7 (M8–M15) is composed from the grammar, not copied from a capture, except M13.

## 3. Capability parameters: video, audio, ports and the rest

### Takeaway
`wfd_video_formats` in M3 is a menu; in M4 it must collapse to one profile bit, one level bit and one resolution bit, with native `00` and `none none` at the end. The spec, AOSP and WDS agree on every R1 bit position (I compared the tables by script); GND's VESA table does not. The safe floor is `00 00 01 01 00000001 …` (640x480p60, CBP, L3.1) plus `LPCM 00000002 00`, but the captured Samsung TV also offered 1080p30 and `AAC 00000001 00`.

### Cited Findings

**`wfd_video_formats` grammar** [WFD v2.1 §6.1.3](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
```
wfd_video_formats: native SP preferred-display-mode SP
                   profile SP level SP CEA SP VESA SP HH SP latency SP min-slice-size SP
                   slice-enc-params SP frame-rate-control SP max-hres SP max-vres  *("," SP profile …)
                 | none
```

| Field | Hex digits | Meaning |
|---|---|---|
| native | 2 | bits 2:0 = table (0 CEA, 1 VESA, 2 HH); bits 7:3 = bit index in that table |
| preferred-display-mode | 2 | 0/1; deprecated in v2.1, send 00 |
| profile | 2 | 0x01 CBP, 0x02 CHP (called RHP in v2.1) |
| level | 2 | 0x01 3.1, 0x02 3.2, 0x04 4.0, 0x08 4.1, 0x10 4.2 |
| CEA / VESA / HH | 8 each | Resolution bitmaps (below) |
| latency | 2 | Decoder latency in units of 5 ms; 0 = not specified |
| min-slice-size | 4 | Smallest slice in macroblocks; 0 = sink cannot decode multiple slices per picture |
| slice-enc-params | 4 | bits 9:0 max slices per picture − 1; bits 12:10 max/min slice-size ratio |
| frame-rate-control | 2 | bit 0 frame skipping; bits 3:1 max skip interval ×0.5 s (0 = no limit); bit 4 dynamic refresh-rate change |
| max-hres / max-vres | 4 or `none` | Only for preferred-display-mode; `none` otherwise |

Table source: [WFD v2.1 §5.1.5, §6.1.3](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)

- In an M3 response the sink sends one tuple per profile, with the **maximum** level. In M4 the source sends exactly one tuple with one bit set across the three bitmaps, one profile bit and one level bit. If the sink's min-slice-size is 0, M4's is 0 and the source must use one slice per picture. [WFD v2.1 §6.1.3](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- AOSP builds M4 with native 00 (`getFormatSpec(true /* forM4Message */)`), and WDS comments `NativeVideoFormat(),  // Should be all zeros.` [AOSP 8.1 WifiDisplaySource.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/WifiDisplaySource.cpp) [WDS cap_negotiation_state.cpp](https://github.com/intel/wds/blob/2d7db6cd406ed59ac9c88c58904aab294d3fc35d/libwds/source/cap_negotiation_state.cpp)

**CEA bitmap** (p = progressive, i = interlaced) [WFD v2.1 §5.1.5.1](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf), identical in `mResolutionTable` [AOSP 8.1 VideoFormats.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/VideoFormats.cpp) and in WDS [WDS video_format.h](https://github.com/intel/wds/blob/2d7db6cd406ed59ac9c88c58904aab294d3fc35d/libwds/public/video_format.h)

| Bit | Mask | Format | Bit | Mask | Format |
|---|---|---|---|---|---|
| 0 | 00000001 | 640x480 p60 (mandatory) | 9 | 00000200 | 1920x1080 i60 |
| 1 | 00000002 | 720x480 p60 | 10 | 00000400 | 1280x720 p25 |
| 2 | 00000004 | 720x480 i60 | 11 | 00000800 | 1280x720 p50 |
| 3 | 00000008 | 720x576 p50 | 12 | 00001000 | 1920x1080 p25 |
| 4 | 00000010 | 720x576 i50 | 13 | 00002000 | 1920x1080 p50 |
| 5 | 00000020 | 1280x720 p30 | 14 | 00004000 | 1920x1080 i50 |
| 6 | 00000040 | 1280x720 p60 | 15 | 00008000 | 1280x720 p24 |
| 7 | 00000080 | 1920x1080 p30 | 16 | 00010000 | 1920x1080 p24 |
| 8 | 00000100 | 1920x1080 p60 | 17–31 | – | Reserved in R1 |

R2 only (`wfd2_video_formats`): 17–21 = 3840x2160 p24/p25/p30/p50/p60; 22–26 = 4096x2160 p24/p25/p30/p50/p60. [WFD v2.1 §5.4.1.1](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)

**VESA bitmap** (all progressive; even bit = p30, odd bit = p60) [WFD v2.1 §5.1.5.2](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf) [AOSP 8.1 VideoFormats.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/VideoFormats.cpp) [WDS video_format.h](https://github.com/intel/wds/blob/2d7db6cd406ed59ac9c88c58904aab294d3fc35d/libwds/public/video_format.h)

| Bits (p30/p60) | Format | Bits (p30/p60) | Format |
|---|---|---|---|
| 0 / 1 | 800x600 | 16 / 17 | 1400x1050 |
| 2 / 3 | 1024x768 | 18 / 19 | 1440x900 |
| 4 / 5 | 1152x864 | 20 / 21 | 1600x900 |
| 6 / 7 | 1280x768 | 22 / 23 | 1600x1200 |
| 8 / 9 | 1280x800 | 24 / 25 | 1680x1024 |
| 10 / 11 | 1360x768 | 26 / 27 | 1680x1050 |
| 12 / 13 | 1366x768 | 28 / 29 | 1920x1200 |
| 14 / 15 | 1280x1024 | 30, 31 | Reserved in R1 |

- **Conflict**: bit 29 (1920x1200 p60) is in AOSP's table and R2, but the v2.1 R1 table marks it reserved. Do not select it for an R1 session. [AOSP 8.1 VideoFormats.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/VideoFormats.cpp) [WFD v2.1 §5.1.5.2](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- **Do not copy GND's VESA table**: at the commit I read, bit 25 is listed as 1680x1024 p30 instead of p60, and 1920x1200 p60 is missing, which shifts every later entry down by one. [GND wfd-video-codec.c](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/blob/4c362f3d2c020686ee46ea7275f4f0448d04ece0/src/wfd/wfd-video-codec.c)
- A sink may only set a VESA p60 bit if the matching p30 bit is set too. [WFD v2.1 §5.1.5.2](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- R2 only: 30/31 = 2560x1440 p30/p60; 32/33 = 2560x1600 p30/p60. [WFD v2.1 §5.4.1.2](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)

**HH bitmap** (progressive) [WFD v2.1 §5.1.5.3](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf) [AOSP 8.1 VideoFormats.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/VideoFormats.cpp) [WDS video_format.h](https://github.com/intel/wds/blob/2d7db6cd406ed59ac9c88c58904aab294d3fc35d/libwds/public/video_format.h)

| Bits (p30/p60) | Format | Bits (p30/p60) | Format |
|---|---|---|---|
| 0 / 1 | 800x480 | 6 / 7 | 640x360 |
| 2 / 3 | 854x480 | 8 / 9 | 960x540 |
| 4 / 5 | 864x480 | 10 / 11 | 848x480 |

- Mandatory set: 640x480p60 CBP L3.1 always. A device supporting anything higher in the 60 Hz family must also support 720x480p60; in the 50 Hz family, 720x576p50. [WFD v2.1 §3.4.2](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- Minimum levels from the spec's Table 10 include 3.1 for 480p60 and 720p30, 3.2 for 720p60, 4.0 for 1080p30 and 4.2 for 1080p60. [WFD v2.1 §3.4.2](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- H.264 tools: CBP allows I/P slices, CAVLC, deblocking, 4:2:0 8-bit; no B slices, no CABAC, no multiple reference frames. CHP/RHP adds 8x8 transform, scaling matrices, multiple refs and interlace, but "a WFD Source shall not use the B slice tool or the CABAC entropy coding tool when using CHP". [WFD v2.1 §3.4.2, Table 6](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- Sinks do not always follow the one-tuple-per-profile rule, so treat profile as a bitmask. MiracleCast answers with one tuple with profile `03`, `00 00 03 10 …`. [MiracleCast ctl-sink.c](https://github.com/albfan/miraclecast/blob/0b7f1f1f6586dc65ff480f3cda5c2170a70aa020/src/ctl/ctl-sink.c) lazycast offers only profile `02`, `00 00 02 10 0001FEFF 3FFFFFFF 00000FFF …`, with no CBP tuple. [lazycast d2.py](https://github.com/homeworkc/lazycast/blob/a089e1dde9faf14252b3da37477c64821ea7890b/d2.py)
- **Native field**: ignore it. GND's decoder also has VESA and HH swapped relative to the spec, with no practical effect because it does not use the value. [GND wfd-video-codec.c](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/blob/4c362f3d2c020686ee46ea7275f4f0448d04ece0/src/wfd/wfd-video-codec.c)
- Selection logic in the wild: AOSP picks the highest `w*h*fps` (doubled for progressive) common to both sides, then the minimum of the two profile/level caps, and it advertised at most 720p30. [AOSP 8.1 VideoFormats.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/VideoFormats.cpp) GND picks the CBP codec entry and streams 1920x1080p30 by default. [GND wfd-client.c](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/blob/4c362f3d2c020686ee46ea7275f4f0448d04ece0/src/wfd/wfd-client.c)

**`wfd_audio_codecs`**: `none` or a list of `<codec> <modes 8 hex> <latency 2 hex, ×5 ms>` separated by `, ` [WFD v2.1 §6.1](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)

| Codec | Bit 0 | Bit 1 | Bit 2 | Bit 3 |
|---|---|---|---|---|
| LPCM | 44.1 kHz/16-bit/2ch | 48 kHz/16-bit/2ch (**mandatory**) | – | – |
| AAC (AAC-LC, 48 kHz, 16-bit) | 2ch | 4ch | 6ch | 8ch |
| AC3 (48 kHz, 16-bit) | 2ch | 4ch | 6ch | – |

- M4 carries exactly one codec with one mode bit. AOSP sends `AAC 00000001 00` or `LPCM 00000002 00`. [AOSP 8.1 WifiDisplaySource.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/WifiDisplaySource.cpp) AOSP prefers AAC unless the `media.wfd.use-pcm-audio` property is set or the sink lacks AAC. [AOSP 8.1 WifiDisplaySource.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/WifiDisplaySource.cpp)

**Other R1 parameters** [WFD v2.1 §6.1](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)

| Parameter | Value syntax | Notes |
|---|---|---|
| `wfd_client_rtp_ports` | `RTP/AVP/UDP;unicast <port0> <port1> mode=play` | Primary sink: port0 ≠ 0, port1 = 0 |
| `wfd_presentation_URL` | `rtsp://<source-ip>/wfd1.0/streamid=0 none` | Second URL is for a secondary sink |
| `wfd_trigger_method` | `SETUP` / `PLAY` / `PAUSE` / `TEARDOWN` | M5 |
| `wfd_content_protection` | `none` / `HDCP2.0 port=N` / `HDCP2.1 port=N` | HDCP 2.2 sinks still say `HDCP2.1` |
| `wfd_display_edid` | `none` / `<4 hex: number of 128-byte blocks> <hex EDID>` | e.g. `0002 00ffffffffffff00…` |
| `wfd_coupled_sink` | `none` / status + MAC | Answer/expect `none` |
| `wfd_connector_type` | `none` / 2 hex | 00 VGA, 01 S-Video, 02 composite, 03 component, 04 DVI, 05 HDMI, 07 Wi-Fi Display, 08 D-terminal, 09 SDI, 0A DP, 0C UDI, FF other |
| `wfd_standby_resume_capability` | `none` / `supported` | |
| `wfd_standby` | (no value) | M12 |
| `wfd_uibc_capability` | `none` / `input_category_list=…;generic_cap_list=…;hidc_cap_list=…;port=N` or `port=none` | Sink says `port=none`; source gives its TCP port in M4/M14 |
| `wfd_uibc_setting` | `enable` / `disable` | |
| `wfd_I2C` | `none` / port | |
| `wfd_av_format_change_timing` | `<PTS 10 hex> <DTS 10 hex>` | 33-bit values left-aligned in 40 bits (low 7 bits 0) |
| `wfd_3d_video_formats` | `none` or list | Deprecated in v2.1 |
| `wfd_idr_request` | (no value) | M13 |

**UIBC wire format (optional; the sink connects to the source's TCP port)**
- Header: 16 bits = Version(3)=0, T(1), Reserved(8), Input Category(4: 0 Generic, 1 HIDC). Then Length(16, whole packet including padding), optional Timestamp(16) if T=1, then the body, padded to an even length. [WFD v2.1 §4.11.1](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- Generic body: `Type(1) | Length(2) | Describe`. Types: 0 left/touch down, 1 up, 2 move, 3 key down, 4 key up, 5 zoom, 6 vertical scroll, 7 horizontal scroll, 8 rotate. Touch Describe is `N(1)` then N × `ID(1) X(2) Y(2)` in negotiated-video coordinates. [WFD v2.1 §4.11.3.1](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- HIDC body: `Path(1: 0 IR, 1 USB, 2 BT, 3 Zigbee, 4 Wi-Fi) | Type(1: 0 keyboard, 1 mouse, 2 single touch, 3 multi touch, …) | Usage(1: 0 report, 1 descriptor) | Length(2) | data`. [WFD v2.1 §4.11.3.2](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf) lazycast's mouse packets match: `0001 0010 01 01 00 0006 28…`. [lazycast d2.py](https://github.com/homeworkc/lazycast/blob/a089e1dde9faf14252b3da37477c64821ea7890b/d2.py)

**R2 (`wfd2_*`)** [WFD v2.1 §6.1](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- An R2 source asks for both `wfd_*` and `wfd2_*`; an R2 sink then answers with only the `wfd2_*` form. R2↔R1 sessions use the R1 procedures. [WFD v2.1 §4.17](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- `wfd2_video_formats: native {codec(2) profile(2) level(4) CEA(12) VESA(12) HH(12) latency min-slice slice-enc frame-rate-control}, … non-transcoding(2) [portrait]`. Codec bit 0 = H.264, bit 1 = H.265. Native uses bits 1:0 for the table and 7:2 for the index, which differs from R1. [WFD v2.1 §6.1](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- `wfd2_audio_codecs` adds LPCM bits 2–9 (48/16/1, 48/16/6, 48/16/8, 48/24/2, 96/16/2, 96/24/2, 96/24/6, 96/24/8 as kHz/bits/channels), CTA pass-through and AAC-ELDv2. [WFD v2.1 §6.1](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- Others: `wfd2_aux_stream_formats`, `wfd2_direct_streaming_mode: active|inactive`, `wfd2_transport_switch: RTP/AVP/TCP;unicast mode=play`, `wfd2_buffer_length`, `wfd2_audio_playback_status`, `wfd2_video_playback_status`, `wfd2_cta_datablock_collection`. [WFD v2.1 §6.1](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)

**Vendor parameters seen in current sinks** (MS-WFDPE v20260810)
- `wfd_idr_request_capability: 0|1` says whether the sink will ever send M13; if not, the source should insert IDRs more often. [MS-WFDPE §2.6.1.1](https://winprotocoldoc.z19.web.core.windows.net/MS-WFDPE/%5bMS-WFDPE%5d.pdf) GND uses it to pick a GOP of 1 s or 10 s. [GND wfd-media-factory.c](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/blob/4c362f3d2c020686ee46ea7275f4f0448d04ece0/src/wfd/wfd-media-factory.c) lazycast answers `1` when asked. [lazycast d2.py](https://github.com/homeworkc/lazycast/blob/a089e1dde9faf14252b3da37477c64821ea7890b/d2.py)
- `microsoft_latency_management_capability: supported|none` in M3, then `low` (<50 ms), `normal` (<100 ms) or `high` (<500 ms) via SET_PARAMETER. [MS-WFDPE §2.4.1.1](https://winprotocoldoc.z19.web.core.windows.net/MS-WFDPE/%5bMS-WFDPE%5d.pdf)
- `microsoft_format_change_capability: supported` lets the source change resolution/frame rate with just a new SPS/PPS + IDR and no M4. [MS-WFDPE §2.3.1.1](https://winprotocoldoc.z19.web.core.windows.net/MS-WFDPE/%5bMS-WFDPE%5d.pdf)
- `microsoft_diagnostics_capability: supported` makes the sink add `microsoft_teardown_reason: <HRESULT> <text>` to M8. For example, `C00D4278` is a keep-alive/RTP timeout, `C00D36F0` a bad TS, `C00D36C0` corrupted timestamps and `C00D3E8C` an unsupported format. [MS-WFDPE §2.2.1](https://winprotocoldoc.z19.web.core.windows.net/MS-WFDPE/%5bMS-WFDPE%5d.pdf)
- `microsoft_max_bitrate: <bps>`, `microsoft_rtcp_capability`, `wfdx_video_formats`, `microsoft_video_formats`, `microsoft_custom_video_formats`. If M3 returns both `wfdx_video_formats` and `wfd_video_formats`, the source must not use the latter. [MS-WFDPE §2.7–2.10](https://winprotocoldoc.z19.web.core.windows.net/MS-WFDPE/%5bMS-WFDPE%5d.pdf)

### Inferences
- Asking for `wfd_idr_request_capability` and `microsoft_diagnostics_capability` in M3 is low-risk and gives useful data. The diagnostics reason is a cheap way to learn *why* a sink hung up.
- Choose the format by filtering on (sink bitmap ∩ encoder ability ∩ level ≥ required), preferring 1080p30 or 720p30 CBP first; add 60 fps later.
- AAC first, LPCM as the mandatory fallback. Implement both, since GND lists one tested receiver (Measy A2W) that takes LPCM only.

### Gaps
- Spec inconsistency: the R2 mandatory-format text says "B0 and B15" while the table puts 1280x720p30 at bit 5.
- The exact `wfd2_*` grammar should be re-read in §6.1 before any R2 work; I summarise it here. No open-source R2 implementation was found to cross-check it.
- AC-3 PES details (Table 107) were not transcribed.

## 4. Media transport: RTP, MPEG-TS, PES, H.264 and audio framing

### Takeaway
Use RTP payload type 33 with 7 TS packets per datagram (12 + 1316 = 1328 bytes). PIDs are fixed by the spec: PAT 0x0000, PMT 0x0100, PCR 0x1000, video 0x1011, audio 0x1100. Video is stream type 0x1B, AAC-ADTS 0x0F, LPCM 0x83 with the private header `A0 06 00 11` before 1920 bytes of big-endian PCM.

### Cited Findings

**RTP**
- PT is 33. Marker is 1 "whenever timestamp is discontinuous". The 90 kHz timestamp is the *target transmission time*, synchronized with the PCR; it is not the PTS. At most 7 TS packets per RTP packet. [WFD v2.1 App. B.1, Table 110](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- AOSP header: `80 | 21 | seq(2) | ts(4) | SSRC(4)`, where `rtpTime = (nowUs * 9) / 100`, SSRC `0xdeadbeef`, and the marker is never set. Packets per datagram = `(1472 - 12) / 188` = 7. [AOSP 8.1 RTPSender.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/rtp/RTPSender.cpp) [AOSP 8.1 RTPSender.h](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/rtp/RTPSender.h)
- GND: SSRC 1, `mpegtsmux` alignment 7. [GND wfd-media-factory.c](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/blob/4c362f3d2c020686ee46ea7275f4f0448d04ece0/src/wfd/wfd-media-factory.c)

**PIDs** — "The following PID values shall be used for Wi-Fi Display" [WFD v2.1 App. D.4.2](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)

| PID | Use |
|---|---|
| 0x0000 | PAT |
| 0x0100 | PMT |
| 0x1000 | PCR |
| 0x1011 | Video |
| 0x1100–0x111F | Audio (consecutive from 0x1100) |
| 0x1120–0x112F | Auxiliary (R2) |

- PAT/PMT must repeat at least every 100 ms outside standby. [WFD v2.1 App. D.4.2](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf) AOSP emits PAT + PMT + PCR together at least every 100 ms, ahead of an access unit. [AOSP 8.1 MediaSender.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/MediaSender.cpp)
- One PES carries exactly one video access unit. [WFD v2.1 App. D.4.1](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)

**Stream types** [WFD v2.1 App. B, Table 105](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)

| Codec | PES stream_id | stream_type | Descriptor tag |
|---|---|---|---|
| H.264 | 0xE0–0xEF | 0x1B | 0x28 (AVC video) + 0x2A (AVC timing/HRD) |
| H.265 (R2) | 0xE0–0xEF | 0x24 / 0x25 | 0x38 |
| LPCM | 0xBD | 0x83 | 0x83 |
| AAC-LC | 0xC0–0xDF | 0x0F | 0x2B |
| AC-3 | 0xBD | 0x81 | 0x81 |

- The AVC timing and HRD descriptor is mandatory: "A WFD Source shall include the AVC timing and HRD descriptor in PMT when transmitting video stream". [WFD v2.1 App. D.4.3](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- AOSP's descriptors: `28 04 <profile_idc> <constraints> <level_idc> 3F`, `2A 02 7E 1F`, and for 48 kHz stereo LPCM `83 02 46 2F`. It sends no AAC descriptor. [AOSP 8.1 TSPacketizer.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/TSPacketizer.cpp)

**PSI, byte for byte.** Computed with my own script from AOSP's layout (CBP, level 3.1; continuity counter 0). The rest of each 188-byte packet is `FF`. CRC-32 is poly 0x04C11DB7, init 0xFFFFFFFF, MSB first, no final XOR. [AOSP 8.1 TSPacketizer.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/TSPacketizer.cpp)
```
PAT        47 40 00 10 00 | 00 B0 0D 00 00 C3 00 00 00 01 E1 00 | 2D F6 52 95
PMT (AAC)  47 41 00 10 00 | 02 B0 21 00 01 C3 00 00 F0 00 F0 00
             1B F0 11 F0 0A 28 04 42 C0 1F 3F 2A 02 7E 1F | 0F F1 00 F0 00 | 40 98 D5 A0
PMT (LPCM) 47 41 00 10 00 | 02 B0 25 00 01 C3 00 00 F0 00 F0 00
             1B F0 11 F0 0A 28 04 42 C0 1F 3F 2A 02 7E 1F | 83 F1 00 F0 04 83 02 46 2F | 91 4C 0F 26
PCR        47 50 00 20 B7 10 | PCR(6) | FF…        (adaptation field only; CC does not advance)
```
- `PCR = nowUs * 27`, `base = PCR/300`, `ext = PCR%300`. The six wire bytes are `base>>25, base>>17, base>>9, base>>1, ((base&1)<<7)|0x7E|(ext>>8), ext&0xFF`: a 33-bit base, 6 reserved bits and a 9-bit extension, as AOSP's own comment lists the fields. [AOSP 8.1 TSPacketizer.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/TSPacketizer.cpp)
- **AOSP bug, do not copy.** `TSPacketizer.cpp` lines 861–865 write only *five* PCR bytes; the `(PCR_base >> 1) & 0xff` byte is missing, and the sixth byte is `FF` padding. The same lines are in 7.1.2_r36 and 8.1.0_r1. My simulation shows it shifts the decoded PCR by up to 5.7 ms. [AOSP 8.1 TSPacketizer.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/TSPacketizer.cpp)

**PES header** [AOSP 8.1 TSPacketizer.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/TSPacketizer.cpp)
```
00 00 01 <stream_id> <len hi> <len lo> 84 80 05  PTS[5]          (video, AAC)
PTS = timeUs*9/100
  0x20|((PTS>>30)&7)<<1|1, PTS>>22, ((PTS>>15)&0x7F)<<1|1, PTS>>7, (PTS&0x7F)<<1|1
```
- PTS only, no DTS (there are no B frames). `PES_packet_length` = 0 when it would be ≥ 65536, which is allowed for video only. Short final packets are padded with adaptation-field stuffing. [AOSP 8.1 TSPacketizer.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/TSPacketizer.cpp)
- **Conflict**: AOSP sets `data_alignment_indicator` = 1 (`0x84`); the spec's LPCM table has 0 (`0x80`). [WFD v2.1 App. B, Table 106](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf) AOSP-era sources shipped with 1.

**LPCM PES** [WFD v2.1 App. B, Table 106](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf) with the same private header as `Converter::feedRawAudioInputBuffers()` [AOSP 8.1 Converter.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/Converter.cpp)
```
00 00 01 BD 07 8E 80 80 07  PTS[5]  FF FF   A0 06 00 11   <1920 bytes PCM>
```
- PES_packet_length 0x078E = 1934 = 3 + 7 + 4 + 1920. Header data length 0x07 = 5 PTS + 2 stuffing bytes.

| Private header byte | Value | Meaning |
|---|---|---|
| 0 | 0xA0 | sub_stream_id |
| 1 | 0x06 | number_of_frame_headers = 6 access units |
| 2 | 0x00 | reserved(7), audio_emphasis_flag(1) |
| 3 | 0x11 | quantization(2)=00 16-bit, sampling frequency(3)=010 48 kHz, channels(3)=001 stereo |

- 6 AUs × 80 frames = 480 stereo frames (1920 bytes) = **10 ms per PES** at 48 kHz (PTS step 900). For 44.1 kHz the frequency code is 001, giving byte 3 = 0x09. [AOSP 8.1 Converter.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/Converter.cpp) [WFD v2.1 App. B.3, Table 117](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- Samples are "in network byte order (big-endian)". [WFD v2.1 App. B](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf) AOSP: `*ptr = htons(*ptr);`. [AOSP 8.1 Converter.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/Converter.cpp)

**AAC PES**: ADTS frames (7-byte header, no CRC), one per PES in AOSP, starting `FF F9` (MPEG-2 ID bit). [AOSP 8.1 TSPacketizer.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/TSPacketizer.cpp) PES payload is 1–2020 bytes. [WFD v2.1 App. B, Table 109](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)

**H.264 encoder settings compared**

| Setting | AOSP 8.1 (history) | GND (2026) |
|---|---|---|
| Resolution | ≤1280x720p30 advertised | 1920x1080p30 |
| Profile | CHP or CBP | Constrained baseline / baseline |
| Bitrate | 5 Mbps CBR default, 0.5–10 Mbps adaptive | min(level max, 4096 kbit/s) |
| IDR interval | 15 s + 10 % cyclic intra refresh | 1 s, or 10 s if the sink can send M13 |
| SPS/PPS | Before every IDR | Before every IDR (`config-interval -1`) |
| B frames / CABAC / slices | none / off / 1 | none / off / 1 |

AOSP column: [AOSP 8.1 Converter.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/Converter.cpp) [AOSP 8.1 VideoFormats.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/VideoFormats.cpp) [AOSP 8.1 MediaSender.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/MediaSender.cpp). GND column: [GND wfd-media-factory.c](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/blob/4c362f3d2c020686ee46ea7275f4f0448d04ece0/src/wfd/wfd-media-factory.c)

- AOSP repeats the last frame when the screen is static, so the stream keeps a constant frame rate. [AOSP 8.1 RepeaterSource.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/RepeaterSource.cpp)

### Inferences
- On Android's MediaCodec: Baseline (constrained), `KEY_PREPEND_HEADER_TO_SYNC_FRAMES=1`, `KEY_MAX_B_FRAMES=0`, CBR, `KEY_REPEAT_PREVIOUS_FRAME_AFTER` for static screens, and `PARAMETER_KEY_REQUEST_SYNC_FRAME` for M13. These key names are from memory; verify them.
- Derive PCR and PTS from the same monotonic clock and keep PTS slightly ahead of PCR (GND's pipeline latency is 500 ms; the capture's Intel hints say `PlaybackDelay=50`). MS-WFDPE's `C00D36C0` teardown reason shows sinks do check timestamps.
- Set `data_alignment_indicator` to 0 for audio as the spec says, 1 for video.

### Gaps
- UNCONFIRMED: whether any sink rejects a PMT without descriptor 0x2A or 0x2B.
- UNCONFIRMED: the best PTS−PCR offset for particular TVs.

## 5. RTCP, UDP ports and pacing

### Takeaway
RTCP is optional and most sinks ask for none (`client_port` with one port). Bind an even UDP port, report it in `server_port`, send to the sink's `client_port`, and do not depend on receiver reports. No implementation I read paces packets explicitly; you should, because IDR bursts are the main loss risk.

### Cited Findings
- RTCP is optional. The sink signals it by giving two client ports; the source accepts by giving two server ports. [WFD v2.1 §6.2.4](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- MS-WFDPE makes it explicit: if the sink returns `microsoft_rtcp_capability: supported`, the source must include the second `server_port`; otherwise it must give exactly one. [MS-WFDPE §2.8.1.1](https://winprotocoldoc.z19.web.core.windows.net/MS-WFDPE/%5bMS-WFDPE%5d.pdf)
- AOSP picks a random even local port, uses port+1 for RTCP only when the sink gave `a-b`, sends no sender reports that I could find, and parses RR, SDES, APP and generic NACK (205/1), retransmitting from a 1024-packet history. [AOSP 8.1 RTPSender.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/rtp/RTPSender.cpp)
- AOSP sets 256 KiB send and receive buffers on UDP sockets. The `IP_TOS = 224 // VOICE` and `TCP_NODELAY` options are applied only to its active TCP-datagram mode, **not** to UDP. [ANetworkSession.cpp, android-8.1.0_r1](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/foundation/ANetworkSession.cpp)
- The average video rate should not exceed the maximum throughput in the sink's Device Information subelement. [WFD v2.1 App. D.1.1](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf) The source may adapt its bitrate freely, by a policy outside the spec. [WFD v2.1 §4.10.3](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- Ports seen in the wild: sink RTP port 1028 (lazycast, spec example) and 19000 (Samsung TV, and AOSP's fallback for old LG dongles). [lazycast d2.py](https://github.com/homeworkc/lazycast/blob/a089e1dde9faf14252b3da37477c64821ea7890b/d2.py) [WDS rtsp-capture-win8.txt](https://github.com/intel/wds/blob/2d7db6cd406ed59ac9c88c58904aab294d3fc35d/datadumps/rtsp-capture-win8.txt) [AOSP 8.1 WifiDisplaySource.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/WifiDisplaySource.cpp)

### Inferences
- Spread an IDR over roughly half to one frame interval, for example with a token bucket at 2–3× the target bitrate. A 100 KB IDR is about 76 datagrams. This is my recommendation, not from a source.
- Mark UDP video with a video-class DSCP so it lands in WMM AC_VI. Also my recommendation.
- Liveness should come from RTSP responses, not RTCP.

### Gaps
- UNCONFIRMED: loss tolerance and jitter-buffer depth of real sinks. The spec's R1 parameters expose only the decoder latency field.

## 6. HDCP 2.x: when it is needed

### Takeaway
HDCP is required only if the source intends to send protected content. A source that never advertises or negotiates it is spec-conformant for unprotected mirroring, and GND ships that way with several consumer TVs on its tested list. DRM-protected video cannot be sent.

### Cited Findings
- The obligation is on "A WFD Source intending to include content subject to Link Content Protection requirements". If *both* sides support HDCP 2.x they shall complete key establishment before RTP starts. If it fails, the sink may still send M7 and the source may send only content that needs no protection. [WFD v2.1 §4.7](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- `wfd_content_protection` belongs in M3 only if the source supports HDCP 2.x. [WFD v2.1 §6.3](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- Once a sink has reported HDCP support in M3, "the WFD Source and the WFD Sink shall start the HDCP 2.x authentication key exchange upon successful completion of the RTSP M3 message exchange". The sink listens; the source sends AKE_Init. [WFD v2.1 §6.4.3](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- When used, the AKE runs on a separate TCP connection. The **sink** is the server on the port in `wfd_content_protection: HDCP2.1 port=N`. [WFD v2.1 §4.7](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf)
- AOSP falls back at runtime: `ALOGE("Unable to instantiate HDCP component. " "Not using HDCP after all."); mUsingHDCP = false;` and continues to M4. [AOSP 8.1 WifiDisplaySource.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/WifiDisplaySource.cpp)
- Two sources skip HDCP entirely. GND's M3 list has no `wfd_content_protection`. [GND wfd-params.c](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/blob/4c362f3d2c020686ee46ea7275f4f0448d04ece0/src/wfd/wfd-params.c) WDS's M3 list has none either. [WDS cap_negotiation_state.cpp](https://github.com/intel/wds/blob/2d7db6cd406ed59ac9c88c58904aab294d3fc35d/libwds/source/cap_negotiation_state.cpp)
- GND's tested-device list: Microsoft 4K Wireless Display Adapter, LG WebOS TV, MontoView, MiraScreen, Clayton TV, HP Elite x3 Lap Dock, Samsung M7 43", Hisense AE7000, and Measy A2W (LPCM only). [GND README.md](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/blob/4c362f3d2c020686ee46ea7275f4f0448d04ece0/README.md)
- With HDCP on, AOSP adds the registration descriptor `05 05 48 44 43 50 20` to the PMT program info and 16 bytes of PES private data (stream counter + input counter), and aligns each TS payload to 16 bytes. [AOSP 8.1 TSPacketizer.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/TSPacketizer.cpp) [AOSP 8.1 MediaSender.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/MediaSender.cpp)

### Inferences
- Consumer sinks generally accept a session from a source without HDCP. The evidence is the spec text plus GND's list, not a systematic test.
- Do not query `wfd_content_protection` at all. If you ask and the sink answers with an HDCP port, §6.4.3 obliges you to start the AKE.

### Gaps
- UNCONFIRMED: whether any particular sink (for example a hotel or enterprise display set to "HDCP required") refuses such sessions. I found no source documenting one.
- HDCP 2.x keys need a licence from DCP LLC; not researched here.

## 7. Interoperability quirks handled by real implementations

### Takeaway
Most breakage is in small RTSP details: session-ID length, `Session` header contents, the keep-alive URL, `client_port` oddities and SETUP URIs. Every item below comes from code or a commit message.

### Cited Findings

| Quirk | What to do | Source |
|---|---|---|
| Some LG TVs reject a 16-character session ID; longer IDs trouble other devices | Keep it ≤10 characters | [GND 1e2fcc0254](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/commit/1e2fcc0254) [GND 5dacea464f](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/commit/5dacea464f) |
| `;timeout=30` in the `Session` header of source *requests* "seems to be confuse some clients" | Put the timeout only in the M6 response | [GND wfd-client.c](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/blob/4c362f3d2c020686ee46ea7275f4f0448d04ece0/src/wfd/wfd-client.c) |
| Keep-alive to the wrong URL | M16 goes to `rtsp://localhost/wfd1.0`, not `…/streamid=0` (fixed Dec 2025) | [GND cfc07e3010](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/commit/cfc07e3010) |
| Roku and Hisense drop after 20–40 s | "Devices require keep-alive messages and disconnect after 30s if not received" (fixed Jan 2026) | [GND b61640a449](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/commit/b61640a449) |
| Same commit rewrites a zero second RTP port to port+1 in M4 | Conflicts with the spec, where 0 is normal; echo the sink's value first, treat this as a fallback | [GND b61640a449](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/commit/b61640a449) [WFD v2.1 §6.1](https://tools.barco.com/kb-downloads/4814/Wi-Fi_Display_Technical_Specification_v2.pdf) |
| Expired session leaves TCP open and the UI "streaming" | Close the control connection on expiry (Nov 2026) | [GND db726bd818](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/commit/db726bd818) |
| Old LG dongles send `Transport: RTP/AVP/UDP;unicast` with no `client_port` | Assume port 19000 | [AOSP 8.1 WifiDisplaySource.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/WifiDisplaySource.cpp) |
| "older dongles do not always include a 'Session:' header" | Accept requests without it when there is one session | [AOSP 8.1 WifiDisplaySource.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/WifiDisplaySource.cpp) |
| "Some sinks do not reply with the correct session-id" | Count any response as liveness | [GND wfd-client.c](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/blob/4c362f3d2c020686ee46ea7275f4f0448d04ece0/src/wfd/wfd-client.c) |
| Transport given as `RTP/AVP;unicast;…` | Accept both that and `RTP/AVP/UDP;unicast;…` | [AOSP 8.1 WifiDisplaySource.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.1.0_r1/media/libstagefright/wifi-display/source/WifiDisplaySource.cpp) |
| Samsung TV uses `rtsp://localhost/wfd1.0` in SETUP/PLAY | Do not validate the URI strictly | [WDS rtsp-capture-win8.txt](https://github.com/intel/wds/blob/2d7db6cd406ed59ac9c88c58904aab294d3fc35d/datadumps/rtsp-capture-win8.txt) |
| Broadcom dongles (`DIRECT-…Broadcom`) "ignore the port we broadcast in our WFD IE" | Listen on **8554** for them; still in Android 16 | [WifiDisplayController.java, android-16.0.0_r1](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/services/core/java/com/android/server/display/WifiDisplayController.java) |
| Sink cannot send M13 | Shorten the IDR interval | [MS-WFDPE §2.6.1.1](https://winprotocoldoc.z19.web.core.windows.net/MS-WFDPE/%5bMS-WFDPE%5d.pdf) |
| Receiver takes LPCM only (Measy A2W) | Implement LPCM | [GND README.md](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/blob/4c362f3d2c020686ee46ea7275f4f0448d04ece0/README.md) |
| lazycast reads `server_port` as exactly 5 characters | Prefer 5-digit server ports | [lazycast d2.py](https://github.com/homeworkc/lazycast/blob/a089e1dde9faf14252b3da37477c64821ea7890b/d2.py) |
| lazycast hard-codes response CSeq 1, 2, 3, 4 for M1, M3, M4, M5, and jumps its own CSeq from 1 (M2) to 5 (M6) | Start your CSeq at 1 and send nothing extra before M5; do not enforce that the sink's CSeq is contiguous | [lazycast d2.py](https://github.com/homeworkc/lazycast/blob/a089e1dde9faf14252b3da37477c64821ea7890b/d2.py) |

- GND's CEA table had wrong rows for 1280x720p25 and 1920x1080p24 until Nov 2026. [GND 435a781471](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/commit/435a781471)

### Inferences
- Pick a session ID of 8 decimal or hex digits: numeric IDs also suit any parser that treats the ID as an integer, as AOSP's own source does.
- Send the M2 response and M3 as separate writes. lazycast does one `recv` for each, so a sink written like it could stall if they arrive in one segment.
- Log the sink's `User-Agent`, M3 response and any `microsoft_teardown_reason`; these are the inputs for a per-device quirk table.

### Gaps
- UNCONFIRMED: which 2024–2026 TV firmwares still show the older quirks. The AOSP workarounds date from Android 4.x–8.x and carry no model names.
- No primary data on Pixel-specific behaviour was collected here; that belongs to the other research topics.
