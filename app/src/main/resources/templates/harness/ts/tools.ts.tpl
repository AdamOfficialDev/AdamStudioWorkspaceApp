import type { HarnessTool, ToolContext, ToolResult } from "./contracts.js";
import { validateArgs } from "./guards.js";

export function createNotesTools(notesStore = new Map<string, string>()): {
  inspectStatusTool: HarnessTool;
  saveNoteTool: HarnessTool;
} {
  const inspectStatusTool: HarnessTool = {
    name: "inspect_status",
    description: "Read-only inspection of current workspace notes and agent state.",
    isReadOnly: true,
    isMutating: false,
    inputSchema: {
      required: ["key"],
      properties: {
        key: { type: "string" },
      },
    },
    async execute(args: Record<string, unknown>): Promise<ToolResult> {
      const key = String(args.key ?? "").trim();
      if (!key) {
        return { ok: false, output: {}, error: "key must be non-empty" };
      }
      return {
        ok: true,
        output: { key, exists: notesStore.has(key), value: notesStore.get(key) ?? null },
      };
    },
  };

  const saveNoteTool: HarnessTool = {
    name: "save_note",
    description: "Mutating tool that persists a note under a named key.",
    isReadOnly: false,
    isMutating: true,
    inputSchema: {
      required: ["key", "value"],
      properties: {
        key: { type: "string" },
        value: { type: "string" },
      },
    },
    async execute(args: Record<string, unknown>): Promise<ToolResult> {
      const key = String(args.key ?? "").trim();
      const value = String(args.value ?? "");
      if (!key) {
        return { ok: false, output: {}, error: "key must be non-empty" };
      }
      notesStore.set(key, value);
      return { ok: true, output: { saved: true, key, length: value.length } };
    },
  };

  return { inspectStatusTool, saveNoteTool };
}

export class ToolRegistry {
  private readonly tools = new Map<string, HarnessTool>();

  constructor(initialTools: HarnessTool[] = []) {
    for (const tool of initialTools) {
      this.registerTool(tool);
    }
  }

  registerTool(tool: HarnessTool): void {
    if (tool.isReadOnly && tool.isMutating) {
      throw new Error(`Tool '${tool.name}' cannot be both readOnly and mutating.`);
    }
    this.tools.set(tool.name, tool);
  }

  find(name: string): HarnessTool | undefined {
    return this.tools.get(name);
  }

  names(): string[] {
    return [...this.tools.keys()];
  }

  async executeSafely(
    name: string,
    args: Record<string, unknown>,
    ctx: ToolContext,
  ): Promise<ToolResult> {
    const tool = this.tools.get(name);
    if (!tool) {
      return { ok: false, output: {}, error: `Unknown tool: ${name}` };
    }
    const validation = validateArgs(tool, args);
    if (!validation.ok) {
      return { ok: false, output: {}, error: validation.error };
    }
    if (tool.isMutating && ctx.autonomyProfile === "read_only") {
      return {
        ok: false,
        output: {},
        error: `Tool '${tool.name}' blocked under read_only autonomy profile.`,
      };
    }
    if (tool.isMutating && ctx.autonomyProfile === "sandbox_with_approval") {
      let approved = false;
      if (ctx.requestApproval) {
        try {
          approved = (await ctx.requestApproval(tool.name, args)) === true;
        } catch (err) {
          const message = err instanceof Error ? err.message : String(err);
          return {
            ok: false,
            output: {},
            approvalDenied: true,
            error: `Approval callback failed for tool '${tool.name}': ${message}`,
          };
        }
      }
      if (!approved) {
        return {
          ok: false,
          output: {},
          approvalDenied: true,
          error: `Approval denied for mutating tool '${tool.name}'.`,
        };
      }
    }
    try {
      return await tool.execute(args, ctx);
    } catch (err) {
      const message = err instanceof Error ? err.message : String(err);
      return { ok: false, output: {}, error: `Tool '${tool.name}' failed: ${message}` };
    }
  }
}

export function createDefaultToolRegistry(): ToolRegistry {
  const { inspectStatusTool, saveNoteTool } = createNotesTools();
  return new ToolRegistry([inspectStatusTool, saveNoteTool]);
}
