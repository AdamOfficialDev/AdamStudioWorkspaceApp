package com.adamstudio.workspace.data.remote

import org.json.JSONArray
import org.json.JSONObject

private val ALLOWED_API_METHODS = setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS")
private val ALLOWED_E2E_VIEWPORTS = setOf("desktop", "mobile", "tablet")

internal const val DAYTONA_PATH_BOOTSTRAP: String =
    "export PATH=\"/usr/local/bin:\$HOME/.local/bin:\$PATH\"; " +
        "if ! command -v node >/dev/null 2>&1 && [ -s \"\$HOME/.nvm/nvm.sh\" ]; then . \"\$HOME/.nvm/nvm.sh\" >/dev/null 2>&1 || true; fi"

internal fun buildPlaywrightExecCommand(runnerFilePath: String, runnerB64: String): String = """
$DAYTONA_PATH_BOOTSTRAP
PW_DIR="/tmp/adam-pw"
if [ ! -d "${'$'}PW_DIR/node_modules/playwright" ] && [ ! -d "${'$'}PW_DIR/node_modules/playwright-core" ]; then
  mkdir -p "${'$'}PW_DIR"
  cd "${'$'}PW_DIR"
  npm init -y >/dev/null 2>&1 || true
  if ! (npm install --no-audit --no-fund playwright >/tmp/adam-pw-install.log 2>&1 || npm install --no-audit --no-fund playwright-core >>/tmp/adam-pw-install.log 2>&1); then
    echo "PLAYWRIGHT_NPM_INSTALL_FAILED"
    tail -n 30 /tmp/adam-pw-install.log 2>/dev/null || true
    exit 11
  fi
fi
HAS_CHROME=0
for c in /usr/bin/chromium /usr/bin/chromium-browser /usr/bin/google-chrome /usr/bin/google-chrome-stable; do
  if [ -x "${'$'}c" ]; then HAS_CHROME=1; break; fi
done
if [ "${'$'}HAS_CHROME" -eq 0 ] && ! ls -d "${'$'}HOME"/.cache/ms-playwright/chromium* >/dev/null 2>&1 && ! ls -d /ms-playwright/chromium* >/dev/null 2>&1; then
  if ! (cd "${'$'}PW_DIR" && npx playwright install chromium --with-deps >/tmp/adam-pw-chrome.log 2>&1 || npx playwright install chromium >>/tmp/adam-pw-chrome.log 2>&1); then
    echo "PLAYWRIGHT_CHROMIUM_INSTALL_FAILED"
    tail -n 30 /tmp/adam-pw-chrome.log 2>/dev/null || true
    exit 12
  fi
fi
printf '%s' '$runnerB64' | base64 -d > $runnerFilePath
NODE_PATH="${'$'}PW_DIR/node_modules:${'$'}NODE_PATH" node $runnerFilePath
""".trimIndent()

internal const val JS_FIND_EXISTING_CHROME: String = """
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
"""

internal const val JS_RESOLVE_ACTION_LOCATOR: String = """
async function pickFirstVisible(loc) {
  const cnt = await loc.count().catch(() => 0);
  if (cnt <= 0) return null;
  for (let i = 0; i < Math.min(cnt, 12); i++) {
    const nth = loc.nth(i);
    if (await nth.isVisible().catch(() => false)) return nth;
  }
  return loc.first();
}

async function resolveActionLocator(page, sel, txt) {
  if (sel) {
    const picked = await pickFirstVisible(page.locator(sel));
    if (picked) return picked;
  }
  if (txt) {
    const byRole = page.getByRole('button', { name: txt })
      .or(page.getByRole('tab', { name: txt }))
      .or(page.getByRole('link', { name: txt }));
    const rolePicked = await pickFirstVisible(byRole);
    if (rolePicked) return rolePicked;
    const byLabel = await pickFirstVisible(page.getByLabel(txt, { exact: false }));
    if (byLabel) return byLabel;
    const byPlaceholder = await pickFirstVisible(page.getByPlaceholder(txt, { exact: false }));
    if (byPlaceholder) return byPlaceholder;
    const byText = await pickFirstVisible(page.getByText(txt, { exact: false }));
    if (byText) return byText;
  }
  return null;
}
"""

internal const val JS_ACQUIRE_WARM_BROWSER: String = """
async function acquireWarmBrowser(pw, launchOpts) {
  const cp = require('child_process');
  const statePath = '/tmp/.adam-pw-ws.json';
  const daemonPath = '/tmp/.adam-pw-daemon.cjs';
  try {
    if (fs.existsSync(statePath)) {
      const info = JSON.parse(fs.readFileSync(statePath, 'utf8'));
      if (info && info.wsEndpoint && (!info.expiresAt || info.expiresAt > Date.now())) {
        const b = await pw.chromium.connect(info.wsEndpoint, { timeout: 3500 }).catch(() => null);
        if (b) return { browser: b, isWarmDaemon: true };
      }
      try { fs.unlinkSync(statePath); } catch {}
    }
  } catch {}

  if (typeof pw.chromium.launchServer === 'function') {
    try {
      const pwModulePath = (() => {
        try { return require.resolve('/tmp/adam-pw/node_modules/playwright'); } catch {}
        try { return require.resolve('playwright'); } catch {}
        return require.resolve('/tmp/adam-pw/node_modules/playwright-core');
      })();
      const daemonScript = [
        "const fs = require('fs');",
        "const pw = require(" + JSON.stringify(pwModulePath) + ");",
        "const statePath = " + JSON.stringify(statePath) + ";",
        "(async () => {",
        "  const server = await pw.chromium.launchServer(" + JSON.stringify(launchOpts) + ");",
        "  const wsEndpoint = server.wsEndpoint();",
        "  fs.writeFileSync(statePath, JSON.stringify({ wsEndpoint, pid: process.pid, expiresAt: Date.now() + 8 * 60 * 1000 }));",
        "  setTimeout(async () => { try { fs.unlinkSync(statePath); } catch {}; await server.close().catch(() => {}); process.exit(0); }, 8 * 60 * 1000);",
        "})().catch(() => process.exit(1));",
      ].join('\n');
      fs.writeFileSync(daemonPath, daemonScript);
      const child = cp.spawn(process.execPath, [daemonPath], {
        detached: true,
        stdio: 'ignore',
      });
      child.unref();
      for (let i = 0; i < 25; i++) {
        await new Promise((r) => setTimeout(r, 150));
        if (fs.existsSync(statePath)) {
          const info = JSON.parse(fs.readFileSync(statePath, 'utf8'));
          if (info && info.wsEndpoint) {
            const b = await pw.chromium.connect(info.wsEndpoint, { timeout: 3500 }).catch(() => null);
            if (b) return { browser: b, isWarmDaemon: true };
          }
        }
      }
    } catch {}
  }

  const fallbackBrowser = await pw.chromium.launch(launchOpts);
  return { browser: fallbackBrowser, isWarmDaemon: false };
}
"""

