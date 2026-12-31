import json
import math
from typing import Self, final

from mokksy._json import JsonValue
from mokksy._reply import require_number


class _Key:
    """Keeps `Match` from being constructed outside its factories."""


@final
class Match:
    """A condition on a body value other than equality, for `body(pointer, match)`.

    ```python
    mokksy.post("/orders").body("/note", Match.contains("urgent")).body("/total", Match.near(9.99))
    ```
    """

    def __init__(self, key: _Key, condition: dict[str, JsonValue]) -> None:
        self._condition = condition

    @classmethod
    def contains(cls, text: str) -> Self:
        """The value, or any value inside it, contains `text`."""
        return cls(_Key(), {"contains": text})

    @classmethod
    def matches(cls, regex: str) -> Self:
        """The whole string value matches the regular expression."""
        return cls(_Key(), {"matches": regex})

    @classmethod
    def near(cls, x: float, epsilon: float = 1e-6) -> Self:
        """The number is within `epsilon` of `x`, tolerating float rounding such as `0.7` sent as an f32."""
        require_number(x, "near")
        require_number(epsilon, "epsilon")
        if not math.isfinite(x) or not math.isfinite(epsilon) or epsilon < 0:
            raise ValueError(f"near needs a finite number and an epsilon >= 0, got {x!r} and {epsilon!r}")
        return cls(_Key(), {"near": x, **({"epsilon": epsilon} if epsilon != 1e-6 else {})})


def matcher(pointer: str, expected: JsonValue | Match) -> dict[str, JsonValue]:
    """The wire matcher of `body(pointer, expected)`: a plain value means equals, and is copied as it will be sent."""
    if isinstance(expected, Match):
        return {"path": pointer, **expected._condition}  # pyright: ignore[reportPrivateUsage]
    if expected is None:
        raise ValueError(f"JSON null cannot be matched: body({pointer!r}, None)")
    return {"path": pointer, "equals": json.loads(json.dumps(expected, allow_nan=False))}
