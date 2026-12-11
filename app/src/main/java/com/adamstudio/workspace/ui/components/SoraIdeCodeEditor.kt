package com.adamstudio.workspace.ui.components

import android.content.Context
import android.graphics.Typeface
import android.view.ViewGroup
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.res.ResourcesCompat
import com.adamstudio.workspace.R
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.StudioColors
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.lang.EmptyLanguage
import io.github.rosemoe.sora.langs.textmate.TextMateColorScheme
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.langs.textmate.registry.model.ThemeModel
import io.github.rosemoe.sora.langs.textmate.registry.provider.AssetsFileResolver
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.EditorSearcher
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import org.eclipse.tm4e.core.registry.IThemeSource

private object StudioSoraTextMateManager {
    @Volatile
    private var initialized = false

    fun ensureInitialized(context: Context): Boolean {
        if (initialized) return true
        return synchronized(this) {
            if (initialized) return@synchronized true
            runCatching {
                val appCtx = context.applicationContext
                FileProviderRegistry.getInstance().addFileProvider(
                    AssetsFileResolver(appCtx.assets),
                )
                val themeRegistry = ThemeRegistry.getInstance()
                val themePath = "textmate/adam_obsidian.json"
                val themeStream: java.io.InputStream? =
                    FileProviderRegistry.getInstance().tryGetInputStream(themePath)
                themeStream?.use { stream ->
                    val model = ThemeModel(
                        IThemeSource.fromInputStream(stream, themePath, null),
                        "adam_obsidian",
                    )
                    model.isDark = true
                    themeRegistry.loadTheme(model)
                }
                themeRegistry.setTheme("adam_obsidian")
                GrammarRegistry.getInstance().loadGrammars("textmate/languages.json")
                initialized = true
                true
            }.getOrDefault(false)
        }
    }

    fun resolveScopeName(language: String): String? {
        return when (language.trim().lowercase()) {
            "ts", "tsx", "typescript", "js", "jsx", "javascript", "mjs", "cjs" -> "source.ts"
            "kt", "kts", "kotlin", "java", "groovy", "gradle" -> "source.kotlin"
            "py", "python", "pyw" -> "source.python"
            "html", "htm", "svg", "xml", "xhtml" -> "text.html.basic"
            "css", "scss", "less" -> "source.css"
            "json", "jsonc", "toml", "yaml", "yml" -> "source.json"
            "md", "markdown", "mdx" -> "text.html.markdown"
            "sh", "bash", "zsh", "shell", "shellscript", "env" -> "source.shell"
            else -> null
        }
    }
}