internal const val JS_DOM_CONTRAST_AND_PLACEHOLDER: String = """
function auditWcagAndPlaceholders() {
  let _colorCtx = null;
  function getColorCtx() {
    if (_colorCtx) return _colorCtx;
    try {
      const cv = document.createElement('canvas');
      cv.width = 1;
      cv.height = 1;
      _colorCtx = cv.getContext('2d', { willReadFrequently: true });
    } catch {}
    return _colorCtx;
  }
  function parseColor(raw) {
    if (!raw) return null;
    const s = String(raw).trim();
    if (!s || s === 'none') return null;
    if (s.toLowerCase() === 'transparent') return { r: 0, g: 0, b: 0, a: 0 };
    let m = s.match(/^rgba?\(\s*([\d.]+)\s*,\s*([\d.]+)\s*,\s*([\d.]+)(?:\s*,\s*([\d.%]+))?\s*\)$/i);
    if (!m) {
      m = s.match(/^rgba?\(\s*([\d.]+)\s+([\d.]+)\s+([\d.]+)(?:\s*\/\s*([\d.%]+))?\s*\)$/i);
    }
    if (m) {
      let a = 1;
      if (m[4] !== undefined) {
        a = m[4].endsWith('%') ? Number(m[4].slice(0, -1)) / 100 : Number(m[4]);
      }
      return { r: Number(m[1]), g: Number(m[2]), b: Number(m[3]), a };
    }
    const ctx = getColorCtx();
    if (!ctx) return null;
    try {
      ctx.fillStyle = '#010203';
      ctx.fillStyle = s;
      const c1 = ctx.fillStyle;
      ctx.fillStyle = '#040506';
      ctx.fillStyle = s;
      const c2 = ctx.fillStyle;
      if (c1 !== c2) return null;
      ctx.clearRect(0, 0, 1, 1);
      ctx.fillRect(0, 0, 1, 1);
      const d = ctx.getImageData(0, 0, 1, 1).data;
      return { r: d[0], g: d[1], b: d[2], a: d[3] / 255 };
    } catch {
      return null;
    }
  }
  function extractGradientColorStops(bgImg) {
    const tokens = [];
    const str = String(bgImg);
    const fnRe = /\b(?:rgba?|hsla?|oklch|oklab|lch|lab|color-mix|color)\s*\(/gi;
    let m;
    while ((m = fnRe.exec(str)) !== null) {
      let depth = 0;
      let i = m.index + m[0].length - 1;
      for (; i < str.length; i++) {
        if (str[i] === '(') depth++;
        else if (str[i] === ')') {
          depth--;
          if (depth === 0) {
            tokens.push(str.slice(m.index, i + 1));
            fnRe.lastIndex = i + 1;
            break;
          }
        }
      }
    }
    const hexRe = /#[0-9a-f]{3,8}\b/gi;
    while ((m = hexRe.exec(str)) !== null) {
      tokens.push(m[0]);
    }
    return tokens;
  }
  function parseGradientAvg(bgImg) {
    if (!bgImg || bgImg === 'none') return null;
    if (!/gradient\(/i.test(bgImg)) return { unknown: true };
    const matches = extractGradientColorStops(bgImg);
    const parsed = matches.map(parseColor).filter((c) => c && c.a > 0.05);
    if (!parsed.length) return { unknown: true };
    let r = 0, g = 0, b = 0, a = 0;
    for (const c of parsed) {
      r += c.r;
      g += c.g;
      b += c.b;
      a += c.a;
    }
    const n = parsed.length;
    return {
      r: Math.round(r / n),
      g: Math.round(g / n),
      b: Math.round(b / n),
      a: Math.min(1, a / n),
    };
  }
  function compositeOver(fg, bg) {
    const a = fg.a;
    return {
      r: Math.round(fg.r * a + bg.r * (1 - a)),
      g: Math.round(fg.g * a + bg.g * (1 - a)),
      b: Math.round(fg.b * a + bg.b * (1 - a)),
      a: 1,
    };
  }
  function effectiveBg(el) {
    const layers = [];
    let cur = el;
    while (cur && cur.nodeType === 1) {
      const cs = window.getComputedStyle(cur);
      const grad = parseGradientAvg(cs.backgroundImage);
      if (grad) {
        if (grad.unknown) return { unknown: true };
        layers.push(grad);
      }
      const c = parseColor(cs.backgroundColor);
      if (c && c.a > 0.01) layers.push(c);
      cur = cur.parentElement;
    }
    let acc = { r: 255, g: 255, b: 255, a: 1 };
    for (let i = layers.length - 1; i >= 0; i--) {
      acc = compositeOver(layers[i], acc);
    }
    return acc;
  }
  function relLum(c) {
    const f = (v) => {
      const s = v / 255;
      return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    };
    return 0.2126 * f(c.r) + 0.7152 * f(c.g) + 0.0722 * f(c.b);
  }
  function contrastRatio(c1, c2) {
    const l1 = relLum(c1);
    const l2 = relLum(c2);
    return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
  }

  let wcagContrastIssueCount = 0;
  const wcagContrastDetails = [];
  const textEls = Array.from(document.querySelectorAll('h1,h2,h3,h4,p,a,button,label,span,li,td,th')).slice(0, 120);
  for (const el of textEls) {
    const st = window.getComputedStyle(el);
    if (st.display === 'none' || st.visibility === 'hidden' || Number(st.opacity) < 0.25) continue;
    const r = el.getBoundingClientRect();
    if (r.width <= 0 || r.height <= 0) continue;
    const directText = Array.from(el.childNodes)
      .filter((n) => n.nodeType === 3)
      .map((n) => n.textContent || '')
      .join(' ')
      .trim()
      .replace(/\s+/g, ' ');
    if (directText.length < 2) continue;
    const fg = parseColor(st.color);
    if (!fg || fg.a < 0.25) continue;
    const bg = effectiveBg(el);
    if (!bg || bg.unknown) continue;
    const effFg = fg.a < 0.99 ? compositeOver(fg, bg) : fg;
    const ratio = contrastRatio(effFg, bg);
    const fontSize = parseFloat(st.fontSize) || 14;
    const weight = parseInt(st.fontWeight, 10) || 400;
    const isLarge = fontSize >= 24 || (fontSize >= 18.66 && weight >= 700);
    const hardMin = isLarge ? 3.0 : 4.5;
    if (ratio < hardMin) {
      wcagContrastIssueCount += 1;
      if (wcagContrastDetails.length < 5) {
        wcagContrastDetails.push(el.tagName.toLowerCase() + '("' + directText.slice(0, 22) + '") ratio=' + ratio.toFixed(2));
      }
    }
  }

  let rawSelectCount = 0;
  for (const selEl of Array.from(document.querySelectorAll('select'))) {
    const st = window.getComputedStyle(selEl);
    if (st.display === 'none' || st.visibility === 'hidden') continue;
    if (selEl.getAttribute('aria-hidden') === 'true' || selEl.getAttribute('data-adam-custom-select') === '1') continue;
    const r = selEl.getBoundingClientRect();
    if (r.width > 0 && r.height > 0) rawSelectCount += 1;
  }

  let rawNativeControlCount = 0;
  for (const ctrlEl of Array.from(document.querySelectorAll('input:not([type="hidden"])')).slice(0, 120)) {
    const st = window.getComputedStyle(ctrlEl);
    if (st.display === 'none' || st.visibility === 'hidden') continue;
    if (ctrlEl.getAttribute('aria-hidden') === 'true' || ctrlEl.className.includes('sr-only') || st.opacity === '0') continue;
    const r = ctrlEl.getBoundingClientRect();
    if (r.width <= 0 || r.height <= 0) continue;
    const tp = (ctrlEl.getAttribute('type') || 'text').toLowerCase();
    const app = String(st.appearance || st.webkitAppearance || '').toLowerCase();
    const isOsNativeType = tp === 'date' || tp === 'time' || tp === 'datetime-local' || tp === 'color' || tp === 'range' || tp === 'checkbox' || tp === 'radio';
    if (isOsNativeType && app !== 'none') {
      rawNativeControlCount += 1;
    }
  }

  function splitGradientCalls(bgImg) {
    const calls = [];
    const str = String(bgImg || '');
    const re = /(?:repeating-)?(?:linear|radial|conic)-gradient\s*\(/gi;
    let m;
    while ((m = re.exec(str)) !== null) {
      let depth = 0;
      let i = m.index + m[0].length - 1;
      for (; i < str.length; i++) {
        if (str[i] === '(') depth++;
        else if (str[i] === ')') {
          depth--;
          if (depth === 0) {
            calls.push(str.slice(m.index, i + 1));
            re.lastIndex = i + 1;
            break;
          }
        }
      }
    }
    return calls;
  }

  function isAchromaticScrim(gradCall) {
    const rawStops = extractGradientColorStops(gradCall);
    const parsed = rawStops.map(parseColor).filter(Boolean);
    if (parsed.length === 0) return false;
    const visible = parsed.filter((c) => c.a > 0.03);
    if (visible.length === 0) return true;
    return visible.every((c) => Math.max(c.r, c.g, c.b) - Math.min(c.r, c.g, c.b) <= 18);
  }

  function countCssGradientStops(gradCall) {
    const openIdx = gradCall.indexOf('(');
    const closeIdx = gradCall.lastIndexOf(')');
    if (openIdx < 0 || closeIdx <= openIdx) return 0;
    const inner = gradCall.slice(openIdx + 1, closeIdx);
    const args = [];
    let depth = 0;
    let cur = '';
    for (let i = 0; i < inner.length; i++) {
      const ch = inner[i];
      if (ch === '(') { depth++; cur += ch; }
      else if (ch === ')') { if (depth > 0) depth--; cur += ch; }
      else if (ch === ',' && depth === 0) {
        if (cur.trim()) args.push(cur.trim());
        cur = '';
      } else {
        cur += ch;
      }
    }
    if (cur.trim()) args.push(cur.trim());
    const first = (args[0] || '').toLowerCase();
    const hasDir = first.startsWith('to ') || first.startsWith('in ') || first.endsWith('deg') || first.endsWith('rad') || first.endsWith('turn') || first.startsWith('at ') || first.startsWith('circle') || first.startsWith('ellipse') || first.startsWith('from ');
    return Math.max(0, args.length - (hasDir ? 1 : 0));
  }

  let gradientCount = 0;
  let garishGradientCount = 0;
  for (const gEl of Array.from(document.querySelectorAll('body,body *')).slice(0, 420)) {
    const st = window.getComputedStyle(gEl);
    if (st.display === 'none' || st.visibility === 'hidden') continue;
    const bgImg = String(st.backgroundImage || '');
    const calls = splitGradientCalls(bgImg);
    if (calls.length > 0) {
      const r = gEl.getBoundingClientRect();
      if (r.width > 0 && r.height > 0) {
        gradientCount += 1;
        if (calls.some((call) => countCssGradientStops(call) >= 3 && !isAchromaticScrim(call))) {
          garishGradientCount += 1;
        }
      }
    }
  }

  const docHeightNow = Math.max(
    document.documentElement ? document.documentElement.scrollHeight : 0,
    document.body ? document.body.scrollHeight : 0
  );
  const needsScroll = docHeightNow > window.innerHeight + 120;
  let hasCustomScrollbar = !needsScroll;
  if (needsScroll) {
    try {
      const rootSb = window.getComputedStyle(document.documentElement).scrollbarWidth;
      const bodySb = document.body ? window.getComputedStyle(document.body).scrollbarWidth : 'auto';
      if (rootSb === 'thin' || rootSb === 'none' || bodySb === 'thin' || bodySb === 'none') {
        hasCustomScrollbar = true;
      } else {
        for (const sheet of Array.from(document.styleSheets || [])) {
          try {
            const rules = sheet.cssRules || [];
            for (const rule of Array.from(rules)) {
              const cssText = String(rule.cssText || '');
              if (cssText.includes('scrollbar-width') || cssText.includes('-webkit-scrollbar')) {
                hasCustomScrollbar = true;
                break;
              }
            }
          } catch {}
          if (hasCustomScrollbar) break;
        }
      }
    } catch {
      hasCustomScrollbar = true;
    }
  }

  const bodyText = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ');
  const phMatches = bodyText.match(/(?:lorem ipsum|dolor sit amet|consectetur adipiscing|\[insert [a-z0-9 _-]{2,28}\])/gi) || [];
  return { wcagContrastIssueCount, wcagContrastDetails, placeholderTextCount: phMatches.length, rawSelectCount, rawNativeControlCount, gradientCount, garishGradientCount, hasCustomScrollbar };
}
"""

