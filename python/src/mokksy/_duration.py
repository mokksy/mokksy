import math
from decimal import Decimal


def to_ms(seconds: float) -> int:
    """Whole milliseconds of a duration in seconds, truncating sub-millisecond fractions."""
    if isinstance(seconds, bool) or not isinstance(seconds, int | float):  # pyright: ignore[reportUnnecessaryIsInstance]
        raise TypeError(f"duration must be a number of seconds, got {seconds!r}")
    if not math.isfinite(seconds) or seconds < 0:
        raise ValueError(f"duration must be finite and non-negative, got {seconds!r}")
    return int(Decimal(str(seconds)) * 1000)
