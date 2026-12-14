import re
from collections.abc import Mapping
from dataclasses import fields, is_dataclass
from enum import Enum
from functools import cache
from types import UnionType
from typing import Any, Union, cast, get_args, get_origin, get_type_hints


def _camel(name: str) -> str:
    return re.sub(r"_([a-z0-9])", lambda m: m.group(1).upper(), name)


@cache
def _hints(cls: type) -> dict[str, Any]:
    return get_type_hints(cls)


def _convert(tp: Any, value: object) -> object:
    if value is None:
        return None
    args = [a for a in get_args(tp) if a is not type(None)]
    origin = get_origin(tp)
    if origin is Union or origin is UnionType:
        if len(args) != 1:
            raise TypeError(f"unsupported union {tp}: only `X | None` is handled")
        return _convert(args[0], value)
    if origin is list and isinstance(value, list):
        return [_convert(args[0], v) for v in cast(list[object], value)]
    if isinstance(tp, type) and is_dataclass(tp) and isinstance(value, Mapping):
        return from_wire(tp, cast(Mapping[str, object], value))
    if isinstance(tp, type) and issubclass(tp, Enum):
        return tp(value)
    return value


def from_wire[T](cls: type[T], data: Mapping[str, object]) -> T:
    """Builds the generated dataclass `cls` from a camelCase wire object, recursing into nested dataclasses and lists.

    Keys the dataclass does not declare are ignored; a missing required key raises `TypeError`.
    """
    hints = _hints(cls)
    kwargs = {
        f.name: _convert(hints[f.name], data[_camel(f.name)]) for f in fields(cast(Any, cls)) if _camel(f.name) in data
    }
    return cls(**kwargs)
