#!/usr/bin/env python3
"""A minimal Miracast receiver for testing. Not a player: it records the stream and checks it.

It implements the sink side of [MS-MICE] and of the Wi-Fi Display RTSP exchange from the specifications,
sharing no code with the app, so that the two check each other.

    tools/fake_sink.py --out cast.ts --seconds 10
    ffplay cast.ts

With an Android emulator, whose network is behind NAT, the sink cannot reach the source directly:

    adb emu redir add tcp:17236:7236
    tools/fake_sink.py --bind 127.0.0.1 --rtsp 127.0.0.1:17236

then connect the app to 10.0.2.2. Exits with status 1 if the session or the stream is wrong.
"""
import argparse
import json
import socket
import struct
import sys
import threading
import time
from collections import Counter

PROFILES = {
    "tv": {
        "wfd_video_formats": "40 00 01 10 0001FFFF 1FFFFFFF 00000FFF 00 0000 0000 11 none none, 02 10 0001FFFF 1FFFFFFF 00000FFF 00 0000 0000 11 none none",
        "wfd_audio_codecs": "LPCM 00000003 00, AAC 00000001 00",
    },
    "lpcm-only": {
        "wfd_video_formats": "00 00 01 01 00000021 00000000 00000000 00 0000 0000 00 none none",
        "wfd_audio_codecs": "LPCM 00000002 00",
    },
    # Like lazycast: High profile only, and 1080p60 on offer.
    "high-only": {
        "wfd_video_formats": "00 00 02 10 0001FEFF 3FFFFFFF 00000FFF 00 0000 0000 11 none none",
        "wfd_audio_codecs": "AAC 00000001 00",
    },
    "silent": {
        "wfd_video_formats": "00 00 01 04 000000A1 00000000 00000000 00 0000 0000 00 none none",
        "wfd_audio_codecs": "none",
    },
}


def log(text):
    print(f"[{time.strftime('%H:%M:%S')}] {text}", file=sys.stderr, flush=True)


def recv_exact(sock, n):
    data = b""
    while len(data) < n:
        chunk = sock.recv(n - len(data))
        if not chunk:
            return None
        data += chunk
    return data


def read_mice(sock):
    head = recv_exact(sock, 4)
    if head is None:
        return None
    size, version, command = struct.unpack(">HBB", head)
    body = recv_exact(sock, size - 4)
    tlvs, at = {}, 0
    while at < len(body):
        kind, length = struct.unpack_from(">BH", body, at)
        tlvs[kind] = body[at + 3:at + 3 + length]
        at += 3 + length
    assert version == 1 and at == len(body), "malformed MICE message"
    return command, tlvs


class Media(threading.Thread):
    """Receives RTP, checks the framing and writes the transport stream to a file."""

    def __init__(self, path, bind, port):
        super().__init__(daemon=True)
        self.sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 4 << 20)
        self.sock.bind((bind, port))
        self.port = self.sock.getsockname()[1]
        self.out = open(path, "wb")
        self.packets = self.lost = self.bytes = 0
        self.first = self.last = None
        self.last_seq = None
        self.problems = Counter()
        self.pids = Counter()
        self.continuity = {}
        self.first_pids = []

    def run(self):
        while True:
            try:
                data = self.sock.recv(65536)
            except OSError:
                return
            now = time.monotonic()
            self.first = self.first or now
            self.last = now
            flags, pt, seq, _ts, _ssrc = struct.unpack_from(">BBHII", data)
            if flags != 0x80 or pt & 0x7F != 33:
                self.problems["bad RTP header"] += 1
            if self.last_seq is not None and seq != (self.last_seq + 1) & 0xFFFF:
                self.lost += (seq - self.last_seq - 1) & 0xFFFF
            self.last_seq = seq
            payload = data[12:]
            if len(payload) % 188 or len(payload) > 1316:
                self.problems["bad RTP payload size"] += 1
            for at in range(0, len(payload), 188):
                self.ts(payload[at:at + 188])
            self.packets += 1
            self.bytes += len(data)
            self.out.write(payload)

    def ts(self, p):
        if p[0] != 0x47:
            self.problems["lost TS sync"] += 1
            return
        pid = (p[1] & 0x1F) << 8 | p[2]
        self.pids[pid] += 1
        if len(self.first_pids) < 4:
            self.first_pids.append(f"{pid:#x}")
        if p[3] & 0x10:
            counter = p[3] & 0xF
            if pid in self.continuity and counter != (self.continuity[pid] + 1) & 0xF:
                self.problems["TS continuity error"] += 1
            self.continuity[pid] = counter

    def stop(self):
        self.sock.close()
        self.out.close()


