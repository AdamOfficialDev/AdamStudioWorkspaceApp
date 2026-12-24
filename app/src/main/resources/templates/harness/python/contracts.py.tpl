from dataclasses import dataclass, field
from typing import Any, Callable, Dict, List, Literal, Optional, Protocol

AutonomyProfile = Literal["read_only", "workspace_tools", "sandbox_with_approval"]
StopReason = Literal["completed", "max_rounds", "doom_loop", "error", "approval_denied"]


@dataclass
class ToolCall:
    id: str
    name: str
    args: Dict[str, Any]


@dataclass
class ToolResult:
    ok: bool
    output: Dict[str, Any] = field(default_factory=dict)
    error: Optional[str] = None
    approval_denied: bool = False


@dataclass
class ToolContext:
    autonomy_profile: AutonomyProfile
    request_approval: Optional[Callable[[str, Dict[str, Any]], bool]] = None


@dataclass
class HarnessTool:
    name: str
    description: str
    is_read_only: bool
    is_mutating: bool
    input_schema: Dict[str, Any]
    execute: Callable[[Dict[str, Any], ToolContext], ToolResult]


@dataclass
class ModelTurnResponse:
    text: str
    tool_calls: List[ToolCall] = field(default_factory=list)
    finish_reason: Optional[str] = None


class ModelTransport(Protocol):
    is_dry_run_stub: bool

    def generate_turn(
        self,
        system_prompt: str,
        messages: List[Dict[str, Any]],
        round_index: int,
        tool_names: List[str],
    ) -> ModelTurnResponse:
        raise NotImplementedError


@dataclass
class ToolTraceEntry:
    round_index: int
    tool_name: str
    is_read_only: bool
    ok: bool
    duration_ms: int = 0
    error: Optional[str] = None


@dataclass
class AgentRunResult:
    ok: bool
    stop_reason: StopReason
    rounds_used: int
    final_text: str
    trace: List[ToolTraceEntry]
    is_dry_run_stub: bool
    error_message: Optional[str] = None