internal fun sanitizeLocalApiPath(rawPath: String): String? {
    val trimmed = rawPath.trim()
    if (!trimmed.startsWith("/") || trimmed.startsWith("//")) return null
    if (trimmed.contains("://") || trimmed.contains('\\') || trimmed.contains("..")) return null
    if (Regex("%2e|%5c|%00", RegexOption.IGNORE_CASE).containsMatchIn(trimmed)) return null
    if (trimmed.any { it.isWhitespace() || it.code < 32 }) return null
    return trimmed
}

internal suspend fun DaytonaClient.readServerLogsImpl(
    sandboxId: String?,
    projectId: String = "",
    lines: Int = 120,
    source: String = "all",
    apiKey: String,
    apiUrl: String? = null,
): DaytonaLogResult {
    var ensuredSbId: String? = sandboxId
    return suspendRunCatching {
        val sbId = ensureSandbox(sandboxId, projectId, apiKey, apiUrl).getOrThrow().also { ensuredSbId = it }
        val tb = resolveToolboxBaseUrl(sbId, apiKey, apiUrl)
        val safeLines = lines.coerceIn(10, 400)
        val safeSource = source.trim().lowercase().takeIf { it in setOf("all", "dev", "backend", "npm") } ?: "all"

        val pyScript = """
import glob, json, os, subprocess

safe_lines = $safeLines
safe_source = '$safeSource'
home = os.path.expanduser('~')
app_dir = os.path.realpath(os.path.join(home, 'adam-app'))
tmp_dir = os.path.realpath('/tmp')

def is_safe_log_path(p):
    try:
        rp = os.path.realpath(p)
    except Exception:
        return False
    if not os.path.isfile(rp):
        return False
    return rp.startswith(tmp_dir + os.sep) or rp.startswith(app_dir + os.sep)

def tail_text(path, max_lines, max_chars=6000):
    if not is_safe_log_path(path):
        return ''
    try:
        with open(path, 'r', encoding='utf-8', errors='replace') as f:
            all_lines = f.readlines()
        joined = ''.join(all_lines[-max_lines:])
        if len(joined) > max_chars:
            joined = joined[-max_chars:]
        return joined
    except Exception as e:
        return f'[Error membaca {os.path.basename(path)}: {e}]'

dev_log = ''
host_log_path = os.path.join(app_dir, '.adam-host', 'host.log')
if safe_source in ('all', 'dev'):
    dev_log = tail_text('/tmp/adam-dev.log', safe_lines, 6500)
elif safe_source == 'backend':
    dev_log = tail_text(host_log_path, safe_lines, 6500)

extra_logs = {}
candidate_patterns = []
if safe_source in ('all', 'dev', 'backend'):
    candidate_patterns.extend([
        host_log_path,
        '/tmp/adam-*.log',
        os.path.join(app_dir, '*.log'),
        os.path.join(app_dir, 'logs', '*.log'),
    ])
if safe_source in ('all', 'npm'):
    npm_logs_dir = os.path.join(home, '.npm', '_logs')
    if os.path.isdir(npm_logs_dir):
        candidate_patterns.append(os.path.join(npm_logs_dir, '*.log'))

seen = {os.path.realpath('/tmp/adam-dev.log')}
for pat in candidate_patterns:
    for p in sorted(glob.glob(pat)):
        rp = os.path.realpath(p)
        if rp in seen:
            continue
        if len(extra_logs) >= 4:
            break
        if pat.endswith('.npm/_logs/*.log') or is_safe_log_path(p):
            if os.path.isfile(rp):
                seen.add(rp)
                label = os.path.relpath(rp, app_dir) if rp.startswith(app_dir + os.sep) else rp
                try:
                    with open(rp, 'r', encoding='utf-8', errors='replace') as f:
                        tail_text_raw = ''.join(f.readlines()[-min(safe_lines, 80):])[-2500:]
                except Exception:
                    tail_text_raw = ''
                if tail_text_raw:
                    extra_logs[label] = tail_text_raw

active_pids = []
server_alive = False
if os.path.isfile('/tmp/adam-dev.pid'):
    try:
        with open('/tmp/adam-dev.pid', 'r') as pf:
            pid = pf.read().strip()
        if pid.isdigit():
            active_pids.append(pid)
            os.kill(int(pid), 0)
            server_alive = True
    except Exception:
        pass

ports = set()
try:
    out = subprocess.check_output(['sh', '-lc', 'ss -tln 2>/dev/null || netstat -tln 2>/dev/null || true'], text=True, timeout=3)
    for line in out.splitlines():
        if 'LISTEN' in line or ':5173' in line or ':3000' in line or ':8080' in line:
            for tok in line.split():
                if ':' in tok:
                    maybe_port = tok.rsplit(':', 1)[-1]
                    if maybe_port.isdigit():
                        p_num = int(maybe_port)
                        if 1024 <= p_num <= 65535:
                            ports.add(p_num)
except Exception:
    pass

print('__ADAM_LOG_JSON_START__')
print(json.dumps({
    'ok': True,
    'devLogTail': dev_log,
    'extraLogs': extra_logs,
    'serverAlive': server_alive,
    'activePids': active_pids,
    'listeningPorts': sorted(ports)[:16],
}))
print('__ADAM_LOG_JSON_END__')
""".trimIndent()
        val pyB64 = toB64(pyScript)
        val cmd = """
if command -v python3 >/dev/null 2>&1; then
  printf '%s' '$pyB64' | base64 -d | python3 -
else
  echo '__ADAM_LOG_FALLBACK__'
  if [ -f /tmp/adam-dev.log ]; then tail -n $safeLines /tmp/adam-dev.log; fi
fi
""".trimIndent()
        val execRes = execCommand(sbId, tb, cmd, timeoutSec = 25, apiKey = apiKey, apiUrl = apiUrl)
        if (execRes.output.contains("__ADAM_LOG_JSON_START__")) {
            val rawJson = execRes.output
                .substringAfter("__ADAM_LOG_JSON_START__")
                .substringBefore("__ADAM_LOG_JSON_END__")
                .trim()
            val obj = runCatching { JSONObject(rawJson) }.getOrNull()
            if (obj != null) {
                val extraMap = buildMap {
                    val eObj = obj.optJSONObject("extraLogs")
                    if (eObj != null) {
                        val keys = eObj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val v = eObj.optString(k)
                            if (v.isNotBlank()) put(k, v)
                        }
                    }
                }
                val pids = obj.optJSONArray("activePids")?.let { arr ->
                    (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
                }.orEmpty()
                val ports = obj.optJSONArray("listeningPorts")?.let { arr ->
                    (0 until arr.length()).mapNotNull { i -> arr.optInt(i, -1).takeIf { p -> p in 1024..65535 } }
                }.orEmpty()
                val devLog = obj.optString("devLogTail", "")
                val alive = obj.optBoolean("serverAlive", false)
                return DaytonaLogResult(
                    ok = true,
                    sandboxId = sbId,
                    devLogTail = devLog,
                    extraLogs = extraMap,
                    serverAlive = alive,
                    activePids = pids,
                    listeningPorts = ports,
                    message = if (devLog.isBlank() && extraMap.isEmpty()) {
                        "Belum ada log server di Daytona VM (serverAlive=$alive)."
                    } else {
                        "Log VM berhasil dibaca (serverAlive=$alive, ${extraMap.size + if (devLog.isNotBlank()) 1 else 0} sumber)."
                    },
                )
            }
        }

        val fallbackText = execRes.output.substringAfter("__ADAM_LOG_FALLBACK__", execRes.output).trim().takeLast(6000)
        DaytonaLogResult(
            ok = execRes.exitCode == 0,
            sandboxId = sbId,
            devLogTail = fallbackText,
            message = if (execRes.exitCode == 0) "Log VM dibaca (mode teks)." else "Gagal membaca log VM.",
            output = fallbackText,
        )
    }.getOrElse { e ->
        DaytonaLogResult(
            ok = false,
            sandboxId = ensuredSbId,
            message = e.message ?: "Gagal membaca log di Daytona VM.",
        )
    }
}