class Rtsp:
    def __init__(self, sock, capabilities, media):
        self.sock, self.capabilities, self.media = sock, capabilities, media
        self.buffer = b""
        self.cseq = 0
        self.session = None
        self.url = "rtsp://localhost/wfd1.0"
        self.waiting = {}
        self.format = {}
        self.keepalives = 0
        self.playing_since = None
        self.done = False
        self.failure = None

    def read(self):
        while b"\r\n\r\n" not in self.buffer:
            chunk = self.sock.recv(4096)
            if not chunk:
                return None
            self.buffer += chunk
        head, self.buffer = self.buffer.split(b"\r\n\r\n", 1)
        lines = head.decode().split("\r\n")
        headers = {k.strip().lower(): v.strip() for k, v in (line.split(":", 1) for line in lines[1:])}
        length = int(headers.get("content-length", 0))
        while len(self.buffer) < length:
            self.buffer += self.sock.recv(4096)
        body, self.buffer = self.buffer[:length].decode(), self.buffer[length:]
        assert body == "" or body.endswith("\r\n"), "parameter lines must end in CRLF"
        return lines[0], headers, body

    def send(self, start, headers, body=""):
        lines = [start] + [f"{k}: {v}" for k, v in headers.items()]
        if body:
            lines += ["Content-Type: text/parameters", f"Content-Length: {len(body)}"]
        self.sock.sendall(("\r\n".join(lines) + "\r\n\r\n" + body).encode())
        log("SINK   -> " + start)

    def ask(self, method, url=None, extra=None, body="", then=None):
        self.cseq += 1
        headers = {"CSeq": self.cseq}
        if self.session:
            headers["Session"] = self.session
        headers.update(extra or {})
        self.waiting[self.cseq] = (method, then)
        self.send(f"{method} {url or self.url} RTSP/1.0", headers, body)

    def run(self):
        while not self.done:
            message = self.read()
            if message is None:
                return
            start, headers, body = message
            log("SOURCE -> " + start + ("\n    " + body.strip().replace("\r\n", "\n    ") if body else ""))
            if start.startswith("RTSP/1.0"):
                status = int(start.split()[1])
                method, then = self.waiting.pop(int(headers["cseq"]))
                if status != 200:
                    raise AssertionError(f"{method} answered with {status}")
                if then:
                    then(headers)
            else:
                self.on_request(start, headers, body)

    def on_request(self, start, headers, body):
        method, url, _ = start.split()
        ok = {"CSeq": headers["cseq"]}
        if method == "OPTIONS":
            assert headers.get("require") == "org.wfa.wfd1.0"
            self.send("RTSP/1.0 200 OK", {**ok, "Public": "org.wfa.wfd1.0, SET_PARAMETER, GET_PARAMETER"})
            self.ask("OPTIONS", "*", {"Require": "org.wfa.wfd1.0"})
        elif method == "GET_PARAMETER":
            assert url == "rtsp://localhost/wfd1.0"
            if not body:
                self.keepalives += 1
            known = {**self.capabilities, "wfd_client_rtp_ports": f"RTP/AVP/UDP;unicast {self.media.port} 0 mode=play",
                     "wfd_idr_request_capability": "1"}
            answer = "".join(f"{name}: {known.get(name, 'none')}\r\n" for name in body.split())
            self.send("RTSP/1.0 200 OK", ok, answer)
        elif method == "SET_PARAMETER":
            parameters = dict(line.split(": ", 1) for line in body.strip().split("\r\n"))
            self.format.update(parameters)
            self.send("RTSP/1.0 200 OK", ok)
            if "wfd_presentation_URL" in parameters:
                self.url = parameters["wfd_presentation_URL"].split()[0]
            trigger = parameters.get("wfd_trigger_method")
            if trigger == "SETUP":
                self.ask("SETUP", extra={"Transport": f"RTP/AVP/UDP;unicast;client_port={self.media.port}"}, then=self.on_setup)
            elif trigger == "TEARDOWN":
                self.teardown()
        else:
            raise AssertionError(f"a source must not send {method}")

    def on_setup(self, headers):
        assert "server_port=" in headers["transport"]
        self.session = headers["session"].split(";")[0]
        self.ask("PLAY", then=lambda _: setattr(self, "playing_since", time.monotonic()))

    def request_idr(self):
        self.ask("SET_PARAMETER", body="wfd_idr_request\r\n")

    def pause_and_resume(self):
        """Some receivers send PAUSE right after PLAY and carry on a little later."""
        self.ask("PAUSE")
        time.sleep(1)
        before = self.media.packets
        time.sleep(1)
        if self.media.packets != before:
            self.media.problems["media while paused"] += 1
        self.ask("PLAY")

    def teardown(self):
        self.ask("TEARDOWN", then=lambda _: setattr(self, "done", True))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--port", type=int, default=7250, help="MICE port to listen on")
    parser.add_argument("--rtsp", help="host:port to use instead of the source's own address")
    parser.add_argument("--no-mice", action="store_true",
                        help="connect to --rtsp at once, like a Wi-Fi Direct receiver that has joined the group")
    parser.add_argument("--rtp-port", type=int, default=0, help="UDP port for the stream; any free port by default")
    parser.add_argument("--profile", choices=PROFILES, default="tv", help="which receiver to imitate")
    parser.add_argument("--seconds", type=float, default=10, help="stop after this long; 0 waits for the source")
    parser.add_argument("--pause", action="store_true", help="send PAUSE right after PLAY, and PLAY again 2 s later")
    parser.add_argument("--bind", default="0.0.0.0", help="address to listen on")
    parser.add_argument("--out", default="cast.ts")
    args = parser.parse_args()

    if args.no_mice and not args.rtsp:
        parser.error("--no-mice needs --rtsp")
    stop_seen = threading.Event()
    name = None
    if args.no_mice:
        host, port = args.rtsp.rsplit(":", 1)
    else:
        server = socket.create_server((args.bind, args.port))
        log(f"waiting for a source on port {args.port}")
        control, address = server.accept()
        command, tlvs = read_mice(control)
        assert command == 1, "the first message must be SOURCE_READY"
        name = tlvs[0].decode("utf-16-le")
        port = struct.unpack(">H", tlvs[2])[0]
        assert len(tlvs[3]) == 16
        log(f"SOURCE_READY from {name!r} at {address[0]}, RTSP port {port}")
        host, port = (args.rtsp.rsplit(":", 1) if args.rtsp else (address[0], port))

        def watch_control():
            message = read_mice(control)
            if message and message[0] == 2:
                log("STOP_PROJECTION received")
                stop_seen.set()

        threading.Thread(target=watch_control, daemon=True).start()

    media = Media(args.out, args.bind, args.rtp_port)
    media.start()
    rtsp = Rtsp(socket.create_connection((host, int(port)), timeout=60), PROFILES[args.profile], media)

    def script():
        while rtsp.playing_since is None:
            time.sleep(0.05)
        if args.pause:
            rtsp.pause_and_resume()
        if args.seconds:
            time.sleep(args.seconds / 2)
            rtsp.request_idr()
            time.sleep(args.seconds / 2)
            rtsp.teardown()

    threading.Thread(target=script, daemon=True).start()
    error = None
    try:
        rtsp.run()
    except (AssertionError, OSError, KeyError, ValueError) as e:
        error = repr(e)
    if not args.no_mice:
        stop_seen.wait(3)
    media.stop()

    duration = (media.last - media.first) if media.first else 0
    result = {
        "source": name,
        "format": {k: v for k, v in rtsp.format.items() if k in ("wfd_video_formats", "wfd_audio_codecs")},
        "seconds": round(duration, 1),
        "datagrams": media.packets,
        "lost": media.lost,
        "mbps": round(media.bytes * 8 / duration / 1e6, 2) if duration else 0,
        "first_pids": media.first_pids,
        "pids": {f"{pid:#x}": n for pid, n in sorted(media.pids.items())},
        "keepalives": rtsp.keepalives,
        "stop_projection": stop_seen.is_set(),
        "problems": dict(media.problems),
        "error": error,
    }
    print(json.dumps(result, indent=2))
    sys.exit(1 if error or media.problems or not media.packets else 0)


if __name__ == "__main__":
    main()
