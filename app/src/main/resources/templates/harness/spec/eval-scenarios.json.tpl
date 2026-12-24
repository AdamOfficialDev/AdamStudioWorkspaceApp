{
  "scenarios": [
    {
      "id": "happy_path_rw_split",
      "description": "Read-only inspect runs safely alongside mutating save_note and finishes with stopReason=completed.",
      "expectedStopReason": "completed"
    },
    {
      "id": "schema_validation_honesty",
      "description": "Missing required argument returns ok=false with explicit error message instead of crashing or mocking success.",
      "expectedToolOk": false
    },
    {
      "id": "doom_loop_termination",
      "description": "Repeating identical tool call reaches doomLoopThreshold and halts with stopReason=doom_loop.",
      "expectedStopReason": "doom_loop"
    },
    {
      "id": "autonomy_governance",
      "description": "Mutating tools fail closed under read_only profile or denied sandbox_with_approval callback.",
      "expectedToolOk": false
    },
    {
      "id": "max_rounds_cutoff",
      "description": "Loop halts deterministically with stopReason=max_rounds when iteration budget is exhausted.",
      "expectedStopReason": "max_rounds"
    }
  ]
}
