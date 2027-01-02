package com.adamstudio.workspace

import android.accessibilityservice.AccessibilityService
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.adamstudio.workspace.harness.live.LiveElementMatcher
import com.adamstudio.workspace.harness.live.LivePrivacyGuard
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveDeviceControlService
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class LivePlaceholderInputFixTest {

    data class RecordedAction(
        val action: Int,
        val setText: String? = null,
        val selStart: Int? = null,
        val selEnd: Int? = null,
    )

    @Implements(AccessibilityNodeInfo::class)
    class ActionRecordingNodeShadow : org.robolectric.shadows.ShadowAccessibilityNodeInfo() {
        @RealObject
        lateinit var realNode: AccessibilityNodeInfo

        override fun performAction(action: Int, arguments: Bundle?): Boolean {
            val hook = actionHook
            if (hook != null) {
                return hook(realNode, action, arguments)
            }
            return super.performAction(action, arguments)
        }

        override fun performAction(action: Int): Boolean {
            val hook = actionHook
            if (hook != null) {
                return hook(realNode, action, null)
            }
            return super.performAction(action)
        }

        override fun refresh(): Boolean = true

        companion object {
            var actionHook: ((AccessibilityNodeInfo, Int, Bundle?) -> Boolean)? = null
        }
    }

    private fun buildServiceWithWindow(root: AccessibilityNodeInfo): LiveDeviceControlService {
        val service = Robolectric.buildService(LiveDeviceControlService::class.java).create().get()
        val shadowSvc = Shadows.shadowOf(service as AccessibilityService)
        val win = AccessibilityWindowInfo.obtain().apply {
            Shadows.shadowOf(this).apply {
                setType(AccessibilityWindowInfo.TYPE_APPLICATION)
                setActive(true)
                setFocused(true)
                setRoot(root)
            }
        }
        shadowSvc.setWindows(listOf(win))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        return service
    }

    private fun createEditableNode(
        pkg: String = "com.whatsapp",
        text: CharSequence? = null,
        hintText: CharSequence? = null,
        isShowingHint: Boolean = false,
        desc: CharSequence? = null,
        viewId: String? = null,
        focused: Boolean = true,
        bounds: Rect = Rect(40, 200, 1000, 320),
    ): AccessibilityNodeInfo {
        return AccessibilityNodeInfo.obtain().apply {
            packageName = pkg
            className = "android.widget.EditText"
            isEditable = true
            isClickable = true
            isFocusable = true
            isFocused = focused
            isEnabled = true
            isVisibleToUser = true
            if (text != null) this.text = text
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (hintText != null) this.hintText = hintText
                this.isShowingHintText = isShowingHint
            }
            if (desc != null) contentDescription = desc
            if (viewId != null) viewIdResourceName = viewId
            setBoundsInScreen(bounds)
        }
    }

    @Test
    fun `pure placeholder helpers separate placeholders without stripping real labels or trailing spaces`() {
        assertEquals(
            "cari",
            LiveDeviceControlService.normalizePlaceholderComparable("  Cari\u00A0… "),
        )

        // isShowingHintText = true with null/empty hintText moves raw text into hint
        val showingHint = LiveDeviceControlService.resolveEffectiveTextAndHint(
            rawText = "Search",
            hintText = "",
            isShowingHintText = true,
            isEditable = true,
        )
        assertEquals("", showingHint.text)
        assertEquals("Search", showingHint.hint)

        // Ellipsis/NBSP/casing mismatch between text and hintText still resolves as placeholder
        val fuzzyHint = LiveDeviceControlService.resolveEffectiveTextAndHint(
            rawText = "Cari\u00A0...",
            hintText = "cari…",
            isShowingHintText = false,
            isEditable = true,
        )
        assertEquals("", fuzzyHint.text)
        assertEquals("cari…", fuzzyHint.hint)

        // Search-like viewId catches fake placeholder even without hintText or isShowingHintText
        assertEquals(
            "",
            LiveDeviceControlService.resolveEffectiveFieldText(
                rawText = "Tanya Meta AI atau Cari",
                hintText = "",
                isShowingHintText = false,
                viewId = "com.whatsapp:id/search_input",
            ),
        )

        // Real user search query inside search viewId is preserved untouched
        assertEquals(
            "Salman",
            LiveDeviceControlService.resolveEffectiveFieldText(
                rawText = "Salman",
                hintText = "Search",
                isShowingHintText = false,
                viewId = "com.whatsapp:id/search_input",
            ),
        )

        // Real user text with trailing space is preserved for append & backspace
        assertEquals(
            "Halo ",
            LiveDeviceControlService.resolveEffectiveFieldText(
                rawText = "Halo ",
                hintText = "Type a message",
                isShowingHintText = false,
            ),
        )

        // Non-editable button labeled "Search" is NEVER stripped into hint
        val button = LiveDeviceControlService.resolveEffectiveTextAndHint(
            rawText = "Search",
            hintText = "",
            isShowingHintText = false,
            isEditable = false,
        )
        assertEquals("Search", button.text)
        assertEquals("", button.hint)

        // Non-generic contentDescription matching user text on EditText is NOT stripped
        assertEquals(
            "Nama",
            LiveDeviceControlService.resolveEffectiveFieldText(
                rawText = "Nama",
                hintText = "",
                isShowingHintText = false,
                contentDescription = "Nama",
            ),
        )
    }

    @Test
    @Config(shadows = [ActionRecordingNodeShadow::class])
    fun `typeTextIntoField never prepends placeholder for isShowingHintText, fuzzy hint, or fake WhatsApp search hint`() = runBlocking {
        val cases = listOf(
            // Case 1: isShowingHintText = true with hintText = null (custom EditText/Compose/TikTok)
            createEditableNode(
                pkg = "com.zhiliaoapp.musically",
                text = "Search",
                hintText = null,
                isShowingHint = true,
            ),
            // Case 2: hintText differs by ellipsis/NBSP/case
            createEditableNode(
                pkg = "com.whatsapp",
                text = "Cari\u00A0...",
                hintText = "cari…",
                isShowingHint = false,
            ),
            // Case 3: WhatsApp-style fake placeholder with search viewId and missing hint metadata
            createEditableNode(
                pkg = "com.whatsapp",
                text = "Tanya Meta AI atau Cari",
                hintText = null,
                isShowingHint = false,
                viewId = "com.whatsapp:id/search_bar",
            ),
        )

        for (node in cases) {
            val recorded = CopyOnWriteArrayList<RecordedAction>()
            ActionRecordingNodeShadow.actionHook = { _, action, args ->
                recorded += RecordedAction(
                    action = action,
                    setText = args?.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE)?.toString(),
                    selStart = if (args?.containsKey(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT) == true) {
                        args.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT)
                    } else null,
                    selEnd = if (args?.containsKey(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT) == true) {
                        args.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT)
                    } else null,
                )
                true
            }
            try {
                val service = buildServiceWithWindow(node)
                val res = service.typeTextIntoField(text = "Salman", clearExisting = false)
                assertTrue(res.optBoolean("ok"))
                assertEquals("action_set_text", res.optString("method"))
                val setTextAction = recorded.firstOrNull { it.action == AccessibilityNodeInfo.ACTION_SET_TEXT }
                assertEquals("Salman", setTextAction?.setText)
            } finally {
                ActionRecordingNodeShadow.actionHook = null
            }
        }
    }

    @Test
    @Config(shadows = [ActionRecordingNodeShadow::class])
    fun `typeTextIntoField with targetIndex on clickable search wrapper carries placeholder text into focused EditText`() = runBlocking {
        val wrapper = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.whatsapp"
            className = "android.widget.LinearLayout"
            isClickable = true
            isEditable = false
            isVisibleToUser = true
            text = "Ask Meta AI or Search"
            viewIdResourceName = "com.whatsapp:id/search_bar_wrapper"
            setBoundsInScreen(Rect(30, 140, 760, 260))
        }
        val leakedInput = createEditableNode(
            pkg = "com.whatsapp",
            text = "Ask Meta AI or Search",
            hintText = null,
            isShowingHint = false,
            viewId = "com.whatsapp:id/my_box",
            focused = false,
            bounds = Rect(30, 140, 760, 260),
        )
        val root = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.whatsapp"
            className = "android.widget.FrameLayout"
            isVisibleToUser = true
            setBoundsInScreen(Rect(0, 0, 824, 1830))
        }
        Shadow.extract<org.robolectric.shadows.ShadowAccessibilityNodeInfo>(root).addChild(wrapper)

        val recorded = CopyOnWriteArrayList<RecordedAction>()
        var serviceRef: LiveDeviceControlService? = null
        ActionRecordingNodeShadow.actionHook = { targetNode, action, args ->
            if (targetNode.viewIdResourceName == "com.whatsapp:id/search_bar_wrapper" &&
                action == AccessibilityNodeInfo.ACTION_CLICK
            ) {
                // Simulate WhatsApp opening an EditText after tapping the search wrapper
                leakedInput.isFocused = true
                val newRoot = AccessibilityNodeInfo.obtain().apply {
                    packageName = "com.whatsapp"
                    className = "android.widget.FrameLayout"
                    isVisibleToUser = true
                    setBoundsInScreen(Rect(0, 0, 824, 1830))
                }
                Shadow.extract<org.robolectric.shadows.ShadowAccessibilityNodeInfo>(newRoot).addChild(leakedInput)
                val svc = serviceRef!!
                val win = AccessibilityWindowInfo.obtain().apply {
                    Shadows.shadowOf(this).apply {
                        setType(AccessibilityWindowInfo.TYPE_APPLICATION)
                        setActive(true)
                        setFocused(true)
                        setRoot(newRoot)
                    }
                }
                Shadows.shadowOf(svc as AccessibilityService).setWindows(listOf(win))
                true
            } else {
                recorded += RecordedAction(
                    action = action,
                    setText = args?.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE)?.toString(),
                )
                true
            }
        }
        try {
            val service = buildServiceWithWindow(root)
            serviceRef = service
            val dump = service.dumpScreenElements()
            assertTrue(dump.optBoolean("ok"))
            val res = service.typeTextIntoField(text = "Salman", clearExisting = false, targetIndex = 0)
            assertTrue("Expected ok=true but got: $res", res.optBoolean("ok"))
            val setTextAction = recorded.firstOrNull { it.action == AccessibilityNodeInfo.ACTION_SET_TEXT }
            assertEquals("Salman", setTextAction?.setText)
        } finally {
            ActionRecordingNodeShadow.actionHook = null
        }
    }

    @Test
    @Config(shadows = [ActionRecordingNodeShadow::class])
    fun `typeTextIntoField appends real text with trailing space and replaces when clearExisting is true`() = runBlocking {
        val realNode = createEditableNode(
            pkg = "com.whatsapp",
            text = "Halo ",
            hintText = "Type a message",
            isShowingHint = false,
        )
        val recorded = CopyOnWriteArrayList<RecordedAction>()
        ActionRecordingNodeShadow.actionHook = { _, action, args ->
            recorded += RecordedAction(
                action = action,
                setText = args?.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE)?.toString(),
            )
            true
        }
        try {
            val service = buildServiceWithWindow(realNode)
            val appendRes = service.typeTextIntoField(text = "Salman", clearExisting = false)
            assertTrue(appendRes.optBoolean("ok"))
            assertEquals(
                "Halo Salman",
                recorded.last { it.action == AccessibilityNodeInfo.ACTION_SET_TEXT }.setText,
            )

            recorded.clear()
            val replaceRes = service.typeTextIntoField(text = "Salman", clearExisting = true)
            assertTrue(replaceRes.optBoolean("ok"))
            assertEquals(
                "Salman",
                recorded.last { it.action == AccessibilityNodeInfo.ACTION_SET_TEXT }.setText,
            )
        } finally {
            ActionRecordingNodeShadow.actionHook = null
        }
    }

    @Test
    @Config(shadows = [ActionRecordingNodeShadow::class])
    fun `clipboard ACTION_PASTE fallback selects full buffer to replace fake placeholder and avoid duplicating real text`() = runBlocking {
        val fakePlaceholderNode = createEditableNode(
            pkg = "com.zhiliaoapp.musically",
            text = "Search",
            hintText = null,
            isShowingHint = true,
        )
        val recorded = CopyOnWriteArrayList<RecordedAction>()
        var pastedClipText: String? = null
        var cmRef: ClipboardManager? = null
        ActionRecordingNodeShadow.actionHook = { _, action, args ->
            if (action == AccessibilityNodeInfo.ACTION_PASTE) {
                pastedClipText = cmRef?.primaryClip?.getItemAt(0)?.text?.toString()
            }
            recorded += RecordedAction(
                action = action,
                setText = args?.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE)?.toString(),
                selStart = if (args?.containsKey(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT) == true) {
                    args.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT)
                } else null,
                selEnd = if (args?.containsKey(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT) == true) {
                    args.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT)
                } else null,
            )
            // Reject ACTION_SET_TEXT to force clipboard paste fallback
            action != AccessibilityNodeInfo.ACTION_SET_TEXT
        }
        try {
            val service = buildServiceWithWindow(fakePlaceholderNode)
            val cm = service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cmRef = cm
            cm.setPrimaryClip(android.content.ClipData.newPlainText("orig", "prior_clip"))
            val resPlaceholder = service.typeTextIntoField(text = "Salman", clearExisting = false)
            assertTrue(resPlaceholder.optBoolean("ok"))
            assertEquals("clipboard_paste", resPlaceholder.optString("method"))
            assertEquals("Salman", pastedClipText)
            assertEquals("prior_clip", cm.primaryClip?.getItemAt(0)?.text?.toString())
            val selPlaceholder = recorded.firstOrNull { it.action == AccessibilityNodeInfo.ACTION_SET_SELECTION }
            assertEquals(0, selPlaceholder?.selStart)
            assertEquals("Search".length, selPlaceholder?.selEnd)

            // Real text append fallback selects existing text and pastes combined string (no duplication)
            recorded.clear()
            pastedClipText = null
            cm.clearPrimaryClip()
            val realNode = createEditableNode(
                pkg = "com.whatsapp",
                text = "Halo ",
                hintText = "Message",
                isShowingHint = false,
            )
            val service2 = buildServiceWithWindow(realNode)
            val resReal = service2.typeTextIntoField(text = "Salman", clearExisting = false)
            assertTrue(resReal.optBoolean("ok"))
            assertEquals("clipboard_paste", resReal.optString("method"))
            assertEquals("Halo Salman", pastedClipText)
            assertTrue(cm.primaryClip == null || cm.primaryClip?.itemCount == 0)
            val selReal = recorded.firstOrNull { it.action == AccessibilityNodeInfo.ACTION_SET_SELECTION }
            assertEquals(0, selReal?.selStart)
            assertEquals("Halo ".length, selReal?.selEnd)
        } finally {
            ActionRecordingNodeShadow.actionHook = null
        }
    }

    @Test
    @Config(shadows = [ActionRecordingNodeShadow::class])
    fun `pressKeyAction backspace and select_all ignore placeholders while editing real text accurately`() {
        val placeholderNode = createEditableNode(
            text = "Search",
            hintText = null,
            isShowingHint = true,
        )
        val recorded = CopyOnWriteArrayList<RecordedAction>()
        ActionRecordingNodeShadow.actionHook = { _, action, args ->
            recorded += RecordedAction(
                action = action,
                setText = args?.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE)?.toString(),
                selStart = if (args?.containsKey(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT) == true) {
                    args.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT)
                } else null,
                selEnd = if (args?.containsKey(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT) == true) {
                    args.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT)
                } else null,
            )
            true
        }
        try {
            val svc = buildServiceWithWindow(placeholderNode)
            assertTrue(svc.pressKeyAction("backspace").optBoolean("ok"))
            assertNull(recorded.firstOrNull { it.action == AccessibilityNodeInfo.ACTION_SET_TEXT })

            assertTrue(svc.pressKeyAction("select_all").optBoolean("ok"))
            assertNull(recorded.firstOrNull { it.action == AccessibilityNodeInfo.ACTION_SET_SELECTION })

            // Real text with trailing space deletes only the trailing space
            recorded.clear()
            val realNode = createEditableNode(text = "Halo ", hintText = "Message", isShowingHint = false)
            val svc2 = buildServiceWithWindow(realNode)
            assertTrue(svc2.pressKeyAction("backspace").optBoolean("ok"))
            assertEquals("Halo", recorded.firstOrNull { it.action == AccessibilityNodeInfo.ACTION_SET_TEXT }?.setText)

            recorded.clear()
            assertTrue(svc2.pressKeyAction("select_all").optBoolean("ok"))
            val sel = recorded.firstOrNull { it.action == AccessibilityNodeInfo.ACTION_SET_SELECTION }
            assertEquals(0, sel?.selStart)
            assertEquals("Halo ".length, sel?.selEnd)
        } finally {
            ActionRecordingNodeShadow.actionHook = null
        }
    }

    @Test
    fun `dumpScreenElements separates placeholder text into hint, masks real passwords only, and keeps buttons intact`() {
        val root = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.whatsapp"
            className = "android.widget.FrameLayout"
            isVisibleToUser = true
            setBoundsInScreen(Rect(0, 0, 824, 1830))
        }
        val searchField = createEditableNode(
            pkg = "com.whatsapp",
            text = "Search",
            hintText = null,
            isShowingHint = true,
            bounds = Rect(40, 120, 620, 220),
        )
        val searchButton = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.whatsapp"
            className = "android.widget.Button"
            isClickable = true
            isEditable = false
            isVisibleToUser = true
            text = "Search"
            setBoundsInScreen(Rect(640, 120, 790, 220))
        }
        val pwPlaceholder = createEditableNode(
            pkg = "com.whatsapp",
            text = "Enter PIN",
            hintText = null,
            isShowingHint = true,
            bounds = Rect(40, 300, 780, 400),
        ).apply { isPassword = true }
        val pwReal = createEditableNode(
            pkg = "com.whatsapp",
            text = "123456",
            hintText = "Enter PIN",
            isShowingHint = false,
            bounds = Rect(40, 440, 780, 540),
        ).apply { isPassword = true }

        val rootShadow = Shadow.extract<org.robolectric.shadows.ShadowAccessibilityNodeInfo>(root)
        listOf(searchField, searchButton, pwPlaceholder, pwReal).forEach { rootShadow.addChild(it) }

        val dump = buildServiceWithWindow(root).dumpScreenElements()
        assertTrue(dump.optBoolean("ok"))
        val elements = (0 until dump.getJSONArray("elements").length())
            .map { dump.getJSONArray("elements").getJSONObject(it) }

        val dumpedSearchField = elements.first { it.optBoolean("editable") && !it.optBoolean("isPassword") }
        assertFalse(dumpedSearchField.has("text"))
        assertEquals("Search", dumpedSearchField.optString("hint"))

        val dumpedSearchButton = elements.first { it.optString("class") == "Button" }
        assertEquals("Search", dumpedSearchButton.optString("text"))

        val dumpedPwPlaceholder = elements.first { it.optBoolean("isPassword") && it.optString("hint") == "Enter PIN" && !it.has("text") }
        assertEquals("", dumpedPwPlaceholder.optString("text"))

        val dumpedPwReal = elements.first { it.optBoolean("isPassword") && it.has("text") }
        assertEquals(LivePrivacyGuard.MASKED_PASSWORD_TEXT, dumpedPwReal.optString("text"))
    }

    @Test
    fun `matchesSnapshotIdentity matches hint-only EditText and rejects contradictory hint sharing viewId`() {
        val snap = IndexedScreenNode(
            index = 0,
            text = "",
            desc = "",
            hint = "Search",
            viewId = "search_input",
            className = "EditText",
            packageName = "com.whatsapp",
            windowType = "app",
            rect = Rect(40, 120, 900, 220),
            xNorm = 435,
            yNorm = 71,
            observedScreenW = 1080,
            observedScreenH = 2400,
            clickable = true,
            longClickable = false,
            editable = true,
            scrollable = false,
            enabled = true,
        )
        assertTrue(
            LiveElementMatcher.matchesSnapshotIdentity(
                snapshot = snap,
                liveText = "",
                liveDesc = "",
                liveViewId = "search_input",
                liveHint = "Search",
            ),
        )
        assertFalse(
            LiveElementMatcher.matchesSnapshotIdentity(
                snapshot = snap,
                liveText = "",
                liveDesc = "",
                liveViewId = "search_input",
                liveHint = "Cari kontak",
            ),
        )
        assertTrue(
            LiveElementMatcher.matchesSnapshotIdentity(
                snapshot = snap,
                liveText = "Salman",
                liveDesc = "",
                liveViewId = "search_input",
                liveHint = "Search",
            ),
        )

        val typeTextDesc = LiveToolRegistry.DESCRIPTORS.first { it.name == "type_text" }
        assertTrue(typeTextDesc.description.contains("clear_existing=true"))
    }
}
