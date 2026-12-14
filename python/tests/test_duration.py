import math

import pytest

from mokksy import MokksyClient
from mokksy._duration import to_ms


@pytest.mark.parametrize(("seconds", "expected"), [(0, 0), (2, 2000), (0.5, 500), (0.0015, 1), (1.001, 1001)])
def test_accepts_int_and_float(seconds: float, expected: int) -> None:
    # [PY-43]
    assert to_ms(seconds) == expected


@pytest.mark.parametrize("value", [True, "1", None])
def test_rejects_non_numbers(value: object) -> None:
    # [PY-43]
    with pytest.raises(TypeError):
        to_ms(value)  # pyright: ignore[reportArgumentType]


@pytest.mark.parametrize("value", [-1, -0.001, math.nan, math.inf, -math.inf])
def test_rejects_negative_and_non_finite(value: float) -> None:
    # [PY-43]
    with pytest.raises(ValueError):
        to_ms(value)


@pytest.mark.parametrize("bad", [-1, math.nan])
def test_invalid_delay_makes_no_request(mokksy: MokksyClient, bad: float) -> None:
    # [PY-43]
    with pytest.raises(ValueError):
        mokksy.stub("GET", "/d").delay(bad)
    assert mokksy.requests() == []
    mokksy.verify_no_unmatched_stubs()  # no stub was registered
