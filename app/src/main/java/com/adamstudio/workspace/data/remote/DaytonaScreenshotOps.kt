package com.adamstudio.workspace.data.remote

import org.json.JSONArray
import org.json.JSONObject

internal suspend fun DaytonaClient.capturePreviewScreenshotsImpl(
    sandboxId: String?,
    projectId: String = "",
    files: List<Pair<String, String>> = emptyList(),
    deletedPaths: List<String> = emptyList(),
    port: Int = 5173,
    route: String = "/",
    viewports: List<String> = listOf("desktop", "mobile"),
    fullPage: Boolean = false,
    apiKey: String,
    apiUrl: String? = null,
): DaytonaScreenshotResult {
    var ensuredSbId: String? = sandboxId
    return suspendRunCatching {
        val sbId = ensureSandbox(sandboxId, projectId, apiKey, apiUrl).getOrThrow().also { ensuredSbId = it }
        var tb = resolveToolboxBaseUrl(sbId, apiKey, apiUrl)
        val safePort = port.coerceIn(1024, 65535)
        val cleanRoute = if (route.isBlank()) "/" else if (route.startsWith("/")) route else "/$route"

        if (files.isNotEmpty() || deletedPaths.isNotEmpty()) {
            tb = syncFiles(
                sandboxId = sbId,
                toolboxBaseUrl = tb,
                files = files,
                deletedPaths = deletedPaths,
                allowEmpty = deletedPaths.isNotEmpty(),
                projectId = projectId,
                apiKey = apiKey,
                apiUrl = apiUrl,
            )
        }

        val pathBootstrap = "export PATH=\"/usr/local/bin:\${'$'}HOME/.local/bin:\${'$'}PATH\"; " +
            "if ! command -v node >/dev/null 2>&1 && [ -s \"\${'$'}HOME/.nvm/nvm.sh\" ]; then . \"\${'$'}HOME/.nvm/nvm.sh\" >/dev/null 2>&1 || true; fi"

        // Ensure local dev/preview server is listening on 127.0.0.1:$safePort before taking screenshots
        val probeAliveCmd = """
$pathBootstrap
if command -v curl >/dev/null 2>&1; then
  curl -fsS -m 3 -o /dev/null http://127.0.0.1:$safePort && echo "__ALIVE__" || echo "__DEAD__"
elif command -v node >/dev/null 2>&1; then
  node -e "fetch('http://127.0.0.1:$safePort').then(r=>console.log(r.status<500?'__ALIVE__':'__DEAD__')).catch(()=>console.log('__DEAD__'))"
else
  echo "__DEAD__"
fi
""".trimIndent()
        val probeRes = execCommand(sbId, tb, probeAliveCmd, timeoutSec = 20, apiKey = apiKey, apiUrl = apiUrl)
        tb = probeRes.toolboxBaseUrl
        if (!probeRes.output.contains("__ALIVE__")) {
            val deployRes = deployAndPreview(
                sandboxId = sbId,
                projectId = projectId,
                files = files,
                deletedPaths = deletedPaths,
                port = safePort,
                preferBundle = false,
                apiKey = apiKey,
                apiUrl = apiUrl,
            )
            if (!deployRes.ok) {
                return DaytonaScreenshotResult(
                    ok = false,
                    sandboxId = sbId,
                    message = deployRes.message ?: "Dev server gagal dijalankan untuk screenshot.",
                    output = deployRes.output,
                )
            }
        }

        val requestedViewports = viewports
            .map { it.trim().lowercase() }
            .filter { it == "desktop" || it == "mobile" || it == "tablet" }
            .distinct()
            .ifEmpty { listOf("desktop", "mobile") }

        val vpJson = JSONArray(requestedViewports).toString()
        val fullPageFlag = if (fullPage) "true" else "false"
        val targetUrl = "http://127.0.0.1:$safePort$cleanRoute"

        val runnerJs = """
const fs = require('fs');
const path = require('path');

function findExistingChrome() {
  const candidates = [
    process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH,
    '/usr/bin/chromium',
    '/usr/bin/chromium-browser',
    '/usr/bin/google-chrome',
    '/usr/bin/google-chrome-stable',
  ].filter(Boolean);
  for (const c of candidates) {
    try { if (fs.existsSync(c)) return c; } catch {}
  }
  const cacheDirs = [
    path.join(process.env.HOME || '/root', '.cache', 'ms-playwright'),
    '/ms-playwright',
    '/root/.cache/ms-playwright',
  ];
  for (const base of cacheDirs) {
    try {
      if (!fs.existsSync(base)) continue;
      for (const entry of fs.readdirSync(base)) {
        if (!entry.startsWith('chromium')) continue;
        const p1 = path.join(base, entry, 'chrome-linux', 'chrome');
        const p2 = path.join(base, entry, 'chrome-linux64', 'chrome');
        if (fs.existsSync(p1)) return p1;
        if (fs.existsSync(p2)) return p2;
      }
    } catch {}
  }
  return null;
}

(async () => {
  let pw;
  try {
    pw = require('/tmp/adam-pw/node_modules/playwright');
  } catch {
    try {
      pw = require('playwright');
    } catch {
      pw = require('/tmp/adam-pw/node_modules/playwright-core');
    }
  }

  const exePath = findExistingChrome();
  const launchOpts = {
    headless: true,
    args: ['--no-sandbox', '--disable-setuid-sandbox', '--disable-dev-shm-usage', '--disable-gpu'],
  };
  if (exePath) launchOpts.executablePath = exePath;

  const browser = await pw.chromium.launch(launchOpts);
  const viewports = $vpJson;
  const specMap = {
    desktop: { width: 1440, height: 900, isMobile: false, hasTouch: false, deviceScaleFactor: 1 },
    tablet: { width: 768, height: 1024, isMobile: true, hasTouch: true, deviceScaleFactor: 1 },
    mobile: { width: 390, height: 844, isMobile: true, hasTouch: true, deviceScaleFactor: 2 },
  };
  const captures = [];

  try {
    for (const vpName of viewports) {
      const spec = specMap[vpName] || specMap.desktop;
      const context = await browser.newContext({
        viewport: { width: spec.width, height: spec.height },
        isMobile: spec.isMobile,
        hasTouch: spec.hasTouch,
        deviceScaleFactor: spec.deviceScaleFactor,
      });
      const page = await context.newPage();
      const consoleErrors = [];
      const pageErrors = [];
      const httpErrors = [];

      page.on('console', (msg) => {
        if (msg.type() === 'error' && consoleErrors.length < 15) {
          consoleErrors.push(msg.text().slice(0, 260));
        }
      });
      page.on('pageerror', (err) => {
        if (pageErrors.length < 15) {
          pageErrors.push(String(err && err.message ? err.message : err).slice(0, 260));
        }
      });
      page.on('response', (resp) => {
        try {
          const st = resp.status();
          const u = resp.url();
          if (st >= 400 && !u.endsWith('/favicon.ico') && httpErrors.length < 15) {
            httpErrors.push(st + ' ' + u.slice(0, 180));
          }
        } catch {}
      });

      await page.goto(${JSONObject.quote(targetUrl)}, { waitUntil: 'networkidle', timeout: 25000 }).catch(async () => {
        await page.goto(${JSONObject.quote(targetUrl)}, { waitUntil: 'domcontentloaded', timeout: 20000 });
      });
      await page.waitForTimeout(1100);

      const metrics = await page.evaluate(() => {
        const docEl = document.documentElement;
        const body = document.body;
        const root = document.getElementById('root') || document.getElementById('app') || body;
        const overflowPx = Math.max(0, Math.round((docEl ? docEl.scrollWidth : 0) - window.innerWidth));
        const textLen = ((root && root.innerText) || '').trim().length;
        return {
          title: document.title || '',
          overflowPx,
          rootTextLength: textLen,
        };
      });

      const buf = await page.screenshot({
        type: 'jpeg',
        quality: 88,
        fullPage: $fullPageFlag,
      });

      captures.push({
        viewport: vpName,
        width: spec.width,
        height: spec.height,
        mimeType: 'image/jpeg',
        base64Data: buf.toString('base64'),
        documentTitle: metrics.title,
        consoleErrors,
        pageErrors,
        httpErrors,
        horizontalOverflowPx: metrics.overflowPx,
        rootTextLength: metrics.rootTextLength,
      });
      await context.close();
    }
  } finally {
    await browser.close();
  }

  console.log('__ADAM_SS_START__');
  console.log(JSON.stringify({ ok: true, captures }));
  console.log('__ADAM_SS_END__');
})().catch((err) => {
  console.log('__ADAM_SS_START__');
  console.log(JSON.stringify({ ok: false, error: String(err && err.stack ? err.stack : err).slice(0, 1200) }));
  console.log('__ADAM_SS_END__');
  process.exit(1);
});
""".trimIndent()

        val runnerB64 = toB64(runnerJs)
        val cmd = """
$pathBootstrap
PW_DIR="/tmp/adam-pw"
if [ ! -d "${'$'}PW_DIR/node_modules/playwright" ] && [ ! -d "${'$'}PW_DIR/node_modules/playwright-core" ]; then
  mkdir -p "${'$'}PW_DIR"
  cd "${'$'}PW_DIR"
  npm init -y >/dev/null 2>&1 || true
  npm install --no-audit --no-fund playwright >/dev/null 2>&1 || npm install --no-audit --no-fund playwright-core >/dev/null 2>&1
fi
HAS_CHROME=0
for c in /usr/bin/chromium /usr/bin/chromium-browser /usr/bin/google-chrome /usr/bin/google-chrome-stable; do
  if [ -x "${'$'}c" ]; then HAS_CHROME=1; break; fi
done
if [ "${'$'}HAS_CHROME" -eq 0 ] && ! ls -d "${'$'}HOME"/.cache/ms-playwright/chromium* >/dev/null 2>&1 && ! ls -d /ms-playwright/chromium* >/dev/null 2>&1; then
  (cd "${'$'}PW_DIR" && npx playwright install chromium --with-deps >/dev/null 2>&1) || (cd "${'$'}PW_DIR" && npx playwright install chromium >/dev/null 2>&1) || true
fi
printf '%s' '$runnerB64' | base64 -d > /tmp/adam-ss-runner.cjs
NODE_PATH="${'$'}PW_DIR/node_modules:${'$'}NODE_PATH" node /tmp/adam-ss-runner.cjs
""".trimIndent()

        val execRes = execCommand(
            sandboxId = sbId,
            toolboxBaseUrl = tb,
            command = cmd,
            cwd = "\$HOME/adam-app",
            timeoutSec = 210,
            apiKey = apiKey,
            apiUrl = apiUrl,
        )

        if (!execRes.output.contains("__ADAM_SS_START__")) {
            return DaytonaScreenshotResult(
                ok = false,
                sandboxId = sbId,
                message = "Gagal menangkap screenshot di Daytona VM (Chromium/Playwright belum siap).",
                output = execRes.output.takeLast(1200),
            )
        }

        val jsonBody = execRes.output
            .substringAfter("__ADAM_SS_START__")
            .substringBefore("__ADAM_SS_END__")
            .trim()
        val parsed = runCatching { JSONObject(jsonBody) }.getOrNull()
        if (parsed == null || !parsed.optBoolean("ok", false)) {
            val errMsg = parsed?.optString("error")?.ifBlank { null } ?: "Gagal menjalankan Playwright screenshot."
            return DaytonaScreenshotResult(
                ok = false,
                sandboxId = sbId,
                message = errMsg.take(300),
                output = execRes.output.takeLast(1200),
            )
        }

        val capArr = parsed.optJSONArray("captures") ?: JSONArray()
        val captures = (0 until capArr.length()).mapNotNull { idx ->
            val obj = capArr.optJSONObject(idx) ?: return@mapNotNull null
            val b64 = obj.optString("base64Data")
            if (b64.isBlank()) return@mapNotNull null
            val cErrs = obj.optJSONArray("consoleErrors")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
            }.orEmpty()
            val pErrs = obj.optJSONArray("pageErrors")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
            }.orEmpty()
            val hErrs = obj.optJSONArray("httpErrors")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
            }.orEmpty()
            DaytonaScreenshotCapture(
                viewport = obj.optString("viewport", "desktop"),
                width = obj.optInt("width", 1440),
                height = obj.optInt("height", 900),
                mimeType = obj.optString("mimeType", "image/jpeg"),
                base64Data = b64,
                documentTitle = obj.optString("documentTitle", ""),
                consoleErrors = cErrs,
                pageErrors = pErrs,
                httpErrors = hErrs,
                horizontalOverflowPx = obj.optInt("horizontalOverflowPx", 0),
                rootTextLength = obj.optInt("rootTextLength", 0),
            )
        }

        if (captures.isEmpty()) {
            DaytonaScreenshotResult(
                ok = false,
                sandboxId = sbId,
                message = "Screenshot selesai tetapi hasil gambar kosong.",
                output = execRes.output.takeLast(800),
            )
        } else {
            DaytonaScreenshotResult(
                ok = true,
                sandboxId = sbId,
                captures = captures,
                message = "Berhasil mengambil ${captures.size} screenshot dari Daytona VM.",
            )
        }
    }.getOrElse { e ->
        DaytonaScreenshotResult(
            ok = false,
            sandboxId = ensuredSbId,
            message = e.message ?: "Gagal mengambil screenshot di Daytona VM.",
        )
    }
}