internal suspend fun DaytonaClient.verifyE2eInSandboxImpl(
    sandboxId: String?,
    projectId: String = "",
    files: List<Pair<String, String>> = emptyList(),
    deletedPaths: List<String> = emptyList(),
    port: Int = 5173,
    apiPort: Int? = null,
    route: String = "/",
    mode: String = "auto",
    viewports: List<String> = listOf("desktop"),
    steps: List<DaytonaE2eStep> = emptyList(),
    assertions: List<DaytonaE2eAssertion> = emptyList(),
    apiChecks: List<DaytonaE2eApiCheck> = emptyList(),
    failOnBrowserErrors: Boolean = true,
    failOnDomIssues: Boolean = true,
    stopOnActionError: Boolean = true,
    apiKey: String,
    apiUrl: String? = null,
): DaytonaE2eResult {
    var ensuredSbId: String? = sandboxId
    return suspendRunCatching {
        val sbId = ensureSandbox(sandboxId, projectId, apiKey, apiUrl).getOrThrow().also { ensuredSbId = it }
        var tb = resolveToolboxBaseUrl(sbId, apiKey, apiUrl)
        val safePort = port.coerceIn(1024, 65535)
        val safeApiPort = (apiPort ?: safePort).coerceIn(1024, 65535)
        val cleanRoute = if (route.isBlank()) "/" else sanitizeLocalApiPath(if (route.startsWith("/")) route else "/$route")
            ?: return DaytonaE2eResult(
                ok = false,
                sandboxId = sbId,
                url = "http://127.0.0.1:$safePort/",
                message = "Route E2E tidak valid: wajib path relatif lokal dimulai '/'.",
            )

        val normMode = mode.trim().lowercase().takeIf { it in setOf("auto", "full", "browser", "api_only") } ?: "auto"
        val runBrowser = when (normMode) {
            "api_only" -> false
            "full", "browser" -> true
            else -> steps.isNotEmpty() || assertions.isNotEmpty() || apiChecks.isEmpty()
        }
        val cleanViewports = viewports
            .map { it.trim().lowercase() }
            .filter { it in ALLOWED_E2E_VIEWPORTS }
            .distinct()
            .ifEmpty { listOf("desktop") }

        val invalidApiResults = mutableListOf<DaytonaE2eCheckResult>()
        val apiChecksJsonArr = JSONArray().apply {
            apiChecks.take(20).forEach { c ->
                val cleanPath = sanitizeLocalApiPath(c.path)
                val safeMethod = c.method.trim().uppercase().ifBlank { "GET" }
                val invalidHeader = c.headers.entries.any { (k, v) ->
                    k.isBlank() || k.contains('\n') || k.contains('\r') || v.contains('\n') || v.contains('\r')
                }
                val invalidJsonContains = c.jsonContains?.trim()?.takeIf { it.isNotBlank() }?.let { raw ->
                    runCatching { JSONObject(raw) }.isFailure
                } == true
                when {
                    cleanPath == null -> {
                        invalidApiResults.add(
                            DaytonaE2eCheckResult(
                                kind = "api",
                                target = "${c.method} ${c.path}",
                                passed = false,
                                detail = "Path API tidak valid: wajib path relatif dimulai '/' tanpa '..' atau host eksternal.",
                            ),
                        )
                    }
                    safeMethod !in ALLOWED_API_METHODS -> {
                        invalidApiResults.add(
                            DaytonaE2eCheckResult(
                                kind = "api",
                                target = "$safeMethod $cleanPath",
                                passed = false,
                                detail = "HTTP method '$safeMethod' tidak diizinkan.",
                            ),
                        )
                    }
                    invalidHeader -> {
                        invalidApiResults.add(
                            DaytonaE2eCheckResult(
                                kind = "api",
                                target = "$safeMethod $cleanPath",
                                passed = false,
                                detail = "Header API tidak valid (kosong atau mengandung newline).",
                            ),
                        )
                    }
                    invalidJsonContains -> {
                        invalidApiResults.add(
                            DaytonaE2eCheckResult(
                                kind = "api",
                                target = "$safeMethod $cleanPath",
                                passed = false,
                                detail = "Parameter jsonContains harus berupa objek JSON yang valid.",
                            ),
                        )
                    }
                    else -> {
                        put(
                            JSONObject().apply {
                                put("method", safeMethod)
                                put("path", cleanPath)
                                put("expectedStatus", c.expectedStatus)
                                c.bodyContains?.takeIf { it.isNotBlank() }?.let { put("bodyContains", it) }
                                c.jsonBody?.takeIf { it.isNotBlank() }?.let { put("jsonBody", it) }
                                if (c.headers.isNotEmpty()) {
                                    put("headers", JSONObject().apply { c.headers.forEach { (k, v) -> put(k.trim(), v) } })
                                }
                                if (c.jsonHasKeys.isNotEmpty()) {
                                    put("jsonHasKeys", JSONArray(c.jsonHasKeys.map { it.trim() }.filter { it.isNotBlank() }))
                                }
                                c.jsonContains?.trim()?.takeIf { it.isNotBlank() }?.let { put("jsonContains", JSONObject(it)) }
                                if (c.extract.isNotEmpty()) {
                                    put("extract", JSONObject().apply { c.extract.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) put(k.trim(), v.trim()) } })
                                }
                            },
                        )
                    }
                }
            }
        }
        if (invalidApiResults.isNotEmpty()) {
            return DaytonaE2eResult(
                ok = false,
                sandboxId = sbId,
                url = "http://127.0.0.1:$safePort$cleanRoute",
                browserRan = false,
                failedApiChecks = invalidApiResults.size,
                results = invalidApiResults,
                message = "E2E GAGAL: ${invalidApiResults.size} cek API tidak valid.",
            )
        }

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

        val portsToProbe = if (runBrowser && safeApiPort != safePort) {
            listOf(safePort, safeApiPort)
        } else {
            listOf(safeApiPort)
        }
        val probePortList = portsToProbe.joinToString(" ")
        val nodeProbeUrls = portsToProbe.joinToString(",") { "'http://127.0.0.1:$it'" }
        val probeAliveCmd = """
$DAYTONA_PATH_BOOTSTRAP
if command -v curl >/dev/null 2>&1; then
  ALL_OK=1
  for P in $probePortList; do
    ST="${'$'}(curl -sS -m 3 -o /dev/null -w '%{http_code}' "http://127.0.0.1:${'$'}P" 2>/dev/null || echo 000)"
    if [ "${'$'}ST" = "000" ] || [ "${'$'}ST" -ge 500 ]; then
      ALL_OK=0
      echo "__DEAD_PORT__=${'$'}P"
    fi
  done
  [ "${'$'}ALL_OK" = "1" ] && echo "__ALIVE__" || echo "__DEAD__"
elif command -v node >/dev/null 2>&1; then
  node -e "Promise.all([$nodeProbeUrls].map(u=>fetch(u).then(r=>r.status<500).catch(()=>false))).then(rs=>console.log(rs.every(Boolean)?'__ALIVE__':'__DEAD__'))"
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
                return DaytonaE2eResult(
                    ok = false,
                    sandboxId = sbId,
                    url = "http://127.0.0.1:$safePort$cleanRoute",
                    browserRan = false,
                    message = deployRes.message ?: "Dev server gagal dijalankan untuk verifikasi E2E.",
                    output = deployRes.output,
                )
            }
            previewUrl = deployRes.previewUrl
            previewToken = deployRes.previewToken
            effectiveHostMode = "dev"
        } else if (serverAlive && runBrowser) {
            val fetched = runCatching { getPreviewUrl(sbId, safePort, apiKey, apiUrl) }.getOrNull()
            previewUrl = fetched?.first
            previewToken = fetched?.second
        }

        val stepsJson = JSONArray().apply {
            steps.take(30).forEach { s ->
                put(
                    JSONObject().apply {
                        put("type", s.type.trim().lowercase())
                        s.selector?.takeIf { it.isNotBlank() }?.let { put("selector", it) }
                        s.text?.takeIf { it.isNotBlank() }?.let { put("text", it) }
                        s.value?.let { put("value", it) }
                        s.ms?.let { put("ms", it.coerceIn(50, 12000)) }
                        s.assertType?.takeIf { it.isNotBlank() }?.let { put("assertType", it) }
                        s.expected?.let { put("expected", it) }
                    },
                )
            }
        }.toString()

        val assertionsJson = JSONArray().apply {
            assertions.take(30).forEach { a ->
                put(
                    JSONObject().apply {
                        put("type", a.type.trim())
                        a.selector?.takeIf { it.isNotBlank() }?.let { put("selector", it) }
                        a.text?.takeIf { it.isNotBlank() }?.let { put("text", it) }
                        a.expected?.let { put("expected", it) }
                    },
                )
            }
        }.toString()

        val apiChecksJson = apiChecksJsonArr.toString()
        val targetUrl = "http://127.0.0.1:$safePort$cleanRoute"
        val apiBaseUrl = "http://127.0.0.1:$safeApiPort"
        val runnerJs = buildE2eVerificationRunnerJs(
            targetUrl = targetUrl,
            apiBaseUrl = apiBaseUrl,
            stepsJson = stepsJson,
            assertionsJson = assertionsJson,
            apiChecksJson = apiChecksJson,
            vpJson = JSONArray(cleanViewports).toString(),
            runBrowser = runBrowser,
            stopOnActionError = stopOnActionError,
        )
        val runnerB64 = toB64(runnerJs)
        val cmd = if (runBrowser) {
            buildPlaywrightExecCommand("/tmp/adam-e2e-runner.cjs", runnerB64)
        } else {
            """
