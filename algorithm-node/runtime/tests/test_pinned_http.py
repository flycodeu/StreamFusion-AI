"""Loopback HTTP media, virtual hosts and TLS through the actual PyAV reader."""

from __future__ import annotations

import base64
import io
import shutil
import ssl
import subprocess
from collections.abc import Iterator
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from threading import Thread
from uuid import uuid4

import av
import numpy as np
import pytest
from pydantic import ValidationError

from app.sources.hls import HlsCatalog
from app.sources.media import MediaSourceError, PyAvMediaSource
from app.sources.pinned_http import PinnedHttp
from app.sources.probe import probe_source
from app.worker.protocol import ProbeSourceRequest, StartRunRequest


def _video(format_name: str, codec: str, width: int = 96) -> bytes:
    data = io.BytesIO()
    with av.open(data, "w", format=format_name) as container:
        stream = container.add_stream(codec, rate=8)
        stream.width, stream.height = width, 64
        stream.pix_fmt = "yuv420p"
        for index in range(12):
            image = np.full((64, width, 3), index * 18, dtype=np.uint8)
            container.mux(stream.encode(av.VideoFrame.from_ndarray(image, format="rgb24")))
        container.mux(stream.encode())
    return data.getvalue()


class Origin:
    def __init__(self, tls: ssl.SSLContext | None = None) -> None:
        self.requests: list[tuple[str, str, str | None, str | None]] = []
        self.media = {
            "/live.flv?sig=demo": _video("flv", "flv"),
            "/other.flv": _video("flv", "flv", 160),
            "/video.ts?sig=part": _video("mpegts", "mpeg2video"),
        }
        origin = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, fmt: str, *args: object) -> None:
                pass

            def do_GET(self) -> None:
                host = self.headers["Host"]
                byte_range = self.headers.get("Range")
                auth = self.headers.get("Authorization")
                origin.requests.append((host, self.path, auth, byte_range))
                if self.path == "/redirect.flv":
                    self.send_response(302)
                    self.send_header("Location", f"http://127.0.0.1:{origin.port}/other.flv")
                    self.end_headers()
                    return
                key = "/other.flv" if host == f"alt.invalid:{origin.port}" else self.path
                body = origin.media.get(key, b"")
                if byte_range:
                    start, end = map(int, byte_range.removeprefix("bytes=").split("-"))
                    self.send_response(206)
                    self.send_header("Content-Range", f"bytes {start}-{end}/{len(body)}")
                    body = body[start : end + 1]
                else:
                    self.send_response(200 if body else 404)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

        self.server = HTTPServer(("127.0.0.1", 0), Handler)
        self.port = self.server.server_port
        if tls:
            self.server.socket = tls.wrap_socket(self.server.socket, server_side=True)
        self.scheme = "https" if tls else "http"
        self.thread = Thread(
            target=self.server.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True
        )
        self.thread.start()

    def url(self, path: str, host: str = "video.invalid") -> str:
        return f"{self.scheme}://user:p%40ss+word@127.0.0.1:{self.port}/{path}#sf-origin={host}"

    def close(self) -> None:
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(2)


@pytest.fixture
def origin() -> Iterator[Origin]:
    site = Origin()
    try:
        yield site
    finally:
        site.close()


def test_http_flv_uses_host_and_port_on_one_ip_for_probe_and_worker(origin: Origin) -> None:
    for domain, width in [("video.invalid", 96), ("alt.invalid", 160)]:
        url = origin.url("live.flv?sig=demo", domain)
        assert probe_source(url).width == width
        frames = list(PyAvMediaSource(url).open_session())
        assert len(frames) == 12 and frames[0].width == width
    auth = "Basic " + base64.b64encode(b"user:p@ss+word").decode()
    assert origin.requests == [
        (f"{host}:{origin.port}", "/live.flv?sig=demo", auth, None)
        for host in ("video.invalid", "alt.invalid")
        for _ in range(2)
    ]


def test_hls_variant_and_range_segment_keep_origin_and_signed_paths(origin: Origin) -> None:
    origin.media["/master.m3u8"] = (
        b"#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=500000\nsub/playlist?sig=next\n"
    )
    ts = origin.media["/video.ts?sig=part"]
    origin.media["/video.ts?sig=part"] = b"1234" + ts
    origin.media["/sub/playlist?sig=next"] = (
        "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXT-X-VERSION:4\n#EXTINF:1.5,\n"
        f"#EXT-X-BYTERANGE:{len(ts)}@4\nhttp://video.invalid:{origin.port}/video.ts?sig=part\n"
        "#EXT-X-ENDLIST\n"
    ).encode()
    url = origin.url("master.m3u8")
    assert len(list(PyAvMediaSource(url).open_session())) == 12
    assert probe_source(url).height == 64
    assert all(h == f"video.invalid:{origin.port}" and a for h, _, a, _ in origin.requests)
    assert [p for _, p, _, _ in origin.requests] == [
        "/master.m3u8",
        "/sub/playlist?sig=next",
        "/video.ts?sig=part",
    ] * 2
    assert origin.requests[-1][3] == f"bytes=4-{len(ts) + 3}"


