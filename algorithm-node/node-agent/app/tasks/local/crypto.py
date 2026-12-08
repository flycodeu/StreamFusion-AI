"""Zero-dependency AEAD encryption and credential masking for local video sources."""

from __future__ import annotations

import base64
import hashlib
import hmac
import os
import secrets
from pathlib import Path
from typing import Literal
from urllib.parse import urlsplit

from app.config.settings import Settings
from app.diagnostics.logging import redact

_KEY_BYTES = 32
_NONCE_BYTES = 16
_MAC_BYTES = 32
_VERSION_PREFIX = "v1:"
_STREAM_SCHEMES = frozenset({"rtsp", "rtsps", "rtmp", "http", "https"})


def _load_or_create_key(directory: Path, environment: str) -> bytes:
    directory.mkdir(parents=True, exist_ok=True)
    target = directory / f".source-key-{environment}"
    if not target.exists():
        raw_key = secrets.token_bytes(_KEY_BYTES)
        encoded = base64.urlsafe_b64encode(raw_key).decode("ascii")
        tmp = target.with_name(f".source-key-{environment}.{os.getpid()}.tmp")
        tmp.write_text(encoded, encoding="ascii")
        try:
            try:
                os.chmod(tmp, 0o600)
            except OSError:
                pass
            os.link(tmp, target)
        except FileExistsError:
            pass
        except PermissionError:
            try:
                fd = os.open(target, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
            except FileExistsError:
                pass
            else:
                with os.fdopen(fd, "w", encoding="ascii") as handle:
                    handle.write(encoded)
        finally:
            tmp.unlink(missing_ok=True)
    data = base64.urlsafe_b64decode(target.read_text(encoding="ascii").strip())
    if len(data) != _KEY_BYTES:
        raise ValueError("Invalid local source encryption key length")
    return data


def _derive_keys(master: bytes) -> tuple[bytes, bytes]:
    enc_key = hmac.new(master, b"enc", hashlib.sha256).digest()
    mac_key = hmac.new(master, b"mac", hashlib.sha256).digest()
    return enc_key, mac_key


def _keystream(enc_key: bytes, nonce: bytes, length: int) -> bytes:
    out = bytearray()
    counter = 0
    while len(out) < length:
        block = hashlib.sha256(enc_key + nonce + counter.to_bytes(4, "big")).digest()
        out.extend(block)
        counter += 1
    return bytes(out[:length])


def encrypt_source(settings: Settings, raw_url: str) -> str:
    cleaned = raw_url.strip()
    if not cleaned:
        raise ValueError("视频源地址不能为空")
    master = _load_or_create_key(settings.work_dir, settings.environment)
    enc_key, mac_key = _derive_keys(master)
    nonce = secrets.token_bytes(_NONCE_BYTES)
    plain = cleaned.encode("utf-8")
    stream = _keystream(enc_key, nonce, len(plain))
    cipher = bytes(a ^ b for a, b in zip(plain, stream, strict=True))
    tag = hmac.new(mac_key, b"v1" + nonce + cipher, hashlib.sha256).digest()
    token = base64.urlsafe_b64encode(nonce + cipher + tag).decode("ascii")
    return f"{_VERSION_PREFIX}{token}"


def decrypt_source(settings: Settings, token: str) -> str:
    if not token.startswith(_VERSION_PREFIX):
        raise ValueError("不支持的视频源密文格式")
    raw = base64.urlsafe_b64decode(token[len(_VERSION_PREFIX) :])
    if len(raw) < _NONCE_BYTES + _MAC_BYTES + 1:
        raise ValueError("视频源密文已损坏")
    nonce = raw[:_NONCE_BYTES]
    tag = raw[-_MAC_BYTES:]
    cipher = raw[_NONCE_BYTES:-_MAC_BYTES]
    master = _load_or_create_key(settings.work_dir, settings.environment)
    enc_key, mac_key = _derive_keys(master)
    expected = hmac.new(mac_key, b"v1" + nonce + cipher, hashlib.sha256).digest()
    if not hmac.compare_digest(tag, expected):
        raise ValueError("视频源密文校验失败")
    stream = _keystream(enc_key, nonce, len(cipher))
    plain = bytes(a ^ b for a, b in zip(cipher, stream, strict=True))
    return plain.decode("utf-8")


def mask_source(raw_url: str) -> str:
    return redact(raw_url.strip())[:512]


def classify_source(raw_url: str) -> Literal["RTSP", "FILE"]:
    scheme = urlsplit(raw_url.strip()).scheme.lower()
    if scheme in _STREAM_SCHEMES:
        return "RTSP"
    return "FILE"
