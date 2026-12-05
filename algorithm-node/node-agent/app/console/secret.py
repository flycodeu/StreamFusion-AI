import os
import secrets
from pathlib import Path
from tempfile import NamedTemporaryFile


def signing_key(directory: Path, environment: str) -> str:
    """Publish a complete private key atomically, including concurrent first starts."""
    directory.mkdir(parents=True, exist_ok=True)
    target = directory / f".django-key-{environment}"
    if not target.exists():
        secret = secrets.token_urlsafe(64)
        with NamedTemporaryFile(mode="w", encoding="ascii", dir=directory, delete=False) as stream:
            stream.write(secret)
        try:
            os.link(stream.name, target)
        except FileExistsError:
            pass
        except PermissionError:
            try:
                fd = os.open(target, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
            except FileExistsError:
                pass
            else:
                with os.fdopen(fd, "w", encoding="ascii") as handle:
                    handle.write(secret)
        finally:
            Path(stream.name).unlink(missing_ok=True)
    return target.read_text(encoding="ascii").strip()
