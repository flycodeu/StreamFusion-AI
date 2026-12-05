from datetime import UTC, datetime

type Value = str | int | float | None
type Values = dict[str, Value]


def now() -> str:
    return datetime.now(UTC).isoformat(timespec="seconds")


def mib(amount: int | float) -> float:
    return round(amount / 1048576, 1)
