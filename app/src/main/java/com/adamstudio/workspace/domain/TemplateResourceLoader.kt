package com.adamstudio.workspace.domain

import java.util.concurrent.ConcurrentHashMap

internal object TemplateResourceLoader {
    private val cache = ConcurrentHashMap<String, String>()

    fun load(relativePath: String, replacements: Map<String, String> = emptyMap()): String {
        val cleanPath = relativePath.trimStart('/')
        val raw = cache.getOrPut(cleanPath) {
            val stream = TemplateResourceLoader::class.java.classLoader
                ?.getResourceAsStream("templates/$cleanPath")
                ?: error("Missing template resource: templates/$cleanPath")
            stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
        if (replacements.isEmpty()) return raw
        var out = raw
        replacements.forEach { (key, value) ->
            out = out.replace("{{$key}}", value)
        }
        return out
    }
}
