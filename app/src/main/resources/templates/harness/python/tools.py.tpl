from typing import Any, Dict, List, Optional, Tuple

from .contracts import HarnessTool, ToolContext, ToolResult
from .guards import validate_args


def create_notes_tools(
    notes_store: Optional[Dict[str, str]] = None,
) -> Tuple[HarnessTool, HarnessTool]:
    store = notes_store if notes_store is not None else {}

    def _inspect_status(args: Dict[str, Any], _ctx: ToolContext) -> ToolResult:
        key = str(args.get("key", "")).strip()
        if not key:
            return ToolResult(ok=False, error="key must be non-empty")
        return ToolResult(
            ok=True,
            output={"key": key, "exists": key in store, "value": store.get(key)},
        )

    def _save_note(args: Dict[str, Any], _ctx: ToolContext) -> ToolResult:
        key = str(args.get("key", "")).strip()
        value = str(args.get("value", ""))
        if not key:
            return ToolResult(ok=False, error="key must be non-empty")
        store[key] = value
        return ToolResult(ok=True, output={"saved": True, "key": key, "length": len(value)})

    inspect_status_tool = HarnessTool(
        name="inspect_status",
        description="Read-only inspection of current workspace notes.",
        is_read_only=True,
        is_mutating=False,
        input_schema={"required": ["key"], "properties": {"key": {"type": "string"}}},
        execute=_inspect_status,
    )

    save_note_tool = HarnessTool(
        name="save_note",
        description="Mutating tool that saves a note under a key.",
        is_read_only=False,
        is_mutating=True,
        input_schema={
            "required": ["key", "value"],
            "properties": {"key": {"type": "string"}, "value": {"type": "string"}},
        },
        execute=_save_note,
    )

    return inspect_status_tool, save_note_tool


class ToolRegistry:
    def __init__(self, initial_tools: Optional[List[HarnessTool]] = None) -> None:
        self._tools: Dict[str, HarnessTool] = {}
        for tool in initial_tools or []:
            self.register_tool(tool)

    def register_tool(self, tool: HarnessTool) -> None:
        if tool.is_read_only and tool.is_mutating:
            raise ValueError(f"Tool '{tool.name}' cannot be both read_only and mutating.")
        self._tools[tool.name] = tool

    def find(self, name: str) -> Optional[HarnessTool]:
        return self._tools.get(name)

    def names(self) -> List[str]:
        return list(self._tools.keys())

    def execute_safely(self, name: str, args: Dict[str, Any], ctx: ToolContext) -> ToolResult:
        tool = self._tools.get(name)
        if tool is None:
            return ToolResult(ok=False, error=f"Unknown tool: {name}")
        valid, err = validate_args(tool, args)
        if not valid:
            return ToolResult(ok=False, error=err)
        if tool.is_mutating and ctx.autonomy_profile == "read_only":
            return ToolResult(
                ok=False,
                error=f"Tool '{tool.name}' blocked under read_only autonomy profile.",
            )
        if tool.is_mutating and ctx.autonomy_profile == "sandbox_with_approval":
            approved = False
            if ctx.request_approval is not None:
                try:
                    approved = ctx.request_approval(tool.name, args) is True
                except Exception as exc:
                    return ToolResult(
                        ok=False,
                        approval_denied=True,
                        error=f"Approval callback failed for tool '{tool.name}': {exc}",
                    )
            if not approved:
                return ToolResult(
                    ok=False,
                    approval_denied=True,
                    error=f"Approval denied for mutating tool '{tool.name}'.",
                )
        try:
            return tool.execute(args, ctx)
        except Exception as exc:
            return ToolResult(ok=False, error=f"Tool '{tool.name}' failed: {exc}")


def create_default_tool_registry() -> ToolRegistry:
    inspect_tool, save_tool = create_notes_tools()
    return ToolRegistry([inspect_tool, save_tool])
