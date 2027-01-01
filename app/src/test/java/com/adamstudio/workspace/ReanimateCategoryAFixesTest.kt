package com.adamstudio.workspace

import com.adamstudio.workspace.data.remote.buildClipCutNormalizeScript
import com.adamstudio.workspace.data.remote.buildFaceTrackScript
import com.adamstudio.workspace.data.remote.buildGridPrecompositeScript
import com.adamstudio.workspace.domain.WorkspaceEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Base64
import kotlin.math.abs

class ReanimateCategoryAFixesTest {

    private fun b64(value: String): String =
        Base64.getEncoder().encodeToString(value.toByteArray(StandardCharsets.UTF_8))

    private fun scaffoldRemotionFiles(): Map<String, String> {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Category A Fixes",
            port = 5173,
        )
        return ws.files.mapValues { (_, f) -> f.content }
    }

    private fun hasTool(vararg cmd: String): Boolean = try {
        val proc = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        proc.inputStream.readBytes()
        proc.waitFor() == 0
    } catch (_: Exception) {
        false
    }

    private fun runBashScript(script: String, envOverrides: Map<String, String> = emptyMap()): Pair<Int, String> {
        val pb = ProcessBuilder("bash", "-s").redirectErrorStream(true)
        pb.environment().putAll(envOverrides)
        val proc = pb.start()
        proc.outputStream.use { it.write(script.toByteArray(StandardCharsets.UTF_8)) }
        val out = proc.inputStream.bufferedReader().readText()
        return proc.waitFor() to out
    }

    private fun runPython(code: String): Pair<Int, String> {
        val pb = ProcessBuilder("python3", "-").redirectErrorStream(true)
        val proc = pb.start()
        proc.outputStream.use { it.write(code.toByteArray(StandardCharsets.UTF_8)) }
        val out = proc.inputStream.bufferedReader().readText()
        return proc.waitFor() to out
    }

    private fun runCmd(vararg cmd: String): Pair<Int, ByteArray> {
        val proc = ProcessBuilder(*cmd).redirectErrorStream(false).start()
        val stdout = proc.inputStream.readBytes()
        val stderr = proc.errorStream.readBytes()
        val code = proc.waitFor()
        if (code != 0) {
            throw AssertionError("Command failed ($code): ${cmd.joinToString(" ")}\n${String(stderr, StandardCharsets.UTF_8)}")
        }
        return code to stdout
    }

    private fun assertBashSyntaxOk(label: String, script: String) {
        if (System.getProperty("os.name")?.lowercase()?.contains("win") == true) return
        val proc = ProcessBuilder("bash", "-n").redirectErrorStream(true).start()
        proc.outputStream.use { it.write(script.toByteArray(StandardCharsets.UTF_8)) }
        val out = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        assertEquals("bash -n failed for $label:\n$out", 0, code)
    }

    private fun extractBetween(source: String, startMarker: String, endMarker: String): String {
        val s = source.indexOf(startMarker)
        assertTrue("Start marker not found: $startMarker", s >= 0)
        val e = source.indexOf(endMarker, s)
        assertTrue("End marker not found: $endMarker", e > s)
        return source.substring(s, e)
    }

    private fun probeVideoMeta(videoFile: File): Triple<Int, Int, String> {
        val (_, outBytes) = runCmd(
            "ffprobe", "-v", "error", "-select_streams", "v:0",
            "-show_entries", "stream=width,height,avg_frame_rate,r_frame_rate",
            "-show_entries", "format=duration",
            "-of", "default=noprint_wrappers=1",
            videoFile.absolutePath,
        )
        val txt = String(outBytes, StandardCharsets.UTF_8)
        val map = txt.lineSequence()
            .mapNotNull { line ->
                val idx = line.indexOf('=')
                if (idx > 0) line.substring(0, idx).trim() to line.substring(idx + 1).trim() else null
            }
            .toMap()
        val w = map["width"]?.toIntOrNull() ?: 0
        val h = map["height"]?.toIntOrNull() ?: 0
        return Triple(w, h, txt)
    }

    private fun extractMarkerJson(raw: String, startMarker: String, endMarker: String): String {
        val s = raw.indexOf(startMarker)
        val e = raw.indexOf(endMarker)
        assertTrue("Markers $startMarker / $endMarker missing in:\n$raw", s >= 0 && e > s)
        return raw.substring(s + startMarker.length, e).trim()
    }

    private fun parseJsonNumber(json: String, key: String): Double {
        val rx = Regex("\"$key\"\\s*:\\s*(-?[0-9]+(?:\\.[0-9]+)?)")
        return rx.find(json)?.groupValues?.get(1)?.toDouble()
            ?: throw AssertionError("Key '$key' not found in JSON: $json")
    }

    private fun parseJsonBoolean(json: String, key: String): Boolean {
        val rx = Regex("\"$key\"\\s*:\\s*(true|false)")
        return rx.find(json)?.groupValues?.get(1)?.toBoolean()
            ?: throw AssertionError("Key '$key' not found in JSON: $json")
    }

    @Test
    fun faceTrackAndGridCrop_executedInPython_preserveTopLeftFaceBoxToCenterCropContract() {
        assumeTrue("python3 required", hasTool("python3", "--version"))
        val faceScript = buildFaceTrackScript(
            remotePathB64 = b64("/home/daytona/.adam-media/podcast.mp4"),
            sampleFps = 3.0,
            minConfidence = 0.5,
        )
        assertBashSyntaxOk("face_track", faceScript)

        val gridScript = buildGridPrecompositeScript(
            remotePathB64 = b64("/home/daytona/.adam-media/raw.mp4"),
            outputRelPathB64 = b64("public/clips/grid.mp4"),
            proxyRelPathB64 = null,
            facesJsonB64 = b64("""[{"x":0.1,"y":0.2,"w":0.2,"h":0.3},{"x":0.6,"y":0.2,"w":0.2,"h":0.3}]"""),
            layout = "grid-2",
        )
        assertBashSyntaxOk("precomposite_grid", gridScript)
        assertTrue(gridScript.contains("ffmpeg/ffprobe tidak tersedia"))

        val detectFnPy = extractBetween(faceScript, "def detect_faces_norm(rgb):", "\ntry:\n")
        val faceBoxBlock = extractBetween(
            faceScript,
            "            sorted_faces = sorted(faces, key=lambda item: item[0])[:4]",
            "            samples.append({",
        ).trimIndent().prependIndent("    ")
        val faceCropFnPy = extractBetween(gridScript, "def even(val):", "\nis_portrait = target_h >= target_w")

        val driverPy = """
import json, re

min_conf = 0.5
class FakeShape:
    shape = (1000, 1000, 3)

class FakeCategory:
    def __init__(self, score): self.score = score

class FakeBBox:
    def __init__(self, ox, oy, w, h):
        self.origin_x, self.origin_y, self.width, self.height = ox, oy, w, h

class FakeRelBBox:
    def __init__(self, xmin, ymin, w, h):
        self.xmin, self.ymin, self.width, self.height = xmin, ymin, w, h

class FakeLoc:
    def __init__(self, rbb): self.relative_bounding_box = rbb

class FakeDet:
    def __init__(self, bb=None, rbb=None, score=0.9):
        self.bounding_box = bb
        self.location_data = FakeLoc(rbb) if rbb is not None else None
        self.categories = [FakeCategory(score)]
        self.score = [score]

class FakeRes:
    def __init__(self, dets): self.detections = dets

class FakeMP:
    class ImageFormat:
        SRGB = 1
    @staticmethod
    def Image(image_format, data): return data

mp = FakeMP()

class TasksDet:
    def detect(self, _):
        # Right speaker first on purpose to verify left-to-right sorting by center cx.
        # Unclamped interior coordinates so crop window never hits frame border.
        return FakeRes([
            FakeDet(bb=FakeBBox(620, 200, 120, 180), score=0.88),
            FakeDet(bb=FakeBBox(320, 200, 120, 180), score=0.95),
        ])

class LegacyDet:
    def process(self, _):
        return FakeRes([
            FakeDet(rbb=FakeRelBBox(0.62, 0.2, 0.12, 0.18), score=0.88),
            FakeDet(rbb=FakeRelBBox(0.32, 0.2, 0.12, 0.18), score=0.95),
        ])

__DETECT_FN__

def emit_boxes(use_tasks):
    global tasks_detector, legacy_detector
    tasks_detector = TasksDet() if use_tasks else None
    legacy_detector = None if use_tasks else LegacyDet()
    faces = detect_faces_norm(FakeShape())
    prev_cx = None
    def rank_face(item):
        cx, cy, wn, hn, sc, _, _ = item
        return wn * hn * (0.5 + 0.5 * sc)
    best = max(faces, key=rank_face)
    cx, cy, wn, _, sc, _, _ = best
    __FACE_BOX_BLOCK__
    return {'focusX': round(cx, 4), 'focusY': round(cy, 4), 'boxes': face_boxes}

tasks_out = emit_boxes(True)
legacy_out = emit_boxes(False)

src_w, src_h = 1000, 1000
__FACE_CROP_FN__

expr0 = face_crop_expr(tasks_out['boxes'][0], 360, 320)
m = re.match(r"crop=(\d+):(\d+):(\d+):(\d+),", expr0)
assert m, f"Unexpected crop expr: {expr0}"
cw, ch, ox, oy = map(int, m.groups())
crop_cx = ox + cw * 0.5
crop_cy = oy + ch * 0.44
print(json.dumps({
    'tasks': tasks_out,
    'legacy': legacy_out,
    'crop': {'cw': cw, 'ch': ch, 'ox': ox, 'oy': oy, 'cx': crop_cx, 'cy': crop_cy}
}))
""".trimIndent()
            .replace("__DETECT_FN__", detectFnPy.trimIndent())
            .replace("    __FACE_BOX_BLOCK__", faceBoxBlock)
            .replace("__FACE_CROP_FN__", faceCropFnPy.trimIndent())

        val (code, out) = runPython(driverPy)
        assertEquals("Python driver failed:\n$out", 0, code)

        // Both Tasks and Legacy must produce identical top-left face boxes sorted left-to-right.
        val verifyPy = """
import json
d = json.loads('''${out.trim()}''')
for name in ('tasks', 'legacy'):
    res = d[name]
    assert abs(res['focusX'] - 0.38) < 1e-4, f"{name} focusX={res['focusX']}"
    assert abs(res['focusY'] - 0.2756) < 1e-4, f"{name} focusY={res['focusY']}"
    b0, b1 = res['boxes'][0], res['boxes'][1]
    assert abs(b0['x'] - 0.32) < 1e-4 and abs(b0['y'] - 0.2) < 1e-4, f"{name} b0={b0}"
    assert abs(b0['w'] - 0.12) < 1e-4 and abs(b0['h'] - 0.18) < 1e-4, f"{name} b0={b0}"
    assert abs(b1['x'] - 0.62) < 1e-4 and abs(b1['y'] - 0.2) < 1e-4, f"{name} b1={b1}"
c = d['crop']
# Left speaker center x = (0.32 + 0.12*0.5)*1000 = 380 (NOT 440 from old center-as-origin bug).
assert abs(c['cx'] - 380.0) <= 2.0, f"crop cx drifted: {c}"
# Left speaker crop vertical target = (0.2 + 0.18*0.48)*1000 = 286.4 (NOT 362).
assert abs(c['cy'] - 286.4) <= 2.0, f"crop cy drifted: {c}"
print('OK')
""".trimIndent()
        val (vCode, vOut) = runPython(verifyPy)
        assertEquals("Contract assertion failed:\n$vOut\nData:\n$out", 0, vCode)

        // Verify TS consumers use the exact same top-left convention.
        val files = scaffoldRemotionFiles()
        val compositor = files.getValue("src/remotion/ClipCompositor.tsx")
        val edl = files.getValue("src/remotion/edl.ts")
        assertTrue(compositor.contains("face.x + face.w * 0.5"))
        assertTrue(compositor.contains("face.y + face.h * 0.55"))
        assertTrue(edl.contains("a.x + a.w * 0.5 - (b.x + b.w * 0.5)"))
    }

    @Test
    fun cutClipScript_executedWithRealFfmpeg_preservesTrueCfrAtSlowFastAndDefaultSpeeds() {
        assumeTrue("ffmpeg/ffprobe/python3 required", hasTool("ffmpeg", "-version") && hasTool("ffprobe", "-version") && hasTool("python3", "--version"))
        val tempHome = Files.createTempDirectory("adam_cat_a_cut_").toFile()
        try {
            val mediaDir = File(tempHome, ".adam-media").apply { mkdirs() }
            val appDir = File(tempHome, "adam-app").apply { mkdirs() }
            val srcVideo = File(mediaDir, "raw.mp4")
            runCmd(
                "ffmpeg", "-y", "-v", "error",
                "-f", "lavfi", "-i", "testsrc=duration=2:size=320x240:rate=30",
                "-f", "lavfi", "-i", "sine=frequency=440:duration=2",
                "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
                "-c:a", "aac", "-shortest",
                srcVideo.absolutePath,
            )
            val segs = b64("""[{"startSec":0,"endSec":2}]""")

            // 1. Slow motion 0.5x + lookPreset + videoFilterPreset (verifies setpts before fps=30 and filters after scale)
            val slowScript = buildClipCutNormalizeScript(
                remotePathB64 = b64(srcVideo.absolutePath),
                outputRelPathB64 = b64("public/clips/slow.mp4"),
                proxyRelPathB64 = null,
                segmentsJsonB64 = segs,
                fps = 30,
                speedFactor = 0.5,
                lookPreset = "teal-orange-subtle",
                videoFilterPreset = "high-contrast-news",
            )
            assertBashSyntaxOk("cut_clip_slow", slowScript)
            assertTrue(slowScript.contains("setpts=PTS/0.5000"))
            assertTrue(slowScript.contains("base_chain = ','.join(f for f in (speed_v_filter, f'fps={fps}', geom_filter, scale_expr, denoise_filter) if f)"))
            assertTrue(slowScript.contains("fc_lines.append(f'{v_in}{base_chain}{post_part},format=yuv420p[vout]')"))
            assertFalse(slowScript.contains("post_filters = [\n        f for f in (\n            speed_v_filter"))

            val (slowCode, slowOut) = runBashScript(slowScript, mapOf("HOME" to tempHome.absolutePath))
            assertEquals("slow cut_clip failed:\n$slowOut", 0, slowCode)
            val slowJson = extractMarkerJson(slowOut, "__ADAM_CLIP_START__", "__ADAM_CLIP_END__")
            val slowDur = parseJsonNumber(slowJson, "durationSec")
            val slowFps = parseJsonNumber(slowJson, "fps")
            assertTrue("Expected slow duration ~4.0s, got $slowDur", abs(slowDur - 4.0) < 0.35)
            assertEquals("Expected true 30fps CFR for 0.5x", 30.0, slowFps, 0.2)
            assertTrue(parseJsonBoolean(slowJson, "hasAudio"))
            assertTrue(parseJsonBoolean(slowJson, "colorGradeBaked"))
            val (_, _, slowProbe) = probeVideoMeta(File(appDir, "public/clips/slow.mp4"))
            assertTrue("avg_frame_rate must be 30/1:\n$slowProbe", slowProbe.contains("avg_frame_rate=30/1"))
            assertTrue("r_frame_rate must be 30/1:\n$slowProbe", slowProbe.contains("r_frame_rate=30/1"))

            // 2. Fast motion 2.0x
            val fastScript = buildClipCutNormalizeScript(
                remotePathB64 = b64(srcVideo.absolutePath),
                outputRelPathB64 = b64("public/clips/fast.mp4"),
                proxyRelPathB64 = null,
                segmentsJsonB64 = segs,
                fps = 30,
                speedFactor = 2.0,
            )
            val (fastCode, fastOut) = runBashScript(fastScript, mapOf("HOME" to tempHome.absolutePath))
            assertEquals("fast cut_clip failed:\n$fastOut", 0, fastCode)
            val fastJson = extractMarkerJson(fastOut, "__ADAM_CLIP_START__", "__ADAM_CLIP_END__")
            val fastDur = parseJsonNumber(fastJson, "durationSec")
            val fastFps = parseJsonNumber(fastJson, "fps")
            assertTrue("Expected fast duration ~1.0s, got $fastDur", abs(fastDur - 1.0) < 0.25)
            assertEquals("Expected true 30fps CFR for 2.0x", 30.0, fastFps, 0.2)
            val (_, _, fastProbe) = probeVideoMeta(File(appDir, "public/clips/fast.mp4"))
            assertTrue("avg_frame_rate must be 30/1:\n$fastProbe", fastProbe.contains("avg_frame_rate=30/1"))
            assertTrue("r_frame_rate must be 30/1:\n$fastProbe", fastProbe.contains("r_frame_rate=30/1"))

            // 3. Default speed (1.0x) must not emit setpts=PTS/
            val defaultScript = buildClipCutNormalizeScript(
                remotePathB64 = b64(srcVideo.absolutePath),
                outputRelPathB64 = b64("public/clips/default.mp4"),
                proxyRelPathB64 = null,
                segmentsJsonB64 = segs,
                fps = 30,
                speedFactor = null,
            )
            assertFalse("Default 1.0x should not emit setpts=PTS/", defaultScript.contains("setpts=PTS/"))
            val (defCode, defOut) = runBashScript(defaultScript, mapOf("HOME" to tempHome.absolutePath))
            assertEquals("default cut_clip failed:\n$defOut", 0, defCode)
            val defJson = extractMarkerJson(defOut, "__ADAM_CLIP_START__", "__ADAM_CLIP_END__")
            val defDur = parseJsonNumber(defJson, "durationSec")
            assertTrue("Expected default duration ~2.0s, got $defDur", abs(defDur - 2.0) < 0.25)
            assertEquals(30.0, parseJsonNumber(defJson, "fps"), 0.2)

            // 4. Chained atempo 0.25x on mono input (1s -> ~4s, 30fps CFR, loudnorm + aformat negotiation)
            val ultraSlowScript = buildClipCutNormalizeScript(
                remotePathB64 = b64(srcVideo.absolutePath),
                outputRelPathB64 = b64("public/clips/ultraslow.mp4"),
                proxyRelPathB64 = null,
                segmentsJsonB64 = b64("""[{"startSec":0,"endSec":1}]"""),
                fps = 30,
                speedFactor = 0.25,
            )
            assertTrue(ultraSlowScript.contains("atempo=0.5000,atempo=0.5000"))
            val (usCode, usOut) = runBashScript(ultraSlowScript, mapOf("HOME" to tempHome.absolutePath))
            assertEquals("0.25x mono cut_clip failed:\n$usOut", 0, usCode)
            val usJson = extractMarkerJson(usOut, "__ADAM_CLIP_START__", "__ADAM_CLIP_END__")
            assertTrue(abs(parseJsonNumber(usJson, "durationSec") - 4.0) < 0.35)
            assertEquals(30.0, parseJsonNumber(usJson, "fps"), 0.2)

            // 5. Chained atempo 4.0x on stereo input (2s -> ~0.5s, 30fps CFR)
            val stereoSrc = File(mediaDir, "raw_stereo.mp4")
            runCmd(
                "ffmpeg", "-y", "-v", "error",
                "-f", "lavfi", "-i", "testsrc=duration=2:size=320x240:rate=30",
                "-f", "lavfi", "-i", "sine=frequency=440:duration=2",
                "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
                "-c:a", "aac", "-ac", "2", "-shortest",
                stereoSrc.absolutePath,
            )
            val ultraFastScript = buildClipCutNormalizeScript(
                remotePathB64 = b64(stereoSrc.absolutePath),
                outputRelPathB64 = b64("public/clips/ultrafast_stereo.mp4"),
                proxyRelPathB64 = null,
                segmentsJsonB64 = segs,
                fps = 30,
                speedFactor = 4.0,
            )
            assertTrue(ultraFastScript.contains("atempo=2.0000,atempo=2.0000"))
            val (ufCode, ufOut) = runBashScript(ultraFastScript, mapOf("HOME" to tempHome.absolutePath))
            assertEquals("4.0x stereo cut_clip failed:\n$ufOut", 0, ufCode)
            val ufJson = extractMarkerJson(ufOut, "__ADAM_CLIP_START__", "__ADAM_CLIP_END__")
            assertTrue(abs(parseJsonNumber(ufJson, "durationSec") - 0.5) < 0.25)
            assertEquals(30.0, parseJsonNumber(ufJson, "fps"), 0.2)
            assertTrue(parseJsonBoolean(ufJson, "hasAudio"))
        } finally {
            tempHome.deleteRecursively()
        }
    }

    @Test
    fun precompositeGridScript_executedWithRealFfmpeg_centersTwoColoredSpeakersAndRejectsSingleFace() {
        assumeTrue("ffmpeg/ffprobe/python3 required", hasTool("ffmpeg", "-version") && hasTool("ffprobe", "-version") && hasTool("python3", "--version"))
        val tempHome = Files.createTempDirectory("adam_cat_a_grid_").toFile()
        try {
            val mediaDir = File(tempHome, ".adam-media").apply { mkdirs() }
            val appDir = File(tempHome, "adam-app").apply { mkdirs() }
            val srcVideo = File(mediaDir, "two_speakers.mp4")
            // 1200x600 canvas: pure RED 120x120 box at x=340..460,y=200..320 and BLUE 120x120 box at x=740..860,y=200..320.
            // Unclamped interior crop window so a center-vs-top-left bug shifts the center cleanly off the colored square.
            runCmd(
                "ffmpeg", "-y", "-v", "error",
                "-f", "lavfi", "-i", "color=c=black:s=1200x600:d=1:r=30",
                "-f", "lavfi", "-i", "sine=frequency=440:duration=1",
                "-vf", "drawbox=x=340:y=200:w=120:h=120:color=red@1.0:t=fill,drawbox=x=740:y=200:w=120:h=120:color=blue@1.0:t=fill",
                "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
                "-c:a", "aac", "-shortest",
                srcVideo.absolutePath,
            )
            // Top-left normalized coordinates for the two squares.
            val gridScript = buildGridPrecompositeScript(
                remotePathB64 = b64(srcVideo.absolutePath),
                outputRelPathB64 = b64("public/clips/grid2.mp4"),
                proxyRelPathB64 = null,
                facesJsonB64 = b64("""[{"x":0.2833,"y":0.3333,"w":0.1,"h":0.2},{"x":0.6167,"y":0.3333,"w":0.1,"h":0.2}]"""),
                layout = "grid-2",
                targetWidth = 360,
                targetHeight = 640,
                fps = 30,
                makeProxy = false,
            )
            val (code, out) = runBashScript(gridScript, mapOf("HOME" to tempHome.absolutePath))
            assertEquals("precomposite_grid failed:\n$out", 0, code)
            val outFile = File(appDir, "public/clips/grid2.mp4")
            assertTrue("grid2.mp4 missing", outFile.isFile)
            val (w, h, probe) = probeVideoMeta(outFile)
            assertEquals(360, w)
            assertEquals(640, h)
            assertTrue("avg_frame_rate must be 30/1:\n$probe", probe.contains("avg_frame_rate=30/1"))

            // Extract frame 0 as raw RGB24 and verify top tile center is RED and bottom tile center is BLUE.
            val (_, rgb) = runCmd(
                "ffmpeg", "-v", "error", "-i", outFile.absolutePath,
                "-frames:v", "1", "-f", "rawvideo", "-pix_fmt", "rgb24", "-",
            )
            assertEquals(360 * 640 * 3, rgb.size)
            fun sampleRgb(x: Int, y: Int): Triple<Int, Int, Int> {
                val i = (y * 360 + x) * 3
                return Triple(rgb[i].toInt() and 0xFF, rgb[i + 1].toInt() and 0xFF, rgb[i + 2].toInt() and 0xFF)
            }
            val (tr, tg, tb) = sampleRgb(180, 160)
            val (br, bg, bb) = sampleRgb(180, 480)
            assertTrue("Top tile center should be RED (got R=$tr G=$tg B=$tb)", tr > 180 && tg < 60 && tb < 60)
            assertTrue("Bottom tile center should be BLUE (got R=$br G=$bg B=$bb)", bb > 180 && br < 60 && bg < 60)

            // Failure guard: < 2 faces must fail honestly with non-zero exit.
            val badScript = buildGridPrecompositeScript(
                remotePathB64 = b64(srcVideo.absolutePath),
                outputRelPathB64 = b64("public/clips/bad_grid.mp4"),
                proxyRelPathB64 = null,
                facesJsonB64 = b64("""[{"x":0.1,"y":0.2,"w":0.2,"h":0.4}]"""),
                layout = "grid-2",
                targetWidth = 360,
                targetHeight = 640,
                makeProxy = false,
            )
            val (badCode, badOut) = runBashScript(badScript, mapOf("HOME" to tempHome.absolutePath))
            assertTrue("Expected non-zero exit for <2 faces", badCode != 0)
            assertTrue("Expected honest error message, got:\n$badOut", badOut.contains("Minimal 2 face bounding boxes"))
        } finally {
            tempHome.deleteRecursively()
        }
    }

    @Test
    fun mainVideoAndClipCompositor_wireVoiceoverVolumeToNormalAndJlCutAudio() {
        val files = scaffoldRemotionFiles()
        val mainVideo = files.getValue("src/remotion/MainVideo.tsx")
        val edlBlockStart = mainVideo.indexOf("const EdlClipMainVideo")
        assertTrue("EdlClipMainVideo not found", edlBlockStart >= 0)
        val edlBlock = mainVideo.substring(edlBlockStart)
        val compositorStart = edlBlock.indexOf("<ClipCompositor")
        val compositorEnd = edlBlock.indexOf("/>", compositorStart)
        assertTrue("ClipCompositor call not found in EdlClipMainVideo", compositorStart >= 0 && compositorEnd > compositorStart)
        val compositorCall = edlBlock.substring(compositorStart, compositorEnd)
        assertTrue(
            "EdlClipMainVideo must pass videoVolume={voVol} to ClipCompositor:\n$compositorCall",
            compositorCall.contains("videoVolume={voVol}"),
        )

        val comp = files.getValue("src/remotion/ClipCompositor.tsx")
        assertTrue(comp.contains("const safeMasterVol = Math.max(0, Math.min(1, videoVolume));"))
        // Normal segment audio scales by safeMasterVol.
        assertTrue(comp.contains("Math.max(0, Math.min(1, (seg.volume ?? 1) * safeMasterVol))"))
        // J/L-cut audio path also scales by safeMasterVol and skips muted/ramped segments.
        val jlIdx = comp.indexOf("-jl-audio")
        assertTrue("J/L audio block missing", jlIdx > 0)
        val jlWindow = comp.substring((jlIdx - 600).coerceAtLeast(0), jlIdx)
        assertTrue("J/L audio must skip muted/ramped segments", jlWindow.contains("if (seg.muted || isDynamicSpeedRampSegment(seg)) return null;"))
        assertTrue("J/L audio must multiply by safeMasterVol", jlWindow.contains("const segBaseVol = Math.max(0, Math.min(1, (seg.volume ?? 1) * safeMasterVol));"))
    }

    @Test
    fun clipCompositor_captionTransitionAndAnnotationInvariantsMatchRuntimeMath() {
        val files = scaffoldRemotionFiles()
        val comp = files.getValue("src/remotion/ClipCompositor.tsx")
        val edl = files.getValue("src/remotion/edl.ts")

        // 1. Caption fontSize locked (no flex reflow), single transform scale, centered origin.
        assertTrue(comp.contains("const fontSize = Math.round(layout.captionFontSize);"))
        assertFalse(comp.contains("layout.captionFontSize * (isActive ? profile.captionActiveScale : 1)"))
        assertFalse(comp.contains("capStyle === 'meme-pop' ? 1.06 : 1"))
        assertTrue(comp.contains("transform: `scale(${'$'}{isActive ? profile.captionActiveScale : 1})${'$'}{memeTilt}`"))
        assertTrue(comp.contains("transformOrigin: 'center center'"))

        // 2. Outgoing A/B transition underlay excludes index 0, 'cut', and duration <= 2; matches edl.ts txFrames formula.
        assertTrue(comp.contains("const hasOutgoingUnderlay ="))
        assertTrue(comp.contains("item.index > 0 && trKind !== 'cut' && item.durationInFrames > 2"))
        assertTrue(comp.contains("`${'$'}{segKey}-tx-out`"))
        assertTrue(comp.contains("const prevHoldTrimBefore = prevItem.trimBeforeFrames + prevHoldSourceOffset;"))
        assertTrue(comp.contains("const effectivePlaybackRate = isOutgoingHold ? 1 : targetItem.playbackRate;"))
        assertTrue(comp.contains("const effectiveVol = isOutgoingHold ? 0 : targetSegVol;"))
        assertTrue(comp.contains("muted={isOutgoingHold || panelIdx > 0 || effectiveVol <= 0}"))
        assertTrue(comp.contains("muted={isOutgoingHold || effectiveVol <= 0}"))
        assertTrue(comp.contains("<Freeze frame={0}>"))
        assertTrue(edl.contains("const trFrames = Math.max(2, Math.min(Math.floor(durationInFrames * 0.45), Math.round(transitionDurationSec * safeFps)));"))

        // 3. Verify txFrames & edge cases execute identically in Node (if available).
        if (hasTool("node", "--version")) {
            val jsCheck = """
const calcTxFrames = (idx, kind, dur, fps, trSec = 0.28) => {
  const has = idx > 0 && kind !== 'cut' && dur > 2;
  if (!has) return 0;
  return Math.max(2, Math.min(Math.floor(dur * 0.45), Math.round(trSec * Math.max(1, fps || 30))));
};
const assertEq = (a, b, msg) => { if (a !== b) throw new Error(msg + ': ' + a + ' != ' + b); };
assertEq(calcTxFrames(0, 'fade', 60, 30), 0, 'first segment must not render outgoing underlay');
assertEq(calcTxFrames(1, 'cut', 60, 30), 0, 'cut transition must not render outgoing underlay');
assertEq(calcTxFrames(1, 'fade', 2, 30), 0, 'tiny <=2f segment excluded');
assertEq(calcTxFrames(1, 'fade', 3, 30), 2, '3f segment clamps to 2f');
assertEq(calcTxFrames(1, 'wipe-left', 60, 30, 0.28), 8, 'default 0.28s at 30fps = 8f');
assertEq(calcTxFrames(1, 'zoom-punch', 20, 30, 1.0), 9, 'clamped to 45% of incoming duration');
console.log('OK');
""".trimIndent()
            val proc = ProcessBuilder("node", "-e", jsCheck).redirectErrorStream(true).start()
            val nodeOut = proc.inputStream.bufferedReader().readText()
            assertEquals("Node transition math failed:\n$nodeOut", 0, proc.waitFor())
        }

        // 4. RoughAnnotationOverlay sits above dark scrim inside its own camera-transformed wrapper.
        val scrimIdx = comp.indexOf("linear-gradient(to bottom, rgba(5, 7, 13, 0.14), rgba(5, 7, 13, 0.62))")
        val annIdx = comp.indexOf("<RoughAnnotationOverlay")
        assertTrue("Dark scrim marker missing", scrimIdx >= 0)
        assertTrue("RoughAnnotationOverlay missing", annIdx >= 0)
        assertTrue("RoughAnnotationOverlay should render above dark scrim", annIdx > scrimIdx)
        val beforeAnn = comp.substring(scrimIdx, annIdx)
        assertTrue(
            "RoughAnnotationOverlay wrapper must share buildCameraTransform(camera)",
            beforeAnn.contains("transform: buildCameraTransform(camera)"),
        )
        assertTrue(
            "RoughAnnotationOverlay wrapper must use centered transformOrigin",
            beforeAnn.contains("transformOrigin: 'center center'"),
        )
    }

    @Test
    fun reanimateHarnessDoc_matchesActualJpegQuality85() {
        val docFile = listOf(
            File("REANIMATE_AGENT_HARNESS.md"),
            File("../REANIMATE_AGENT_HARNESS.md"),
        ).firstOrNull { it.isFile } ?: return
        val text = docFile.readText(StandardCharsets.UTF_8)
        assertFalse("Doc should not reference stale --jpeg-quality=95", text.contains("--jpeg-quality=95"))
        assertTrue("Doc should reference --jpeg-quality=85", text.contains("--jpeg-quality=85"))
        assertFalse("Doc should not state old 2-color gradient rule", text.contains("Maksimal 2 warna gradasi"))
        assertTrue("Doc should document solid-first default", text.contains("Solid-First"))
        assertFalse(
            "Doc should not falsely claim audio.m4a always runs first on chunked H.264",
            text.contains("selalu memprioritaskan satu pass audio kontinu (`audio.m4a`)"),
        )
        listOf(
            "ALL_CHUNKS_HAVE_AUDIO=1",
            "audio.m4a",
            "surfaceTheme",
            "videoEffects",
            "cutaways",
            "kineticTitles",
            "beatEffects",
            "speedRamp",
            "audioPreRollSec",
            "foregroundMaskPath",
            "lutPreset",
            "audioFx",
            "videoFilterPreset",
            "lookPreset",
            "isolate_subject",
            "precomposite_grid",
            "analyze_audio_beats",
        ).forEach { token ->
            assertTrue("REANIMATE_AGENT_HARNESS.md missing synced token '$token'", text.contains(token))
        }
    }

    @Test
    fun lightAndPaperThemes_useSurfacePaletteContrastAndAdaptiveOutlines() {
        val files = scaffoldRemotionFiles()
        val mainVideo = files.getValue("src/remotion/MainVideo.tsx")
        val hookScene = files.getValue("src/remotion/scenes/HookScene.tsx")
        val showcaseScene = files.getValue("src/remotion/scenes/ShowcaseScene.tsx")
        val ctaScene = files.getValue("src/remotion/scenes/CtaScene.tsx")
        val comp = files.getValue("src/remotion/ClipCompositor.tsx")
        val cutaways = files.getValue("src/remotion/MotionCutaways.tsx")

        // MotionMainVideo HUD & stroke adapt to surfacePalette
        assertTrue(mainVideo.contains("color: surfacePalette.textMuted"))
        assertTrue(mainVideo.contains("<span style={{ color: surfacePalette.textPrimary }}>{currentTimecode}</span>"))
        assertTrue(mainVideo.contains("surfacePalette.isLight ? 'rgba(15, 23, 42, 0.14)' : 'rgba(255, 255, 255, 0.14)'"))
        assertTrue(mainVideo.contains("buildStrokeShadow(getReadableTextColor(tokenColor, '#020617', '#ffffff'))"))
        assertTrue(mainVideo.contains("<HookScene {...props} surfaceTheme={surfacePalette.mode} />"))
        assertTrue(mainVideo.contains("<ShowcaseScene {...props} surfaceTheme={surfacePalette.mode} />"))
        assertTrue(mainVideo.contains("<CtaScene {...props} surfaceTheme={surfacePalette.mode} />"))

        // Scenes resolve surfacePalette instead of hardcoded dark-only text/card colors
        assertTrue(hookScene.contains("resolveSurfacePalette("))
        assertFalse(hookScene.contains("color: '#ffffff'"))
        assertFalse(hookScene.contains("color: '#cbd5e1'"))
        assertTrue(showcaseScene.contains("background: surfacePalette.cardBg"))
        assertFalse(showcaseScene.contains("color: '#f8fafc'"))
        assertTrue(ctaScene.contains("color: surfacePalette.textPrimary"))
        assertTrue(ctaScene.contains("color: getReadableTextColor(accentHex)"))

        // EDL caption highlight honors explicit override -> secondaryHex -> profile fallback
        assertTrue(comp.contains("const explicitCaptionHighlight = effectiveDirectorOverride?.captionHighlightHex?.trim();"))
        assertTrue(comp.contains("const activeColor = explicitCaptionHighlight || secondaryHex?.trim() || profile.captionHighlightHex;"))
        assertTrue(comp.contains("getReadableTextColor(activeColor, '#05070d', '#f8fafc')"))
        assertTrue(comp.contains("const strokeHex = getReadableTextColor(tokenColor, '#000000', '#ffffff');"))

        // Execute activeColor precedence + stroke contrast rules in Node (when available)
        if (hasTool("node", "--version")) {
            val jsCheck = """
const pickActive = (overrideHex, secondaryHex, profileHex) => {
  const explicit = overrideHex && overrideHex.trim() ? overrideHex.trim() : '';
  return explicit || (secondaryHex && secondaryHex.trim() ? secondaryHex.trim() : '') || profileHex;
};
const assertEq = (a, b, msg) => { if (a !== b) throw new Error(msg + ': ' + a + ' != ' + b); };
assertEq(pickActive('#facc15', '#06b6d4', '#f59e0b'), '#facc15', 'explicit override wins');
assertEq(pickActive(undefined, '#ec4899', '#f59e0b'), '#ec4899', 'secondaryHex beats genre default');
assertEq(pickActive('   ', '#0a0a0a', '#38bdf8'), '#0a0a0a', 'blank override falls through to secondaryHex');
assertEq(pickActive(undefined, '', '#38bdf8'), '#38bdf8', 'empty secondaryHex falls back to profile default');
console.log('OK');
""".trimIndent()
            val proc = ProcessBuilder("node", "-e", jsCheck).redirectErrorStream(true).start()
            val nodeOut = proc.inputStream.bufferedReader().readText()
            assertEquals("Node activeColor test failed:\n$nodeOut", 0, proc.waitFor())
        }

        // MotionCutaways: steps connector adapts on light theme, slam outline adapts to text luminance, stat glass scales once
        assertTrue(cutaways.contains("stroke={isLightTheme ? 'rgba(15,23,42,0.16)' : 'rgba(255,255,255,0.16)'}"))
        assertTrue(cutaways.contains("textShadow: buildOutlineShadow(getReadableTextColor(accent, '#000000', '#ffffff'))"))
        assertTrue(cutaways.contains("textShadow: buildOutlineShadow(getReadableTextColor(textPrimary, '#000000', '#ffffff'))"))
        assertTrue(cutaways.contains("transform: isGlass ? undefined : `scale(${'$'}{statScale.toFixed(3)})`,"))
    }
}
