package com.adamstudio.workspace.domain

internal object HarnessStarterTemplates {

    val TEMPLATE_IDS: Set<String> = setOf(
        "ts-agent-harness",
        "python-agent-harness",
        "spec-only-harness",
    )

    fun isHarnessTemplate(templateId: String): Boolean =
        normalizeHarnessTemplateId(templateId) in TEMPLATE_IDS

    fun normalizeHarnessTemplateId(raw: String): String = when (raw.trim().lowercase()) {
        "ts-agent-harness", "ts-harness", "node-harness", "typescript-harness", "agent-harness-ts" -> "ts-agent-harness"
        "python-agent-harness", "py-harness", "python-harness", "agent-harness-py", "agent-harness-python" -> "python-agent-harness"
        "spec-only-harness", "spec-harness", "harness-spec", "portable-spec" -> "spec-only-harness"
        else -> raw.trim().lowercase()
    }

    fun buildFiles(
        templateId: String,
        title: String,
        slug: String,
    ): Map<String, String> {
        val tokens = mapOf(
            "TITLE" to title,
            "SLUG" to slug,
        )
        return when (normalizeHarnessTemplateId(templateId)) {
            "ts-agent-harness" -> linkedMapOf(
                "package.json" to TemplateResourceLoader.load("harness/ts/package.json.tpl", tokens),
                "tsconfig.json" to TemplateResourceLoader.load("harness/ts/tsconfig.json.tpl", tokens),
                "README.md" to TemplateResourceLoader.load("harness/ts/README.md.tpl", tokens),
                "src/contracts.ts" to TemplateResourceLoader.load("harness/ts/contracts.ts.tpl", tokens),
                "src/guards.ts" to TemplateResourceLoader.load("harness/ts/guards.ts.tpl", tokens),
                "src/tools.ts" to TemplateResourceLoader.load("harness/ts/tools.ts.tpl", tokens),
                "src/transport.ts" to TemplateResourceLoader.load("harness/ts/transport.ts.tpl", tokens),
                "src/loop.ts" to TemplateResourceLoader.load("harness/ts/loop.ts.tpl", tokens),
                "src/dry-run.ts" to TemplateResourceLoader.load("harness/ts/dry-run.ts.tpl", tokens),
                "AGENT_HARNESS.md" to TemplateResourceLoader.load("harness/ts/AGENT_HARNESS.md.tpl", tokens),
                ".env.example" to TemplateResourceLoader.load("harness/ts/env.example.tpl", tokens),
                ".gitignore" to "node_modules/\ndist/\n.env\n",
            )
            "python-agent-harness" -> linkedMapOf(
                "pyproject.toml" to TemplateResourceLoader.load("harness/python/pyproject.toml.tpl", tokens),
                "requirements.txt" to "# Add runtime dependencies here as needed (stdlib works out of the box for dry-run).\n",
                "README.md" to TemplateResourceLoader.load("harness/python/README.md.tpl", tokens),
                "harness/__init__.py" to "from .loop import run_agent_loop\n\n__all__ = [\"run_agent_loop\"]\n",
                "harness/contracts.py" to TemplateResourceLoader.load("harness/python/contracts.py.tpl", tokens),
                "harness/guards.py" to TemplateResourceLoader.load("harness/python/guards.py.tpl", tokens),
                "harness/tools.py" to TemplateResourceLoader.load("harness/python/tools.py.tpl", tokens),
                "harness/transport.py" to TemplateResourceLoader.load("harness/python/transport.py.tpl", tokens),
                "harness/loop.py" to TemplateResourceLoader.load("harness/python/loop.py.tpl", tokens),
                "tests/test_dry_run.py" to TemplateResourceLoader.load("harness/python/test_dry_run.py.tpl", tokens),
                "AGENT_HARNESS.md" to TemplateResourceLoader.load("harness/python/AGENT_HARNESS.md.tpl", tokens),
                ".env.example" to TemplateResourceLoader.load("harness/python/env.example.tpl", tokens),
                ".gitignore" to "__pycache__/\n.pytest_cache/\n.venv/\n.env\n",
            )
            "spec-only-harness" -> linkedMapOf(
                "README.md" to TemplateResourceLoader.load("harness/spec/README.md.tpl", tokens),
                "AGENT_HARNESS.md" to TemplateResourceLoader.load("harness/spec/AGENT_HARNESS.md.tpl", tokens),
                "harness.schema.json" to TemplateResourceLoader.load("harness/spec/harness.schema.json.tpl", tokens),
                "tools.manifest.json" to TemplateResourceLoader.load("harness/spec/tools.manifest.json.tpl", tokens),
                "eval-scenarios.json" to TemplateResourceLoader.load("harness/spec/eval-scenarios.json.tpl", tokens),
            )
            else -> emptyMap()
        }
    }
}
