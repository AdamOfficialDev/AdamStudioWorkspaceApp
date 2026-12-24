import assert from "node:assert/strict";
import { DoomLoopGuard, stableJson } from "./guards.js";
import { runAgentLoop } from "./loop.js";
import { createDefaultToolRegistry } from "./tools.js";
import { DryRunStubTransport } from "./transport.js";

async function runDryRunSuite(): Promise<void> {
  // Scenario 1: Happy path, assistant turn ordering, write-before-read safety & isolated per-registry state
  const registry = createDefaultToolRegistry();
  const happyTransport = new DryRunStubTransport(({ round, messages }) => {
    if (round === 1) {
      return {
        text: "Saving then reading state.",
        toolCalls: [
          { id: "c1", name: "save_note", args: { key: "plan", value: "verified" } },
          { id: "c2", name: "inspect_status", args: { key: "plan" } },
        ],
      };
    }
    // Assistant tool-call turn must precede role:"tool" messages
    assert.equal(messages[2]?.role, "assistant");
    assert.equal(messages[2]?.toolCalls?.length, 2);
    assert.equal(messages[3]?.role, "tool");
    assert.equal(messages[4]?.role, "tool");
    // Read-after-write ordering must preserve save_note -> inspect_status sequence
    const inspectPayload = JSON.parse(messages[4]?.content ?? "{}") as { ok: boolean; output: { exists: boolean; value: string } };
    assert.equal(inspectPayload.ok, true);
    assert.equal(inspectPayload.output.exists, true);
    assert.equal(inspectPayload.output.value, "verified");
    return { text: "Dry-run happy path completed.", toolCalls: [] };
  });
  const happy = await runAgentLoop(happyTransport, registry, {
    systemPrompt: "Test harness",
    userPrompt: "Save and inspect note",
    maxRounds: 4,
    doomLoopThreshold: 3,
    autonomyProfile: "workspace_tools",
  });
  assert.equal(happy.ok, true);
  assert.equal(happy.stopReason, "completed");
  assert.equal(happy.isDryRunStub, true);
  assert.equal(happy.trace.length, 2);
  assert.equal(happy.trace[0]?.toolName, "save_note");
  assert.equal(happy.trace[1]?.toolName, "inspect_status");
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

  // Scenario 3: Autonomy governance (read_only, denial, throwing callback, and stopOnApprovalDenied)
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
  assert.equal(approvalDeniedSave.approvalDenied, true);
  assert.match(approvalDeniedSave.error ?? "", /Approval denied/);

  const throwingApprovalSave = await freshRegistry.executeSafely(
    "save_note",
    { key: "throw", value: "nope" },
    {
      autonomyProfile: "sandbox_with_approval",
      requestApproval: async () => {
        throw new Error("prompt service offline");
      },
    },
  );
  assert.equal(throwingApprovalSave.ok, false);
  assert.equal(throwingApprovalSave.approvalDenied, true);
  assert.match(throwingApprovalSave.error ?? "", /prompt service offline/);

  const haltOnDenial = await runAgentLoop(
    new DryRunStubTransport(() => ({
      text: "",
      toolCalls: [{ id: "halt1", name: "save_note", args: { key: "k", value: "v" } }],
    })),
    freshRegistry,
    {
      systemPrompt: "Test harness",
      userPrompt: "Halt when approval denied",
      maxRounds: 3,
      doomLoopThreshold: 3,
      autonomyProfile: "sandbox_with_approval",
      onApprovalDenied: "stop",
      requestApproval: async () => false,
    },
  );
  assert.equal(haltOnDenial.ok, false);
  assert.equal(haltOnDenial.stopReason, "approval_denied");

  // Scenario 4: Doom-loop guard (consecutive identical + A->B->A->B ping-pong + circular/bigint args)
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

  const pingPongTransport = new DryRunStubTransport(({ round }) => ({
    text: "",
    toolCalls: [
      { id: `pp${round}`, name: "inspect_status", args: { key: round % 2 === 1 ? "A" : "B" } },
    ],
  }));
  const pingPong = await runAgentLoop(pingPongTransport, registry, {
    systemPrompt: "Test harness",
    userPrompt: "Ping pong loop",
    maxRounds: 8,
    doomLoopThreshold: 3,
    autonomyProfile: "read_only",
  });
  assert.equal(pingPong.ok, false);
  assert.equal(pingPong.stopReason, "doom_loop");

  const circular: Record<string, unknown> = { count: 42n };
  circular.self = circular;
  const serialized = stableJson(circular);
  assert.match(serialized, /\[Circular\]/);
  assert.match(serialized, /42n/);
  const guard = new DoomLoopGuard(2);
  assert.equal(guard.recordAndCheck([{ id: "1", name: "inspect_status", args: circular }]), false);
  assert.equal(guard.recordAndCheck([{ id: "2", name: "inspect_status", args: circular }]), true);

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
    pingPongStoppedAtRound: pingPong.roundsUsed,
  }));
}

runDryRunSuite().catch((err) => {
  console.error("DRY_RUN_FAILED", err);
  process.exit(1);
});
