from concurrent.futures import ThreadPoolExecutor
import json
import time
from typing import Any, Callable, Dict, List, Literal, Optional, Tuple

from .contracts import (
    AgentRunResult,
    AutonomyProfile,
    ModelTransport,
    ToolCall,
    ToolContext,
    ToolResult,
    ToolTraceEntry,
)
from .guards import DoomLoopGuard, canonical_json
from .tools import ToolRegistry


def _segment_tool_calls(
    calls: List[ToolCall], registry: ToolRegistry
) -> List[Tuple[bool, List[ToolCall]]]:
    segments: List[Tuple[bool, List[ToolCall]]] = []
    for call in calls:
        tool_def = registry.find(call.name)
        is_read_only = bool(tool_def and tool_def.is_read_only)
        if segments and segments[-1][0] and is_read_only:
            segments[-1][1].append(call)
        else:
            segments.append((is_read_only, [call]))
    return segments


def _serialize_tool_result(result: ToolResult) -> str:
    payload = {"ok": result.ok, "output": result.output, "error": result.error}
    try:
        return json.dumps(payload, default=repr)
    except ValueError:
        return canonical_json(payload)


def run_agent_loop(
    transport: ModelTransport,
    registry: ToolRegistry,
    system_prompt: str,
    user_prompt: str,
    max_rounds: int = 8,
    doom_loop_threshold: int = 3,
    autonomy_profile: AutonomyProfile = "workspace_tools",
    on_approval_denied: Literal["continue", "stop"] = "continue",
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
                error_message=f"Repeated tool call pattern exceeded threshold ({doom_loop_threshold}).",
            )

        # Preserve assistant tool-call turn before any role="tool" messages (required by LLM APIs).
        messages.append(
            {
                "role": "assistant",
                "content": turn.text,
                "tool_calls": [
                    {"id": c.id, "name": c.name, "args": c.args}
                    for c in turn.tool_calls
                ],
            }
        )

        ctx = ToolContext(autonomy_profile=autonomy_profile, request_approval=request_approval)
        segments = _segment_tool_calls(turn.tool_calls, registry)

        for is_parallel_segment, seg_calls in segments:
            if is_parallel_segment and len(seg_calls) > 1:
                def _run_read(call: ToolCall) -> Tuple[ToolCall, ToolResult, int]:
                    started_ns = time.monotonic_ns()
                    res = registry.execute_safely(call.name, call.args, ctx)
                    elapsed_ms = max(0, (time.monotonic_ns() - started_ns) // 1_000_000)
                    return call, res, elapsed_ms

                with ThreadPoolExecutor(max_workers=min(len(seg_calls), 8)) as pool:
                    read_outcomes = list(pool.map(_run_read, seg_calls))

                for call, result, elapsed_ms in read_outcomes:
                    trace.append(
                        ToolTraceEntry(
                            round_index=round_index,
                            tool_name=call.name,
                            is_read_only=True,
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
                            "content": _serialize_tool_result(result),
                        }
                    )
                continue

            for call in seg_calls:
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
                        "content": _serialize_tool_result(result),
                    }
                )
                if result.approval_denied and on_approval_denied == "stop":
                    return AgentRunResult(
                        ok=False,
                        stop_reason="approval_denied",
                        rounds_used=round_index,
                        final_text="",
                        trace=trace,
                        is_dry_run_stub=transport.is_dry_run_stub,
                        error_message=result.error or f"Approval denied for tool '{call.name}'.",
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
