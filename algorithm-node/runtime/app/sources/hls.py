"""Bounded same-origin HLS catalog for the pinned HTTP reader."""

from __future__ import annotations

import hashlib
import re
from urllib.parse import urljoin, urlsplit

from app.sources import HttpMediaError

_ATTRIBUTE = re.compile(r'URI="([^"]*)"')
_ALLOWED = frozenset(
    {
        "VERSION",
        "TARGETDURATION",
        "MEDIA-SEQUENCE",
        "DISCONTINUITY-SEQUENCE",
        "ENDLIST",
        "PLAYLIST-TYPE",
        "INDEPENDENT-SEGMENTS",
        "PROGRAM-DATE-TIME",
        "BYTERANGE",
        "DISCONTINUITY",
        "STREAM-INF",
        "MEDIA",
        "I-FRAME-STREAM-INF",
        "START",
        "ALLOW-CACHE",
        "KEY",
    }
)
MAX_PLAYLIST = 1024 * 1024
_MAX_RESOURCES = 1024


class HlsCatalog:
    """PyAV sees opaque names only. Signed paths stay out of its diagnostics."""

    def __init__(self, root: str) -> None:
        self._origin = urlsplit(root)
        self._resources: dict[str, str] = {}
        self.root = self._register(root, True)

    def _register(self, url: str, playlist: bool) -> str:
        parsed = urlsplit(url)
        default_port = 443 if parsed.scheme == "https" else 80
        if (
            parsed.scheme != self._origin.scheme
            or parsed.hostname != self._origin.hostname
            or (parsed.port if parsed.port is not None else default_port) != self._origin.port
            or parsed.username is not None
            or parsed.fragment
            or not parsed.path.startswith("/")
            or len(url) > 8192
        ):
            raise HttpMediaError("HTTP_MEDIA_ORIGIN_REJECTED")
        key = hashlib.sha256(url.encode()).hexdigest()[:32]
        name = f"http://media.invalid/{key}" + (".m3u8" if playlist else ".ts")
        if name not in self._resources and len(self._resources) >= _MAX_RESOURCES:
            # Keep variant names stable across live refreshes. Drop rolling segments only.
            oldest = next((k for k in self._resources if k.endswith(".ts")), None)
            if oldest is None:
                raise HttpMediaError("HLS_PLAYLIST_INVALID")
            del self._resources[oldest]
        self._resources[name] = url
        return name

    def url(self, name: str) -> str:
        if name not in self._resources:
            raise HttpMediaError("HTTP_MEDIA_ORIGIN_REJECTED")
        return self._resources[name]

    def rewrite(self, url: str, data: bytes) -> bytes:
        if len(data) > MAX_PLAYLIST:
            raise HttpMediaError("HLS_PLAYLIST_INVALID")
        lines = data.decode("utf-8-sig").splitlines()
        if not lines or lines[0] != "#EXTM3U":
            raise HttpMediaError("HLS_PLAYLIST_INVALID")

        def attribute(match: re.Match[str]) -> str:
            return f'URI="{self._register(urljoin(url, match[1]), True)}"'

        variant = False
        output: list[str] = []
        for raw in lines:
            line = raw.strip()
            if line.startswith("#EXT-X-"):
                tag = line[7:].partition(":")[0]
                if tag == "KEY" and line != "#EXT-X-KEY:METHOD=NONE":
                    raise HttpMediaError("HLS_ENCRYPTION_UNSUPPORTED")
                if tag in {"MAP", "PART", "PART-INF"}:
                    raise HttpMediaError("HLS_FMP4_UNSUPPORTED")
                if tag not in _ALLOWED:
                    raise HttpMediaError("HLS_PLAYLIST_INVALID")
                if "URI=" in line:
                    if tag not in {"MEDIA", "I-FRAME-STREAM-INF"} or not _ATTRIBUTE.search(line):
                        raise HttpMediaError("HLS_PLAYLIST_INVALID")
                    line = _ATTRIBUTE.sub(attribute, line)
                if tag == "STREAM-INF":
                    variant = True
            elif line and not line.startswith("#"):
                child = urljoin(url, line)
                line = self._register(
                    child, variant or urlsplit(child).path.lower().endswith(".m3u8")
                )
                variant = False
            output.append(line)
        return ("\n".join(output) + "\n").encode()
