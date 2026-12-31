import math

import pytest
from fake_admin import FakeAdmin, payloads

from mokksy import Mokksy
from mokksy._duration import to_ms


@pytest.mark.parametrize(("seconds", "expected"), [(0, 0), (2, 2000), (0.5, 500), (1.001, 1001)])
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
def test_invalid_delay_makes_no_request(mokksy_server: Mokksy, bad: float) -> None:
    # [PY-43]
    scope = mokksy_server.scope()
    with pytest.raises(ValueError):
        scope.get("/d").reply_text("x", delay=bad)
    assert scope.stubs() == []  # no stub was registered


@pytest.mark.parametrize("value", [0.0015, 1.0000001])
def test_rejects_sub_millisecond_durations(value: float) -> None:
    # [PY-43, CLIENT-109]
    with pytest.raises(ValueError, match="whole number of milliseconds"):
        to_ms(value)


def test_retry_after_rounds_up_a_sub_millisecond_value(fake_registry: FakeAdmin) -> None:
    # [CLIENT-109, CLIENT-101]
    mokksy = Mokksy("http://mokksy.invalid")
    mokksy.register = fake_registry.register  # type: ignore[method-assign]
    mokksy.get("/x").reply_error(503, message="m", retry_after=0.0015)
    assert payloads(fake_registry)[0]["reply"]["headers"] == {"retry-after": "1"}
