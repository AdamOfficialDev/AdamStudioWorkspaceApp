import type { HarnessTool, ToolCall } from "./contracts.js";

export interface ValidationResult {
  ok: boolean;
  error?: string;
}

export function validateArgs(
  tool: HarnessTool,
  args: Record<string, unknown>,
): ValidationResult {
  for (const field of tool.inputSchema.required) {
    if (!(field in args) || args[field] === undefined || args[field] === null) {
      return { ok: false, error: `Missing required argument '${field}' for tool '${tool.name}'.` };
    }
  }
  for (const [key, spec] of Object.entries(tool.inputSchema.properties)) {
    if (!(key in args) || args[key] === undefined) continue;
    const value = args[key];
    const valid =
      (spec.type === "string" && typeof value === "string") ||
      (spec.type === "number" && typeof value === "number" && Number.isFinite(value)) ||
      (spec.type === "integer" && typeof value === "number" && Number.isInteger(value)) ||
      (spec.type === "boolean" && typeof value === "boolean") ||
      (spec.type === "array" && Array.isArray(value)) ||
      (spec.type === "object" && typeof value === "object" && value !== null && !Array.isArray(value));
    if (!valid) {
      return { ok: false, error: `Invalid type for '${key}' in tool '${tool.name}': expected ${spec.type}.` };
    }
    if (spec.enum && !spec.enum.includes(value as string | number | boolean)) {
      return { ok: false, error: `Invalid value for '${key}' in tool '${tool.name}': expected one of [${spec.enum.join(", ")}].` };
    }
  }
  return { ok: true };
}

export class DoomLoopGuard {
  private readonly threshold: number;
  private lastSignature = "";
  private repeatCount = 0;

  constructor(threshold = 3) {
    this.threshold = Math.max(2, threshold);
  }

  recordAndCheck(calls: ToolCall[]): boolean {
    if (calls.length === 0) {
      this.reset();
      return false;
    }
    const sig = calls
      .map((c) => `${c.name}:${stableJson(c.args)}`)
      .sort()
      .join("|");
    if (sig === this.lastSignature) {
      this.repeatCount += 1;
    } else {
      this.lastSignature = sig;
      this.repeatCount = 1;
    }
    return this.repeatCount >= this.threshold;
  }

  reset(): void {
    this.lastSignature = "";
    this.repeatCount = 0;
  }
}

function stableJson(value: unknown, seen = new WeakSet<object>()): string {
  if (Array.isArray(value)) {
    if (seen.has(value)) return '"[Circular]"';
    seen.add(value);
    const body = `[${value.map((item) => stableJson(item, seen)).join(",")}]`;
    seen.delete(value);
    return body;
  }
  if (typeof value === "object" && value !== null) {
    if (seen.has(value)) return '"[Circular]"';
    seen.add(value);
    const entries = Object.entries(value as Record<string, unknown>)
      .sort(([a], [b]) => a.localeCompare(b))
      .map(([k, v]) => `${JSON.stringify(k)}:${stableJson(v, seen)}`);
    seen.delete(value);
    return `{${entries.join(",")}}`;
  }
  return JSON.stringify(value);
}
