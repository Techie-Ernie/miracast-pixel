# Miracast over Infrastructure (MS-MICE) and real-world receiver behaviour

Research date 2026-12-25. Legend: **[READ]** = read in the primary source (spec, source code, vendor doc, issue text). **[REPORTED]** = a third party's own test claim, read first-hand but not independently verified. **[SNIPPET]** = seen only in a search-engine summary. **[INFERRED]** = my reasoning. **UNCONFIRMED** = could not be verified.

Short names used below:
- **SPEC** = [MS-MICE] v20240423, protocol revision 6.0 (the current published version on 2026-12-25; earlier: 5.0 2021-06-25, 4.0 2021-04-07, 3.0 2018-09-12, 2.0 2018-03-16, 1.1 2017-06-01, 1.0 2017-03-16). PDF: https://winprotocoldocs-bhdugrdyduf5h2e4.b02.azurefd.net/MS-MICE/%5bMS-MICE%5d.pdf ; landing page: https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-mice/9598ca72-d937-466c-95f6-70401bb10bdb
- **GND** = GNOME Network Displays, `master` at commit `4c362f3d2c020686ee46ea7275f4f0448d04ece0` (2026-11-20, i.e. 0.99.0 + 35 commits). https://gitlab.gnome.org/GNOME/gnome-network-displays (GPL-3.0-or-later: do not copy code into a differently licensed app)
- **CORPETI** = https://github.com/joan-mp/corpeti-cast , default branch at `ebf0c92` (2026-12-22, v0.5.6; MIT OR Apache-2.0)
- **GMM** = https://github.com/Zhenyi-Wang/gnome-miracast-mice , default branch at `e29dd39` (2026-12-14)
- **LAZYCAST** = https://github.com/homeworkc/lazycast , default branch at `a089e1d` (2025-04-13) - a Raspberry Pi *sink*

## 0. Decision: can an unprivileged Android app on a stock Pixel be an MS-MICE source over a LAN?

### Takeaway
**Yes.** Everything MICE needs is ordinary app-level networking: browse `_display._tcp` with NsdManager, make one outgoing TCP connection to port 7250, accept one incoming TCP connection (RTSP, 7236 by default), send RTP over UDP. No Wi-Fi Direct and no WFD information element are involved. An open-source Android app that does exactly this already exists and its author reports it working from a Pixel 10 Pro to an LG OLED TV. The limit is the receiver: it only helps with sinks that implement MICE and advertise it over mDNS.

