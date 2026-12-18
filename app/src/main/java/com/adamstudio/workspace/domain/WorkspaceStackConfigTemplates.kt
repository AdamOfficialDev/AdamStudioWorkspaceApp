package com.adamstudio.workspace.domain

internal const val DEFAULT_NODE_GITIGNORE: String = """node_modules/
dist/
build/
.env
.env.local
.DS_Store
"""

internal fun modernViteReactConfigTs(
    port: Int,
    apiProxyPort: Int? = null,
    useTailwindVitePlugin: Boolean = true,
): String {
    val proxyBlock = if (apiProxyPort != null) {
        """,
    proxy: {
      '/api': {
        target: 'http://127.0.0.1:$apiProxyPort',
        changeOrigin: true,
      },
    }"""
    } else {
        ""
    }
    val tailwindImport = if (useTailwindVitePlugin) "import tailwindcss from '@tailwindcss/vite';\n" else ""
    val pluginsList = if (useTailwindVitePlugin) "[react(), tailwindcss()]" else "[react()]"
    return TemplateResourceLoader.load(
        "web/vite-react.config.ts.tpl",
        mapOf(
            "TAILWIND_IMPORT" to tailwindImport,
            "PLUGINS_LIST" to pluginsList,
            "PORT" to port.toString(),
            "PROXY_BLOCK" to proxyBlock,
        ),
    )
}

internal fun modernCnHelperTs(): String = """import { clsx, type ClassValue } from 'clsx';
import { twMerge } from 'tailwind-merge';

export function cn(...inputs: ClassValue[]) {
  return twMerge(clsx(inputs));
}
"""

internal fun modernTailwindConfigJs(contentGlobs: String): String =
    TemplateResourceLoader.load(
        "web/tailwind.config.js.tpl",
        mapOf("CONTENT_GLOBS" to contentGlobs),
    )

internal fun modernUiPrimitivesMap(): Map<String, String> = linkedMapOf(
    "src/components/ui/Button.tsx" to TemplateResourceLoader.load("web/ui/Button.tsx.tpl"),
    "src/components/ui/Card.tsx" to TemplateResourceLoader.load("web/ui/Card.tsx.tpl"),
    "src/components/ui/Badge.tsx" to TemplateResourceLoader.load("web/ui/Badge.tsx.tpl"),
    "src/components/ui/Input.tsx" to TemplateResourceLoader.load("web/ui/Input.tsx.tpl"),
    "src/components/ui/Select.tsx" to TemplateResourceLoader.load("web/ui/Select.tsx.tpl"),
    "src/components/ui/Tabs.tsx" to TemplateResourceLoader.load("web/ui/Tabs.tsx.tpl"),
    "src/components/ui/Textarea.tsx" to TemplateResourceLoader.load("web/ui/Textarea.tsx.tpl"),
    "src/components/ui/Switch.tsx" to TemplateResourceLoader.load("web/ui/Switch.tsx.tpl"),
    "src/components/ui/Skeleton.tsx" to TemplateResourceLoader.load("web/ui/Skeleton.tsx.tpl"),
    "src/components/ui/Dialog.tsx" to TemplateResourceLoader.load("web/ui/Dialog.tsx.tpl"),
)

internal fun modernThemeHookTs(): String = TemplateResourceLoader.load("web/useTheme.ts.tpl")
