import math
from decimal import Decimal


def require_duration(seconds: float) -> None:
    """A finite, non-negative number of seconds."""
    if isinstance(seconds, bool) or not isinstance(seconds, int | float):  # pyright: ignore[reportUnnecessaryIsInstance]
        raise TypeError(f"duration must be a number of seconds, got {seconds!r}")
    if not math.isfinite(seconds) or seconds < 0:
        raise ValueError(f"duration must be finite and non-negative, got {seconds!r}")


def to_ms(seconds: float) -> int:
    """The milliseconds of a duration the server can take: a whole number of them."""
    require_duration(seconds)
    millis = Decimal(str(seconds)) * 1000
    if millis != int(millis):
        raise ValueError(f"duration must be a whole number of milliseconds, got {seconds!r} s")
    return int(millis)
