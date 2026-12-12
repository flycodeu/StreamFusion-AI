"""Media source errors safe to propagate to worker status and probes."""


class HttpMediaError(OSError):
    """Only fixed transport reason codes are allowed here. No request URLs."""
