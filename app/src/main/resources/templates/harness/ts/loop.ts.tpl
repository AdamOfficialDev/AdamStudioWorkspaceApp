import type {
  AgentMessage,
  AgentRunResult,
  LoopOptions,
  ModelTransport,
  ToolTraceEntry,
} from "./contracts.js";
import { DoomLoopGuard } from "./guards.js";
import type { ToolRegistry } from "./tools.js";

export async function runAgentLoop(
  transport: ModelTransport,
  registry: ToolRegistry,
  options: LoopOptions,
): Promise<AgentRunResult> {
  const maxRounds = Math.max(1, options.maxRounds);
  const doomGuard = new DoomLoopGuard(options.doomLoopThreshold);
  const messages: AgentMessage[] = [
    { role: "system", content: options.systemPrompt },
    { role: "user", content: options.userPrompt },
  ];
  const trace: ToolTraceEntry[] = [];

  for (let round = 1; round <= maxRounds; round += 1) {
    let turn;
    try {
      turn = await transport.generateTurn({
        systemPrompt: options.systemPrompt,
        messages,
        round,
        toolNames: registry.names(),
      });
    } catch (err) {
      const message = err instanceof Error ? err.message : String(err);
      return {
        ok: false,
        stopReason: "error",
        roundsUsed: round,
        finalText: "",
        trace,
        errorMessage: message,
        isDryRunStub: transport.isDryRunStub,
      };
    }

    if (turn.toolCalls.length === 0) {
      return {
        ok: true,
        stopReason: "completed",
        roundsUsed: round,
        finalText: turn.text,
        trace,
        isDryRunStub: transport.isDryRunStub,
      };
    }

    if (doomGuard.recordAndCheck(turn.toolCalls)) {
      return {
        ok: false,
        stopReason: "doom_loop",
        roundsUsed: round,
        finalText: "",
        trace,
        errorMessage: `Repeated identical tool call exceeded threshold (${options.doomLoopThreshold}).`,
        isDryRunStub: transport.isDryRunStub,
      };
    }

    const readOnlyCalls = turn.toolCalls.filter((call) => registry.find(call.name)?.isReadOnly === true);
    const mutatingCalls = turn.toolCalls.filter((call) => registry.find(call.name)?.isReadOnly !== true);

    const readResults = await Promise.all(
      readOnlyCalls.map(async (call) => {
        const startedAt = Date.now();
        const result = await registry.executeSafely(call.name, call.args, {
          autonomyProfile: options.autonomyProfile,
          requestApproval: options.requestApproval,
        });
        return {
          call,
          result,
          durationMs: Math.max(0, Date.now() - startedAt),
        };
      }),
    );

    for (const { call, result, durationMs } of readResults) {
      trace.push({
        round,
        toolName: call.name,
        isReadOnly: true,
        ok: result.ok,
        durationMs,
        error: result.error,
      });
      messages.push({
        role: "tool",
        toolName: call.name,
        toolCallId: call.id,
        content: JSON.stringify(result),
      });
    }

    for (const call of mutatingCalls) {
      const toolDef = registry.find(call.name);
      const startedAt = Date.now();
      const result = await registry.executeSafely(call.name, call.args, {
        autonomyProfile: options.autonomyProfile,
        requestApproval: options.requestApproval,
      });
      trace.push({
        round,
        toolName: call.name,
        isReadOnly: toolDef?.isReadOnly ?? false,
        ok: result.ok,
        durationMs: Math.max(0, Date.now() - startedAt),
        error: result.error,
      });
      messages.push({
        role: "tool",
        toolName: call.name,
        toolCallId: call.id,
        content: JSON.stringify(result),
      });
    }
  }

  return {
    ok: false,
    stopReason: "max_rounds",
    roundsUsed: maxRounds,
    finalText: "",
    trace,
    errorMessage: `Agent loop reached maxRounds=${maxRounds} without completion.`,
    isDryRunStub: transport.isDryRunStub,
  };
}
