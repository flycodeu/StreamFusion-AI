import http.client
from collections.abc import Iterator
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread

import pytest
from pydantic import SecretStr, ValidationError

from app.config.settings import Settings
from app.platform.transport.client import PlatformClient, RejectedRequest


@contextmanager
def platform_fixture() -> Iterator[tuple[int, list[int]]]:
    ports: list[int] = []

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def do_GET(self) -> None:
            ports.append(self.client_address[1])
            self.send_response(409 if self.path.endswith("/stale") else 200)
            self.send_header("Content-Length", "5" if self.path.endswith("/short") else "2")
            self.end_headers()
            self.wfile.write(b"{}")
            self.close_connection = self.path.endswith("/short")

        def log_message(self, format: str, *args: object) -> None:
            pass

    with ThreadingHTTPServer(("127.0.0.1", 0), Handler) as server:
        thread = Thread(target=server.serve_forever)
        thread.start()
        try:
            yield server.server_port, ports
        finally:
            server.shutdown()
            thread.join(timeout=2)


def test_sync_transport_reuses_connection_and_discards_broken_responses(monkeypatch) -> None:
    # Test HTTP framing and connection lifetime without changing the production TLS configuration.
    monkeypatch.setattr(http.client, "HTTPSConnection", http.client.HTTPConnection)
    with platform_fixture() as (port, requests):
        client = PlatformClient(
            Settings(
                _env_file=None,
                platform_url=f"https://127.0.0.1:{port}",
                node_id="fixture",
                platform_token=SecretStr("x" * 32),
            )
        )
        try:
            assert client.request("/one") == client.request("/two") == b"{}"
            assert len(set(requests)) == 1
            with pytest.raises(RejectedRequest):
                client.request("/stale")
            with pytest.raises(http.client.IncompleteRead):
                client.request("/short")
            assert client.request("/recovered") == b"{}"
            assert len(requests) == 5 and len(set(requests)) == 3
        finally:
            client.close()
        with pytest.raises(OSError, match="stopped"):
            client.request("/late")


def test_http_platform_url_connects_directly_without_tls() -> None:
    with platform_fixture() as (port, requests):
        client = PlatformClient(
            Settings(
                _env_file=None,
                platform_url=f"http://127.0.0.1:{port}",
                node_id="fixture",
                platform_token=SecretStr("x" * 32),
                scenarios={"helmet_missing": "standard-1"},
            )
        )
        try:
            assert client.request("/plain") == b"{}"
            assert client.watch(1, 5) == b"{}"
            assert len(requests) == 2
            # Watch uses a separate TCP connection from control requests.
            assert len(set(requests)) == 2
        finally:
            client.close()


@pytest.mark.parametrize("port", ["0", "65536", "invalid"])
def test_invalid_platform_port_fails_before_sync_startup(port: str) -> None:
    with pytest.raises(ValidationError):
        Settings(
            _env_file=None,
            platform_url=f"https://localhost:{port}",
            node_id="fixture",
            platform_token=SecretStr("x" * 32),
        )