$DAYTONA_PATH_BOOTSTRAP
printf '%s' '$runnerB64' | base64 -d > /tmp/adam-e2e-runner.cjs
node /tmp/adam-e2e-runner.cjs
""".trimIndent()
        }

        val execRes = execCommandResilient(
            sandboxId = sbId,
            toolboxBaseUrl = tb,
            command = cmd,
            cwd = "\$HOME/adam-app",
            timeoutSec = if (runBrowser) 210 else 60,
            apiKey = apiKey,
            apiUrl = apiUrl,
        )

        if (!execRes.output.contains("__ADAM_E2E_START__")) {
            return DaytonaE2eResult(
                ok = false,
                sandboxId = sbId,
                url = targetUrl,
                browserRan = runBrowser,
                previewUrl = previewUrl,
                previewToken = previewToken,
                hostingMode = effectiveHostMode,
                message = if (runBrowser) {
                    "Gagal menjalankan verifikasi E2E di Daytona VM (Chromium/Playwright belum siap)."
                } else {
                    "Gagal menjalankan verifikasi API E2E di Daytona VM."
                },
                output = execRes.output.takeLast(1600),
            )
        }

        val jsonBody = execRes.output
            .substringAfter("__ADAM_E2E_START__")
            .substringBefore("__ADAM_E2E_END__")
            .trim()
        val parsed = runCatching { JSONObject(jsonBody) }.getOrNull()
        if (parsed == null || !parsed.optBoolean("ok", false)) {
            val errMsg = parsed?.optString("error")?.ifBlank { null } ?: "Runner E2E gagal."
            return DaytonaE2eResult(
                ok = false,
                sandboxId = sbId,
                url = targetUrl,
                browserRan = runBrowser,
                previewUrl = previewUrl,
                previewToken = previewToken,
                hostingMode = effectiveHostMode,
                message = errMsg.take(300),
                output = execRes.output.takeLast(1400),
            )
        }

        fun JSONObject.optStringList(key: String): List<String> =
            optJSONArray(key)?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
            }.orEmpty()

        val browserActuallyRan = parsed.optBoolean("browserRan", runBrowser)
        val viewportsTested = parsed.optStringList("viewportsTested").ifEmpty {
            if (browserActuallyRan) cleanViewports else emptyList()
        }
        val consoleErrors = parsed.optStringList("consoleErrors")
        val pageErrors = parsed.optStringList("pageErrors")
        val httpErrors = parsed.optStringList("httpErrors")
        val actionErrors = parsed.optStringList("actionErrors")
        val domAuditWarnings = parsed.optStringList("domAuditWarnings")
        val brokenImageCount = parsed.optInt("brokenImageCount", 0)
        val clippedElementCount = parsed.optInt("clippedElementCount", 0)
        val horizontalOverflowPx = parsed.optInt("horizontalOverflowPx", 0)
        val wcagContrastIssueCount = parsed.optInt("wcagContrastIssueCount", 0)
        val placeholderTextCount = parsed.optInt("placeholderTextCount", 0)
        val rawHtmlControlCount = parsed.optInt("rawHtmlControlCount", 0)
        val hasCustomScrollbar = parsed.optBoolean("hasCustomScrollbar", true)
        val rawCls = parsed.optDouble("clsScore", 0.0)
        val clsScore = if (rawCls.isNaN()) 0.0 else rawCls
        val loadTimeMs = parsed.optLong("loadTimeMs", 0L)
        val pagePreview = parsed.optString("pageTextPreview", "")

        val checkResults = mutableListOf<DaytonaE2eCheckResult>()
        checkResults.addAll(invalidApiResults)
        val resArr = parsed.optJSONArray("results") ?: JSONArray()
        for (i in 0 until resArr.length()) {
            val obj = resArr.optJSONObject(i) ?: continue
            checkResults.add(
                DaytonaE2eCheckResult(
                    kind = obj.optString("kind", "assertion"),
                    target = obj.optString("target", ""),
                    passed = obj.optBoolean("passed", false),
                    detail = obj.optString("detail", ""),
                ),
            )
        }

        val passedAssertions = checkResults.count { it.kind == "assertion" && it.passed }
        val failedAssertions = checkResults.count { it.kind == "assertion" && !it.passed }
        val passedApi = checkResults.count { it.kind == "api" && it.passed }
        val failedApi = checkResults.count { it.kind == "api" && !it.passed }
        val hasBrowserErrors = consoleErrors.isNotEmpty() || pageErrors.isNotEmpty() || httpErrors.isNotEmpty()
        val hasDomFailures = browserActuallyRan && failOnDomIssues &&
            (brokenImageCount > 0 || horizontalOverflowPx > 0 || clippedElementCount > 0 || clsScore > 0.25 || wcagContrastIssueCount > 0 || placeholderTextCount > 0)
        val overallOk = failedAssertions == 0 &&
            failedApi == 0 &&
            actionErrors.isEmpty() &&
            !hasDomFailures &&
            (!browserActuallyRan || !failOnBrowserErrors || !hasBrowserErrors)

        val summaryMsg = buildString {
            append(if (overallOk) "E2E LOLOS" else "E2E GAGAL")
            if (!browserActuallyRan) {
                append(" (API-Only): $passedApi/${passedApi + failedApi} cek API")
            } else {
                append(" (${viewportsTested.joinToString("+")}): $passedAssertions/${passedAssertions + failedAssertions} assertion UI")
                if (passedApi + failedApi > 0) {
                    append(", $passedApi/${passedApi + failedApi} cek API")
                }
            }
            if (actionErrors.isNotEmpty()) append(", ${actionErrors.size} error aksi")
            if (browserActuallyRan && hasBrowserErrors) {
                append(", browserErr=${consoleErrors.size + pageErrors.size + httpErrors.size}")
            }
            if (browserActuallyRan && (brokenImageCount > 0 || horizontalOverflowPx > 0 || clippedElementCount > 0 || clsScore > 0.25 || wcagContrastIssueCount > 0 || placeholderTextCount > 0)) {
                append(" | overflow=${horizontalOverflowPx}px brokenImg=$brokenImageCount clipped=$clippedElementCount CLS=$clsScore")
                if (wcagContrastIssueCount > 0) append(" wcag=$wcagContrastIssueCount")
                if (placeholderTextCount > 0) append(" placeholder=$placeholderTextCount")
            }
        }

        DaytonaE2eResult(
            ok = overallOk,
            sandboxId = sbId,
            url = if (browserActuallyRan) targetUrl else apiBaseUrl,
            browserRan = browserActuallyRan,
            viewportsTested = viewportsTested,
            passedAssertions = passedAssertions,
            failedAssertions = failedAssertions,
            passedApiChecks = passedApi,
            failedApiChecks = failedApi,
            results = checkResults,
            consoleErrors = consoleErrors,
            pageErrors = pageErrors,
            httpErrors = httpErrors,
            actionErrors = actionErrors,
            pageTextPreview = pagePreview,
            brokenImageCount = brokenImageCount,
            clippedElementCount = clippedElementCount,
            horizontalOverflowPx = horizontalOverflowPx,
            clsScore = clsScore,
            loadTimeMs = loadTimeMs,
            wcagContrastIssueCount = wcagContrastIssueCount,
            placeholderTextCount = placeholderTextCount,
            domAuditWarnings = domAuditWarnings,
            rawHtmlControlCount = rawHtmlControlCount,
            hasCustomScrollbar = hasCustomScrollbar,
            previewUrl = previewUrl,
            previewToken = previewToken,
            hostingMode = effectiveHostMode,
            message = summaryMsg,
        )
    }.getOrElse { e ->
        DaytonaE2eResult(
            ok = false,
            sandboxId = ensuredSbId,
            message = e.message ?: "Gagal menjalankan E2E verify di Daytona VM.",
        )
    }
}

internal fun buildE2eVerificationRunnerJs(
    targetUrl: String,
    apiBaseUrl: String,
    stepsJson: String,
    assertionsJson: String,
    apiChecksJson: String,
    vpJson: String = """["desktop"]""",
    runBrowser: Boolean = true,
    stopOnActionError: Boolean = true,
): String {
    return """
const fs = require('fs');
const path = require('path');

$JS_FIND_EXISTING_CHROME

$JS_RESOLVE_ACTION_LOCATOR

$JS_ACQUIRE_WARM_BROWSER

function getDotPath(obj, dotPath) {
  if (obj == null || !dotPath) return undefined;
  let cur = obj;
  for (const part of String(dotPath).split('.')) {
    if (cur == null || typeof cur !== 'object') return undefined;
    cur = cur[part];
  }
  return cur;
}

