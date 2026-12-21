"""Instrumentation-only transport: exercise the unmodified YouTube extractor without a remote service."""
import io
import json
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

from yt_dlp import YoutubeDL
from yt_dlp.networking import Response


VIDEO = "AkulaTest_0"
WATCH_DATA = {"contents": {"twoColumnWatchNextResults": {"results": {"results": {"contents": []}}}}}
original_urlopen = YoutubeDL.urlopen
loopback = Path(__file__).with_name("loopback")


if loopback.exists():
    from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
    from threading import Thread
    from time import sleep
    from yt_dlp.utils import Popen

    responses = {}

    class Metadata(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def do_GET(self):
            with loopback.open("a", encoding="ascii") as log:
                print(self.client_address[1], file=log)
            body, mime = responses[urlsplit(self.path).path]
            if self.path.startswith("/watch"):
                sleep(0.06)
            self.send_response(200)
            self.send_header("Content-Type", mime)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

    server = ThreadingHTTPServer(("127.0.0.1", 0), Metadata)
    Thread(target=server.serve_forever, daemon=True).start()


def player():
    formats = [
        {"itag": tag, "url": f"https://watch-test.invalid/{tag}.m4a",
         "mimeType": 'audio/mp4; codecs="mp4a.40.2"', "bitrate": bitrate,
         "audioQuality": quality, "audioSampleRate": "44100", "audioChannels": 2}
        for tag, bitrate, quality in ((139, 48000, "AUDIO_QUALITY_LOW"), (140, 128000, "AUDIO_QUALITY_MEDIUM"))
    ]
    return {"videoDetails": {"videoId": VIDEO, "title": "Akula watch fixture", "author": "Akula test",
                             "lengthSeconds": "3", "shortDescription": ""},
            "playabilityStatus": {"status": "OK"}, "streamingData": {"adaptiveFormats": formats}}


def fixture_urlopen(self, request):
    url = getattr(request, "url", request)
    loc = urlsplit(url)
    mime = "application/json"
    if loc.hostname == "watch-test.invalid" and loc.path in ("/139.m4a", "/140.m4a"):
        with Path(__file__).with_name("media-requests").open("a", encoding="ascii") as log:
            print(loc.path, file=log)
        body = Path(__file__).with_name("pulse.m4a" if loc.path == "/140.m4a" else "low.m4a").read_bytes()
        mime = "audio/mp4"
    elif loc.hostname == "www.youtube.com" and loc.path == "/watch" and parse_qs(loc.query).get("v") == [VIDEO]:
        if not any(runtime.info and runtime.info.supported for runtime in self._js_runtimes.values()):
            raise AssertionError("The packaged downloader did not detect its configured JavaScript runtime")
        if loopback.exists():
            script = loopback.with_suffix(".js")
            script.write_text("let sum = 0; for (let i = 0; i < 1000000; i++) sum += i;", encoding="ascii")
            _, _, code = Popen.run([self._js_runtimes["quickjs"].info.path, "--script", str(script)])
            if code:
                raise AssertionError("Local JavaScript timing fixture failed")
        mime = "text/html"
        body = f"<html><script>var ytInitialPlayerResponse = {json.dumps(player())};</script></html>".encode()
    elif loc.hostname == "www.youtube.com" and loc.path == "/iframe_api":
        mime, body = "application/javascript", b"// Public fixture with direct stream URLs."
    elif loc.hostname == "www.youtube.com" and loc.path == "/youtubei/v1/player":
        body = json.dumps(player()).encode()
    elif loc.hostname == "www.youtube.com" and loc.path == "/youtubei/v1/next":
        Path(__file__).with_name("extra-watch-request").touch()
        body = json.dumps(WATCH_DATA).encode()
    else:
        raise AssertionError(f"No fixture for {loc.hostname}{loc.path}; test transport never uses the network")
    if loopback.exists() and loc.hostname == "www.youtube.com":
        responses[loc.path] = body, mime
        return original_urlopen(self, f"http://127.0.0.1:{server.server_port}{loc.path}?private-fixture")
    return Response(io.BytesIO(body), url, {"Content-Type": mime, "Content-Length": str(len(body))})


YoutubeDL.urlopen = fixture_urlopen
