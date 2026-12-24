export type AutonomyProfile = "read_only" | "workspace_tools" | "sandbox_with_approval";

export type StopReason =
  | "completed"
  | "max_rounds"
  | "doom_loop"
  | "error"
  | "approval_denied";

export interface ToolCall {
  id: string;
  name: string;
  args: Record<string, unknown>;
}

export interface ToolResult {
  ok: boolean;
  output: Record<string, unknown>;
  error?: string;
  approvalDenied?: boolean;
}

export interface ToolContext {
  autonomyProfile: AutonomyProfile;
  requestApproval?: (toolName: string, args: Record<string, unknown>) => Promise<boolean>;
}

export interface SchemaPropertySpec {
  type: "string" | "number" | "integer" | "boolean" | "object" | "array";
  enum?: readonly (string | number | boolean)[];
}

export interface HarnessTool {
  name: string;
  description: string;
  isReadOnly: boolean;
  isMutating: boolean;
  inputSchema: {
    required: string[];
    properties: Record<string, SchemaPropertySpec>;
  };
  execute: (args: Record<string, unknown>, ctx: ToolContext) => Promise<ToolResult>;
}

export interface AgentMessage {
  role: "system" | "user" | "assistant" | "tool";
  content: string;
  toolCalls?: ToolCall[];
  toolName?: string;
  toolCallId?: string;
}

export interface ModelTurnResponse {
  text: string;
  toolCalls: ToolCall[];
  finishReason?: string;
}

export interface ModelTransport {
  readonly isDryRunStub: boolean;
  generateTurn: (params: {
    systemPrompt: string;
    messages: AgentMessage[];
    round: number;
    toolNames: string[];
  }) => Promise<ModelTurnResponse>;
}

export interface ToolTraceEntry {
  round: number;
  toolName: string;
  isReadOnly: boolean;
  ok: boolean;
  durationMs: number;
  error?: string;
}

export interface AgentRunResult {
  ok: boolean;
  stopReason: StopReason;
  roundsUsed: number;
  finalText: string;
  trace: ToolTraceEntry[];
  errorMessage?: string;
  isDryRunStub: boolean;
}

export interface LoopOptions {
  systemPrompt: string;
  userPrompt: string;
  maxRounds: number;
  doomLoopThreshold: number;
  autonomyProfile: AutonomyProfile;
  onApprovalDenied?: "continue" | "stop";
  requestApproval?: (toolName: string, args: Record<string, unknown>) => Promise<boolean>;
}