function isJsonSubsetMatch(actual, expected) {
  if (expected === null || typeof expected !== 'object') {
    return actual === expected;
  }
  if (Array.isArray(expected)) {
    if (!Array.isArray(actual) || actual.length < expected.length) return false;
    return expected.every((expItem, i) => isJsonSubsetMatch(actual[i], expItem));
  }
  if (actual === null || typeof actual !== 'object' || Array.isArray(actual)) return false;
  for (const k of Object.keys(expected)) {
    if (!(k in actual) || !isJsonSubsetMatch(actual[k], expected[k])) return false;
  }
  return true;
}

function interpolateTemplate(str, vars) {
  if (typeof str !== 'string') return str;
  return str.replace(/\{\{\s*([a-zA-Z0-9_.-]+)\s*\}\}/g, (_, k) => (k in vars ? String(vars[k]) : ''));
}

function resolveSameOriginTarget(baseUrlStr, rawNav) {
  const raw = String(rawNav || '').trim();
  if (!raw) throw new Error('Target goto kosong');
  if (raw.startsWith('/')) {
    if (raw.startsWith('//') || raw.includes('..') || raw.includes('\\')) throw new Error('Path goto tidak valid: ' + raw);
    const u = new URL(baseUrlStr);
    return u.origin + raw;
  }
  const baseU = new URL(baseUrlStr);
  const nextU = new URL(raw);
  if (nextU.origin !== baseU.origin) throw new Error('Cross-origin goto dilarang: ' + nextU.origin);
  return nextU.toString();
}

function checkElementCountMatch(actual, expectedStr) {
  const raw = String(expectedStr || '').trim();
  if (raw.startsWith('>=')) return actual >= Number(raw.slice(2).trim());
  if (raw.startsWith('<=')) return actual <= Number(raw.slice(2).trim());
  if (raw.startsWith('>')) return actual > Number(raw.slice(1).trim());
  if (raw.startsWith('<')) return actual < Number(raw.slice(1).trim());
  return actual === Number(raw);
}

async function runSingleAssertion(page, a, vpPrefix, results, vars) {
  const type = String(a.type || '');
  const sel = a.selector ? interpolateTemplate(String(a.selector), vars) : null;
  const txt = a.text != null ? interpolateTemplate(String(a.text), vars) : null;
  const exp = a.expected != null ? interpolateTemplate(String(a.expected), vars) : null;
  const label = vpPrefix + type + ':' + (sel || txt || exp || '');
  try {
    if (type === 'textVisible') {
      const needle = txt || exp || '';
      if (!needle) {
        results.push({ kind: 'assertion', target: label, passed: false, detail: 'Parameter text/expected wajib diisi untuk textVisible' });
      } else {
        const loc = sel ? page.locator(sel).first() : page.getByText(needle, { exact: false }).first();
        if (!sel) await loc.waitFor({ state: 'visible', timeout: 2500 }).catch(() => {});
        const vis = sel
          ? ((await loc.innerText({ timeout: 3000 }).catch(() => '')).includes(needle))
          : await loc.isVisible().catch(() => false);
        results.push({ kind: 'assertion', target: label, passed: Boolean(vis), detail: vis ? 'Teks ditemukan' : 'Teks tidak terlihat: ' + needle });
      }
    } else if (type === 'textAbsent') {
      const needle = txt || exp || '';
      if (!needle) {
        results.push({ kind: 'assertion', target: label, passed: false, detail: 'Parameter text/expected wajib diisi untuk textAbsent' });
      } else {
        const vis = await page.getByText(needle, { exact: false }).first().isVisible().catch(() => false);
        results.push({ kind: 'assertion', target: label, passed: !vis, detail: !vis ? 'Teks absen sesuai harapan' : 'Teks masih terlihat: ' + needle });
      }
    } else if (type === 'selectorVisible') {
      const loc = sel ? page.locator(sel).first() : null;
      if (loc) await loc.waitFor({ state: 'visible', timeout: 2500 }).catch(() => {});
      const vis = loc ? await loc.isVisible().catch(() => false) : false;
      results.push({ kind: 'assertion', target: label, passed: Boolean(vis), detail: vis ? 'Elemen terlihat' : 'Elemen tidak terlihat: ' + sel });
    } else if (type === 'selectorHidden') {
      const vis = sel ? await page.locator(sel).first().isVisible().catch(() => false) : true;
      results.push({ kind: 'assertion', target: label, passed: !vis, detail: !vis ? 'Elemen tersembunyi/tidak ada' : 'Elemen masih terlihat: ' + sel });
    } else if (type === 'urlContains') {
      const curUrl = page.url();
      const sub = exp || txt || '';
      const okUrl = Boolean(sub) && curUrl.includes(sub);
      results.push({ kind: 'assertion', target: label, passed: okUrl, detail: sub ? ('URL saat ini: ' + curUrl) : 'Parameter expected/text wajib diisi untuk urlContains' });
    } else if (type === 'valueEquals') {
      const actual = sel ? await page.locator(sel).first().inputValue({ timeout: 3500 }).catch(() => '') : '';
      const want = exp != null ? exp : (txt || '');
      const eq = actual === want;
      results.push({ kind: 'assertion', target: label, passed: eq, detail: 'actual=' + actual.slice(0, 100) + ', expected=' + want.slice(0, 100) });
    } else if (type === 'elementCount') {
      if (!sel || exp == null) {
        results.push({ kind: 'assertion', target: label, passed: false, detail: 'selector dan expected wajib diisi untuk elementCount' });
      } else {
        const cnt = await page.locator(sel).count().catch(() => 0);
        const passedCnt = checkElementCountMatch(cnt, exp);
        results.push({ kind: 'assertion', target: label, passed: passedCnt, detail: 'count=' + cnt + ', expected=' + exp });
      }
    } else if (type === 'hasClass') {
      const clsName = exp || txt || '';
      if (!sel || !clsName) {
        results.push({ kind: 'assertion', target: label, passed: false, detail: 'selector dan expected wajib diisi untuk hasClass' });
      } else {
        const clsAttr = await page.locator(sel).first().getAttribute('class', { timeout: 3000 }).catch(() => '');
        const tokens = String(clsAttr || '').split(/\s+/).filter(Boolean);
        const okCls = tokens.includes(clsName);
        results.push({ kind: 'assertion', target: label, passed: okCls, detail: 'class="' + String(clsAttr || '').slice(0, 120) + '"' });
      }
    } else if (type === 'attributeEquals') {
      const attrName = txt || '';
      const want = exp != null ? exp : '';
      if (!sel || !attrName) {
        results.push({ kind: 'assertion', target: label, passed: false, detail: 'selector dan text (nama atribut) wajib diisi untuk attributeEquals' });
      } else {
        const actualAttr = await page.locator(sel).first().getAttribute(attrName, { timeout: 3000 }).catch(() => null);
        const okAttr = String(actualAttr ?? '') === want;
        results.push({ kind: 'assertion', target: label, passed: okAttr, detail: attrName + '=' + String(actualAttr) + ', expected=' + want });
      }
    } else {
      results.push({ kind: 'assertion', target: label, passed: false, detail: 'Tipe assertion tidak dikenal: ' + type });
    }
  } catch (aErr) {
    results.push({ kind: 'assertion', target: label, passed: false, detail: String(aErr && aErr.message ? aErr.message : aErr).slice(0, 180) });
  }
}

