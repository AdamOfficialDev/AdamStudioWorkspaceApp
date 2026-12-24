import json
import math
from typing import Any, Dict, List, Optional, Set, Tuple

from .contracts import HarnessTool, ToolCall


def validate_args(tool: HarnessTool, args: Dict[str, Any]) -> Tuple[bool, Optional[str]]:
    required = tool.input_schema.get("required", [])
    for key in required:
        if key not in args or args[key] is None:
            return False, f"Missing required argument '{key}' for tool '{tool.name}'."
    properties = tool.input_schema.get("properties", {})
    for key, spec in properties.items():
        if key not in args or args[key] is None:
            continue
        expected = spec.get("type")
        val = args[key]
        valid = (
            (expected == "string" and isinstance(val, str))
            or (
                expected == "number"
                and isinstance(val, (int, float))
                and not isinstance(val, bool)
                and math.isfinite(val)
            )
            or (expected == "integer" and isinstance(val, int) and not isinstance(val, bool))
            or (expected == "boolean" and isinstance(val, bool))
            or (expected == "array" and isinstance(val, list))
            or (expected == "object" and isinstance(val, dict))
        )
        if expected and not valid:
            return False, f"Invalid type for '{key}' in tool '{tool.name}': expected {expected}."
        allowed_values = spec.get("enum")
        if allowed_values is not None and val not in allowed_values:
            return False, f"Invalid value for '{key}' in tool '{tool.name}': expected one of {allowed_values}."
    return True, None


def canonical_json(value: Any, _seen: Optional[Set[int]] = None) -> str:
    """Deterministic, circular-reference-safe serializer for doom-loop signatures."""
    if _seen is None:
        _seen = set()
    if value is None or isinstance(value, (bool, int, str)):
        return json.dumps(value)
    if isinstance(value, float):
        return json.dumps(value) if math.isfinite(value) else json.dumps(str(value))
    obj_id = id(value)
    if isinstance(value, dict):
        if obj_id in _seen:
            return '"[Circular]"'
        _seen.add(obj_id)
        try:
            items = sorted(
                ((canonical_json(str(k), _seen), canonical_json(v, _seen)) for k, v in value.items()),
                key=lambda pair: pair[0],
            )
            return "{" + ",".join(f"{k}:{v}" for k, v in items) + "}"
        finally:
            _seen.remove(obj_id)
    if isinstance(value, (list, tuple)):
        if obj_id in _seen:
            return '"[Circular]"'
        _seen.add(obj_id)
        try:
            return "[" + ",".join(canonical_json(item, _seen) for item in value) + "]"
        finally:
            _seen.remove(obj_id)
    if isinstance(value, (set, frozenset)):
        if obj_id in _seen:
            return '"[Circular]"'
        _seen.add(obj_id)
        try:
            items = sorted(canonical_json(item, _seen) for item in value)
            return '{"$set":[' + ",".join(items) + "]}"
        finally:
            _seen.remove(obj_id)
    return json.dumps(repr(value))


class DoomLoopGuard:
    def __init__(self, threshold: int = 3) -> None:
        self.threshold = max(2, threshold)
        self._window_size = self.threshold * 2
        self._last_signature: str = ""
        self._repeat_count: int = 0
        self._history: List[str] = []

    def record_and_check(self, calls: List[ToolCall]) -> bool:
        if not calls:
            self.reset()
            return False
        signature = "|".join(
            sorted(f"{c.name}:{canonical_json(c.args)}" for c in calls)
        )
        # 1. Consecutive identical turn detection
        if signature == self._last_signature:
            self._repeat_count += 1
        else:
            self._last_signature = signature
            self._repeat_count = 1
        if self._repeat_count >= self.threshold:
            return True

        # 2. Sliding-window frequency check (catches A -> B -> A -> B ping-pong loops)
        self._history.append(signature)
        if len(self._history) > self._window_size:
            self._history.pop(0)
        return self._history.count(signature) >= self.threshold

    def reset(self) -> None:
        self._last_signature = ""
        self._repeat_count = 0
        self._history.clear()
