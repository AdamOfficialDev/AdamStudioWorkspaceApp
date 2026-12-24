import json
import time
from typing import Any, Callable, Dict, List, Optional

from .contracts import (
    AgentRunResult,
    AutonomyProfile,
    ModelTransport,
    ToolContext,
    ToolTraceEntry,
)
from .guards import DoomLoopGuard
from .tools import ToolRegistry


def run_agent_loop(
    transport: ModelTransport,
    registry: ToolRegistry,
    system_prompt: str,
    user_prompt: str,
    max_rounds: int = 8,
    doom_loop_threshold: int = 3,
    autonomy_profile: AutonomyProfile = "workspace_tools",
    request_approval: Optional[Callable[[str, Dict[str, Any]], bool]] = None,
) -> AgentRunResult:
    bounded_rounds = max(1, max_rounds)
    doom_guard = DoomLoopGuard(threshold=doom_loop_threshold)
    messages: List[Dict[str, Any]] = [
        {"role": "system", "content": system_prompt},
        {"role": "user", "content": user_prompt},
    ]
    trace: List[ToolTraceEntry] = []

    for round_index in range(1, bounded_rounds + 1):
        try:
            turn = transport.generate_turn(
                system_prompt=system_prompt,
                messages=messages,
                round_index=round_index,
                tool_names=registry.names(),
            )
        except Exception as exc:
            return AgentRunResult(
                ok=False,
                stop_reason="error",
                rounds_used=round_index,
                final_text="",
                trace=trace,
                is_dry_run_stub=transport.is_dry_run_stub,
                error_message=str(exc),
            )

        if not turn.tool_calls:
            return AgentRunResult(
                ok=True,
                stop_reason="completed",
                rounds_used=round_index,
                final_text=turn.text,
                trace=trace,
                is_dry_run_stub=transport.is_dry_run_stub,
            )

        if doom_guard.record_and_check(turn.tool_calls):
            return AgentRunResult(
                ok=False,
                stop_reason="doom_loop",
                rounds_used=round_index,
                final_text="",
                trace=trace,
                is_dry_run_stub=transport.is_dry_run_stub,
                error_message=f"Repeated identical tool call exceeded threshold ({doom_loop_threshold}).",
            )

        ctx = ToolContext(autonomy_profile=autonomy_profile, request_approval=request_approval)
        for call in turn.tool_calls:
            tool_def = registry.find(call.name)
            started_ns = time.monotonic_ns()
            result = registry.execute_safely(call.name, call.args, ctx)
            elapsed_ms = max(0, (time.monotonic_ns() - started_ns) // 1_000_000)
            trace.append(
                ToolTraceEntry(
                    round_index=round_index,
                    tool_name=call.name,
                    is_read_only=bool(tool_def and tool_def.is_read_only),
                    ok=result.ok,
                    duration_ms=elapsed_ms,
                    error=result.error,
                )
            )
            messages.append(
                {
                    "role": "tool",
                    "tool_name": call.name,
                    "tool_call_id": call.id,
                    "content": json.dumps(
                        {"ok": result.ok, "output": result.output, "error": result.error}
                    ),
                }
            )

    return AgentRunResult(
        ok=False,
        stop_reason="max_rounds",
        rounds_used=bounded_rounds,
        final_text="",
        trace=trace,
        is_dry_run_stub=transport.is_dry_run_stub,
        error_message=f"Agent loop reached max_rounds={bounded_rounds} without completion.",
    )
