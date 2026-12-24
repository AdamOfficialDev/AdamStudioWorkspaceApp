import type { AgentMessage, ModelTransport, ModelTurnResponse } from "./contracts.js";

export type StubRoundHandler = (params: {
  systemPrompt: string;
  messages: AgentMessage[];
  round: number;
  toolNames: string[];
}) => Promise<ModelTurnResponse> | ModelTurnResponse;

/**
 * Deterministic stub transport for offline/VM dry-run verification.
 * Always declares isDryRunStub = true so callers never mistake stub runs for live LLM calls.
 */
export class DryRunStubTransport implements ModelTransport {
  readonly isDryRunStub = true;
  private readonly handler: StubRoundHandler;

  constructor(handler: StubRoundHandler) {
    this.handler = handler;
  }

  async generateTurn(params: {
    systemPrompt: string;
    messages: AgentMessage[];
    round: number;
    toolNames: string[];
  }): Promise<ModelTurnResponse> {
    return await this.handler(params);
  }
}

/**
 * Live transport placeholder guard: fails honestly when no provider endpoint/API key is configured.
 * Configure MODEL_API_KEY via environment variables and bind your chosen SDK here.
 */
export function requireLiveApiKey(envVarName = "MODEL_API_KEY"): string {
  const key = process.env[envVarName]?.trim() ?? "";
  if (!key) {
    throw new Error(`Missing environment variable ${envVarName} for live model transport.`);
  }
  return key;
}
