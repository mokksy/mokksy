from collections.abc import Iterator

import httpx
import pytest
from mokksy import MokksyClient


# [CLIENT-41]
# snips-start: verification_unmatched_stubs
def test_unmatched_stubs(mokksy: MokksyClient) -> None:
    mokksy.stub("GET", "/used").reply_text("ok")
    httpx.get(f"{mokksy.base_url}/used")

    # Fails if any stub has never been matched
    mokksy.verify_no_unmatched_stubs()
# snips-end: verification_unmatched_stubs


# [CLIENT-40]
# snips-start: verification_unexpected_requests
def test_unexpected_requests(mokksy: MokksyClient) -> None:
    # Fails if any request arrived with no matching stub
    mokksy.verify_no_unexpected_requests()
# snips-end: verification_unexpected_requests


# [CLIENT-31]
# snips-start: verification_inspect
def test_inspect(mokksy: MokksyClient) -> None:
    stub = mokksy.stub("GET", "/accounts/42").reply_text("found")

    httpx.get(f"{mokksy.base_url}/accounts/42")
    httpx.get(f"{mokksy.base_url}/unknown")

    assert stub.match_count() == 1
    assert len(stub.requests()) == 1
    assert len(mokksy.unmatched_requests()) == 1
# snips-end: verification_inspect


# [SRV-94]
# snips-start: verification_reset
def test_reset(mokksy: MokksyClient) -> None:
    # Clears the stubs and the journal of this client's scope
    mokksy.reset()
# snips-end: verification_reset


# snips-start: verification_lifecycle
@pytest.fixture
def verified_mokksy(mokksy: MokksyClient) -> Iterator[MokksyClient]:
    yield mokksy
    mokksy.verify_no_unexpected_requests()
    mokksy.verify_no_unmatched_stubs()
# snips-end: verification_lifecycle


# [CLIENT-40, CLIENT-41]
def test_verified_fixture(verified_mokksy: MokksyClient) -> None:
    verified_mokksy.stub("GET", "/ping").reply_text("pong")
    httpx.get(f"{verified_mokksy.base_url}/ping")