(async () => {
  const targetUrl = ${JSONObject.quote(targetUrl)};
  const apiBaseUrl = ${JSONObject.quote(apiBaseUrl)};
  const steps = $stepsJson;
  const assertions = $assertionsJson;
  const apiChecks = $apiChecksJson;
  const viewports = $vpJson;
  const runBrowser = $runBrowser;
  const stopOnActionError = $stopOnActionError;
  const runId = Math.random().toString(36).slice(2, 8) + Date.now().toString(36).slice(-3);

  const consoleErrors = [];
  const pageErrors = [];
  const httpErrors = [];
  const actionErrors = [];
  const results = [];
  let pageTextPreview = '';
  let maxBrokenImg = 0;
  let maxClipped = 0;
  let maxOverflow = 0;
  let maxCls = 0;
  let maxLoadMs = 0;
  let maxWcagIssues = 0;
  let maxPlaceholderIssues = 0;
  let maxRawHtmlControls = 0;
  let allHaveCustomScrollbar = true;
  const allDomWarnings = [];
  const viewportsTested = [];

  if (runBrowser) {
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

    const specMap = {
      desktop: { width: 1440, height: 900, isMobile: false, hasTouch: false, deviceScaleFactor: 1 },
      tablet: { width: 768, height: 1024, isMobile: true, hasTouch: true, deviceScaleFactor: 1 },
      mobile: { width: 390, height: 844, isMobile: true, hasTouch: true, deviceScaleFactor: 1 },
    };
    const multiVp = Array.isArray(viewports) && viewports.length > 1;
    const acquired = await acquireWarmBrowser(pw, launchOpts);
    const browser = acquired.browser;

    try {
      for (const vpName of (Array.isArray(viewports) && viewports.length ? viewports : ['desktop'])) {
        const spec = specMap[vpName] || specMap.desktop;
        viewportsTested.push(vpName);
        const vpPrefix = multiVp ? '[' + vpName + '] ' : '';
        const stepVars = { runId, timestamp: String(Date.now()), viewport: vpName };
        const context = await browser.newContext({
          viewport: { width: spec.width, height: spec.height },
          isMobile: spec.isMobile,
          hasTouch: spec.hasTouch,
          deviceScaleFactor: spec.deviceScaleFactor,
        });
        const page = await context.newPage();
        await page.addInitScript(() => {
          window.__adamCls = 0;
          try {
            if (typeof PerformanceObserver !== 'undefined') {
              const obs = new PerformanceObserver((list) => {
                for (const entry of list.getEntries()) {
                  if (!entry.hadRecentInput) window.__adamCls += entry.value;
                }
              });
              obs.observe({ type: 'layout-shift', buffered: true });
            }
          } catch {}
        });

        page.on('console', (msg) => {
          if (msg.type() === 'error' && consoleErrors.length < 25) {
            consoleErrors.push(vpPrefix + msg.text().slice(0, 260));
          }
        });
        page.on('pageerror', (err) => {
          if (pageErrors.length < 25) {
            pageErrors.push(vpPrefix + String(err && err.message ? err.message : err).slice(0, 260));
          }
        });
        page.on('response', (resp) => {
          try {
            const st = resp.status();
            const u = resp.url();
            if (st >= 400 && !u.endsWith('/favicon.ico') && httpErrors.length < 25) {
              httpErrors.push(vpPrefix + st + ' ' + u.slice(0, 180));
            }
          } catch {}
        });

        await page.goto(targetUrl, { waitUntil: 'networkidle', timeout: 25000 }).catch(async () => {
          await page.goto(targetUrl, { waitUntil: 'domcontentloaded', timeout: 20000 });
        });
        await page.evaluate(() => (document.fonts ? document.fonts.ready : Promise.resolve())).catch(() => {});
        await page.waitForTimeout(500);

        for (const step of steps) {
          try {
            const t = String(step.type || '').toLowerCase();
            const stepSel = step.selector ? interpolateTemplate(String(step.selector), stepVars) : null;
            const stepText = step.text != null ? interpolateTemplate(String(step.text), stepVars) : null;
            const stepVal = step.value != null ? interpolateTemplate(String(step.value), stepVars) : null;
            const stepExp = step.expected != null ? interpolateTemplate(String(step.expected), stepVars) : null;

            if (t === 'assert') {
              await runSingleAssertion(
                page,
                { type: step.assertType || stepVal || '', selector: stepSel, text: stepText, expected: stepExp },
                vpPrefix,
                results,
                stepVars,
              );
            } else if (t === 'wait') {
              await page.waitForTimeout(Math.min(12000, Math.max(50, Number(step.ms) || 500)));
            } else if (t === 'wait_for') {
              const timeoutMs = Math.min(12000, Math.max(300, Number(step.ms) || 6000));
              if (stepSel) {
                await page.locator(stepSel).first().waitFor({ state: 'visible', timeout: timeoutMs });
              } else if (stepText) {
                await page.getByText(stepText, { exact: false }).first().waitFor({ state: 'visible', timeout: timeoutMs });
              } else {
                throw new Error('wait_for butuh selector atau text');
              }
            } else if (t === 'reload') {
              await page.reload({ waitUntil: 'networkidle', timeout: 20000 }).catch(async () => {
                await page.reload({ waitUntil: 'domcontentloaded', timeout: 15000 });
              });
              await page.waitForTimeout(400);
            } else if (t === 'goto') {
              const dest = resolveSameOriginTarget(targetUrl, stepVal || stepText || stepSel);
              await page.goto(dest, { waitUntil: 'networkidle', timeout: 20000 }).catch(async () => {
                await page.goto(dest, { waitUntil: 'domcontentloaded', timeout: 15000 });
              });
              await page.waitForTimeout(400);
            } else if (t === 'click') {
              const loc = await resolveActionLocator(page, stepSel, stepText);
              if (!loc) throw new Error('Target click tidak ditemukan: ' + (stepSel || stepText || ''));
              await loc.scrollIntoViewIfNeeded().catch(() => {});
              await loc.click({ timeout: 5000 });
              await Promise.race([
                page.waitForLoadState('networkidle').catch(() => {}),
                page.waitForTimeout(450),
              ]);
            } else if (t === 'hover') {
              const loc = await resolveActionLocator(page, stepSel, stepText);
              if (!loc) throw new Error('Target hover tidak ditemukan: ' + (stepSel || stepText || ''));
              await loc.hover({ timeout: 5000 });
              await page.waitForTimeout(250);
            } else if (t === 'fill') {
              const loc = await resolveActionLocator(page, stepSel, stepText);
              if (!loc) throw new Error('Target fill tidak ditemukan: ' + (stepSel || stepText || ''));
              await loc.scrollIntoViewIfNeeded().catch(() => {});
              await loc.fill(String(stepVal || ''), { timeout: 5000 });
              await page.waitForTimeout(150);
            } else if (t === 'clear') {
              const loc = await resolveActionLocator(page, stepSel, stepText);
              if (!loc) throw new Error('Target clear tidak ditemukan: ' + (stepSel || stepText || ''));
              await loc.fill('', { timeout: 5000 });
              await page.waitForTimeout(150);
            } else if (t === 'check') {
              const loc = await resolveActionLocator(page, stepSel, stepText);
              if (!loc) throw new Error('Target check tidak ditemukan: ' + (stepSel || stepText || ''));
              await loc.check({ timeout: 5000 });
              await page.waitForTimeout(150);
            } else if (t === 'uncheck') {
              const loc = await resolveActionLocator(page, stepSel, stepText);
              if (!loc) throw new Error('Target uncheck tidak ditemukan: ' + (stepSel || stepText || ''));
              await loc.uncheck({ timeout: 5000 });
              await page.waitForTimeout(150);
            } else if (t === 'select') {
              const loc = await resolveActionLocator(page, stepSel, stepText);
              if (!loc) throw new Error('Target select tidak ditemukan: ' + (stepSel || stepText || ''));
              await loc.selectOption(String(stepVal || ''), { timeout: 5000 });
              await page.waitForTimeout(200);
            } else if (t === 'press') {
              const key = String(stepVal || stepText || 'Enter');
              if (stepSel) {
                const loc = await resolveActionLocator(page, stepSel, stepText);
                if (!loc) throw new Error('Target press tidak ditemukan: ' + stepSel);
                await loc.press(key, { timeout: 5000 });
              } else {
                await page.keyboard.press(key);
              }
              await Promise.race([
                page.waitForLoadState('networkidle').catch(() => {}),
                page.waitForTimeout(350),
              ]);
            } else if (t === 'scroll_to') {
              const loc = await resolveActionLocator(page, stepSel, stepText);
              if (!loc) throw new Error('Target scroll_to tidak ditemukan: ' + (stepSel || stepText || ''));
              await loc.scrollIntoViewIfNeeded().catch(() => {});
              await page.waitForTimeout(300);
            }
          } catch (err) {
            actionErrors.push(vpPrefix + String(err && err.message ? err.message : err).slice(0, 220));
            if (stopOnActionError) break;
          }
        }

        for (const a of assertions) {
          await runSingleAssertion(page, a, vpPrefix, results, stepVars);
        }

        const evalRes = await page.evaluate(() => {
          $JS_DOM_CONTRAST_AND_PLACEHOLDER
          const textPreview = ((document.body && document.body.innerText) || '').trim().replace(/\s+/g, ' ').slice(0, 420);
          const docEl = document.documentElement;
          const horizontalOverflowPx = Math.max(0, Math.round((docEl ? docEl.scrollWidth : 0) - window.innerWidth));
          let brokenImageCount = 0;
          for (const img of Array.from(document.querySelectorAll('img'))) {
            const st = window.getComputedStyle(img);
            if (st.display === 'none' || st.visibility === 'hidden') continue;
            if (!img.complete || img.naturalWidth === 0) brokenImageCount += 1;
          }
          let clippedElementCount = 0;
          for (const el of Array.from(document.querySelectorAll('h1,h2,h3,p,button,a,[role="button"]')).slice(0, 200)) {
            const st = window.getComputedStyle(el);
            if (st.display === 'none' || st.visibility === 'hidden') continue;
            const r = el.getBoundingClientRect();
            if (r.width <= 0 || r.height <= 0) continue;
            const isEllipsis = st.textOverflow === 'ellipsis' && st.whiteSpace === 'nowrap';
            if (((st.overflowX === 'hidden' || st.overflowX === 'clip') && !isEllipsis && el.scrollWidth > el.clientWidth + 6) ||
                ((st.overflowY === 'hidden' || st.overflowY === 'clip') && el.scrollHeight > el.clientHeight + 8)) {
              clippedElementCount += 1;
            }
          }
          let loadTimeMs = 0;
          try {
            const nav = performance.getEntriesByType('navigation')[0];
            if (nav && nav.duration > 0) loadTimeMs = Math.round(nav.duration);
          } catch {}
          const clsScore = Number(((window.__adamCls || 0)).toFixed(3));
          const wcag = auditWcagAndPlaceholders();
          const domAuditWarnings = [];
          if (horizontalOverflowPx > 0) domAuditWarnings.push('Overflow horizontal ' + horizontalOverflowPx + 'px');
          if (brokenImageCount > 0) domAuditWarnings.push(brokenImageCount + ' gambar rusak');
          if (clippedElementCount > 0) domAuditWarnings.push(clippedElementCount + ' elemen terpotong');
          if (clsScore > 0.25) domAuditWarnings.push('CLS tinggi (' + clsScore + ')');
          if (wcag.wcagContrastIssueCount > 0) domAuditWarnings.push(wcag.wcagContrastIssueCount + ' teks kontras WCAG rendah (' + wcag.wcagContrastDetails.join(', ') + ')');
          if (wcag.placeholderTextCount > 0) domAuditWarnings.push(wcag.placeholderTextCount + ' teks placeholder (Lorem/Insert)');
          if (wcag.rawSelectCount > 0) domAuditWarnings.push(wcag.rawSelectCount + ' kontrol <select> HTML native terdeteksi — ganti ke custom popover dropdown');
          if (wcag.hasCustomScrollbar === false) domAuditWarnings.push('Scrollbar OS default terdeteksi — tambahkan custom thin scrollbar di CSS');
          return {
            textPreview,
            brokenImageCount,
            clippedElementCount,
            horizontalOverflowPx,
            clsScore,
            loadTimeMs,
            wcagContrastIssueCount: wcag.wcagContrastIssueCount,
            placeholderTextCount: wcag.placeholderTextCount,
            rawHtmlControlCount: wcag.rawSelectCount || 0,
            hasCustomScrollbar: wcag.hasCustomScrollbar !== false,
            domAuditWarnings,
          };
        }).catch(() => null);
        if (evalRes) {
          if (!pageTextPreview && evalRes.textPreview) pageTextPreview = evalRes.textPreview;
          maxBrokenImg = Math.max(maxBrokenImg, evalRes.brokenImageCount || 0);
          maxClipped = Math.max(maxClipped, evalRes.clippedElementCount || 0);
          maxOverflow = Math.max(maxOverflow, evalRes.horizontalOverflowPx || 0);
          maxCls = Math.max(maxCls, evalRes.clsScore || 0);
          maxLoadMs = Math.max(maxLoadMs, evalRes.loadTimeMs || 0);
          maxWcagIssues = Math.max(maxWcagIssues, evalRes.wcagContrastIssueCount || 0);
          maxPlaceholderIssues = Math.max(maxPlaceholderIssues, evalRes.placeholderTextCount || 0);
          maxRawHtmlControls = Math.max(maxRawHtmlControls, evalRes.rawHtmlControlCount || 0);
          if (evalRes.hasCustomScrollbar === false) allHaveCustomScrollbar = false;
          for (const w of (evalRes.domAuditWarnings || [])) {
            allDomWarnings.push(vpPrefix + w);
          }
        }
        await context.close();
      }
    } finally {
      await browser.close().catch(() => {});
    }
  }

  const extractedVars = {};
  const cookieJar = {};
  function storeSetCookies(resp) {
    try {
      const list = (typeof resp.headers.getSetCookie === 'function')
        ? resp.headers.getSetCookie()
        : (resp.headers.get('set-cookie') ? [resp.headers.get('set-cookie')] : []);
      for (const rawCookie of list) {
        if (!rawCookie) continue;
        const firstPart = String(rawCookie).split(';')[0].trim();
        const eqIdx = firstPart.indexOf('=');
        if (eqIdx > 0) {
          const cName = firstPart.slice(0, eqIdx).trim();
          const cVal = firstPart.slice(eqIdx + 1).trim();
          if (cName) cookieJar[cName] = cVal;
        }
      }
    } catch {}
  }

  for (const chk of apiChecks) {
    const apiVars = Object.assign({ runId, timestamp: String(Date.now()), viewport: 'api' }, extractedVars);
    const method = String(chk.method || 'GET').toUpperCase();
    const rawApiPath = interpolateTemplate(String(chk.path || '/'), apiVars);
    const apiPath = rawApiPath;
    const expectedStatus = (chk.expectedStatus !== undefined && chk.expectedStatus !== null) ? Number(chk.expectedStatus) : 200;
    const bodyContains = chk.bodyContains ? interpolateTemplate(String(chk.bodyContains), apiVars) : null;
    if (!/^\/(?!\/)[^\s#]*$/.test(apiPath) || apiPath.includes('..') || apiPath.includes('://')) {
      results.push({ kind: 'api', target: method + ' ' + apiPath, passed: false, detail: 'Interpolated API path tidak valid: ' + apiPath });
      continue;
    }
    const fullApiUrl = apiBaseUrl + apiPath;
    try {
      const controller = new AbortController();
      const timer = setTimeout(() => controller.abort(), 8000);
      const reqHeaders = {};
      if (chk.headers && typeof chk.headers === 'object') {
        for (const hk of Object.keys(chk.headers)) {
          reqHeaders[hk] = interpolateTemplate(String(chk.headers[hk]), apiVars);
        }
      }
      if (Object.keys(cookieJar).length > 0 && !Object.keys(reqHeaders).some(k => k.toLowerCase() === 'cookie')) {
        reqHeaders['Cookie'] = Object.entries(cookieJar).map(([k, v]) => k + '=' + v).join('; ');
      }
      const fetchOpts = { method, signal: controller.signal, headers: reqHeaders };
      if (chk.jsonBody && method !== 'GET' && method !== 'HEAD') {
        if (!Object.keys(reqHeaders).some(k => k.toLowerCase() === 'content-type')) {
          reqHeaders['Content-Type'] = 'application/json';
        }
        fetchOpts.body = interpolateTemplate(String(chk.jsonBody), apiVars);
      }
      const resp = await fetch(fullApiUrl, fetchOpts);
      clearTimeout(timer);
      storeSetCookies(resp);
      const bodyText = await resp.text();
      const statusOk = expectedStatus > 0 ? resp.status === expectedStatus : (resp.status >= 200 && resp.status < 300);
      const bodyOk = !bodyContains || bodyText.includes(bodyContains);

      let parsedJson = null;
      const needsJson = (Array.isArray(chk.jsonHasKeys) && chk.jsonHasKeys.length > 0) ||
        Boolean(chk.jsonContains) ||
        (chk.extract && typeof chk.extract === 'object' && Object.keys(chk.extract).length > 0);
      let jsonOk = true;
      const jsonNotes = [];
      if (needsJson) {
        try {
          parsedJson = JSON.parse(bodyText);
        } catch {
          jsonOk = false;
          jsonNotes.push('invalid JSON');
        }
      }
      if (parsedJson !== null && Array.isArray(chk.jsonHasKeys)) {
        const missing = chk.jsonHasKeys.filter(k => getDotPath(parsedJson, k) === undefined);
        if (missing.length > 0) {
          jsonOk = false;
          jsonNotes.push('missing keys: ' + missing.join(','));
        }
      }
      if (parsedJson !== null && chk.jsonContains) {
        if (!isJsonSubsetMatch(parsedJson, chk.jsonContains)) {
          jsonOk = false;
          jsonNotes.push('jsonContains mismatch');
        }
      }
      if (parsedJson !== null && chk.extract && typeof chk.extract === 'object') {
        for (const varName of Object.keys(chk.extract)) {
          const val = getDotPath(parsedJson, chk.extract[varName]);
          if (val !== undefined && val !== null) extractedVars[varName] = String(val);
        }
      }

      const passed = statusOk && bodyOk && jsonOk;
      results.push({
        kind: 'api',
        target: method + ' ' + apiPath,
        passed,
        detail: 'status=' + resp.status +
          (bodyContains ? (bodyOk ? ' (body match)' : ' (body mismatch)') : '') +
          (jsonNotes.length ? ' [' + jsonNotes.join('; ') + ']' : '') +
          ' | ' + bodyText.slice(0, 140),
      });
    } catch (apiErr) {
      results.push({
        kind: 'api',
        target: method + ' ' + apiPath,
        passed: false,
        detail: String(apiErr && apiErr.message ? apiErr.message : apiErr).slice(0, 180),
      });
    }
  }

  console.log('__ADAM_E2E_START__');
  console.log(JSON.stringify({
    ok: true,
    browserRan: runBrowser,
    viewportsTested,
    results,
    consoleErrors,
    pageErrors,
    httpErrors,
    actionErrors,
    pageTextPreview,
    brokenImageCount: maxBrokenImg,
    clippedElementCount: maxClipped,
    horizontalOverflowPx: maxOverflow,
    clsScore: maxCls,
    loadTimeMs: maxLoadMs,
    wcagContrastIssueCount: maxWcagIssues,
    placeholderTextCount: maxPlaceholderIssues,
    rawHtmlControlCount: maxRawHtmlControls,
    hasCustomScrollbar: allHaveCustomScrollbar,
    domAuditWarnings: allDomWarnings,
  }));
  console.log('__ADAM_E2E_END__');
})().catch((err) => {
  console.log('__ADAM_E2E_START__');
  console.log(JSON.stringify({ ok: false, error: String(err && err.stack ? err.stack : err).slice(0, 1200) }));
  console.log('__ADAM_E2E_END__');
  process.exit(1);
});
""".trimIndent()
}
