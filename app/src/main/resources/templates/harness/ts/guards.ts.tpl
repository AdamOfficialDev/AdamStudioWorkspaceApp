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
  private readonly windowSize: number;
  private lastSignature = "";
  private repeatCount = 0;
  private readonly history: string[] = [];

  constructor(threshold = 3) {
    this.threshold = Math.max(2, threshold);
    this.windowSize = this.threshold * 2;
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

    // 1. Consecutive identical turn detection
    if (sig === this.lastSignature) {
      this.repeatCount += 1;
    } else {
      this.lastSignature = sig;
      this.repeatCount = 1;
    }
    if (this.repeatCount >= this.threshold) {
      return true;
    }

    // 2. Sliding-window frequency check (catches A -> B -> A -> B ping-pong loops)
    this.history.push(sig);
    if (this.history.length > this.windowSize) {
      this.history.shift();
    }
    let windowMatches = 0;
    for (const item of this.history) {
      if (item === sig) windowMatches += 1;
    }
    return windowMatches >= this.threshold;
  }

  reset(): void {
    this.lastSignature = "";
    this.repeatCount = 0;
    this.history.length = 0;
  }
}

export function stableJson(value: unknown, seen = new WeakSet<object>()): string {
  if (value === null) return "null";
  if (value === undefined) return "null";
  if (typeof value === "bigint") return JSON.stringify(`${value.toString()}n`);
  if (typeof value === "symbol" || typeof value === "function") return JSON.stringify(String(value));
  if (typeof value === "number") return Number.isFinite(value) ? String(value) : JSON.stringify(String(value));
  if (typeof value !== "object") return JSON.stringify(value);

  if (value instanceof Date) return JSON.stringify(value.toISOString());
  if (seen.has(value)) return '"[Circular]"';
  seen.add(value);
  try {
    if (Array.isArray(value)) {
      return `[${value.map((item) => stableJson(item, seen)).join(",")}]`;
    }
    if (value instanceof Set) {
      const items = [...value].map((item) => stableJson(item, seen)).sort();
      return `{"$set":[${items.join(",")}]}`;
    }
    if (value instanceof Map) {
      const pairs = [...value.entries()]
        .map(([k, v]) => [stableJson(k, seen), stableJson(v, seen)] as const)
        .sort(([a], [b]) => a.localeCompare(b))
        .map(([k, v]) => `[${k},${v}]`);
      return `{"$map":[${pairs.join(",")}]}`;
    }
    const entries = Object.entries(value as Record<string, unknown>)
      .filter(([, v]) => v !== undefined)
      .sort(([a], [b]) => a.localeCompare(b))
      .map(([k, v]) => `${JSON.stringify(k)}:${stableJson(v, seen)}`);
    return `{${entries.join(",")}}`;
  } finally {
    seen.delete(value);
  }
}