### Cited Findings
- **[READ]** Working precedent: CORPETI has an `android/` app described as "Miracast over Infrastructure (MS-MICE + WFD R1/R2) screen & audio mirroring for Android 10+". — [android/README.md @ebf0c92](https://github.com/joan-mp/corpeti-cast/blob/ebf0c92/android/README.md)
- **[REPORTED]** Its README compatibility table says: "Android 10+ (APK) | Tier 1 (Verified) | ... Verified 1080p60 (40 ms / 24 Mbps, 0 `tx_bad`, 0 M13) on Pixel 10 Pro → LG OLED65GX6LA" and "LG webOS over LAN (MS-MICE) | Verified". — [README.md @ebf0c92](https://github.com/joan-mp/corpeti-cast/blob/ebf0c92/README.md). Caution: the same repo's LG study says this TV's M3 omits the 1080p60 CEA bit, so treat the "1080p60" detail as the author's claim.
- **[READ]** The whole permission list in its manifest is normal/runtime permissions only (no privileged, no location, no NEARBY_WIFI_DEVICES): `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`, `WAKE_LOCK`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `RECORD_AUDIO`, `POST_NOTIFICATIONS`. `minSdk = 29`, `targetSdk = 35`, `compileSdk = 35`. — [AndroidManifest.xml](https://github.com/joan-mp/corpeti-cast/blob/ebf0c92/android/app/src/main/AndroidManifest.xml), [build.gradle.kts](https://github.com/joan-mp/corpeti-cast/blob/ebf0c92/android/app/build.gradle.kts)
- **[READ]** Its connect sequence: bind RTSP listener on `0.0.0.0:7236` (falls back to an ephemeral port and advertises that port in the RTSP Port TLV) → TCP connect to `<sink>:7250` (5 s timeout) → send SOURCE_READY → accept the sink's RTSP connection (20 s timeout) → M1..M7. — [corpeti-android-ffi/src/lib.rs](https://github.com/joan-mp/corpeti-cast/blob/ebf0c92/crates/corpeti-android-ffi/src/lib.rs), [corpeti-wfd/src/mice.rs](https://github.com/joan-mp/corpeti-cast/blob/ebf0c92/crates/corpeti-wfd/src/mice.rs)
- **[READ]** Android local-network protection (page last updated 2026-12-04): "Starting in Android 17 (API level 37), local network protections are enforced for apps targeting Android 17 or higher." Outgoing TCP, **accepting an incoming TCP connection**, sending UDP unicast/multicast and receiving UDP all need the permission; the permission is `android.permission.ACCESS_LOCAL_NETWORK` (runtime, `NEARBY_DEVICES` group). For target SDK < 37: "Apps with INTERNET permission receive an implicit permission grant for ACCESS_LOCAL_NETWORK ... Don't request ACCESS_LOCAL_NETWORK at runtime prior to targeting SDK 37." — [developer.android.com local network permission](https://developer.android.com/privacy-and-security/local-network-permission)
- **[READ]** Same page: without the permission, "TCP Connections will typically result in a timeout error"; UDP errors are `EPERM`; NDK apps can call `android_getnetworkblockedreason(int sockFd)`. The older Android 16 opt-in (`RESTRICT_LOCAL_NETWORK` + `NEARBY_WIFI_DEVICES`) is deprecated. — [same page](https://developer.android.com/privacy-and-security/local-network-permission)
- **[READ]** Same page: `android.net.nsd.DiscoveryRequest#FLAG_SHOW_PICKER` shows a system picker and "Connections to IP addresses obtained this way don't require the ACCESS_LOCAL_NETWORK permission." — [same page](https://developer.android.com/privacy-and-security/local-network-permission)

### Inferences
- **[INFERRED]** Simplest robust route: target SDK 37 and request `ACCESS_LOCAL_NETWORK`, or target ≤ 36 and rely on the implicit grant. Do not rely on the picker exemption alone.
- **[INFERRED]** MICE does not remove the need for MediaProjection consent and a `mediaProjection` foreground service (other researchers cover that).

### Gaps
- UNCONFIRMED: whether the picker exemption also covers the **incoming** RTSP connection and the UDP flow to the picked device. The page only speaks of "connections to IP addresses obtained this way".
- UNCONFIRMED: whether every sink honours an RTSP Port TLV other than 7236. The spec says it must; all the code I read uses 7236 by default.
- I did not run any of this code. The Pixel result is the author's report.

## 1. The MS-MICE protocol: transport, messages, TLVs, sequence, timers, example bytes

### Takeaway
MICE is a tiny big-endian TLV protocol on TCP 7250. The minimum source is: connect to sink:7250, start listening on RTSP port, send one SOURCE_READY (friendly name UTF-16LE + port + 16-byte id), keep the 7250 socket open; the sink then connects **back** to the source's RTSP port and normal Wi-Fi Display M1–M7 follows. At the end send STOP_PROJECTION.

### Cited Findings

**Transport and header [READ]** — SPEC §2.1, §2.2 ([2.1](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-mice/f6af340b-4392-48fa-b793-4f6cdb9db61e), [2.2](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-mice/54c342ee-e2d1-4db5-95e2-29b91611be36))
- "Miracast over Infrastructure messages (section 2.2) are sent over TCP port 7250 to manage the multimedia stream."
- "multi-byte field values are ordered in big-endian format, unless specified otherwise, and string values do not include NUL terminators."

| Offset | Size | Field | Meaning |
|---|---|---|---|
| 0 | 2 | Size | "The size of the message, in bytes" - the whole message including this header (the example proves it: 0x3D = 61) |
| 2 | 1 | Version | 0x01 |
| 3 | 1 | Command | see below |
| 4 | var | TLVArray | "An array of one or more Miracast TLVs" |

| Command | Value | Direction | TLVs ("included in any order") |
|---|---|---|---|
| SOURCE_READY | 0x01 | source→sink | Friendly Name (*not* present if a Session Request was sent), RTSP Port, Source ID |
| STOP_PROJECTION | 0x02 | either side may send | Friendly Name, Source ID |
| SECURITY_HANDSHAKE | 0x03 | both | Security Token, Source ID (optional) |
| SESSION_REQUEST | 0x04 | source→sink | Friendly Name, Source ID, Security Options. "It MUST be the first message sent by the Source." |
| PIN_CHALLENGE | 0x05 | source→sink | Source ID, PIN Challenge |
| PIN_RESPONSE | 0x06 | sink→source | Source ID, PIN Challenge, PIN Response Reason |

**TLVs [READ]** — SPEC §2.2.7 ([link](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-mice/01a637f5-e34c-4492-b707-24ba4e48cc41)). Layout: Type (1 byte), Length (2 bytes BE, length of Value only, "MUST be greater than or equal to 0x0001"), Value.

| Type | Name | Value encoding |
|---|---|---|
| 0x00 | FRIENDLY_NAME | "The friendly name string of the Source, encoded in UTF-16." Max length 520 bytes. No NUL. The example bytes are **little-endian** (`44 00 75 00 …`) with **no BOM** |
| 0x01 | *(not defined)* | skip; RTSP port is 0x02, not 0x01 |
| 0x02 | RTSP_PORT | Length 0x0002; "The RTSP port on which the Source is listening (7236 by default)", big-endian (`1C 44`) |
| 0x03 | SOURCE_ID | Length 0x0010; 16 bytes, "An implementation-defined value that identifies the Source", same in all messages of a session |
| 0x04 | SECURITY_TOKEN | DTLS handshake message payload (RFC 6347) |
| 0x05 | SECURITY_OPTIONS | ≥1 byte. Bit A (0x01) = UseDtlsStreamEncryption; bit B (0x02) = SinkDisplaysPin. "Bit A MUST be set if bit B is set." Example value 0x03 = both. Other bits 0 |
| 0x06 | PIN_CHALLENGE | SHA-256 of PIN + IP (32 bytes), see section 3 |
| 0x07 | PIN_RESPONSE_REASON | 1 byte: 0x00 PIN Accepted, 0x01 Wrong PIN, 0x02 Invalid Message |

**Example packet from the spec, with bytes [READ]** — SPEC §4.2 ([link](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-mice/bb8346ab-e1a4-47e6-b2ae-d10c1e352ceb)). SOURCE_READY, 61 bytes:

```
00 3D                                            // Length (61 bytes)
01                                               // Version
01                                               // SOURCE_READY
00                                               // Friendly Name TLV
00 1E                                            // Length (30 bytes)
44 00 75 00 6D 00 6D 00 79 00 31 00 2D 00 4B 00  // "Dummy1-Kabylake"
61 00 62 00 79 00 6C 00 61 00 6B 00 65 00
02                                               // RTSP Port TLV
00 02                                            // Length (2 bytes)
1C 44                                            // Port (7236)
03                                               // Source ID TLV
00 10                                            // Length (16 bytes)
91 F4 AB E9 EF F5 46 4A AE E2 69 72 2A ED 11 B5  // Source ID
```

STOP_PROJECTION example (SPEC §4.3, [link](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-mice/751130c4-83e4-4188-917f-c8db98a70ad4)), 56 bytes: `00 38 01 02 | 00 00 1E <30 name bytes> | 03 00 10 <16 id bytes>`.
SESSION_REQUEST example (SPEC §4.5, [link](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-mice/04dcf229-431e-414e-a51e-654444ca8f60)): `00 3A 01 04 | 05 00 01 03 | 00 00 1E <30 name bytes> | 03 00 10 <16 id bytes>`. **Spec error, do not copy the Size field:** the spec prints `00 3A` "58 bytes", but the listed fields add up to 4 + 4 + 33 + 19 = 60 (`00 3C`). Always compute Size.
PIN_CHALLENGE example (SPEC §4.6, [link](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-mice/1d6bdc8a-4507-4068-8163-44cdc3b69929)), 58 bytes: `00 3A 01 05 | 06 00 20 <32 hash bytes> | 03 00 10 <16 id bytes>`.
PIN_RESPONSE example (SPEC §4.7, [link](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-mice/190e84da-e1a6-410b-ba1b-17097db2ad99)), 43 bytes: `00 2B 01 06 | 06 00 20 <32 hash bytes> | 07 00 01 00` (this example omits the Source ID that §2.2.6 lists).
These PIN examples are shown in plaintext; on the wire their TLVArray is DTLS-encrypted (section 3).

I checked the SOURCE_READY arithmetic: 4 + (3+30) + (3+2) + (3+16) = 61. The STOP_PROJECTION, PIN_CHALLENGE and PIN_RESPONSE sizes also add up; only SESSION_REQUEST does not.

**Session sequence, no security [READ]** — SPEC §3, §3.2.5.3, §3.2.5.4, §3.1.5.3
1. Source connects to sink TCP 7250.
2. "Begin listening on RTSP control port 7236 for a connection request."
3. "Send a Source Ready message (section 2.2.1) over the TCP session."
4. Sink "MUST connect back to the Source over TCP on the RTSP port specified in the message" (§3.1.5.3, [link](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-mice/3b17d901-d552-4311-ab9e-85528916b568)). It is allowed to do this directly from the "Socket Connected" state, i.e. SOURCE_READY as the very first message is legal.
5. Standard Miracast RTSP. "If ... the TCP port 7250 connection is lost, the Sink MUST close its session" (§3.1.7) → **keep the 7250 socket open for the whole session**.
6. Stop: source "MUST send the Stop Projection message ... After sending this message, the Source MUST close the TCP session" (§3.2.4.3). The sink may also send it; the source must then stop RTP/RTSP and the 7250 socket is closed (§3).

**Timers [READ]** — SPEC §3.1.2, §3.2.2, Appendix A

| Timer | Side | Value |
|---|---|---|
| Session Establishment | Sink | from accept on 7250 until RTSP is up: 30 s without PIN, 2 min with PIN. On expiry the sink tears down 7250 |
| Security Handshake Message | both | 1 s per DTLS handshake reply |
| Discovery (name resolution) | Source | implementation-specific; Windows uses 1.5 s |
| Control Channel Connection (waiting for the sink's RTSP connection) | Source | implementation-specific; Windows uses 5 s |

**What non-spec implementations do [READ]**
- GND's template message: header, Friendly Name TLV, `0x02 0x00 0x02 0x1C 0x44`, then Source ID = ASCII `GnomeMICEDisplay`. It prefixes the name with a UTF-8 BOM before converting to UTF-16, so it sends `FF FE` first. — `src/nd-wfd-mice-sink.c`, GND
- One tester captured this against a TCL Roku TV: before `ff fe 6e 00 …`, after removing the BOM `6e 00 …`; "Casts played with both". They first thought the BOM caused a box glyph on the TV, then withdrew the claim ("it seems to be coming from the TV itself"). — [GND MR !279](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/merge_requests/279)
- Windows 10 as sink "displays only first 32 characters" of the friendly name. — [GND MR !198](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/merge_requests/198)
- CORPETI: UTF-16LE without BOM, random 16-byte Source ID per session, `TCP_NODELAY`; after STOP_PROJECTION it reads up to 50 ms before closing "so the kernel never sends TCP RST". — [mice.rs](https://github.com/joan-mp/corpeti-cast/blob/ebf0c92/crates/corpeti-wfd/src/mice.rs)
- GND does **not** send STOP_PROJECTION at all (still open). On a Barco ClickShare CX-50 "the last screen is still shown" after closing. — [GND issue #314](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/314)
- CORPETI retries a refused 7250 connection with back-offs 350/550/800/1000/1200/1500 ms, commenting "LG/Samsung TVs often close port 7250 for 1-5 seconds while tearing down a previous Screen Share session". — [corpeti-android-ffi/src/lib.rs](https://github.com/joan-mp/corpeti-cast/blob/ebf0c92/crates/corpeti-android-ffi/src/lib.rs) (author's comment; only the LG is in their tested list)

### Inferences
- **[INFERRED]** Recommended encoder: UTF-16LE, no BOM, truncate to ≤ 32 characters, random or per-install 16-byte Source ID, TLV order name/port/id as in the spec example.
- **[INFERRED]** Use a longer RTSP wait than Windows' 5 s. The Roku logs in section 4 show 5.4–5.6 s between SOURCE_READY and the sink's RTSP connect (a user prompt may be on screen). 20–30 s matches the sink's own 30 s limit.

### Gaps
- The spec does not say "little-endian" in words for the friendly name; it is shown only by the example bytes. Every implementation I read uses LE.

## 2. Discovery: beacon, mDNS, or both? Can a LAN-only source find the sink?

### Takeaway
Both exist. The spec's *source* procedure starts from the Wi-Fi Direct beacon/probe vendor attribute, but every *sink* MUST also register `<name>._display._tcp.local` (port 7250, TXT `container_id`). So a LAN-only source can find sinks with NsdManager; GND, CORPETI and others do exactly this. What a LAN-only source loses is the Capability attribute (whether the sink supports encryption/PIN).

### Cited Findings
- **[READ]** Sink registration, SPEC §3.1.3 ([link](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-mice/f6b2c820-ff11-4593-8b87-614868401a60)): "the Miracast Sink MUST register the following service instance name ... `<instance name>._display._tcp.local`. The `<instance name>` is the friendly name of the Sink, which will be associated with both port 7250 and the following TXT key-value pair ... Key: `container_id` Value: A GUID that identifies the Sink." It then "MUST start listening on TCP port 7250", and "MUST begin being discoverable by Beacons and/or Probe Requests ... every Beacon and Probe Response the Sink sends MUST include a Vendor Extension attribute".
- **[READ]** Microsoft's sink guidance repeats it: "An SRV record associated with port 7250: `<instance name>._display._tcp.local`" plus TXT `container_id`; a minimal receiver only has to handle SOURCE_READY and STOP_PROJECTION and the three TLVs Friendly Name, RTSP Port, Source ID. — [Microsoft Learn](https://learn.microsoft.com/en-us/windows-hardware/design/device-experiences/wireless-projection-implementing-over-existing-network)
- **[READ]** Windows policies show Windows advertises and browses over mDNS (Windows 10 1709+): `AllowMdnsAdvertisement` "allows you to turn off the Wireless Display multicast DNS service advertisement from a Wireless Display receiver"; `AllowMdnsDiscovery` "allows you to turn off discovering the display service advertised over multicast DNS by a Wireless Display receiver". Both default to 1 (allowed). — [WirelessDisplay Policy CSP](https://learn.microsoft.com/en-us/windows/client-management/mdm/policy-csp-wirelessdisplay)
- **[READ]** GND finds sinks purely with Avahi: `ga_service_browser_new ("_display._tcp")`, resolves IPv4 only (`GA_PROTOCOL_INET`), then connects to a **hard-coded** port 7250 (it does not use the SRV port). It reads one non-spec TXT key, `p2pMAC`, to merge the entry with the Wi-Fi Direct peer. — `src/nd-wfd-mice-provider.c`, `src/nd-wfd-mice-sink.c`, GND
- **[READ]** The GND maintainer: "MICE discovery works via DNS-SD ... Under the hood, GND essentially does `avahi-browse _display._tcp -rt`". — [GND issue #414](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/414)
- **[READ]** Android example: `nsdManager.discoverServices("_display._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)`, then `registerServiceInfoCallback` on API 34+ or `resolveService` below, take the first non-loopback `Inet4Address` from `hostAddresses`, use `info.port` or 7250. It holds a `WifiManager.MulticastLock` and runs its own raw mDNS query in parallel because "Android NsdManager misses records" on some routers. It also allows manual IP entry and caches known TVs. — [TvDiscoveryManager.kt](https://github.com/joan-mp/corpeti-cast/blob/ebf0c92/android/app/src/main/java/dev/corpeti/cast/discovery/TvDiscoveryManager.kt)
- **[READ]** How the spec's source gets the IP: from the IP Address attribute in the beacon if present ("SHOULD skip name resolution"), else it resolves the Host Name attribute "by using DNS and/or mDNS" (SPEC §3.2.5.1, [link](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-mice/dc134434-62ec-431e-81ba-eda2ddce5227)). Windows runs DNS and mDNS in parallel, first answer wins (on VPN it prefers mDNS), tries only the first IP, and the Windows sink "adds a single IP Address attribute with an IPv4 address" (Appendix A notes 1, 7, 9).
- **[READ]** Beacon attribute layout (SPEC §2.2.8, [link](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-mice/76925868-ebe3-412e-8cf6-2cdac9e9a9a9)): a WSC attribute `0x1049`, 2-byte length, OUI `00 01 37`, then sub-attributes (2-byte ID, 2-byte length, all big-endian): `0x2001` Capability (1 byte), `0x2002` Host Name (ASCII, mandatory, no '.' allowed), `0x2003` BSSID (6 bytes), `0x2004` Connection Preference (4 bytes, nibbles: 1 = MICE, 2 = Wi-Fi Direct), `0x2005` IP Address (ASCII string, 0..n). CapabilityInfo byte: bit0 MiracastOverInfrastructureSupport, bit1 StreamEncryptionSupported, bits2–4 Version (=1), bit5 PinSupported, bits6–7 reserved. Spec example value `05` = MICE supported, version 1, no encryption, no PIN.
- **[READ]** The real-hardware traces of Roku sinks over mDNS: "NdWFDMiceProvider: Found sink Roku Stick at X02500X6WNVM.local:7250". — [GND issue #470](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/470)
- **[SNIPPET]** An LG TV owner lists `_display._tcp.local` among the services the TV advertises. — [TP-Link community](https://community.tp-link.com/en/business/forum/topic/671216) (page would not load for me)
- **[READ]** Not every "Miracast" TV on the LAN is a MICE sink: a 2015 Samsung UE40J5200 did not appear in `avahi-browse _display._tcp`, only via SSDP. — [GND issue #414](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/414)

### Inferences
- **[INFERRED]** The mDNS record carries no capability bits, so a LAN-only source must probe: try plain SOURCE_READY; if the sink closes 7250 or never connects back, retry with SESSION_REQUEST (options 0x03) and ask for the PIN.
- **[INFERRED]** An Android app could in principle read the beacon attribute from Wi-Fi scan results (a vendor IE holding WSC attributes) as an extra discovery path when multicast is blocked. That needs location permission and scan throttling applies. I did not test it or check it against API docs: UNCONFIRMED.
- **[INFERRED]** Prefer the SRV port over a hard-coded 7250, and always offer "enter IP address", because multicast is often filtered between Wi-Fi and Ethernet or between VLANs.

### Gaps
- UNCONFIRMED: which sink vendor sends the `p2pMAC` TXT key (GND added it in Jan 2024 for de-duplication).
- UNCONFIRMED: whether Windows 11 advertises `_display._tcp` permanently or only while the Wireless Display app is open.

## 3. Security: when are DTLS and PIN needed, and do Windows/Surface Hub/Teams Rooms/the Microsoft adapter accept other sources?

### Takeaway
In the protocol the **source** chooses. A sink must accept a plain SOURCE_READY as first message, and encryption is only a SHOULD for Windows sources. In practice unencrypted, PIN-less MICE from a non-Windows source has worked with Windows 10, LG webOS and Roku. Sinks configured to require a PIN need the DTLS path; the spec leaves the RTP encryption format undefined, but one project reports a format that worked on real hardware.

### Cited Findings
- **[READ]** SPEC §5 ([link](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-mice/74391d64-6fc6-43f9-b75c-8002f817b77c)): DTLS "if it is supported by both the Source and Sink. Alternatively, it should be used only when security is provided at another layer, such as link layer security (WPA2)". Note 13: Windows does not attempt MICE on a Wi-Fi network without link-layer security.
- **[READ]** SPEC §3.2.5.4 ([link](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-mice/0707178a-e3b1-4593-a0db-94a13b5fe276)): if the sink set StreamEncryptionSupported "the Source SHOULD use stream encryption"; if PinSupported, "SHOULD use PIN display"; "The decision to use these capabilities is implementation specific". Windows 10 1703–1803 supports neither encryption nor PIN, as source or sink; in 1809+ the sink's PinSupported bit is configurable (notes 2, 3, 10, 11).
- **[READ]** SPEC defines no message by which a sink can demand a PIN after SOURCE_READY. Unexpected messages lead to teardown of 7250 (§3.1.5.8).
- **[READ]** Full secure order: SESSION_REQUEST → (sink shows random 8-digit PIN) → SECURITY_HANDSHAKE messages both ways → PIN_CHALLENGE → PIN_RESPONSE → listen on 7236 → SOURCE_READY. After the handshake, if a SESSION_REQUEST was sent, "the TLVArray of all further messages MUST be encrypted ... using the DTLS Encryption Key" (§3.1.5.5). RTP packets and the UIBC input body "MUST be encrypted" with that key (§3.2.5.7).
- **[READ]** PIN hash (§3.1.5.6.1, [link](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-mice/64d50b21-272c-4bd9-a6a0-cd4611e341b9)): SHA-256 over ASCII PIN (no NUL) followed by the binary IP address **of the sender** of that message. Test vector: `31 32 33 34 35 36 37 38 c0 00 02 64` → `605409f8 32308ad0 b893a7f9 1be42b26 4c7372b3 6e907750 6e1b4cc1 83de79da`. I recomputed this and it matches.
- **[READ + recomputed]** Spec wording trap: §3.1.5.6 and §3.2.5.6 contradict each other about whose IP is used. The §4.7 example settles it: the PIN_RESPONSE hash `18 D8 D8 AF …` equals SHA-256("12345678" + 192.0.2.200), i.e. the *sink's* IP (the comment "1234578" in the spec is a typo). So the source hashes its own IP in the challenge and verifies the response against the sink's IP.
- **[READ]** Windows PC as sink: `RequirePinForPairing` defaults to 0 ("PIN isn't required"), 1 = first time, 2 = always; `AllowProjectionToPCOverInfrastructure` defaults to 1 (1703+). Windows 11 21H2+ also has `AllowPCReceiverToBeTCPServer` / `AllowPCSenderToBeTCPClient`, which let two PCs reverse the direction of "the TCP session carrying the projection stream". — [WirelessDisplay Policy CSP](https://learn.microsoft.com/en-us/windows/client-management/mdm/policy-csp-wirelessdisplay)
- **[READ]** **Windows accepts non-Windows sources, plain MICE:** the author of GND's hostname patch wrote "I didn't know you could use a Win 10 or 11 as a MICE sink. I have now managed to test this feature successfully" ([!179](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/merge_requests/179)); the merged version: "tested with a Windows 10 computer as a sink, seems to work" ([!198](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/merge_requests/198), Sept 2023). GND implements only unencrypted SOURCE_READY.
- **[READ]** An existing 7250 session: the Windows sink rejects a second connection, "except on the Surface Hub SKU, where the new connection replaces the existing one" (SPEC note 4).
- **[READ]** Surface Hub: needs TCP 7250 open; "If the Surface Hub or device is connected to an open Wi-Fi connection, Miracast over Infrastructure will disable itself"; its `PinRequired` setting "isn't required for Miracast over Infrastructure"; "A Windows PC or phone can act as a Miracast over Infrastructure source". — [Surface Hub docs, updated 2026-07-14](https://learn.microsoft.com/en-us/surface-hub/miracast-over-infrastructure)
- **[READ]** Teams Rooms on Windows: Miracast is off by default, enabled in the Pro Management Portal, needs an all-in-one touch board and a Teams Rooms Pro licence, "supports both peer-to-peer and over the network", has a Connection PIN setting (Always on recommended). "Miracast isn't available for Teams Rooms on Android." — [Microsoft Learn](https://learn.microsoft.com/en-us/MicrosoftTeams/rooms/miracast). **[SNIPPET]** rollout mid to late May 2026 — [MC1186374](https://mc.merill.net/message/MC1186374)
- **[READ]** "Only the Microsoft 4K Wireless Display Adapter supports Miracast® over Wi-Fi"; it must first be joined to a 5 GHz WPA/WPA2/WPA3 (non-enterprise) network. — [Microsoft Support](https://support.microsoft.com/en-us/help/4034899). Joining is done with the Windows "Microsoft Wireless Display Adapter" app, Network page. — [Microsoft Support](https://support.microsoft.com/help/4052258)
- **[READ]** DTLS details the spec leaves out, from GMM's code: source is DTLS **client**, DTLS 1.2 only, no certificate verification, records carried in Security Token TLVs; post-handshake messages are the plain 4-byte MICE header followed by one DTLS application-data record in place of the TLVArray. — [engine/mice_engine.c](https://github.com/Zhenyi-Wang/gnome-miracast-mice/blob/e29dd39/engine/mice_engine.c)
- **[REPORTED]** RTP format: "each full RTP datagram (12B header + 7×188B TS = 1328B) must be encrypted via `SSL_write()` on the same negotiated DTLS `SSL` object into a single DTLS application-data record (`ContentType=23`)" and sent to the sink's UDP port; plaintext RTP after a DTLS session gave a black screen. — [pitfalls-and-notes.md](https://github.com/Zhenyi-Wang/gnome-miracast-mice/blob/e29dd39/docs/pitfalls-and-notes.md). Conflict: a header comment in the same repo says "Receiver compatibility remains unverified" ([mice_rtp_dtls.h](https://github.com/Zhenyi-Wang/gnome-miracast-mice/blob/e29dd39/engine/mice_rtp_dtls.h)). The tested receivers are described only as "Reflector/AirScreen-class stacks".

### Inferences
- **[INFERRED]** Ship plain MICE first. Add the PIN/DTLS path second, for Teams Rooms, meeting-room gear and PCs with a PIN policy.
- **[INFERRED]** On Android the DTLS path needs a DTLS-in-memory library (e.g. BoringSSL/OpenSSL via NDK, or BouncyCastle), because records travel inside TCP and later over UDP with one shared write state.

### Gaps
- UNCONFIRMED: how Windows 11, Surface Hub and Teams Rooms react to a plain SOURCE_READY when a PIN is required (refuse, or accept without PIN).
- UNCONFIRMED: any hands-on report of a non-Windows MICE source with Surface Hub, Teams Rooms or the Microsoft 4K adapter. The macOS project Mira targets the 4K adapter but says "Miracast and DLNA are not tested on real hardware yet" ([README](https://github.com/eliasthecactus/mira)).
- UNCONFIRMED: exact wording/options of Windows 11's "Projecting to this PC" page (availability, "Ask to project", Private-network requirement). Mira's README describes them, but I found no Microsoft page that does.

## 4. Which receivers support MICE, and which only Wi-Fi Direct?

### Takeaway
Confirmed or well-reported MICE sinks: Windows 10/11 PCs, Surface Hub, Teams Rooms boards, Microsoft 4K adapter, Xbox (Microsoft statement), LG webOS, **Roku sticks and Roku TVs**, Cisco RoomOS and Barco ClickShare. For Fire TV, Samsung, Sony, dongles and Crestron/AirServer I found no evidence of MICE.

### Cited Findings

| Receiver | MICE? | Evidence |
|---|---|---|
| Windows 10 1703+ / 11 PC | Yes | SPEC Appendix A; plain MICE from GND tested ([!198](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/merge_requests/198)) |
| Surface Hub, Surface Hub 2S, Xbox | Yes per Microsoft (2019 page) | "implemented on all Windows devices running the Creators Update including Windows, Surface Hub, Surface Hub 2S and Xbox" — [Microsoft Learn](https://learn.microsoft.com/en-us/windows-hardware/design/device-experiences/wireless-projection-implementing-over-existing-network) |
| Teams Rooms on Windows (touch boards) | Yes, off by default | [Microsoft Learn](https://learn.microsoft.com/en-us/MicrosoftTeams/rooms/miracast) |
| Microsoft 4K Wireless Display Adapter | Yes, after joining Wi-Fi; older adapters no | [Microsoft Support](https://support.microsoft.com/en-us/help/4034899) |
| LG webOS TV | Yes | GND's MICE author: "Successfully tested streaming (audio+video) ... to an LGWebOSTV over Ethernet, and WiFi (non-P2P)", Jan 2022 ([!157](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/merge_requests/157)); LG OLED65GX6LA, Dec 2026 ([CORPETI](https://github.com/joan-mp/corpeti-cast/blob/ebf0c92/docs/PERFORMANCE_STUDY.md)) |
| Roku Stick 4K, TCL Roku TV (50S535, Roku OS 15.3.4), JVC Roku TV SI55UR (OS 15.3), Hisense Roku TV | Yes, with stream quirks | [#470](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/470), [#521](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/521), [#513](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/513), [!274](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/merge_requests/274). No official Roku statement found |
| Cisco Board/Desk/Room | Yes since RoomOS 11.8 | "Miracast over infrastructure (MS-MICE) is supported by: Windows 10 v1809 and greater"; in "Infrastructure" mode Android cannot connect. — [Webex Help](https://help.webex.com/en-us/article/w60modb) |
| Barco ClickShare | Yes on LAN-connected units | MICE session confirmed from logs in [#314](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/314); **[SNIPPET]** ports TCP 7236, 7250 + UDP 7236, TCP/UDP 4100–4103 ([Barco KB](https://www.barco.com/en/support/knowledge-base/4130-which-ports-does-the-clickshare-button-and-base-unit-use), HTTP 403 for me) |
| Samsung TV | Not found. A 2015 model had no `_display._tcp` | [#414](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/414). GND logs for newer Samsungs show the P2P path ([#507](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/507), QE55S90F) |
| Fire TV | Not found. Seen as Wi-Fi Direct only | [#285](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/285) |
| Sony, AnyCast/MiraScreen/EZCast dongles, Crestron AirMedia, AirServer, Epson | UNCONFIRMED | no source found either way |

**Stream behaviour a source must handle (apply to MICE and Wi-Fi Direct) [READ issue text; causes are the reporters' analysis]**
- **Roku: first PMT must list both video and audio.** If the TS starts with a video-only PMT and audio appears later, the TV sends TEARDOWN 0.65–1.0 s after PLAY. Holding video until audio reaches the muxer fixed it on a TCL Roku TV, and another user confirmed it on two more Roku TVs. — [#521](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/521). A 200 ms muxer latency also fixed it: 0 of 6 casts before, 6 of 6 after. — [!274](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/merge_requests/274)
- **Roku / Hisense / some TCL report `wfd_client_rtp_ports` with second port 0** (e.g. `1028 0`). GND auto-corrects RTCP to primary+1 and then turns its keep-alive off (`WFD_QUIRK_NO_KEEPALIVE`), because the drop came 20–40 s in. — [#482](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/482), `src/wfd/wfd-params.c`. In #521 echoing `1028 0` back made no difference to that TV's teardown.
- **~30 s disconnects = keep-alive (M16) problems.** Fixed for Roku Stick 4K by using the correct URL in the keep-alive ([#470](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/470), GND 0.98.0 notes). Another project: a GET_PARAMETER with a non-standard body did not reset the receiver's `timeout=30`; an empty-body GET_PARAMETER with `CSeq` and `Session` every 10 s did. — [GMM pitfalls](https://github.com/Zhenyi-Wang/gnome-miracast-mice/blob/e29dd39/docs/pitfalls-and-notes.md)
- **MediaTek-based Hisense VIDAA and LG webOS: black screen** when PMT was on PID 0x20 and PCR on the audio PID; PMT on 0x100 and PCR on the video PID fixed both TVs. — [#516](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/516)
- RTSP details GND works around: some sinks answer with a wrong session id; `;timeout=30` is stripped from the Session header in outgoing requests ("seems to be confuse some clients"); session id kept to 10 characters. — `src/wfd/wfd-client.c`, NEWS 0.94.0, GND
- Some TVs send M2 before answering M1; accept either order. A strict sink may refuse M3 if it contains an unknown Microsoft parameter, so retry plain. — [corpeti-wfd/src/rtsp.rs](https://github.com/joan-mp/corpeti-cast/blob/ebf0c92/crates/corpeti-wfd/src/rtsp.rs)
- LG OLED65GX6LA M3: `wfd_video_formats: 40 00 01 10 000194FF 155575DF 00000555 00 0000 0000 1F none none, 02 10 000194FF …`. Native byte `40` says 1080p60 but the mask lacks CEA bit 8 (1080p60); bit 7 = 1080p30, bit 6 = 720p60 are present. Choose from the mask, never from the native byte. — [CORPETI LG plan](https://github.com/joan-mp/corpeti-cast/blob/ebf0c92/docs/Corpeti-Cast-LG-Fix-Plan.md)
- Some receivers offer only LPCM (`LPCM 00000002 00`), so support LPCM as well as AAC. — [GMM pitfalls](https://github.com/Zhenyi-Wang/gnome-miracast-mice/blob/e29dd39/docs/pitfalls-and-notes.md)
- An AnyCast/EZCast dongle froze for good after the sender dropped frames; a steady full-rate stream with regular keyframes avoids it. — [#498](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/498)
- The Roku prompt: Settings → System → Screen mirroring has "Prompt" / "Always allow", so the first connection may wait for the user. — [#513](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/513)

### Inferences
- **[INFERRED]** For a Pixel user at home, MICE most likely covers LG webOS, Roku and Windows PCs. Samsung, Fire TV and dongles need Wi-Fi Direct, or Google Cast where present.

### Gaps
- LG model/webOS version boundary for MICE is unknown, and so is the Roku OS version that introduced it. The Roku reports date from Nov 2025 onward.
- Vendor sites for Barco and HP Poly returned HTTP 403, so those rows rest on search summaries where marked.

## 5. Wi-Fi Direct receivers: source without a WFD IE, group owner role, vendor quirks

### Takeaway
No source proves how commercial TVs react to a P2P peer without a WFD IE. One open-source sink definitely ignores such peers. Group owner role varies: Roku and an Epson projector already run their own group and must be *joined*; a Samsung TV became GO after negotiation; a Fire TV Stick let the source be GO.

### Cited Findings
- **[READ]** MiracleCast's sink drops every event from a peer without WFD subelements, including GO negotiation requests: `if (p->l != running_link || shl_isempty(p->wfd_subelements)) return;` in `ctl_fn_peer_go_neg_request`, `ctl_fn_peer_provision_discovery`, `ctl_fn_peer_connected`. — [src/ctl/sinkctl.c @0b7f1f1](https://github.com/albfan/miraclecast/blob/0b7f1f1f6586dc65ff480f3cda5c2170a70aa020/src/ctl/sinkctl.c)
- **[READ]** LAZYCAST, in contrast, runs an autonomous group and accepts any device with the WPS PIN (`wpa_cli wps_pin any 31415926`); its script has no WFD IE check. — [all.sh](https://github.com/homeworkc/lazycast/blob/master/all.sh)
- **[READ]** GND always sends source WFD IEs with the connection, `00 00 06 00 90 1c 44 00 c8` (subelement 0, length 6, device info 0x0090, port 7236, throughput 200). README says setting them earlier "should not make a difference". The maintainer on whether they are needed: "only WFDIEs might be if the TV refuses otherwise". — `src/nd-wfd-p2p-sink.c`, README.md, [#86](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/86)
- **[READ]** GND ignores *sinks* that show no WFD IE; the same Fire TV Stick was at first ignored "as it has no WFDIEs set". — [#44](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/44)

| Device | Group owner evidence |
|---|---|
| Roku 4 / Roku 3 / Sharp Roku TV | Advertised `group_capab=0x2b`, `config_methods=0x80`. Answered GO Negotiation with **Status 2**, GO Intent **15**, and a P2P Group ID with SSID `DIRECT-roku-709-323EF7` → it already runs a group. `P2P-GO-NEG-FAILURE status=2`. — [#44](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/44) (2019), [#234](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/234) (2022). In 2026 a JVC Roku TV still timed out on P2P: [#513](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/513) |
| Epson EB-L260F projector | Also `group_capab=0x2b`; GO negotiation fails (`status=-1`), while a Galaxy S21 connects. — [#522](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/522) (2026-12-24) |
| Samsung 5 Series (43) TV | `P2P-GO-NEG-SUCCESS role=client` for the source → **TV is GO** at 192.168.49.1. Its DHCP ACK omits the netmask, which broke NetworkManager's client. — [#247](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/247) |
| Fire TV Stick 4K | `group_capab=0x0`; `P2P-GO-NEG-SUCCESS role=GO` for the source in both logged runs → **source is GO**. One run (5785 MHz) ended in `P2P-GROUP-FORMATION-FAILURE`, the other (2472 MHz) in `P2P-GROUP-FORMATION-SUCCESS`; the user still could not cast. — [#285](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/285) |
| Fire TV Stick, seen in another log | `group_capab=0xab` and **no** `wfd_dev_info`, i.e. bit 0 set like Roku but not in a Miracast-ready state. — [#373](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/373) |
| LG webOS TV | OLED48CX8LC advertises `config_methods=0x1188 group_capab=0x0 wfd_dev_info=0x01131c440032` ([#285](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/285)). Another LG shows a connection prompt over P2P; it first timed out after 20-30 s, later worked for the same user. GO role not logged. — [#474](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/474) |
| Galaxy Tab S9 (as sink) | role=client for the source → tablet is GO. — [#373](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/373) |

- **[READ]** Where the logs print it, the Linux source used GO Intent 7 ([#44](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/44), [#86](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/86), [#373](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/373)); in #373 the peer answered with intent 0. The successful negotiations above used `wps_method=PBC`.
- **[READ]** Roku manages remotes by device name; the GND maintainer suspected a missing P2P device name caused rejection, but two users who set a name saw no change. — [#44](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/44), [#454](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/454)

### Inferences
- **[INFERRED]** With Roku and Epson the Linux failures look like "negotiating with an existing group owner instead of joining it". On Android, check `WifiP2pDevice.isGroupOwner()`; an app should not force `groupOwnerIntent = 15` on such peers.
- **[INFERRED]** A source must support both roles: as GO wait for the sink's DHCP lease and accept its RTSP connection; as client listen on 7236 on the P2P address. In both cases the *sink* opens the RTSP connection.
- **[INFERRED]** An app without the WFD IE should be treated as "may work on some sinks, will be ignored by others". It must be tested per vendor.

### Gaps
- UNCONFIRMED: acceptance of a source without WFD IE by Samsung, LG, Roku, Fire TV, Microsoft adapters and AnyCast/MiraScreen. I found no test report either way.
- UNCONFIRMED here: the meaning of `group_capab` bit 0 = Group Owner (from memory of the P2P spec; consistent with the Group ID and intent 15 in the log).
- No GO-role evidence found for LG, Microsoft adapters or AnyCast/MiraScreen dongles.
- The device evidence comes from Linux (wpa_supplicant/NetworkManager) logs, one or two devices per vendor and some from 2019-2023. Android's own P2P stack may behave differently: reporters say Android phones reach the same Roku, Samsung and Epson sinks.

## 6. Firewall and router requirements

### Takeaway
Phone → sink TCP 7250; sink → phone TCP 7236 (inbound); phone → sink UDP to the port in `wfd_client_rtp_ports`; mDNS UDP 5353 for discovery. Client/AP isolation breaks all of it. Stock Android has no user-facing inbound firewall, so the main phone-side gate is the Android 17 local-network permission.

### Cited Findings
- **[READ]** Surface Hub: "Open TCP port: 7250"; both devices on the same enterprise network, Ethernet or secured Wi-Fi. — [Microsoft Learn](https://learn.microsoft.com/en-us/surface-hub/miracast-over-infrastructure)
- **[READ]** SPEC §1.5: source and sink on "the same logical IP network"; either same subnet or the sink's name resolvable in DNS. — [link](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-mice/5acb2307-b63c-43c3-99fe-559e9f558bb8)
- **[READ]** Cisco lists for the source PC: TCP 7236 (RTSP), TCP 7250, and currently TCP 50000 for UIBC and port 7492 for RTCP on Windows; the RTP port is chosen by the receiver and signalled. DSCP CS5 by default. — [Webex Help](https://help.webex.com/en-us/article/w60modb)
- **[READ]** CORPETI: "Miracast receivers connect inbound to your PC on TCP port 7236 (WFD RTSP), and LAN discovery uses UDP 5353". — [README](https://github.com/joan-mp/corpeti-cast/blob/ebf0c92/README.md)
- **[READ]** LAZYCAST: ports "include but are not limited to UDP 53 (DNS), UDP 5353 (mDNS), TCP 7236 and TCP 7250". — [README](https://github.com/homeworkc/lazycast/blob/master/README.md)
- **[READ]** mDNS may not cross from Wi-Fi to wired on some routers. — [GND #414](https://gitlab.gnome.org/GNOME/gnome-network-displays/-/issues/414)
- **[READ]** Android 17 with target SDK 37 blocks inbound LAN connections without `ACCESS_LOCAL_NETWORK`. — [developer.android.com](https://developer.android.com/privacy-and-security/local-network-permission)
- **[READ]** Microsoft notes that disabling inbound mDNS on the Public profile "might interfere with Miracast screen sharing, which relies on the Public profile". — [Microsoft networking blog](https://techcommunity.microsoft.com/blog/networkingblog/mdns-in-the-enterprise/3275777)

### Inferences
- **[INFERRED]** If 7250 connects but the sink never opens RTSP, suspect in order: missing local-network permission on Android 17, client isolation or a VLAN rule that allows only one direction, an unanswered prompt on the TV, a sink that insists on PIN.
- **[INFERRED]** An active VPN on the phone can break this. Bind the sockets to the Wi-Fi `Network`, and use the local address of the 7250 socket in `wfd_presentation_URL` and in the PIN hash.
- **[INFERRED]** NAT between phone and sink breaks both the call-back and the PIN hash, since the hash contains the sender's IP.

### Gaps
- UNCONFIRMED: exact Windows Defender Firewall rule names for the MICE sink; I found no Microsoft page listing them.
