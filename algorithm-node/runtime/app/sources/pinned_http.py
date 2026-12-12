"""Read HTTP media at the platform-selected IP. Never resolve the virtual host."""

from __future__ import annotations

import base64
import io
import ipaddress
import re
import ssl
from contextlib import ExitStack
from http.client import HTTPConnection, HTTPResponse
from time import monotonic
from urllib.parse import unquote, unquote_to_bytes, urlsplit

from app.sources import HttpMediaError
from app.sources.hls import MAX_PLAYLIST, HlsCatalog

_ORIGIN = re.compile(r"sf-origin=([A-Za-z0-9][A-Za-z0-9.-]{0,252})")
_MAX_SEGMENT = 64 * 1024 * 1024


def is_pinned_http(url: str) -> bool:
    uri = urlsplit(url)
    if uri.scheme not in {"http", "https"}:
        return False
    if uri.fragment:
        return True
    # Literal origins can arrive without a fragment, especially IPv6.
    try:
        ipaddress.ip_address(uri.hostname or "")
    except ValueError:
        return False
    return unquote(uri.path).lower().endswith((".flv", ".m3u8"))


class PinnedHttp:
    """A single PyAV session with fixed peer, credentials and TLS identity."""

    def __init__(self, url: str, open_timeout: float, read_timeout: float) -> None:
        uri = urlsplit(url)
        self.ip = str(ipaddress.ip_address(uri.hostname or ""))
        match = _ORIGIN.fullmatch(uri.fragment)
        if (
            uri.scheme not in {"http", "https"}
            or (uri.fragment and not match)
            or "%" in self.ip
            or uri.port == 0
            or not uri.path.startswith("/")
        ):
            raise HttpMediaError("DESTINATION_REJECTED")
        self.host = match[1] if match else self.ip
        self.tls = ssl.create_default_context() if uri.scheme == "https" else None
        self.port = uri.port or (443 if self.tls else 80)
        self.timeout = open_timeout
        self.read_timeout = read_timeout
        authority = f"[{self.host}]:{self.port}" if ":" in self.host else f"{self.host}:{self.port}"
        self._headers = {"Host": authority, "Connection": "close", "Accept-Encoding": "identity"}
        if uri.username is not None:
            auth = unquote_to_bytes(uri.netloc.rpartition("@")[0])
            self._headers["Authorization"] = "Basic " + base64.b64encode(auth).decode("ascii")
        self._url = uri._replace(netloc=authority, fragment="").geturl()
        self._hls = HlsCatalog(self._url) if unquote(uri.path).lower().endswith(".m3u8") else None
        self.format = "hls" if self._hls else "flv"
        self.name = self._hls.root if self._hls else "source.flv"
        self._readers: set[_Reader] = set()
        self._root: _Reader | None = None
        self._attempted = False

    def read(self, size: int) -> bytes:
        if self._root is None:
            # A failed PyAV probe can call read again. Only the worker owns retries.
            if self._attempted:
                return b""
            self._attempted = True
            self._root = self._open(self.name, self._url, {})
        return self._root.read(size)

    def child(self, name: str, flags: int, options: dict[str, str]) -> _Reader:
        if self._hls is None or flags != 1 or len(self._readers) >= 8:
            raise HttpMediaError("HTTP_MEDIA_REQUEST_REJECTED")
        return self._open(name, self._hls.url(name), options)

    def _open(self, name: str, url: str, options: dict[str, str]) -> _Reader:
        request = urlsplit(url)
        path = request.path + ("?" + request.query if request.query else "")
        headers = self._headers.copy()
        if "offset" in options or "end_offset" in options:
            start, end = int(options.get("offset", 0)), int(options.get("end_offset", 0))
            if not 0 <= start < end <= 10**12 or end - start > _MAX_SEGMENT:
                raise HttpMediaError("HTTP_MEDIA_RANGE_REJECTED")
            headers["Range"] = f"bytes={start}-{end - 1}"
        connection = HTTPConnection(self.ip, self.port, timeout=self.timeout)
        with ExitStack() as stack:
            stack.callback(connection.close)
            connection.connect()
            if connection.sock is None:
                raise HttpMediaError("HTTP_MEDIA_UNAVAILABLE")
            if self.tls is not None:
                connection.sock = self.tls.wrap_socket(connection.sock, server_hostname=self.host)
            connection.sock.settimeout(self.read_timeout)
            connection.request("GET", path, headers=headers)
            response = stack.enter_context(connection.getresponse())
            _check_response(response, headers.get("Range"))
            if self._hls and name.endswith(".m3u8"):
                data = self._hls.rewrite(url, _playlist(response, self.timeout))
                body: HTTPResponse | io.BytesIO = io.BytesIO(data)
            else:
                body = response
            reader = _Reader(name, body, stack.pop_all(), self._readers)
            self._readers.add(reader)
            return reader

    def close(self) -> None:
        for reader in list(self._readers):
            reader.close()


def _playlist(response: HTTPResponse, timeout: float) -> bytes:
    deadline = monotonic() + timeout
    data = bytearray()
    while len(data) <= MAX_PLAYLIST:
        chunk = response.read1(min(32768, MAX_PLAYLIST + 1 - len(data)))
        if monotonic() > deadline:
            raise HttpMediaError("HTTP_MEDIA_TIMEOUT")
        if not chunk:
            return bytes(data)
        data.extend(chunk)
    raise HttpMediaError("HLS_PLAYLIST_INVALID")


def _check_response(response: HTTPResponse, requested: str | None) -> None:
    if 300 <= response.status < 400:
        raise HttpMediaError("HTTP_MEDIA_REDIRECT_REJECTED")
    if requested:
        expected = requested.replace("=", " ") + "/"
        if response.status != 206 or not response.getheader("Content-Range", "").startswith(
            expected
        ):
            raise HttpMediaError("HTTP_MEDIA_RANGE_REJECTED")
    elif response.status != 200:
        raise HttpMediaError("HTTP_MEDIA_UPSTREAM_REJECTED")
    encoding = response.getheader("Content-Encoding", "identity")
    transfer = response.getheader("Transfer-Encoding")
    if (
        encoding.lower() != "identity"
        or (transfer and (transfer.lower() != "chunked" or "Content-Length" in response.headers))
        or len(response.headers.get_all("Content-Length", [])) > 1
    ):
        raise HttpMediaError("HTTP_MEDIA_UPSTREAM_REJECTED")


class _Reader:
    """Non-seekable input. read1 yields live FLV packets without waiting for a full buffer."""

    def __init__(
        self,
        name: str,
        response: HTTPResponse | io.BytesIO,
        stack: ExitStack,
        readers: set[_Reader],
    ) -> None:
        self.name = name
        self._response = response
        self._stack = stack
        self._readers = readers
        self._size = 0
        self._deadline = monotonic() + 20 if name.endswith(".ts") else None

    def read(self, size: int) -> bytes:
        chunk = self._response.read1(size)
        self._size += len(chunk)
        if self._deadline is not None:
            if monotonic() > self._deadline:
                raise HttpMediaError("HTTP_MEDIA_TIMEOUT")
            if self._size > _MAX_SEGMENT:
                raise HttpMediaError("HTTP_MEDIA_RESOURCE_TOO_LARGE")
        return chunk

    def close(self) -> None:
        self._readers.discard(self)
        self._stack.close()