@Composable
fun SoraIdeCodeEditor(
    value: String,
    onValueChange: (String) -> Unit,
    language: String,
    modifier: Modifier = Modifier,
    readOnly: Boolean = false,
    accentColor: Color = LocalStudioColors.current.primary,
    editorTestTag: String? = null,
) {
    val context = LocalContext.current
    val colors = LocalStudioColors.current
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    var wordWrap by remember { mutableStateOf(false) }
    var showSearchBar by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var replaceQuery by remember { mutableStateOf("") }
    var editorInstance by remember { mutableStateOf<CodeEditor?>(null) }
    var lastInternalText by remember { mutableStateOf(value) }

    val textMateReady = remember(context) {
        StudioSoraTextMateManager.ensureInitialized(context)
    }
    val resolvedScope = remember(language) {
        StudioSoraTextMateManager.resolveScopeName(language)
    }

    LaunchedEffect(editorInstance, value) {
        val editor = editorInstance ?: return@LaunchedEffect
        if (value != lastInternalText && editor.text.toString() != value) {
            lastInternalText = value
            editor.setText(value)
        }
    }

    LaunchedEffect(editorInstance, colors, accentColor, textMateReady) {
        val editor = editorInstance ?: return@LaunchedEffect
        applyStudioScheme(editor, colors, accentColor, useTextMate = textMateReady)
    }

    LaunchedEffect(editorInstance, resolvedScope, textMateReady) {
        val editor = editorInstance ?: return@LaunchedEffect
        applyEditorLanguage(editor, resolvedScope, textMateReady)
    }

    LaunchedEffect(editorInstance, wordWrap, readOnly) {
        val editor = editorInstance ?: return@LaunchedEffect
        editor.isWordwrap = wordWrap
        editor.isEditable = !readOnly
    }

    LaunchedEffect(editorInstance, searchQuery, showSearchBar) {
        val editor = editorInstance ?: return@LaunchedEffect
        if (!showSearchBar || searchQuery.isEmpty()) {
            runCatching { editor.searcher.stopSearch() }
        } else {
            runCatching {
                editor.searcher.search(
                    searchQuery,
                    EditorSearcher.SearchOptions(false, false),
                )
            }
        }
    }

    DisposableEffect(editorInstance) {
        onDispose {
            runCatching { editorInstance?.release() }
        }
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.codeBackground,
        border = BorderStroke(1.dp, colors.border),
        modifier = modifier
            .fillMaxWidth()
            .then(if (editorTestTag != null) Modifier.testTag(editorTestTag) else Modifier),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Sora Pro Quick Toolbar: Language Badge, Undo, Redo, WordWrap, Find & Replace
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.cardElevated)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = accentColor.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.3f)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (textMateReady && resolvedScope != null) {
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .background(colors.emerald, CircleShape),
                            )
                        }
                        Text(
                            text = "SORA • ${language.ifBlank { "txt" }.uppercase()}",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = accentColor,
                        )
                    }
                }

                if (!readOnly) {
                    SoraMiniActionButton(
                        icon = Icons.AutoMirrored.Filled.Undo,
                        contentDescription = "Undo",
                        onClick = { runCatching { editorInstance?.undo() } },
                    )
                    SoraMiniActionButton(
                        icon = Icons.AutoMirrored.Filled.Redo,
                        contentDescription = "Redo",
                        onClick = { runCatching { editorInstance?.redo() } },
                    )
                }

                SoraMiniActionButton(
                    icon = Icons.AutoMirrored.Filled.WrapText,
                    contentDescription = "Word Wrap",
                    active = wordWrap,
                    accent = accentColor,
                    onClick = { wordWrap = !wordWrap },
                )

                SoraMiniActionButton(
                    icon = Icons.Filled.Search,
                    contentDescription = "Cari & Ganti",
                    active = showSearchBar,
                    accent = accentColor,
                    onClick = { showSearchBar = !showSearchBar },
                )
            }

            AnimatedVisibility(visible = showSearchBar) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.card)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = colors.background,
                            border = BorderStroke(1.dp, colors.border),
                            modifier = Modifier.weight(1f),
                        ) {
                            Box(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                                if (searchQuery.isEmpty()) {
                                    Text("Cari di file…", style = MaterialTheme.typography.labelSmall, color = colors.mutedForeground)
                                }
                                BasicTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = JetBrainsMonoFontFamily,
                                        color = colors.foreground,
                                    ),
                                    cursorBrush = SolidColor(accentColor),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                        SoraMiniActionButton(
                            icon = Icons.Filled.KeyboardArrowUp,
                            contentDescription = "Sebelumnya",
                            onClick = { runCatching { editorInstance?.searcher?.gotoPrevious() } },
                        )
                        SoraMiniActionButton(
                            icon = Icons.Filled.KeyboardArrowDown,
                            contentDescription = "Berikutnya",
                            onClick = { runCatching { editorInstance?.searcher?.gotoNext() } },
                        )
                        SoraMiniActionButton(
                            icon = Icons.Filled.Close,
                            contentDescription = "Tutup pencarian",
                            onClick = {
                                showSearchBar = false
                                searchQuery = ""
                            },
                        )
                    }
                    if (!readOnly) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = colors.background,
                                border = BorderStroke(1.dp, colors.border),
                                modifier = Modifier.weight(1f),
                            ) {
                                Box(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                                    if (replaceQuery.isEmpty()) {
                                        Text("Ganti dengan…", style = MaterialTheme.typography.labelSmall, color = colors.mutedForeground)
                                    }
                                    BasicTextField(
                                        value = replaceQuery,
                                        onValueChange = { replaceQuery = it },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = JetBrainsMonoFontFamily,
                                            color = colors.foreground,
                                        ),
                                        cursorBrush = SolidColor(accentColor),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                            StudioInteractiveSurface(
                                onClick = {
                                    if (searchQuery.isNotEmpty()) {
                                        runCatching { editorInstance?.searcher?.replaceCurrentMatch(replaceQuery) }
                                    }
                                },
                                shape = RoundedCornerShape(8.dp),
                                color = accentColor.copy(alpha = 0.14f),
                                borderColor = accentColor.copy(alpha = 0.38f),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(Icons.Filled.FindReplace, null, tint = accentColor, modifier = Modifier.size(13.dp))
                                    Text("Replace", style = MaterialTheme.typography.labelSmall, color = accentColor, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = colors.border.copy(alpha = 0.7f))

            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                factory = { ctx ->
                    StudioSoraTextMateManager.ensureInitialized(ctx)
                    val monoTypeface = runCatching { ResourcesCompat.getFont(ctx, R.font.jetbrains_mono) }
                        .getOrNull() ?: Typeface.MONOSPACE
                    CodeEditor(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        typefaceText = monoTypeface
                        typefaceLineNumber = monoTypeface
                        setTextSize(12.5f)
                        isLineNumberEnabled = true
                        setPinLineNumber(true)
                        isWordwrap = wordWrap
                        isEditable = !readOnly
                        tabWidth = 2
                        applyStudioScheme(this, colors, accentColor, useTextMate = textMateReady)
                        applyEditorLanguage(this, resolvedScope, textMateReady)
                        lastInternalText = value
                        setText(value)
                        subscribeEvent(ContentChangeEvent::class.java) { _, _ ->
                            val current = text.toString()
                            if (current != lastInternalText) {
                                lastInternalText = current
                                latestOnValueChange(current)
                            }
                        }
                        editorInstance = this
                    }
                },
                update = { editor ->
                    editorInstance = editor
                },
            )
        }
    }
}

