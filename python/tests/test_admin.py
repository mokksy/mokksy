import dataclasses
import os
import subprocess
import sys
import uuid
from pathlib import Path

import httpx
import pytest

from mokksy import FieldInfo, MokksyClient, StubInfo, _admin_models
from mokksy._admin_models import RequestEvent
from mokksy._admin_wire import _camel, from_wire


def test_stubs_lists_registered_stub_with_match_count(mokksy: MokksyClient) -> None:
    # [SRV-91]
    path = f"/stubs-{uuid.uuid4()}"
    stub = mokksy.stub("GET", path).reply_text("x")
    assert mokksy.stubs() == [StubInfo(id=stub.id, path=path, method="GET", match_count=0)]
    httpx.get(f"{mokksy.base_url}{path}")
    assert [s.match_count for s in mokksy.stubs()] == [1]


def test_get_stub_returns_stub_or_none_when_gone(mokksy: MokksyClient) -> None:
    # [SRV-142]
    stub = mokksy.stub("GET", f"/get-{uuid.uuid4()}").reply_text("x")
    found = mokksy.get_stub(stub.id)
    assert found is not None
    assert found.id == stub.id
    stub.remove()
    assert mokksy.get_stub(stub.id) is None


def test_kinds_lists_fields_with_common_ones(mokksy: MokksyClient) -> None:
    # [SRV-132]
    kinds = {k.kind: k for k in mokksy.kinds()}
    assert {"raw", "sse"} <= kinds.keys()
    assert "delayMs" in {f.name for f in kinds["raw"].fields}
    finish = FieldInfo(name="finishReason", type="string", default="STOP")
    assert finish in kinds["gemini.generate"].fields
    assert next(f for f in kinds["anthropic.messages"].fields if f.name == "finishReason").default is None


def test_from_wire_maps_camel_case_recursively() -> None:
    # [CLIENT-35]
    entry = from_wire(
        RequestEvent,
        {
            "seq": 1,
            "exchange": 1,
            "type": "request",
            "method": "GET",
            "path": "/p",
            "headers": {"a": "b"},
            "timestampMs": 7,
            "body": {"k": 1},
            "matchedStub": "m",
            "closestStub": {"id": "c", "failed": ["x"], "unknown": 1},
        },
    )
    assert entry.timestamp_ms == 7
    assert entry.matched_stub == "m"
    assert entry.closest_stub is not None
    assert entry.closest_stub.failed == ["x"]
    assert entry.closest_stub.name is None


def _require(module: str) -> None:
    if os.environ.get("CI"):
        __import__(module)  # fail, not skip, on CI
    else:
        pytest.importorskip(module)


def test_committed_models_match_the_spec() -> None:
    # [PY-2]
    _require("datamodel_code_generator")
    script = Path(__file__).parent.parent / "scripts" / "generate_models.py"
    result = subprocess.run([sys.executable, str(script), "--check"], check=False, capture_output=True, text=True)
    assert result.returncode == 0, result.stderr


def test_every_field_camel_cases_to_a_spec_property() -> None:
    # [PY-2]
    _require("yaml")
    import yaml

    spec = Path(__file__).parent.parent.parent / "rust/crates/mokksy-client/openapi.yaml"
    schemas = yaml.safe_load(spec.read_text())["components"]["schemas"]
    for name, cls in vars(_admin_models).items():
        if isinstance(cls, type) and dataclasses.is_dataclass(cls):
            parts = schemas[name].get("allOf", [schemas[name]])
            resolved = [schemas[p["$ref"].rsplit("/", 1)[1]] if "$ref" in p else p for p in parts]
            props = {key for part in resolved for key in part["properties"]}
            for f in dataclasses.fields(cls):
                assert _camel(f.name) in props, f"{name}.{f.name}"
