"""Zero-dependency S3 / SeaweedFS HTTP client with optional AWS SigV4 signing."""

from __future__ import annotations

import hashlib
import hmac
import http.client
from contextlib import closing
from datetime import UTC, datetime
from urllib.parse import quote

MAX_READ_BYTES = 32 * 1024 * 1024


class StorageError(RuntimeError):
    def __init__(self, message: str, *, status: int | None = None) -> None:
        self.status = status
        super().__init__(message)


def _hmac_sha256(key: bytes, msg: str) -> bytes:
    return hmac.new(key, msg.encode("utf-8"), hashlib.sha256).digest()


def _sigv4_headers(
    *,
    method: str,
    host_header: str,
    canonical_uri: str,
    payload_sha256: str,
    access_key: str,
    secret_key: str,
    region: str,
    content_type: str | None = None,
) -> dict[str, str]:
    now = datetime.now(UTC)
    amz_date = now.strftime("%Y%m%dT%H%M%SZ")
    date_stamp = now.strftime("%Y%m%d")

    signed_map: dict[str, str] = {
        "host": host_header,
        "x-amz-content-sha256": payload_sha256,
        "x-amz-date": amz_date,
    }
    if content_type:
        signed_map["content-type"] = content_type

    sorted_keys = sorted(signed_map)
    canonical_headers = "".join(f"{k}:{signed_map[k]}\n" for k in sorted_keys)
    signed_headers = ";".join(sorted_keys)
    canonical_request = "\n".join(
        [
            method,
            canonical_uri,
            "",
            canonical_headers,
            signed_headers,
            payload_sha256,
        ]
    )
    credential_scope = f"{date_stamp}/{region}/s3/aws4_request"
    string_to_sign = "\n".join(
        [
            "AWS4-HMAC-SHA256",
            amz_date,
            credential_scope,
            hashlib.sha256(canonical_request.encode("utf-8")).hexdigest(),
        ]
    )
    k_date = _hmac_sha256(("AWS4" + secret_key).encode("utf-8"), date_stamp)
    k_region = _hmac_sha256(k_date, region)
    k_service = _hmac_sha256(k_region, "s3")
    k_signing = _hmac_sha256(k_service, "aws4_request")
    signature = hmac.new(k_signing, string_to_sign.encode("utf-8"), hashlib.sha256).hexdigest()

    headers: dict[str, str] = {
        "Host": host_header,
        "x-amz-date": amz_date,
        "x-amz-content-sha256": payload_sha256,
        "Authorization": (
            f"AWS4-HMAC-SHA256 Credential={access_key}/{credential_scope}, "
            f"SignedHeaders={signed_headers}, Signature={signature}"
        ),
    }
    if content_type:
        headers["Content-Type"] = content_type
    return headers


class SeaweedFsClient:
    """Bounded path-style S3 client targeting local/node SeaweedFS S3 gateway."""

    def __init__(
        self,
        *,
        host: str,
        port: int,
        bucket: str,
        access_key: str | None = None,
        secret_key: str | None = None,
        region: str = "us-east-1",
        timeout: float = 8.0,
    ) -> None:
        self.host = host
        self.port = port
        self.bucket = bucket
        self._access_key = access_key
        self._secret_key = secret_key
        self.region = region
        self.timeout = timeout
        self._bucket_checked = False

    def _host_header(self) -> str:
        formatted = f"[{self.host}]" if ":" in self.host else self.host
        return f"{formatted}:{self.port}"

    def _object_path(self, key: str | None = None) -> str:
        bucket_enc = quote(self.bucket.strip("/"), safe="")
        if key is None:
            return f"/{bucket_enc}"
        key_enc = quote(key.lstrip("/"), safe="/")
        return f"/{bucket_enc}/{key_enc}"

    def _request(
        self,
        method: str,
        uri: str,
        body: bytes = b"",
        *,
        content_type: str | None = None,
    ) -> tuple[int, bytes]:
        payload_hash = hashlib.sha256(body).hexdigest()
        if self._access_key and self._secret_key:
            headers = _sigv4_headers(
                method=method,
                host_header=self._host_header(),
                canonical_uri=uri,
                payload_sha256=payload_hash,
                access_key=self._access_key,
                secret_key=self._secret_key,
                region=self.region,
                content_type=content_type,
            )
        else:
            headers = {"Host": self._host_header(), "x-amz-content-sha256": payload_hash}
            if content_type:
                headers["Content-Type"] = content_type

        if method in {"PUT", "POST"}:
            headers["Content-Length"] = str(len(body))

        try:
            with closing(
                http.client.HTTPConnection(self.host, self.port, timeout=self.timeout)
            ) as conn:
                conn.request(method, uri, body if method in {"PUT", "POST"} else None, headers)
                with conn.getresponse() as response:
                    data = response.read(MAX_READ_BYTES + 1)
                    if len(data) > MAX_READ_BYTES:
                        raise StorageError("S3 response exceeded read limit")
                    return response.status, data
        except (OSError, http.client.HTTPException) as exc:
            raise StorageError(f"S3 transport error: {type(exc).__name__}") from exc

    def check_bucket_access(self) -> int:
        """Issue HEAD against configured bucket and return HTTP status."""
        status, _ = self._request("HEAD", self._object_path(None))
        return status

    def ensure_bucket(self) -> None:
        if self._bucket_checked:
            return
        uri = self._object_path(None)
        status, _ = self._request("HEAD", uri)
        if status == 200:
            self._bucket_checked = True
            return
        if status not in (404, 400):
            raise StorageError(f"S3 bucket check failed status={status}", status=status)
        put_status, _ = self._request("PUT", uri)
        if put_status not in (200, 201, 204, 409):
            raise StorageError(f"S3 create bucket failed status={put_status}", status=put_status)
        self._bucket_checked = True

    def put_object(self, key: str, data: bytes, content_type: str = "image/jpeg") -> None:
        self.ensure_bucket()
        status, _ = self._request("PUT", self._object_path(key), data, content_type=content_type)
        if status not in (200, 201, 204):
            raise StorageError(f"S3 PUT failed key={key} status={status}", status=status)

    def get_object(self, key: str) -> bytes:
        status, data = self._request("GET", self._object_path(key))
        if status != 200:
            raise StorageError(f"S3 GET failed key={key} status={status}", status=status)
        return data

    def delete_object(self, key: str) -> None:
        status, _ = self._request("DELETE", self._object_path(key))
        if status not in (200, 204, 404):
            raise StorageError(f"S3 DELETE failed key={key} status={status}", status=status)
