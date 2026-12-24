{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "title": "{{TITLE}} Harness Contract",
  "type": "object",
  "required": ["name", "autonomyProfile", "maxRounds", "doomLoopThreshold", "tools"],
  "properties": {
    "name": { "type": "string", "default": "{{SLUG}}" },
    "autonomyProfile": {
      "type": "string",
      "enum": ["read_only", "workspace_tools", "sandbox_with_approval"]
    },
    "maxRounds": { "type": "integer", "minimum": 1, "maximum": 100, "default": 12 },
    "doomLoopThreshold": { "type": "integer", "minimum": 2, "maximum": 10, "default": 3 },
    "tools": {
      "type": "array",
      "items": {
        "type": "object",
        "required": ["name", "readOnly", "mutating", "inputSchema"],
        "properties": {
          "name": { "type": "string" },
          "readOnly": { "type": "boolean" },
          "mutating": { "type": "boolean" },
          "inputSchema": { "type": "object" }
        }
      }
    }
  }
}
