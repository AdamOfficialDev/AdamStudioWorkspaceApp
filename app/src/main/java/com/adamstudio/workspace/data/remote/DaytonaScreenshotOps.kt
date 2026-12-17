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
    selector: String? = null,
    textTarget: String? = null,
    scrollPercent: Int? = null,
    captureScope: String = "auto",
    actions: List<DaytonaScreenshotAction> = emptyList(),
    allowGradients: Boolean = true,
    allowMultiStopGradients: Boolean = false,
    auditVariants: Boolean = true,
    apiKey: String,
    apiUrl: String? = null,
): DaytonaScreenshotResult {
    var ensuredSbId: String? = sandboxId
    return suspendRunCatching {
        val sbId = ensureSandbox(sandboxId, projectId, apiKey, apiUrl).getOrThrow().also { ensuredSbId = it }
        var tb = resolveToolboxBaseUrl(sbId, apiKey, apiUrl)
        val safePort = port.coerceIn(1024, 65535)
        val cleanRoute = if (route.isBlank()) "/" else if (route.startsWith("/")) route else "/$route"

        var syncOutcome: DaytonaSyncOutcome? = null
        if (files.isNotEmpty() || deletedPaths.isNotEmpty()) {
            syncOutcome = syncFilesWithOutcomeImpl(
                sandboxId = sbId,
                toolboxBaseUrl = tb,
                files = files,
                deletedPaths = deletedPaths,
                allowEmpty = deletedPaths.isNotEmpty(),
                projectId = projectId,
                apiKey = apiKey,
                apiUrl = apiUrl,
            )
            tb = syncOutcome.toolboxBaseUrl
        }

        // Ensure local dev/preview server is listening and fresh on 127.0.0.1:$safePort before taking screenshots
        val probeAliveCmd = """
$DAYTONA_PATH_BOOTSTRAP
if command -v curl >/dev/null 2>&1; then
  ST="${'$'}(curl -sS -m 3 -o /dev/null -w '%{http_code}' http://127.0.0.1:$safePort 2>/dev/null || echo 000)"
  [ "${'$'}ST" != "000" ] && [ "${'$'}ST" -lt 500 ] && echo "__ALIVE__" || echo "__DEAD__"
elif command -v node >/dev/null 2>&1; then
  node -e "fetch('http://127.0.0.1:$safePort').then(r=>console.log(r.status<500?'__ALIVE__':'__DEAD__')).catch(()=>console.log('__DEAD__'))"
else
  echo "__DEAD__"
fi
HOST_MODE="${'$'}(cat "${'$'}HOME/adam-app/.adam-host/mode" 2>/dev/null || echo 'dev')"
echo "__HOST_MODE__=${'$'}HOST_MODE"
""".trimIndent()
        val probeRes = execCommand(sbId, tb, probeAliveCmd, timeoutSec = 20, apiKey = apiKey, apiUrl = apiUrl)
        tb = probeRes.toolboxBaseUrl
        val serverAlive = probeRes.output.contains("__ALIVE__")
        val hostMode = probeRes.output.lineSequence()
            .firstOrNull { it.startsWith("__HOST_MODE__=") }
            ?.removePrefix("__HOST_MODE__=")
            ?.trim()
            ?.lowercase()
            ?: "dev"
        val changedDeltaPaths = syncOutcome?.deltaPaths.orEmpty()
        val hasChangedFiles = changedDeltaPaths.isNotEmpty() || (syncOutcome?.deletedPathsCount ?: 0) > 0
        val needRebuildRestart = !serverAlive || (
            hasChangedFiles && (
                hostMode == "production" ||
                    touchesBackendOrServerConfig(changedDeltaPaths, deletedPaths)
                )
            )
        var previewUrl: String? = null
        var previewToken: String? = null
        var effectiveHostMode: String = hostMode
        if (needRebuildRestart) {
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
            previewUrl = deployRes.previewUrl
            previewToken = deployRes.previewToken
            effectiveHostMode = "dev"
        } else if (serverAlive) {
            val fetched = runCatching { getPreviewUrl(sbId, safePort, apiKey, apiUrl) }.getOrNull()
            previewUrl = fetched?.first
            previewToken = fetched?.second
        }

        val requestedViewports = viewports
            .map { it.trim().lowercase() }
            .filter { it == "desktop" || it == "mobile" || it == "tablet" }
            .distinct()
            .ifEmpty { listOf("desktop", "mobile") }

        val effectiveScope = when {
            fullPage -> "fullpage"
            captureScope.trim().lowercase() in setOf("auto", "viewport", "element", "fullpage") ->
                captureScope.trim().lowercase()
            else -> "auto"
        }
        val cleanSelector = selector?.trim()?.takeIf { it.isNotBlank() }
        val cleanTextTarget = textTarget?.trim()?.takeIf { it.isNotBlank() }
        val cleanScrollPct = scrollPercent?.coerceIn(0, 100)
        val actionsJson = JSONArray().apply {
            actions.take(10).forEach { act ->
                put(
                    JSONObject().apply {
                        put("type", act.type.trim().lowercase())
                        act.selector?.takeIf { it.isNotBlank() }?.let { put("selector", it) }
                        act.text?.takeIf { it.isNotBlank() }?.let { put("text", it) }
                        act.value?.let { put("value", it) }
                        act.ms?.let { put("ms", it.coerceIn(50, 5000)) }
                    },
                )
            }
        }.toString()

        val vpJson = JSONArray(requestedViewports).toString()
        val targetUrl = "http://127.0.0.1:$safePort$cleanRoute"

        val runnerJs = buildSmartScreenshotRunnerJs(
            targetUrl = targetUrl,
            vpJson = vpJson,
            captureScope = effectiveScope,
            selector = cleanSelector,
            textTarget = cleanTextTarget,
            scrollPercent = cleanScrollPct,
            actionsJson = actionsJson,
            allowGradients = allowGradients,
            allowMultiStopGradients = allowMultiStopGradients,
            auditVariants = auditVariants,
        )

        val runnerB64 = toB64(runnerJs)
        val cmd = buildPlaywrightExecCommand("/tmp/adam-ss-runner.cjs", runnerB64)

        val execRes = execCommandResilient(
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
                previewUrl = previewUrl,
                previewToken = previewToken,
                hostingMode = effectiveHostMode,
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
                previewUrl = previewUrl,
                previewToken = previewToken,
                hostingMode = effectiveHostMode,
                message = errMsg.take(300),
                output = execRes.output.takeLast(1200),
            )
        }

        val capArr = parsed.optJSONArray("captures") ?: JSONArray()
        val captures = (0 until capArr.length()).mapNotNull { idx ->
            val obj = capArr.optJSONObject(idx) ?: return@mapNotNull null
            val b64 = obj.optString("base64Data")
            if (b64.isBlank()) return@mapNotNull null
            fun JSONObject.optStrList(k: String): List<String> =
                optJSONArray(k)?.let { arr ->
                    (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
                }.orEmpty()
            val cErrs = obj.optStrList("consoleErrors")
            val pErrs = obj.optStrList("pageErrors")
            val hErrs = obj.optStrList("httpErrors")
            val sections = obj.optStrList("discoveredSections")
            val actErrors = obj.optStrList("actionErrors")
            val brokenImgUrls = obj.optStrList("brokenImageUrls")
            val clippedList = obj.optStrList("clippedDetails")
            val wcagDetails = obj.optStrList("wcagContrastDetails")
            val domWarnings = obj.optStrList("domAuditWarnings")
            val rawCls = obj.optDouble("clsScore", 0.0)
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
                captureMode = obj.optString("captureMode", "viewport"),
                matchedTarget = obj.optString("matchedTarget", "").takeIf { it.isNotBlank() },
                scrollY = obj.optInt("scrollY", 0),
                documentHeight = obj.optInt("documentHeight", 0),
                discoveredSections = sections,
                actionErrors = actErrors,
                brokenImageCount = obj.optInt("brokenImageCount", brokenImgUrls.size),
                brokenImageUrls = brokenImgUrls,
                emptySvgCount = obj.optInt("emptySvgCount", 0),
                clippedElementCount = obj.optInt("clippedElementCount", clippedList.size),
                clippedDetails = clippedList,
                deadControlCount = obj.optInt("deadControlCount", 0),
                missingLabelCount = obj.optInt("missingLabelCount", 0),
                unloadedFontCount = obj.optInt("unloadedFontCount", 0),
                clsScore = if (rawCls.isNaN()) 0.0 else rawCls,
                loadTimeMs = obj.optLong("loadTimeMs", 0L),
                domNodeCount = obj.optInt("domNodeCount", 0),
                heavyAssetCount = obj.optInt("heavyAssetCount", 0),
                wcagContrastIssueCount = obj.optInt("wcagContrastIssueCount", wcagDetails.size),
                wcagContrastDetails = wcagDetails,
                placeholderTextCount = obj.optInt("placeholderTextCount", 0),
                interactiveProbeNote = obj.optString("interactiveProbeNote", "").takeIf { it.isNotBlank() },
                domAuditWarnings = domWarnings,
                rawHtmlControlCount = obj.optInt("rawHtmlControlCount", 0),
                hasCustomScrollbar = obj.optBoolean("hasCustomScrollbar", true),
                lcpMs = obj.optLong("lcpMs", 0L),
                longTaskCount = obj.optInt("longTaskCount", 0),
                maxLongTaskMs = obj.optInt("maxLongTaskMs", 0),
                distortedImageCount = obj.optInt("distortedImageCount", 0),
                smallTapTargetCount = obj.optInt("smallTapTargetCount", 0),
                overlapIssueCount = obj.optInt("overlapIssueCount", 0),
                gradientCount = obj.optInt("gradientCount", 0),
                garishGradientCount = obj.optInt("garishGradientCount", 0),
                stuckHiddenCount = obj.optInt("stuckHiddenCount", 0),
                themeProbeNote = obj.optString("themeProbeNote", "").takeIf { it.isNotBlank() },
            )
        }

        if (captures.isEmpty()) {
            DaytonaScreenshotResult(
                ok = false,
                sandboxId = sbId,
                previewUrl = previewUrl,
                previewToken = previewToken,
                hostingMode = effectiveHostMode,
                message = "Screenshot selesai tetapi hasil gambar kosong.",
                output = execRes.output.takeLast(800),
            )
        } else {
            DaytonaScreenshotResult(
                ok = true,
                sandboxId = sbId,
                previewUrl = previewUrl,
                previewToken = previewToken,
                hostingMode = effectiveHostMode,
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

internal fun buildSmartScreenshotRunnerJs(
    targetUrl: String,
    vpJson: String,
    captureScope: String,
    selector: String?,
    textTarget: String?,
    scrollPercent: Int?,
    actionsJson: String,
    allowGradients: Boolean = false,
    allowMultiStopGradients: Boolean = false,
    auditVariants: Boolean = true,
): String {
    val selectorLiteral = if (selector != null) JSONObject.quote(selector) else "null"
    val textTargetLiteral = if (textTarget != null) JSONObject.quote(textTarget) else "null"
    val scrollPctLiteral = scrollPercent?.toString() ?: "null"
    val allowGradientsLiteral = if (allowGradients) "true" else "false"
    val allowMultiStopLiteral = if (allowMultiStopGradients) "true" else "false"
    val auditVariantsLiteral = if (auditVariants) "true" else "false"
    return """
const fs = require('fs');
const path = require('path');

$JS_FIND_EXISTING_CHROME

$JS_RESOLVE_ACTION_LOCATOR

$JS_ACQUIRE_WARM_BROWSER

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

  const acquired = await acquireWarmBrowser(pw, launchOpts);
  const browser = acquired.browser;
  const viewports = $vpJson;
  const captureScope = ${JSONObject.quote(captureScope)};
  const targetSelector = $selectorLiteral;
  const targetText = $textTargetLiteral;
  const targetScrollPct = $scrollPctLiteral;
  const allowGradients = $allowGradientsLiteral;
  const allowMultiStopGradients = $allowMultiStopLiteral;
  const auditVariants = $auditVariantsLiteral;
  const actions = $actionsJson;
  const specMap = {
    desktop: { width: 1440, height: 900, isMobile: false, hasTouch: false, deviceScaleFactor: 1.25 },
    tablet: { width: 768, height: 1024, isMobile: true, hasTouch: true, deviceScaleFactor: 1.5 },
    mobile: { width: 390, height: 844, isMobile: true, hasTouch: true, deviceScaleFactor: 2 },
  };
  const captures = [];

  async function runVariantAudit(targetPage, label) {
    try {
      return await targetPage.evaluate((lbl) => {
        const docEl = document.documentElement;
        const overflowPx = Math.max(0, Math.round((docEl ? docEl.scrollWidth : 0) - window.innerWidth));
        const brokenImageUrls = [];
        for (const img of Array.from(document.querySelectorAll('img'))) {
          const st = window.getComputedStyle(img);
          if (st.display === 'none' || st.visibility === 'hidden') continue;
          const r = img.getBoundingClientRect();
          if (r.bottom < -40 || r.top > window.innerHeight + 40) continue;
          if (!img.complete || img.naturalWidth === 0) {
            const u = img.currentSrc || img.getAttribute('src') || '(no-src)';
            if (brokenImageUrls.length < 6) brokenImageUrls.push(String(u).slice(0, 120));
          }
        }
        let stuckHiddenCount = 0;
        try {
          const revealCandidates = Array.from(document.querySelectorAll('main section, section, article, main h1, main h2, main h3, [data-section], [data-reveal], [data-animate]')).slice(0, 120);
          for (const el of revealCandidates) {
            if (el.getAttribute('aria-hidden') === 'true' || (typeof el.className === 'string' && el.className.includes('sr-only'))) continue;
            const st = window.getComputedStyle(el);
            if (st.display === 'none') continue;
            const r = el.getBoundingClientRect();
            if (r.width < 40 || r.height < 16) continue;
            if (r.bottom <= 24 || r.top >= window.innerHeight - 24) continue;
            if (st.visibility === 'hidden' || Number(st.opacity) < 0.08) stuckHiddenCount += 1;
          }
        } catch {}
        $JS_DOM_CONTRAST_AND_PLACEHOLDER
        const wcag = auditWcagAndPlaceholders();
        const domAuditWarnings = [];
        if (overflowPx > 0) domAuditWarnings.push('[' + lbl + '] overflow horizontal ' + overflowPx + 'px');
        if (brokenImageUrls.length > 0) domAuditWarnings.push('[' + lbl + '] ' + brokenImageUrls.length + ' gambar rusak');
        if (wcag.wcagContrastIssueCount > 0) domAuditWarnings.push('[' + lbl + '] ' + wcag.wcagContrastIssueCount + ' teks kontras WCAG rendah (' + wcag.wcagContrastDetails.join(', ') + ')');
        if (stuckHiddenCount > 0) domAuditWarnings.push('[' + lbl + '] ' + stuckHiddenCount + ' elemen terlihat masih opacity: 0 / hidden');
        return {
          overflowPx,
          brokenImageCount: brokenImageUrls.length,
          brokenImageUrls,
          wcagContrastIssueCount: wcag.wcagContrastIssueCount || 0,
          wcagContrastDetails: wcag.wcagContrastDetails || [],
          stuckHiddenCount,
          domAuditWarnings,
        };
      }, label);
    } catch {
      return {
        overflowPx: 0,
        brokenImageCount: 0,
        brokenImageUrls: [],
        wcagContrastIssueCount: 0,
        wcagContrastDetails: [],
        stuckHiddenCount: 0,
        domAuditWarnings: [],
      };
    }
  }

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
      await page.addInitScript(() => {
        window.__adamCls = 0;
        window.__adamLcpMs = 0;
        window.__adamLongTaskCount = 0;
        window.__adamMaxLongTaskMs = 0;
        try {
          if (typeof PerformanceObserver !== 'undefined') {
            const clsObs = new PerformanceObserver((list) => {
              for (const entry of list.getEntries()) {
                if (!entry.hadRecentInput) window.__adamCls += entry.value;
              }
            });
            clsObs.observe({ type: 'layout-shift', buffered: true });

            const lcpObs = new PerformanceObserver((list) => {
              const entries = list.getEntries();
              if (entries && entries.length) {
                const last = entries[entries.length - 1];
                const t = last.renderTime || last.loadTime || last.startTime || 0;
                if (t > 0) window.__adamLcpMs = Math.round(t);
              }
            });
            lcpObs.observe({ type: 'largest-contentful-paint', buffered: true });

            const ltObs = new PerformanceObserver((list) => {
              for (const entry of list.getEntries()) {
                const dur = Math.round(entry.duration || 0);
                if (dur >= 50) {
                  window.__adamLongTaskCount += 1;
                  if (dur > window.__adamMaxLongTaskMs) window.__adamMaxLongTaskMs = dur;
                }
              }
            });
            ltObs.observe({ type: 'longtask', buffered: true });
          }
        } catch {}
      });
      const consoleErrors = [];
      const pageErrors = [];
      const httpErrors = [];
      const actionErrors = [];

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
      await page.evaluate(() => (document.fonts ? document.fonts.ready : Promise.resolve())).catch(() => {});
      await page.waitForTimeout(900);

      for (const act of actions) {
        try {
          const t = String(act.type || '').toLowerCase();
          if (t === 'wait') {
            await page.waitForTimeout(Math.min(5000, Math.max(50, Number(act.ms) || 500)));
          } else if (t === 'click') {
            const loc = await resolveActionLocator(page, act.selector, act.text);
            if (!loc) throw new Error('Target click tidak ditemukan: ' + (act.selector || act.text || ''));
            await loc.scrollIntoViewIfNeeded().catch(() => {});
            await loc.click({ timeout: 5000 });
            await page.waitForTimeout(450);
          } else if (t === 'hover') {
            const loc = await resolveActionLocator(page, act.selector, act.text);
            if (!loc) throw new Error('Target hover tidak ditemukan: ' + (act.selector || act.text || ''));
            await loc.scrollIntoViewIfNeeded().catch(() => {});
            await loc.hover({ timeout: 5000 });
            await page.waitForTimeout(300);
          } else if (t === 'fill') {
            const loc = await resolveActionLocator(page, act.selector, act.text);
            if (!loc) throw new Error('Target fill tidak ditemukan: ' + (act.selector || act.text || ''));
            await loc.fill(String(act.value || ''), { timeout: 5000 });
            await page.waitForTimeout(250);
          } else if (t === 'scroll_to') {
            const loc = await resolveActionLocator(page, act.selector, act.text);
            if (!loc) throw new Error('Target scroll_to tidak ditemukan: ' + (act.selector || act.text || ''));
            await loc.scrollIntoViewIfNeeded().catch(() => {});
            await page.waitForTimeout(400);
          }
        } catch (actErr) {
          actionErrors.push(String(actErr && actErr.message ? actErr.message : actErr).slice(0, 180));
        }
      }

      const targetResolution = await page.evaluate(({ sel, txt, scrollPct }) => {
        const docEl = document.documentElement;
        const body = document.body;
        const docHeight = Math.max(docEl ? docEl.scrollHeight : 0, body ? body.scrollHeight : 0, window.innerHeight);

        function cssEscape(s) {
          const str = String(s || '');
          if (typeof CSS !== 'undefined' && typeof CSS.escape === 'function') return CSS.escape(str);
          return str.replace(/([^\w-])/g, '\\$1');
        }
        function buildSel(el) {
          if (!el || el.nodeType !== 1) return '';
          if (el.id) return '#' + cssEscape(el.id);
          const dsSection = el.getAttribute('data-section');
          if (dsSection) return el.tagName.toLowerCase() + '[data-section=' + JSON.stringify(dsSection) + ']';
          const dsTestId = el.getAttribute('data-testid');
          if (dsTestId) return el.tagName.toLowerCase() + '[data-testid=' + JSON.stringify(dsTestId) + ']';
          const tag = el.tagName.toLowerCase();
          const cls = (typeof el.className === 'string' ? el.className : '').trim().split(/\s+/).filter((c) => c && !c.includes(':') && c.length < 32).slice(0, 2);
          return cls.length ? tag + '.' + cls.map(cssEscape).join('.') : tag;
        }

        function pickSectionContainer(el) {
          if (!el) return null;
          const isHeadingOrInline = /^(H1|H2|H3|H4|H5|H6|P|SPAN|A|STRONG|EM|LABEL|BUTTON|LI)$/i.test(el.tagName);
          if (!isHeadingOrInline) {
            const r0 = el.getBoundingClientRect();
            if (r0.height >= 60) return el;
          }
          let cur = el.parentElement;
          let fallback = el;
          while (cur && cur !== document.body && cur !== document.documentElement) {
            const r = cur.getBoundingClientRect();
            if (r.height > docHeight * 0.78) break;
            if (/^(SECTION|ARTICLE|MAIN|HEADER|FOOTER|FORM|ASIDE|DIALOG)$/i.test(cur.tagName) || cur.getAttribute('role') === 'dialog' || cur.getAttribute('role') === 'region' || cur.hasAttribute('data-section')) {
              return cur;
            }
            if (r.height >= 120 && r.width >= window.innerWidth * 0.45) {
              fallback = cur;
            }
            cur = cur.parentElement;
          }
          return fallback;
        }

        function isVisible(el) {
          const st = window.getComputedStyle(el);
          if (st.display === 'none' || st.visibility === 'hidden' || Number(st.opacity) === 0) return false;
          const r = el.getBoundingClientRect();
          return r.width > 12 && r.height > 12;
        }

        let targetEl = null;
        let matchedLabel = '';

        if (sel) {
          try {
            const found = document.querySelector(sel);
            if (found && isVisible(found)) {
              targetEl = found;
              matchedLabel = sel;
            }
          } catch {}
        }

        if (!targetEl && txt) {
          const q = txt.trim().toLowerCase();
          const priorityNodes = Array.from(document.querySelectorAll('section, article, [data-section], [role="dialog"], [role="region"], h1, h2, h3, h4, main > div, [id]'));
          for (const node of priorityNodes) {
            if (!isVisible(node)) continue;
            const rawText = (node.innerText || node.textContent || '').trim().replace(/\s+/g, ' ');
            const aria = (node.getAttribute('aria-label') || node.id || '').toLowerCase();
            if ((rawText && rawText.toLowerCase().includes(q)) || (aria && aria.includes(q))) {
              targetEl = pickSectionContainer(node);
              matchedLabel = buildSel(targetEl) + ' ("' + txt + '")';
              break;
            }
          }
          if (!targetEl) {
            const walker = document.createTreeWalker(document.body || docEl, NodeFilter.SHOW_ELEMENT);
            let node;
            while ((node = walker.nextNode())) {
              if (!isVisible(node)) continue;
              const rawText = (node.innerText || '').trim().replace(/\s+/g, ' ');
              if (rawText.length > 0 && rawText.length < 320 && rawText.toLowerCase().includes(q)) {
                targetEl = pickSectionContainer(node);
                matchedLabel = buildSel(targetEl) + ' ("' + txt + '")';
                break;
              }
            }
          }
        }

        document.querySelectorAll('[data-adam-qa-target]').forEach((n) => n.removeAttribute('data-adam-qa-target'));
        if (targetEl) {
          targetEl.setAttribute('data-adam-qa-target', '1');
          const r = targetEl.getBoundingClientRect();
          const absTop = r.top + window.scrollY;
          const targetScroll = r.height <= window.innerHeight * 0.85
            ? Math.max(0, Math.round(absTop - (window.innerHeight - r.height) / 2))
            : Math.max(0, Math.round(absTop - 72));
          window.scrollTo({ top: targetScroll, behavior: 'instant' });
        } else if (typeof scrollPct === 'number' && scrollPct >= 0) {
          const maxScroll = Math.max(0, docHeight - window.innerHeight);
          window.scrollTo({ top: Math.round((maxScroll * scrollPct) / 100), behavior: 'instant' });
          matchedLabel = 'scroll=' + scrollPct + '%';
        }

        const sections = [];
        const candEls = Array.from(document.querySelectorAll('header, nav, section, article, footer, [data-section], [role="dialog"], main > section, main > div[id], body > section, body > div[id]'));
        const seen = new Set();
        for (const el of candEls) {
          if (sections.length >= 16) break;
          if (!isVisible(el)) continue;
          const s = buildSel(el);
          const rect = el.getBoundingClientRect();
          if (rect.height < 48 || rect.width < 120) continue;
          const y = Math.round(rect.top + window.scrollY);
          const h = Math.round(rect.height);
          const hText = ((el.querySelector('h1,h2,h3,h4')?.innerText) || el.getAttribute('aria-label') || el.innerText || '').trim().replace(/\s+/g, ' ').slice(0, 44);
          const key = s + '@' + y;
          if (seen.has(key)) continue;
          seen.add(key);
          sections.push(s + (hText ? ' ("' + hText + '")' : '') + ' @y=' + y + 'px h=' + h + 'px');
        }

        const rectAfter = targetEl ? targetEl.getBoundingClientRect() : null;
        return {
          matchedLabel: matchedLabel || null,
          targetBox: rectAfter ? {
            x: Math.max(0, Math.floor(rectAfter.left)),
            y: Math.max(0, Math.floor(rectAfter.top + window.scrollY)),
            width: Math.min(window.innerWidth, Math.ceil(rectAfter.width)),
            height: Math.ceil(rectAfter.height),
          } : null,
          scrollY: Math.round(window.scrollY),
          docHeight,
          sections,
        };
      }, { sel: targetSelector, txt: targetText, scrollPct: targetScrollPct });

      // Wait for intersection observers / lazy reveals / CSS scroll transitions after scroll
      await page.waitForTimeout(550);

      let interactiveProbeNote = '';
      if (vpName === 'mobile' && actions.length === 0 && !targetSelector && !targetText && targetScrollPct === null) {
        try {
          const probeToggle = await page.evaluate(() => {
            const btns = Array.from(document.querySelectorAll('header button, nav button, [role="banner"] button'));
            for (const b of btns) {
              const st = window.getComputedStyle(b);
              if (st.display === 'none' || st.visibility === 'hidden') continue;
              const r = b.getBoundingClientRect();
              if (r.width < 16 || r.height < 16) continue;
              const label = ((b.getAttribute('aria-label') || b.innerText || '') + ' ' + (b.className || '')).toLowerCase();
              if (/menu|nav|drawer|toggle|sidebar|hamburger/.test(label) || b.querySelector('svg')) {
                b.setAttribute('data-adam-mob-probe', '1');
                return true;
              }
            }
            return false;
          });
          if (probeToggle) {
            const errCountBefore = pageErrors.length + consoleErrors.length;
            const loc = page.locator('[data-adam-mob-probe="1"]').first();
            await loc.click({ timeout: 2500 });
            await page.waitForTimeout(260);
            const afterState = await loc.getAttribute('aria-expanded').catch(() => null);
            await page.keyboard.press('Escape').catch(() => {});
            await loc.click({ timeout: 1500 }).catch(() => {});
            await page.waitForTimeout(220);
            await page.evaluate(() => {
              document.querySelectorAll('[data-adam-mob-probe]').forEach((n) => n.removeAttribute('data-adam-mob-probe'));
            }).catch(() => {});
            const errDelta = (pageErrors.length + consoleErrors.length) - errCountBefore;
            interactiveProbeNote = errDelta === 0
              ? ('Mobile nav toggle OK' + (afterState ? ' (expanded=' + afterState + ')' : ''))
              : ('Mobile nav toggle memicu ' + errDelta + ' error');
          }
        } catch (probeErr) {
          interactiveProbeNote = 'Mobile nav probe skipped';
        }
      }

      if (vpName === 'desktop' && actions.length === 0 && !targetSelector && !targetText && targetScrollPct === null) {
        try {
          const hasComboProbe = await page.evaluate(() => {
            const triggers = Array.from(document.querySelectorAll('[aria-haspopup="listbox"], [role="combobox"], [aria-haspopup="menu"]'));
            for (const el of triggers) {
              const st = window.getComputedStyle(el);
              if (st.display === 'none' || st.visibility === 'hidden') continue;
              const r = el.getBoundingClientRect();
              if (r.width < 16 || r.height < 16) continue;
              el.setAttribute('data-adam-combo-probe', '1');
              return true;
            }
            return false;
          });
          if (hasComboProbe) {
            const errBefore = pageErrors.length + consoleErrors.length;
            const comboLoc = page.locator('[data-adam-combo-probe="1"]').first();
            await comboLoc.click({ timeout: 2000 });
            await page.waitForTimeout(180);
            const openListbox = await page.locator('[role="listbox"], [role="menu"]').count().catch(() => 0);
            await page.keyboard.press('Escape').catch(() => {});
            await page.waitForTimeout(160);
            const comboExpandedAfterEsc = await comboLoc.getAttribute('aria-expanded').catch(() => null);
            await page.evaluate(() => {
              document.querySelectorAll('[data-adam-combo-probe]').forEach((n) => n.removeAttribute('data-adam-combo-probe'));
            }).catch(() => {});
            const errDelta = (pageErrors.length + consoleErrors.length) - errBefore;
            const comboStatus = errDelta === 0
              ? ('Custom dropdown probe OK (listbox=' + openListbox + (comboExpandedAfterEsc ? ', escExpanded=' + comboExpandedAfterEsc : '') + ')')
              : ('Custom dropdown probe memicu ' + errDelta + ' error');
            interactiveProbeNote = interactiveProbeNote ? (interactiveProbeNote + '; ' + comboStatus) : comboStatus;
          }
        } catch {
          interactiveProbeNote = interactiveProbeNote || '';
        }
      }

      let themeProbeNote = '';
      let altThemeCapture = null;
      if (vpName === 'desktop' && actions.length === 0 && !targetSelector && !targetText && targetScrollPct === null) {
        try {
          const themeBefore = await page.evaluate(() => {
            const btns = Array.from(document.querySelectorAll('button, [role="switch"]'));
            for (const b of btns) {
              const st = window.getComputedStyle(b);
              if (st.display === 'none' || st.visibility === 'hidden' || Number(st.opacity) === 0) continue;
              const r = b.getBoundingClientRect();
              if (r.width < 16 || r.height < 16 || r.top > window.innerHeight) continue;
              const lbl = ((b.getAttribute('aria-label') || '') + ' ' + (b.getAttribute('title') || '') + ' ' + (b.innerText || '')).toLowerCase();
              if (/(hapus|delete|logout|keluar|submit|kirim|save|simpan)/i.test(lbl)) continue;
              if (/(tema|theme|dark|light|gelap|terang|night|sun|moon)/i.test(lbl)) {
                b.setAttribute('data-adam-theme-probe', '1');
                return {
                  found: true,
                  cls: document.documentElement.className || '',
                  dataTheme: document.documentElement.getAttribute('data-theme') || '',
                  bg: window.getComputedStyle(document.body).backgroundColor || '',
                };
              }
            }
            return { found: false };
          });
          if (themeBefore && themeBefore.found) {
            const errBeforeTheme = pageErrors.length + consoleErrors.length;
            const cErrStartTheme = consoleErrors.length;
            const pErrStartTheme = pageErrors.length;
            const themeLoc = page.locator('[data-adam-theme-probe="1"]').first();
            await themeLoc.click({ timeout: 2000 });
            await page.waitForTimeout(280);
            const themeAfter = await page.evaluate(() => ({
              cls: document.documentElement.className || '',
              dataTheme: document.documentElement.getAttribute('data-theme') || '',
              bg: window.getComputedStyle(document.body).backgroundColor || '',
            }));
            const changed = themeAfter.cls !== themeBefore.cls ||
              themeAfter.dataTheme !== themeBefore.dataTheme ||
              themeAfter.bg !== themeBefore.bg;
            const errDeltaTheme = (pageErrors.length + consoleErrors.length) - errBeforeTheme;
            if (auditVariants && changed && captureScope !== 'element') {
              const altLabel = themeAfter.dataTheme || (themeAfter.cls.includes('dark') ? 'dark' : 'toggled');
              const altAudit = await runVariantAudit(page, 'alt-theme:' + altLabel);
              const altBuf = await page.screenshot({ type: 'jpeg', quality: 78, fullPage: false }).catch(() => null);
              if (altBuf) {
                altThemeCapture = {
                  base64Data: altBuf.toString('base64'),
                  matchedTarget: 'Alternate Theme (' + altLabel + ')',
                  audit: altAudit,
                  consoleErrors: consoleErrors.slice(cErrStartTheme),
                  pageErrors: pageErrors.slice(pErrStartTheme),
                };
              }
            }
            await themeLoc.click({ timeout: 2000 }).catch(() => {});
            await page.waitForTimeout(180);
            await page.evaluate(() => {
              document.querySelectorAll('[data-adam-theme-probe]').forEach((n) => n.removeAttribute('data-adam-theme-probe'));
            }).catch(() => {});
            if (errDeltaTheme > 0) {
              themeProbeNote = 'Theme toggle memicu ' + errDeltaTheme + ' error';
            } else if (changed) {
              themeProbeNote = 'Theme toggle OK (light/dark berubah mulus)';
            } else {
              themeProbeNote = 'Theme toggle terdeteksi tetapi tidak mengubah class/background';
            }
            interactiveProbeNote = interactiveProbeNote ? (interactiveProbeNote + '; ' + themeProbeNote) : themeProbeNote;
          }
        } catch {
          themeProbeNote = '';
        }
      }

      const metrics = await page.evaluate((allowGradients) => {
        const docEl = document.documentElement;
        const body = document.body;
        const root = document.getElementById('root') || document.getElementById('app') || body;
        const overflowPx = Math.max(0, Math.round((docEl ? docEl.scrollWidth : 0) - window.innerWidth));
        const textLen = ((root && root.innerText) || '').trim().length;

        const brokenImgUrls = [];
        let distortedImageCount = 0;
        for (const img of Array.from(document.querySelectorAll('img'))) {
          const st = window.getComputedStyle(img);
          if (st.display === 'none' || st.visibility === 'hidden') continue;
          if (!img.complete || img.naturalWidth === 0) {
            const u = img.currentSrc || img.getAttribute('src') || '(no-src)';
            if (brokenImgUrls.length < 8) brokenImgUrls.push(String(u).slice(0, 120));
          } else if (img.naturalHeight > 0) {
            const r = img.getBoundingClientRect();
            if (r.width >= 32 && r.height >= 32) {
              const naturalRatio = img.naturalWidth / img.naturalHeight;
              const renderRatio = r.width / r.height;
              const ratioSkew = Math.max(naturalRatio / renderRatio, renderRatio / naturalRatio);
              const fit = (st.objectFit || '').toLowerCase();
              if (ratioSkew > 1.45 && fit !== 'cover' && fit !== 'contain' && fit !== 'scale-down') {
                distortedImageCount += 1;
              }
            }
          }
        }

        let smallTapTargetCount = 0;
        if (window.innerWidth <= 500) {
          const tapEls = Array.from(document.querySelectorAll('button, a, [role="button"], [role="tab"], input, select')).slice(0, 180);
          for (const el of tapEls) {
            const st = window.getComputedStyle(el);
            if (st.display === 'none' || st.visibility === 'hidden' || st.pointerEvents === 'none') continue;
            if (el.tagName === 'A' && el.closest('p')) continue;
            const r = el.getBoundingClientRect();
            if (r.width <= 0 || r.height <= 0) continue;
            if (r.width < 44 || r.height < 44) {
              smallTapTargetCount += 1;
            }
          }
        }

        let overlapIssueCount = 0;
        try {
          const overlapCandidates = Array.from(document.querySelectorAll('h1, h2, h3, button, [role="button"], a.btn, input, textarea, [role="combobox"]'))
            .filter((el) => {
              const st = window.getComputedStyle(el);
              if (st.display === 'none' || st.visibility === 'hidden' || Number(st.opacity) === 0) return false;
              const r = el.getBoundingClientRect();
              return r.width >= 20 && r.height >= 16 && r.bottom > 0 && r.top < window.innerHeight;
            })
            .slice(0, 90);
          const isPinnedOverlay = (el) => {
            let cur = el;
            while (cur && cur !== document.body && cur !== document.documentElement) {
              const pos = window.getComputedStyle(cur).position;
              if (pos === 'fixed' || pos === 'sticky') return true;
              cur = cur.parentElement;
            }
            return false;
          };
          const rects = overlapCandidates.map((el) => ({ el, r: el.getBoundingClientRect(), pinned: isPinnedOverlay(el) }));
          for (let i = 0; i < rects.length; i += 1) {
            for (let j = i + 1; j < rects.length; j += 1) {
              const a = rects[i];
              const b = rects[j];
              if (a.pinned !== b.pinned) continue;
              if (a.el.contains(b.el) || b.el.contains(a.el)) continue;
              const ix = Math.max(0, Math.min(a.r.right, b.r.right) - Math.max(a.r.left, b.r.left));
              const iy = Math.max(0, Math.min(a.r.bottom, b.r.bottom) - Math.max(a.r.top, b.r.top));
              const interArea = ix * iy;
              if (interArea <= 0) continue;
              const minArea = Math.min(a.r.width * a.r.height, b.r.width * b.r.height);
              if (minArea > 0 && interArea / minArea > 0.25) {
                overlapIssueCount += 1;
              }
            }
          }
        } catch {}

        let emptySvgCount = 0;
        for (const svg of Array.from(document.querySelectorAll('svg'))) {
          const st = window.getComputedStyle(svg);
          if (st.display === 'none' || st.visibility === 'hidden') continue;
          const r = svg.getBoundingClientRect();
          const hasShapes = svg.querySelectorAll('path,circle,rect,line,polyline,polygon,ellipse,use,image,text,g').length > 0;
          if ((r.width === 0 && r.height === 0) || !hasShapes) {
            emptySvgCount += 1;
          }
        }

        const clippedDetails = [];
        const clipCandidates = Array.from(document.querySelectorAll('h1,h2,h3,h4,p,button,a,[role="button"]')).slice(0, 240);
        for (const el of clipCandidates) {
          const st = window.getComputedStyle(el);
          if (st.display === 'none' || st.visibility === 'hidden') continue;
          const r = el.getBoundingClientRect();
          if (r.width <= 0 || r.height <= 0) continue;
          const isEllipsis = st.textOverflow === 'ellipsis' && st.whiteSpace === 'nowrap';
          const clipX = (st.overflowX === 'hidden' || st.overflowX === 'clip') && !isEllipsis && el.scrollWidth > el.clientWidth + 6;
          const clipY = (st.overflowY === 'hidden' || st.overflowY === 'clip') && el.scrollHeight > el.clientHeight + 8;
          if (clipX || clipY) {
            const lbl = (el.innerText || el.getAttribute('aria-label') || '').trim().replace(/\s+/g, ' ').slice(0, 28);
            if (clippedDetails.length < 6) {
              clippedDetails.push(el.tagName.toLowerCase() + (lbl ? '("' + lbl + '")' : ''));
            }
          }
        }

        let deadControlCount = 0;
        for (const a of Array.from(document.querySelectorAll('a'))) {
          const st = window.getComputedStyle(a);
          if (st.display === 'none' || st.visibility === 'hidden') continue;
          if ((a.getAttribute('href') || '').trim() === '#') deadControlCount += 1;
        }
        for (const btn of Array.from(document.querySelectorAll('button'))) {
          const st = window.getComputedStyle(btn);
          if (st.display === 'none' || st.visibility === 'hidden') continue;
          const hasText = Boolean((btn.innerText || btn.getAttribute('aria-label') || btn.getAttribute('title') || '').trim());
          const hasIconOrImg = Boolean(btn.querySelector('svg,img'));
          if (!hasText && !hasIconOrImg) deadControlCount += 1;
        }

        let missingLabelCount = 0;
        for (const inp of Array.from(document.querySelectorAll('input:not([type="hidden"]),textarea,select'))) {
          const st = window.getComputedStyle(inp);
          if (st.display === 'none' || st.visibility === 'hidden') continue;
          const id = inp.id;
          const hasForLabel = id ? Boolean(document.querySelector('label[for="' + id + '"]')) : false;
          const hasLabel = Boolean(
            inp.getAttribute('aria-label') ||
            inp.getAttribute('aria-labelledby') ||
            inp.getAttribute('title') ||
            hasForLabel ||
            inp.closest('label')
          );
          if (!hasLabel) missingLabelCount += 1;
        }

        let unloadedFontCount = 0;
        try {
          if (document.fonts && typeof document.fonts.forEach === 'function') {
            document.fonts.forEach((f) => {
              if (f.status === 'error') unloadedFontCount += 1;
            });
          }
        } catch {}

        let loadTimeMs = 0;
        let heavyAssetCount = 0;
        try {
          const nav = performance.getEntriesByType('navigation')[0];
          if (nav && nav.duration > 0) loadTimeMs = Math.round(nav.duration);
          for (const res of performance.getEntriesByType('resource')) {
            if (res.transferSize && res.transferSize > 500000) heavyAssetCount += 1;
          }
        } catch {}

        const domNodeCount = document.querySelectorAll('*').length;
        const clsScore = Number(((window.__adamCls || 0)).toFixed(3));
        const lcpMs = Number(window.__adamLcpMs || 0);
        const longTaskCount = Number(window.__adamLongTaskCount || 0);
        const maxLongTaskMs = Number(window.__adamMaxLongTaskMs || 0);
        let stuckHiddenCount = 0;
        try {
          const revealCandidates = Array.from(document.querySelectorAll('main section, section, article, main h1, main h2, main h3, [data-section], [data-reveal], [data-animate]')).slice(0, 120);
          for (const el of revealCandidates) {
            if (el.getAttribute('aria-hidden') === 'true' || (typeof el.className === 'string' && el.className.includes('sr-only'))) continue;
            const st = window.getComputedStyle(el);
            if (st.display === 'none') continue;
            const r = el.getBoundingClientRect();
            if (r.width < 40 || r.height < 16) continue;
            if (r.bottom <= 24 || r.top >= window.innerHeight - 24) continue;
            if (st.visibility === 'hidden' || Number(st.opacity) < 0.08) {
              stuckHiddenCount += 1;
            }
          }
        } catch {}

        $JS_DOM_CONTRAST_AND_PLACEHOLDER
        const wcag = auditWcagAndPlaceholders();
        const domAuditWarnings = [];
        if (brokenImgUrls.length > 0) domAuditWarnings.push(brokenImgUrls.length + ' gambar rusak/gagal dimuat');
        if (distortedImageCount > 0) domAuditWarnings.push(distortedImageCount + ' gambar terdistorsi/gepeng tanpa object-fit: cover');
        if (smallTapTargetCount > 0) domAuditWarnings.push(smallTapTargetCount + ' tombol/kontrol mobile < 44px (rawan salah sentuh)');
        if (overlapIssueCount > 0) domAuditWarnings.push(overlapIssueCount + ' elemen interaktif/heading saling menumpuk (overlap > 25%)');
        if (emptySvgCount > 0) domAuditWarnings.push(emptySvgCount + ' SVG kosong/0px');
        if (clippedDetails.length > 0) domAuditWarnings.push('Teks terpotong pada ' + clippedDetails.join(', '));
        if (unloadedFontCount > 0) domAuditWarnings.push(unloadedFontCount + ' custom font gagal dimuat');
        if (clsScore > 0.25) domAuditWarnings.push('CLS tinggi (' + clsScore + ' > 0.25)');
        if (lcpMs > 2500) domAuditWarnings.push('LCP lambat (' + lcpMs + 'ms > 2500ms) — periksa hero image preload/chunk JS');
        if (maxLongTaskMs >= 200 || longTaskCount >= 3) domAuditWarnings.push('Main-thread jank: ' + longTaskCount + ' Long Task (maks ' + maxLongTaskMs + 'ms)');
        if (deadControlCount >= 2) domAuditWarnings.push(deadControlCount + ' kontrol/tautan placeholder (#)');
        if (missingLabelCount > 0) domAuditWarnings.push(missingLabelCount + ' input form tanpa label A11y');
        if (wcag.wcagContrastIssueCount > 0) domAuditWarnings.push(wcag.wcagContrastIssueCount + ' teks kontras WCAG rendah (' + wcag.wcagContrastDetails.join(', ') + ')');
        if (wcag.placeholderTextCount > 0) domAuditWarnings.push(wcag.placeholderTextCount + ' teks placeholder (Lorem/Insert)');
        if (stuckHiddenCount > 0) domAuditWarnings.push(stuckHiddenCount + ' elemen terlihat masih tersembunyi (opacity: 0 / hidden) — periksa scroll-reveal/IntersectionObserver');
        const totalRawHtmlControls = (wcag.rawSelectCount || 0) + (wcag.rawNativeControlCount || 0);
        const reportedGradientCount = allowGradients ? 0 : (wcag.gradientCount || 0);
        const rawGarishGradientCount = wcag.garishGradientCount || 0;
        if (totalRawHtmlControls > 0) domAuditWarnings.push(totalRawHtmlControls + ' komponen UI HTML bawaan browser terdeteksi — ganti ke custom component atau UI library');
        if (reportedGradientCount > 0) domAuditWarnings.push(reportedGradientCount + ' elemen memakai warna gradasi — ganti ke warna solid modern sesuai arahan user');
        if (wcag.hasCustomScrollbar === false) domAuditWarnings.push('Scrollbar OS default terdeteksi — tambahkan custom thin scrollbar di CSS');
        if (domNodeCount > 2200) domAuditWarnings.push('DOM terlalu padat (' + domNodeCount + ' node) — pertimbangkan paginasi/content-visibility: auto');
        if (loadTimeMs > 3500) domAuditWarnings.push('Waktu muat lambat (' + loadTimeMs + 'ms) — periksa bundle/lazy-load');

        return {
          title: document.title || '',
          overflowPx,
          rootTextLength: textLen,
          scrollY: Math.round(window.scrollY),
          docHeight: Math.max(docEl ? docEl.scrollHeight : 0, body ? body.scrollHeight : 0, window.innerHeight),
          brokenImageCount: brokenImgUrls.length,
          brokenImageUrls: brokenImgUrls,
          distortedImageCount,
          smallTapTargetCount,
          overlapIssueCount,
          emptySvgCount,
          clippedElementCount: clippedDetails.length,
          clippedDetails,
          deadControlCount,
          missingLabelCount,
          unloadedFontCount,
          clsScore,
          loadTimeMs,
          lcpMs,
          longTaskCount,
          maxLongTaskMs,
          domNodeCount,
          heavyAssetCount,
          wcagContrastIssueCount: wcag.wcagContrastIssueCount,
          wcagContrastDetails: wcag.wcagContrastDetails,
          placeholderTextCount: wcag.placeholderTextCount,
          rawHtmlControlCount: totalRawHtmlControls,
          gradientCount: reportedGradientCount,
          garishGradientCount: rawGarishGradientCount,
          stuckHiddenCount,
          hasCustomScrollbar: wcag.hasCustomScrollbar !== false,
          domAuditWarnings,
        };
      }, allowGradients);

      const reportedGarishGradientCount = allowMultiStopGradients ? 0 : (metrics.garishGradientCount || 0);
      metrics.garishGradientCount = reportedGarishGradientCount;
      if (reportedGarishGradientCount > 0) {
        metrics.domAuditWarnings.push(reportedGarishGradientCount + ' elemen memakai gradasi ramai >=3 warna — batasi maksimal 2 warna harmonis antara light & dark mode');
      }

      let captureMode = 'viewport';
      let buf;
      const box = targetResolution.targetBox;
      const useElementLocator = box && box.width >= 60 && box.height >= 40 && (
        captureScope === 'element' ||
        (captureScope === 'auto' && box.height > spec.height * 0.95 && box.height <= 2400)
      );

      if (captureScope === 'fullpage') {
        captureMode = 'full_page';
        buf = await page.screenshot({ type: 'jpeg', quality: 80, fullPage: true });
        if (buf && buf.length > 520000) {
          buf = await page.screenshot({ type: 'jpeg', quality: 66, fullPage: true });
        }
      } else if (useElementLocator) {
        captureMode = 'element';
        buf = await page.locator('[data-adam-qa-target="1"]').first().screenshot({
          type: 'jpeg',
          quality: 84,
        }).catch(async () => {
          captureMode = 'scrolled_viewport';
          return await page.screenshot({ type: 'jpeg', quality: 82, fullPage: false });
        });
      } else {
        if (targetResolution.matchedLabel || metrics.scrollY > 0) {
          captureMode = 'scrolled_viewport';
        }
        buf = await page.screenshot({ type: 'jpeg', quality: 82, fullPage: false });
      }
      await page.evaluate(() => {
        document.querySelectorAll('[data-adam-qa-target]').forEach((n) => n.removeAttribute('data-adam-qa-target'));
      }).catch(() => {});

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
        captureMode,
        matchedTarget: targetResolution.matchedLabel,
        scrollY: metrics.scrollY,
        documentHeight: metrics.docHeight,
        discoveredSections: targetResolution.sections,
        actionErrors,
        brokenImageCount: metrics.brokenImageCount,
        brokenImageUrls: metrics.brokenImageUrls,
        distortedImageCount: metrics.distortedImageCount,
        smallTapTargetCount: metrics.smallTapTargetCount,
        overlapIssueCount: metrics.overlapIssueCount,
        emptySvgCount: metrics.emptySvgCount,
        clippedElementCount: metrics.clippedElementCount,
        clippedDetails: metrics.clippedDetails,
        deadControlCount: metrics.deadControlCount,
        missingLabelCount: metrics.missingLabelCount,
        unloadedFontCount: metrics.unloadedFontCount,
        clsScore: metrics.clsScore,
        loadTimeMs: metrics.loadTimeMs,
        lcpMs: metrics.lcpMs,
        longTaskCount: metrics.longTaskCount,
        maxLongTaskMs: metrics.maxLongTaskMs,
        domNodeCount: metrics.domNodeCount,
        heavyAssetCount: metrics.heavyAssetCount,
        wcagContrastIssueCount: metrics.wcagContrastIssueCount,
        wcagContrastDetails: metrics.wcagContrastDetails,
        placeholderTextCount: metrics.placeholderTextCount,
        rawHtmlControlCount: metrics.rawHtmlControlCount,
        gradientCount: metrics.gradientCount,
        garishGradientCount: metrics.garishGradientCount,
        stuckHiddenCount: metrics.stuckHiddenCount,
        hasCustomScrollbar: metrics.hasCustomScrollbar,
        interactiveProbeNote,
        themeProbeNote: themeProbeNote || null,
        domAuditWarnings: metrics.domAuditWarnings,
      });

      if (altThemeCapture) {
        const aa = altThemeCapture.audit || {};
        captures.push({
          viewport: 'desktop_alt_theme',
          width: spec.width,
          height: spec.height,
          mimeType: 'image/jpeg',
          base64Data: altThemeCapture.base64Data,
          documentTitle: metrics.title,
          consoleErrors: altThemeCapture.consoleErrors || [],
          pageErrors: altThemeCapture.pageErrors || [],
          httpErrors: [],
          horizontalOverflowPx: aa.overflowPx ?? metrics.overflowPx,
          rootTextLength: metrics.rootTextLength,
          captureMode: 'theme_variant',
          matchedTarget: altThemeCapture.matchedTarget,
          scrollY: metrics.scrollY,
          documentHeight: metrics.docHeight,
          discoveredSections: targetResolution.sections,
          actionErrors: [],
          brokenImageCount: aa.brokenImageCount || 0,
          brokenImageUrls: aa.brokenImageUrls || [],
          distortedImageCount: 0,
          smallTapTargetCount: 0,
          overlapIssueCount: 0,
          emptySvgCount: 0,
          clippedElementCount: 0,
          clippedDetails: [],
          deadControlCount: 0,
          missingLabelCount: 0,
          unloadedFontCount: 0,
          clsScore: metrics.clsScore,
          loadTimeMs: metrics.loadTimeMs,
          lcpMs: metrics.lcpMs,
          longTaskCount: 0,
          maxLongTaskMs: 0,
          domNodeCount: metrics.domNodeCount,
          heavyAssetCount: 0,
          wcagContrastIssueCount: aa.wcagContrastIssueCount || 0,
          wcagContrastDetails: aa.wcagContrastDetails || [],
          placeholderTextCount: 0,
          rawHtmlControlCount: 0,
          gradientCount: 0,
          garishGradientCount: 0,
          stuckHiddenCount: aa.stuckHiddenCount || 0,
          hasCustomScrollbar: true,
          interactiveProbeNote: altThemeCapture.matchedTarget,
          themeProbeNote: altThemeCapture.matchedTarget,
          domAuditWarnings: aa.domAuditWarnings || [],
        });
      }

      if (
        auditVariants &&
        vpName === 'desktop' &&
        actions.length === 0 &&
        !targetSelector &&
        !targetText &&
        targetScrollPct === null &&
        captureScope === 'auto' &&
        metrics.docHeight > spec.height * 1.45
      ) {
        const scrollTargets = [
          {
            name: 'desktop_lower',
            label: 'Mid/Lower Scroll (~55%)',
            y: Math.max(0, Math.round((metrics.docHeight - spec.height) * 0.55)),
          },
        ];
        if (metrics.docHeight > spec.height * 2.1) {
          scrollTargets.push({
            name: 'desktop_footer',
            label: 'Bottom/Footer Scroll (100%)',
            y: Math.max(0, metrics.docHeight - spec.height),
          });
        }
        for (const stTarget of scrollTargets) {
          await page.evaluate((y) => window.scrollTo({ top: y, behavior: 'instant' }), stTarget.y).catch(() => {});
          await page.waitForTimeout(450);
          const sa = await runVariantAudit(page, stTarget.name);
          const sBuf = await page.screenshot({ type: 'jpeg', quality: 78, fullPage: false }).catch(() => null);
          if (sBuf) {
            captures.push({
              viewport: stTarget.name,
              width: spec.width,
              height: spec.height,
              mimeType: 'image/jpeg',
              base64Data: sBuf.toString('base64'),
              documentTitle: metrics.title,
              consoleErrors: [],
              pageErrors: [],
              httpErrors: [],
              horizontalOverflowPx: sa.overflowPx ?? metrics.overflowPx,
              rootTextLength: metrics.rootTextLength,
              captureMode: 'scrolled_viewport',
              matchedTarget: stTarget.label,
              scrollY: stTarget.y,
              documentHeight: metrics.docHeight,
              discoveredSections: targetResolution.sections,
              actionErrors: [],
              brokenImageCount: sa.brokenImageCount || 0,
              brokenImageUrls: sa.brokenImageUrls || [],
              distortedImageCount: 0,
              smallTapTargetCount: 0,
              overlapIssueCount: 0,
              emptySvgCount: 0,
              clippedElementCount: 0,
              clippedDetails: [],
              deadControlCount: 0,
              missingLabelCount: 0,
              unloadedFontCount: 0,
              clsScore: metrics.clsScore,
              loadTimeMs: metrics.loadTimeMs,
              lcpMs: metrics.lcpMs,
              longTaskCount: 0,
              maxLongTaskMs: 0,
              domNodeCount: metrics.domNodeCount,
              heavyAssetCount: 0,
              wcagContrastIssueCount: sa.wcagContrastIssueCount || 0,
              wcagContrastDetails: sa.wcagContrastDetails || [],
              placeholderTextCount: 0,
              rawHtmlControlCount: 0,
              gradientCount: 0,
              garishGradientCount: 0,
              stuckHiddenCount: sa.stuckHiddenCount || 0,
              hasCustomScrollbar: true,
              interactiveProbeNote: stTarget.label + ' @y=' + stTarget.y + 'px',
              themeProbeNote: null,
              domAuditWarnings: sa.domAuditWarnings || [],
            });
          }
        }
      }
      await context.close();
    }
  } finally {
    await browser.close().catch(() => {});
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
}
