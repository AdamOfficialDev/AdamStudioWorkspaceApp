import assert from "node:assert/strict";
import { runAgentLoop } from "./loop.js";
import { createDefaultToolRegistry } from "./tools.js";
import { DryRunStubTransport } from "./transport.js";

async function runDryRunSuite(): Promise<void> {
  // Scenario 1: Happy path + isolated per-registry state
  const registry = createDefaultToolRegistry();
  const happyTransport = new DryRunStubTransport(({ round }) => {
    if (round === 1) {
      return {
        text: "",
        toolCalls: [
          { id: "c1", name: "inspect_status", args: { key: "plan" } },
          { id: "c2", name: "save_note", args: { key: "plan", value: "verified" } },
        ],
      };
    }
    return { text: "Dry-run happy path completed.", toolCalls: [] };
  });
  const happy = await runAgentLoop(happyTransport, registry, {
    systemPrompt: "Test harness",
    userPrompt: "Inspect and save note",
    maxRounds: 4,
    doomLoopThreshold: 3,
    autonomyProfile: "workspace_tools",
  });
  assert.equal(happy.ok, true);
  assert.equal(happy.stopReason, "completed");
  assert.equal(happy.isDryRunStub, true);
  assert.equal(happy.trace.length, 2);
  assert.equal(typeof happy.trace[0]?.durationMs, "number");

  // Fresh registry must not inherit state from prior registry
  const freshRegistry = createDefaultToolRegistry();
  const isolatedInspect = await freshRegistry.executeSafely(
    "inspect_status",
    { key: "plan" },
    { autonomyProfile: "read_only" },
  );
  assert.equal(isolatedInspect.ok, true);
  assert.equal(isolatedInspect.output.exists, false);

  // Scenario 2: Validation error honesty (missing required arg)
  const invalidTransport = new DryRunStubTransport(({ round, messages }) => {
    if (round === 1) {
      return { text: "", toolCalls: [{ id: "bad1", name: "save_note", args: { key: "only_key" } }] };
    }
    const lastTool = messages.at(-1)?.content ?? "";
    assert.match(lastTool, /Missing required argument 'value'/);
    return { text: "Recovered honestly from validation error.", toolCalls: [] };
  });
  const invalid = await runAgentLoop(invalidTransport, registry, {
    systemPrompt: "Test harness",
    userPrompt: "Trigger validation error",
    maxRounds: 3,
    doomLoopThreshold: 3,
    autonomyProfile: "workspace_tools",
  });
  assert.equal(invalid.ok, true);
  assert.equal(invalid.trace[0]?.ok, false);

  // Scenario 3: Autonomy governance (read_only & sandbox_with_approval denial)
  const readOnlySave = await freshRegistry.executeSafely(
    "save_note",
    { key: "blocked", value: "nope" },
    { autonomyProfile: "read_only" },
  );
  assert.equal(readOnlySave.ok, false);
  assert.match(readOnlySave.error ?? "", /read_only/);

  const approvalDeniedSave = await freshRegistry.executeSafely(
    "save_note",
    { key: "denied", value: "nope" },
    { autonomyProfile: "sandbox_with_approval", requestApproval: async () => false },
  );
  assert.equal(approvalDeniedSave.ok, false);
  assert.match(approvalDeniedSave.error ?? "", /Approval denied/);

  // Scenario 4: Doom-loop guard trip
  const doomTransport = new DryRunStubTransport(() => ({
    text: "",
    toolCalls: [{ id: "dup", name: "inspect_status", args: { key: "loop" } }],
  }));
  const doom = await runAgentLoop(doomTransport, registry, {
    systemPrompt: "Test harness",
    userPrompt: "Loop forever",
    maxRounds: 6,
    doomLoopThreshold: 3,
    autonomyProfile: "read_only",
  });
  assert.equal(doom.ok, false);
  assert.equal(doom.stopReason, "doom_loop");

  // Scenario 5: maxRounds cutoff when calls keep varying
  const maxRoundsTransport = new DryRunStubTransport(({ round }) => ({
    text: "",
    toolCalls: [{ id: `r${round}`, name: "inspect_status", args: { key: `k_${round}` } }],
  }));
  const bounded = await runAgentLoop(maxRoundsTransport, freshRegistry, {
    systemPrompt: "Test harness",
    userPrompt: "Hit maxRounds",
    maxRounds: 2,
    doomLoopThreshold: 3,
    autonomyProfile: "read_only",
  });
  assert.equal(bounded.ok, false);
  assert.equal(bounded.stopReason, "max_rounds");
  assert.equal(bounded.roundsUsed, 2);

  console.log("DRY_RUN_OK", JSON.stringify({
    mode: "dry-run-stub",
    scenariosPassed: 5,
    happyRounds: happy.roundsUsed,
    doomStoppedAtRound: doom.roundsUsed,
  }));
}

runDryRunSuite().catch((err) => {
  console.error("DRY_RUN_FAILED", err);
  process.exit(1);
});