@pytest.mark.parametrize(
    "entry",
    [
        "//different.invalid/live.ts",
        "https://video.invalid/live.ts",
        "file:///segment.ts",
        "http://video.invalid:82/live.ts",
        "http://user@video.invalid/live.ts",
        '#EXT-X-MEDIA:TYPE=AUDIO,URI="//different.invalid/a.m3u8"',
        '#EXT-X-KEY:METHOD=AES-128,URI="key"',
        '#EXT-X-MAP:URI="init.mp4"',
        '#EXT-X-PART:DURATION=1,URI="p.ts"',
    ],
)
def test_hls_rejects_foreign_and_unsupported_resources(entry: str) -> None:
    url = "http://video.invalid:80/playlist.m3u8"
    with pytest.raises(OSError):
        HlsCatalog(url).rewrite(url, f"#EXTM3U\n{entry}\n".encode())


@pytest.mark.parametrize("path", ["redirect.flv", "other.m3u8"])
def test_no_followup_request_after_redirect_or_cross_origin_hls(origin: Origin, path: str) -> None:
    origin.media["/other.m3u8"] = (
        "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:1,\n"
        f"http://127.0.0.1:{origin.port}/other.flv\n#EXT-X-ENDLIST\n"
    ).encode()
    reader = PyAvMediaSource(origin.url(path))
    with pytest.raises(MediaSourceError) as error:
        list(reader.open_session())
    assert len(origin.requests) == 1
    assert reader.health.last_error == (
        "HTTP_MEDIA_REDIRECT_REJECTED" if path.endswith(".flv") else "HTTP_MEDIA_ORIGIN_REJECTED"
    )
    assert "user" not in str(error.value) and "word" not in str(error.value)
    reader.close()


def test_bad_transport_metadata_is_not_resolved() -> None:
    for url in (
        "http://example.invalid/live.flv#sf-origin=video.invalid",
        "http://127.0.0.1/live.flv#sf-origin=video.invalid:9000",
        "http://127.0.0.1/live.flv#sf-origin=video.invalid%0AHost",
        "http://127.0.0.1/live.flv#bad",
    ):
        with pytest.raises((OSError, ValueError)):
            PinnedHttp(url, 1, 1)


def test_https_connects_to_pin_with_origin_sni_and_hostname_validation(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    executable = shutil.which("openssl")
    if not executable and (git := shutil.which("git")):
        candidate = Path(git).resolve().parents[1] / "usr/bin/openssl.exe"
        if candidate.is_file():
            executable = str(candidate)
    if not executable:
        pytest.skip("test certificate generation requires OpenSSL")
    key, cert = tmp_path / "key.pem", tmp_path / "cert.pem"
    subprocess.run(
        [
            executable,
            "req",
            "-x509",
            "-newkey",
            "rsa:2048",
            "-nodes",
            "-days",
            "1",
            "-subj",
            "/CN=video.invalid",
            "-addext",
            "subjectAltName=DNS:video.invalid",
            "-keyout",
            str(key),
            "-out",
            str(cert),
        ],
        check=True,
        capture_output=True,
        timeout=10,
    )
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(cert, key)
    names: list[str | None] = []
    context.set_servername_callback(lambda _sock, name, _context: names.append(name))
    client = ssl.create_default_context(cafile=str(cert))
    site = Origin(context)
    try:
        url = site.url("live.flv?sig=demo")
        with pytest.raises(MediaSourceError):
            list(PyAvMediaSource(url).open_session())
        monkeypatch.setattr(ssl, "create_default_context", lambda: client)
        assert len(list(PyAvMediaSource(url).open_session())) == 12
        with pytest.raises(MediaSourceError):
            list(PyAvMediaSource(site.url("live.flv?sig=demo", "wrong.invalid")).open_session())
        assert names == ["video.invalid", "video.invalid", "wrong.invalid"]
        assert len(site.requests) == 1
    finally:
        site.close()


def test_stream_and_probe_share_platform_url_limit() -> None:
    url = "http://127.0.0.1/live.flv?key=".ljust(8192, "a")
    values = dict(
        runId=uuid4(),
        agentInstanceId="edge",
        assignmentId="1",
        taskId="2",
        taskVersion=1,
        assignmentEpoch=1,
        sha256="a" * 64,
        spec={},
    )
    assert StartRunRequest.model_validate({**values, "streamUrl": url}).streamUrl
    assert ProbeSourceRequest(sourceUrl=url).sourceUrl
    with pytest.raises(ValidationError):
        StartRunRequest.model_validate({**values, "streamUrl": url + "b"})
    with pytest.raises(ValidationError):
        ProbeSourceRequest(sourceUrl=url + "b")
