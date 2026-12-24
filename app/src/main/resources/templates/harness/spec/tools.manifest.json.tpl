{
  "harness": "{{SLUG}}",
  "version": "0.1.0",
  "tools": [
    {
      "name": "inspect_status",
      "description": "Read-only inspection of current workspace notes.",
      "readOnly": true,
      "mutating": false,
      "inputSchema": {
        "type": "object",
        "required": ["key"],
        "properties": {
          "key": { "type": "string" }
        }
      }
    },
    {
      "name": "save_note",
      "description": "Mutating tool that saves a note under a named key.",
      "readOnly": false,
      "mutating": true,
      "inputSchema": {
        "type": "object",
        "required": ["key", "value"],
        "properties": {
          "key": { "type": "string" },
          "value": { "type": "string" }
        }
      }
    }
  ]
}