@Composable
private fun SoraMiniActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    active: Boolean = false,
    accent: Color = LocalStudioColors.current.primary,
    onClick: () -> Unit,
) {
    val colors = LocalStudioColors.current
    StudioInteractiveSurface(
        onClick = onClick,
        shape = RoundedCornerShape(7.dp),
        color = if (active) accent.copy(alpha = 0.16f) else colors.secondary,
        borderColor = if (active) accent.copy(alpha = 0.45f) else colors.border,
        pressedScale = 0.92f,
        modifier = Modifier.size(34.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (active) accent else colors.foreground,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

private fun applyEditorLanguage(
    editor: CodeEditor,
    scopeName: String?,
    useTextMate: Boolean,
) {
    val targetLang = if (useTextMate && scopeName != null) {
        runCatching { TextMateLanguage.create(scopeName, true) }.getOrElse { EmptyLanguage() }
    } else {
        EmptyLanguage()
    }
    runCatching {
        editor.setEditorLanguage(targetLang)
    }
}

private fun applyStudioScheme(
    editor: CodeEditor,
    colors: StudioColors,
    accentColor: Color,
    useTextMate: Boolean,
) {
    val scheme: EditorColorScheme = if (useTextMate) {
        runCatching {
            TextMateColorScheme.create(ThemeRegistry.getInstance())
        }.getOrElse { EditorColorScheme() }
    } else {
        EditorColorScheme()
    }
    scheme.setColor(EditorColorScheme.WHOLE_BACKGROUND, colors.codeBackground.toArgb())
    scheme.setColor(EditorColorScheme.LINE_NUMBER_BACKGROUND, colors.card.toArgb())
    scheme.setColor(EditorColorScheme.LINE_NUMBER, colors.mutedForeground.copy(alpha = 0.72f).toArgb())
    scheme.setColor(EditorColorScheme.LINE_NUMBER_CURRENT, accentColor.toArgb())
    scheme.setColor(EditorColorScheme.LINE_DIVIDER, colors.border.toArgb())
    scheme.setColor(EditorColorScheme.TEXT_NORMAL, colors.foreground.toArgb())
    scheme.setColor(EditorColorScheme.CURRENT_LINE, colors.secondary.copy(alpha = 0.55f).toArgb())
    scheme.setColor(EditorColorScheme.SELECTION_INSERT, accentColor.toArgb())
    scheme.setColor(EditorColorScheme.SELECTION_HANDLE, accentColor.toArgb())
    scheme.setColor(EditorColorScheme.SELECTED_TEXT_BACKGROUND, accentColor.copy(alpha = 0.25f).toArgb())
    scheme.setColor(EditorColorScheme.MATCHED_TEXT_BACKGROUND, colors.amber.copy(alpha = 0.35f).toArgb())
    scheme.setColor(EditorColorScheme.SCROLL_BAR_THUMB, colors.mutedForeground.copy(alpha = 0.4f).toArgb())
    scheme.setColor(EditorColorScheme.SCROLL_BAR_THUMB_PRESSED, accentColor.toArgb())
    editor.colorScheme = scheme
}
