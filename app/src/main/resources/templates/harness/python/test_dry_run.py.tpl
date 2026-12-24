import json
import unittest

from harness.contracts import ModelTurnResponse, ToolCall, ToolContext
from harness.loop import run_agent_loop
from harness.tools import create_default_tool_registry
from harness.transport import DryRunStubTransport


class TestHarnessDryRun(unittest.TestCase):
    def test_happy_path_mutation_and_state_isolation(self) -> None:
        registry_a = create_default_tool_registry()
        registry_b = create_default_tool_registry()

        def handler(_sys, _msgs, round_index, _tools):
            if round_index == 1:
                return ModelTurnResponse(
                    text="",
                    tool_calls=[
                        ToolCall(id="c1", name="inspect_status", args={"key": "plan"}),
                        ToolCall(id="c2", name="save_note", args={"key": "plan", "value": "ok"}),
                    ],
                )
            return ModelTurnResponse(text="Dry-run completed.", tool_calls=[])

        result = run_agent_loop(
            transport=DryRunStubTransport(handler),
            registry=registry_a,
            system_prompt="Test harness",
            user_prompt="Inspect and save",
            max_rounds=4,
            autonomy_profile="workspace_tools",
        )
        self.assertTrue(result.ok)
        self.assertEqual(result.stop_reason, "completed")
        self.assertTrue(result.is_dry_run_stub)
        self.assertEqual(len(result.trace), 2)
        self.assertGreaterEqual(result.trace[0].duration_ms, 0)

        # Separate registry instance must remain completely isolated (no global state leak)
        isolated = registry_b.execute_safely(
            "inspect_status",
            {"key": "plan"},
            ToolContext(autonomy_profile="read_only"),
        )
        self.assertTrue(isolated.ok)
        self.assertFalse(isolated.output.get("exists"))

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

    def test_autonomy_profile_blocks_unauthorized_mutations(self) -> None:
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

        def approval_handler(_sys, msgs, round_index, _tools):
            if round_index == 1:
                return ModelTurnResponse(
                    text="",
                    tool_calls=[ToolCall(id="m2", name="save_note", args={"key": "x", "value": "y"})],
                )
            payload = json.loads(msgs[-1]["content"])
            self.assertFalse(payload["ok"])
            self.assertIn("Approval denied", payload["error"])
            return ModelTurnResponse(text="Blocked without approval.", tool_calls=[])

        denied_res = run_agent_loop(
            transport=DryRunStubTransport(approval_handler),
            registry=registry,
            system_prompt="Test harness",
            user_prompt="Mutate without approval",
            max_rounds=3,
            autonomy_profile="sandbox_with_approval",
            request_approval=lambda _name, _args: False,
        )
        self.assertTrue(denied_res.ok)
        self.assertFalse(denied_res.trace[0].ok)

    def test_doom_loop_guard_trips(self) -> None:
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
