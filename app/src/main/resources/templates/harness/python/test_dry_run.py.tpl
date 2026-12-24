import json
import threading
import unittest

from harness.contracts import HarnessTool, ModelTurnResponse, ToolCall, ToolContext, ToolResult
from harness.guards import DoomLoopGuard, canonical_json
from harness.loop import run_agent_loop
from harness.tools import ToolRegistry, create_default_tool_registry
from harness.transport import DryRunStubTransport


class TestHarnessDryRun(unittest.TestCase):
    def test_happy_path_assistant_turn_order_write_before_read_and_isolation(self) -> None:
        registry_a = create_default_tool_registry()
        registry_b = create_default_tool_registry()

        def handler(_sys, msgs, round_index, _tools):
            if round_index == 1:
                return ModelTurnResponse(
                    text="Saving then inspecting.",
                    tool_calls=[
                        ToolCall(id="c1", name="save_note", args={"key": "plan", "value": "verified"}),
                        ToolCall(id="c2", name="inspect_status", args={"key": "plan"}),
                    ],
                )
            # Assistant tool-call turn must precede role="tool" messages
            self.assertEqual(msgs[2]["role"], "assistant")
            self.assertEqual(len(msgs[2]["tool_calls"]), 2)
            self.assertEqual(msgs[3]["role"], "tool")
            self.assertEqual(msgs[4]["role"], "tool")
            payload = json.loads(msgs[4]["content"])
            self.assertTrue(payload["ok"])
            self.assertTrue(payload["output"]["exists"])
            self.assertEqual(payload["output"]["value"], "verified")
            return ModelTurnResponse(text="Dry-run completed.", tool_calls=[])

        result = run_agent_loop(
            transport=DryRunStubTransport(handler),
            registry=registry_a,
            system_prompt="Test harness",
            user_prompt="Save and inspect",
            max_rounds=4,
            autonomy_profile="workspace_tools",
        )
        self.assertTrue(result.ok)
        self.assertEqual(result.stop_reason, "completed")
        self.assertTrue(result.is_dry_run_stub)
        self.assertEqual([t.tool_name for t in result.trace], ["save_note", "inspect_status"])
        self.assertGreaterEqual(result.trace[0].duration_ms, 0)

        # Separate registry instance must remain completely isolated (no global state leak)
        isolated = registry_b.execute_safely(
            "inspect_status",
            {"key": "plan"},
            ToolContext(autonomy_profile="read_only"),
        )
        self.assertTrue(isolated.ok)
        self.assertFalse(isolated.output.get("exists"))

    def test_parallel_read_only_segment_executes_concurrently(self) -> None:
        barrier = threading.Barrier(2, timeout=2.0)

        def _slow_read(args, _ctx):
            barrier.wait()
            return ToolResult(ok=True, output={"label": args["label"]})

        registry = ToolRegistry(
            [
                HarnessTool(
                    name="read_probe",
                    description="Verifies concurrent read-only execution.",
                    is_read_only=True,
                    is_mutating=False,
                    input_schema={"required": ["label"], "properties": {"label": {"type": "string"}}},
                    execute=_slow_read,
                )
            ]
        )

        def handler(_sys, _msgs, round_index, _tools):
            if round_index == 1:
                return ModelTurnResponse(
                    text="",
                    tool_calls=[
                        ToolCall(id="r1", name="read_probe", args={"label": "a"}),
                        ToolCall(id="r2", name="read_probe", args={"label": "b"}),
                    ],
                )
            return ModelTurnResponse(text="Parallel reads finished.", tool_calls=[])

        result = run_agent_loop(
            transport=DryRunStubTransport(handler),
            registry=registry,
            system_prompt="Test harness",
            user_prompt="Run concurrent reads",
            max_rounds=3,
        )
        self.assertTrue(result.ok)
        self.assertTrue(all(entry.ok for entry in result.trace))

    def test_validation_error_is_honest(self) -> None:
        registry = create_default_tool_registry()

        def handler(_sys, msgs, round_index, _tools):
            if round_index == 1:
                return ModelTurnResponse(
                    text="",
                    tool_calls=[ToolCall(id="bad", name="save_note", args={"key": "only_key"})],
                )
            self.assertIn("Missing required argument 'value'", msgs[-1]["content"])
            return ModelTurnResponse(text="Recovered honestly.", tool_calls=[])

        result = run_agent_loop(
            transport=DryRunStubTransport(handler),
            registry=registry,
            system_prompt="Test harness",
            user_prompt="Trigger validation error",
            max_rounds=3,
        )
        self.assertTrue(result.ok)
        self.assertFalse(result.trace[0].ok)

    def test_autonomy_profile_approval_exception_and_stop_reason(self) -> None:
        registry = create_default_tool_registry()

        def read_only_handler(_sys, msgs, round_index, _tools):
            if round_index == 1:
                return ModelTurnResponse(
                    text="",
                    tool_calls=[ToolCall(id="m1", name="save_note", args={"key": "x", "value": "y"})],
                )
            payload = json.loads(msgs[-1]["content"])
            self.assertFalse(payload["ok"])
            self.assertIn("read_only", payload["error"])
            return ModelTurnResponse(text="Blocked under read_only.", tool_calls=[])

        read_only_res = run_agent_loop(
            transport=DryRunStubTransport(read_only_handler),
            registry=registry,
            system_prompt="Test harness",
            user_prompt="Mutate in read_only",
            max_rounds=3,
            autonomy_profile="read_only",
        )
        self.assertTrue(read_only_res.ok)
        self.assertFalse(read_only_res.trace[0].ok)

        def _throwing_approval(_name, _args):
            raise RuntimeError("approval service down")

        throw_res = registry.execute_safely(
            "save_note",
            {"key": "x", "value": "y"},
            ToolContext(autonomy_profile="sandbox_with_approval", request_approval=_throwing_approval),
        )
        self.assertFalse(throw_res.ok)
        self.assertTrue(throw_res.approval_denied)
        self.assertIn("approval service down", throw_res.error or "")

        stop_res = run_agent_loop(
            transport=DryRunStubTransport(
                lambda _s, _m, _r, _t: ModelTurnResponse(
                    text="",
                    tool_calls=[ToolCall(id="m2", name="save_note", args={"key": "x", "value": "y"})],
                )
            ),
            registry=registry,
            system_prompt="Test harness",
            user_prompt="Stop on approval denial",
            max_rounds=3,
            autonomy_profile="sandbox_with_approval",
            on_approval_denied="stop",
            request_approval=lambda _name, _args: False,
        )
        self.assertFalse(stop_res.ok)
        self.assertEqual(stop_res.stop_reason, "approval_denied")

    def test_doom_loop_consecutive_ping_pong_and_circular_args(self) -> None:
        registry = create_default_tool_registry()
        transport = DryRunStubTransport(
            lambda _s, _m, _r, _t: ModelTurnResponse(
                text="",
                tool_calls=[ToolCall(id="dup", name="inspect_status", args={"key": "loop"})],
            )
        )
        result = run_agent_loop(
            transport=transport,
            registry=registry,
            system_prompt="Test harness",
            user_prompt="Repeat forever",
            max_rounds=6,
            doom_loop_threshold=3,
            autonomy_profile="read_only",
        )
        self.assertFalse(result.ok)
        self.assertEqual(result.stop_reason, "doom_loop")

        ping_pong = run_agent_loop(
            transport=DryRunStubTransport(
                lambda _s, _m, r, _t: ModelTurnResponse(
                    text="",
                    tool_calls=[ToolCall(id=f"pp{r}", name="inspect_status", args={"key": "A" if r % 2 == 1 else "B"})],
                )
            ),
            registry=registry,
            system_prompt="Test harness",
            user_prompt="Ping pong loop",
            max_rounds=8,
            doom_loop_threshold=3,
            autonomy_profile="read_only",
        )
        self.assertFalse(ping_pong.ok)
        self.assertEqual(ping_pong.stop_reason, "doom_loop")

        circular = {"obj": object()}
        circular["self"] = circular
        serialized = canonical_json(circular)
        self.assertIn("[Circular]", serialized)
        guard = DoomLoopGuard(threshold=2)
        self.assertFalse(guard.record_and_check([ToolCall(id="1", name="inspect_status", args=circular)]))
        self.assertTrue(guard.record_and_check([ToolCall(id="2", name="inspect_status", args=circular)]))

    def test_max_rounds_cutoff(self) -> None:
        registry = create_default_tool_registry()
        transport = DryRunStubTransport(
            lambda _s, _m, round_index, _t: ModelTurnResponse(
                text="",
                tool_calls=[
                    ToolCall(
                        id=f"r{round_index}",
                        name="inspect_status",
                        args={"key": f"k{round_index}"},
                    )
                ],
            )
        )
        result = run_agent_loop(
            transport=transport,
            registry=registry,
            system_prompt="Test harness",
            user_prompt="Exhaust bounded rounds",
            max_rounds=2,
            doom_loop_threshold=5,
            autonomy_profile="read_only",
        )
        self.assertFalse(result.ok)
        self.assertEqual(result.stop_reason, "max_rounds")
        self.assertEqual(result.rounds_used, 2)


if __name__ == "__main__":
    unittest.main()
