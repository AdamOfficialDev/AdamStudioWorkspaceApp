import json
from typing import Any, Dict, List, Optional, Tuple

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
            or (expected == "number" and isinstance(val, (int, float)) and not isinstance(val, bool))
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


class DoomLoopGuard:
    def __init__(self, threshold: int = 3) -> None:
        self.threshold = max(2, threshold)
        self._last_signature: str = ""
        self._repeat_count: int = 0

    def record_and_check(self, calls: List[ToolCall]) -> bool:
        if not calls:
            self.reset()
            return False
        signature = "|".join(
            sorted(f"{c.name}:{json.dumps(c.args, sort_keys=True)}" for c in calls)
        )
        if signature == self._last_signature:
            self._repeat_count += 1
        else:
            self._last_signature = signature
            self._repeat_count = 1
        return self._repeat_count >= self.threshold

    def reset(self) -> None:
        self._last_signature = ""
        self._repeat_count = 0
