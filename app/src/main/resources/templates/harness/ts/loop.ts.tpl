import type {
  AgentMessage,
  AgentRunResult,
  LoopOptions,
  ModelTransport,
  ToolCall,
  ToolResult,
  ToolTraceEntry,
} from "./contracts.js";
import { DoomLoopGuard, stableJson } from "./guards.js";
import type { ToolRegistry } from "./tools.js";

interface ExecutionSegment {
  parallel: boolean;
  calls: ToolCall[];
}

function segmentToolCalls(calls: ToolCall[], registry: ToolRegistry): ExecutionSegment[] {
  const segments: ExecutionSegment[] = [];
  for (const call of calls) {
    const isReadOnly = registry.find(call.name)?.isReadOnly === true;
    const prev = segments[segments.length - 1];
    if (prev && prev.parallel && isReadOnly) {
      prev.calls.push(call);
    } else {
      segments.push({ parallel: isReadOnly, calls: [call] });
    }
  }
  return segments;
}

function serializeToolResult(result: ToolResult): string {
  try {
    return JSON.stringify(result);
  } catch {
    return stableJson(result);
  }
}

export async function runAgentLoop(
  transport: ModelTransport,
  registry: ToolRegistry,
  options: LoopOptions,
): Promise<AgentRunResult> {
  const maxRounds = Math.max(1, options.maxRounds);
  const onApprovalDenied = options.onApprovalDenied ?? "continue";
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
        errorMessage: `Repeated tool call pattern exceeded threshold (${options.doomLoopThreshold}).`,
        isDryRunStub: transport.isDryRunStub,
      };
    }

    // Preserve assistant tool-call turn before any role:"tool" messages (required by LLM APIs).
    messages.push({
      role: "assistant",
      content: turn.text,
      toolCalls: turn.toolCalls,
    });

    const segments = segmentToolCalls(turn.toolCalls, registry);
    for (const segment of segments) {
      if (segment.parallel && segment.calls.length > 1) {
        const readResults = await Promise.all(
          segment.calls.map(async (call) => {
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
            content: serializeToolResult(result),
          });
        }
        continue;
      }

      for (const call of segment.calls) {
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
          content: serializeToolResult(result),
        });
        if (result.approvalDenied && onApprovalDenied === "stop") {
          return {
            ok: false,
            stopReason: "approval_denied",
            roundsUsed: round,
            finalText: "",
            trace,
            errorMessage: result.error ?? `Approval denied for tool '${call.name}'.`,
            isDryRunStub: transport.isDryRunStub,
          };
        }
      }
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
