import os
from typing import Any, Callable, Dict, List

from .contracts import ModelTurnResponse

StubHandler = Callable[[str, List[Dict[str, Any]], int, List[str]], ModelTurnResponse]


class DryRunStubTransport:
    """Deterministic stub transport for offline and VM dry-run tests."""

    is_dry_run_stub: bool = True

    def __init__(self, handler: StubHandler) -> None:
        self._handler = handler

    def generate_turn(
        self,
        system_prompt: str,
        messages: List[Dict[str, Any]],
        round_index: int,
        tool_names: List[str],
    ) -> ModelTurnResponse:
        return self._handler(system_prompt, messages, round_index, tool_names)


def require_live_api_key(env_var_name: str = "MODEL_API_KEY") -> str:
    key = os.environ.get(env_var_name, "").strip()
    if not key:
        raise RuntimeError(f"Missing environment variable {env_var_name} for live model transport.")
    return key
