package com.adamstudio.workspace.harness.automation

import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import org.json.JSONArray
import org.json.JSONObject

internal fun buildVmNpmSyncSnippet(): String = """
unset NPM_CONFIG_PRODUCTION npm_config_production NPM_CONFIG_OMIT npm_config_omit
export npm_config_update_notifier=false npm_config_progress=false CI=true
if [ -f package.json ]; then
  NEW_HASH="$(sha256sum package.json 2>/dev/null | awk '{print $1}')"
  OLD_HASH="$(cat .adam-pkg-hash 2>/dev/null || echo '')"
  NEED_INSTALL=0
  if [ ! -d node_modules ] || [ ! -d node_modules/.bin ] || [ "${'$'}NEW_HASH" != "${'$'}OLD_HASH" ]; then
    NEED_INSTALL=1
  elif grep -q '"vite"' package.json 2>/dev/null && [ ! -f node_modules/vite/bin/vite.js ] && [ ! -f ../node_modules/vite/bin/vite.js ]; then
    NEED_INSTALL=1
  elif grep -q '"typescript"' package.json 2>/dev/null && [ ! -d node_modules/typescript ] && [ ! -d ../node_modules/typescript ]; then
    NEED_INSTALL=1
  fi
  if [ -d node_modules/.bin ]; then
    for _bin in node_modules/.bin/*; do
      if [ -e "${'$'}_bin" ] && [ ! -L "${'$'}_bin" ] && grep -qE "\.\./(dist|lib|bin|cli|src|build)/" "${'$'}_bin" 2>/dev/null; then
        rm -rf node_modules/.bin
        NEED_INSTALL=1
        break
      fi
    done
  fi
  if [ "${'$'}NEED_INSTALL" = "1" ]; then
    (NODE_ENV=development npm install --include=dev --no-audit --no-fund --no-progress --prefer-offline >/dev/null 2>&1 || NODE_ENV=development npm install --include=dev --no-audit --no-fund --no-progress --legacy-peer-deps 2>&1) || exit 1
    printf '%s' "${'$'}NEW_HASH" > .adam-pkg-hash
  fi
fi
""".trimIndent()

internal fun buildVmBundleStatsSnippet(): String {
    val js = "const fs=require('fs'),p=require('path');" +
        "const dirs=['dist','.next/static/chunks','build','out'].filter(d=>fs.existsSync(d));" +
        "if(!dirs.length){console.log('__ADAM_BUNDLE_STATS__'+JSON.stringify({available:false})+'__ADAM_BUNDLE_STATS_END__');process.exit(0);}" +
        "let totalJs=0,totalCss=0,maxJs=0,maxName='',assets=0,heavy=[];" +
        "const walk=(d,dep)=>{if(dep>4)return;for(const e of fs.readdirSync(d,{withFileTypes:true})){const fp=p.join(d,e.name);if(e.isDirectory())walk(fp,dep+1);else{const sz=fs.statSync(fp).size;const n=e.name.toLowerCase();assets++;if(n.endsWith('.js')||n.endsWith('.mjs')){totalJs+=sz;if(sz>maxJs){maxJs=sz;maxName=e.name;}}else if(n.endsWith('.css')){totalCss+=sz;}else if(['.png','.jpg','.jpeg','.webp','.gif','.svg','.woff','.woff2','.avif','.mp4'].some(x=>n.endsWith(x))&&sz>512000){heavy.push(e.name+'('+(sz/1024).toFixed(0)+'KB)');}}};};" +
        "walk(dirs[0],0);" +
        "console.log('__ADAM_BUNDLE_STATS__'+JSON.stringify({available:true,totalJsKb:+(totalJs/1024).toFixed(1),largestJsChunk:maxName,largestJsKb:+(maxJs/1024).toFixed(1),totalCssKb:+(totalCss/1024).toFixed(1),assetCount:assets,heavyAssets:heavy.slice(0,8)})+'__ADAM_BUNDLE_STATS_END__');"
    return "node -e \"$js\" 2>/dev/null || true"
}

internal fun sanitizeVmSubdir(raw: String): String? {
    val clean = raw.trim().replace('\\', '/').trim('/')
    if (clean.isEmpty() || clean == ".") return "."
    if (clean.split('/').any { it == ".." || it.isBlank() }) return null
    if (!Regex("""^[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*$""").matches(clean)) return null
    return clean
}

internal fun buildPolyglotVmCheckCommand(
    nodeRoots: List<String>,
    pythonRoots: List<String>,
    checkType: String = "all",
    subdirFilter: String? = null,
    customCmd: String = "",
    okMarker: String = "__ADAM_CHECK_OK__",
): String {
    val pathBootstrap = "export PATH=\"/usr/local/bin:${'$'}HOME/.local/bin:${'$'}PATH\"; " +
        "if ! command -v node >/dev/null 2>&1 && [ -s \"${'$'}HOME/.nvm/nvm.sh\" ]; then . \"${'$'}HOME/.nvm/nvm.sh\" >/dev/null 2>&1 || true; fi"
    if (customCmd.isNotBlank()) {
        val cdSuffix = if (!subdirFilter.isNullOrBlank() && subdirFilter != ".") "/$subdirFilter" else ""
        return "$pathBootstrap\ncd \"${'$'}HOME/adam-app$cdSuffix\" && { $customCmd; } 2>&1"
    }

    val runTsc = checkType == "all" || checkType == "typecheck"
    val runLint = checkType == "all" || checkType == "lint"
    val runBuild = checkType == "all" || checkType == "build"
    val runTest = checkType == "test"

    val effNodeRoots = if (!subdirFilter.isNullOrBlank() && subdirFilter != ".") {
        val exact = nodeRoots.filter { it == subdirFilter }
        if (exact.isNotEmpty()) exact else if (pythonRoots.none { it == subdirFilter }) listOf(subdirFilter) else emptyList()
    } else {
        nodeRoots
    }
    val effPyRoots = if (!subdirFilter.isNullOrBlank() && subdirFilter != ".") {
        pythonRoots.filter { it == subdirFilter }
    } else {
        pythonRoots
    }

    return buildString {
        appendLine(pathBootstrap)
        effNodeRoots.forEach { rootDir ->
            val targetExpr = if (rootDir == ".") "\"${'$'}HOME/adam-app\"" else "\"${'$'}HOME/adam-app/$rootDir\""
            appendLine("if [ -f $targetExpr/package.json ]; then (")
            appendLine("  echo \"=== NODE CHECK [$rootDir] ===\"")
            appendLine("  cd $targetExpr || exit 1")
            appendLine(buildVmNpmSyncSnippet())
            if (runTsc) {
                appendLine("  if [ -f tsconfig.app.json ] && [ -x ./node_modules/.bin/tsc ]; then ./node_modules/.bin/tsc -p tsconfig.app.json --noEmit 2>&1 || exit 2; if [ -f tsconfig.node.json ]; then ./node_modules/.bin/tsc -p tsconfig.node.json --noEmit 2>&1 || exit 2; fi; elif [ -f tsconfig.json ] && [ -x ./node_modules/.bin/tsc ]; then ./node_modules/.bin/tsc --noEmit 2>&1 || exit 2; fi")
            }
            if (runLint) {
                appendLine("  if [ -x ./node_modules/.bin/eslint ] && ls eslint.config.* .eslintrc* >/dev/null 2>&1; then ./node_modules/.bin/eslint . --quiet --format unix 2>&1 || exit 4; elif node -e \"const p=JSON.parse(require('fs').readFileSync('package.json','utf8'));process.exit(p.scripts&&p.scripts.lint?0:1)\" 2>/dev/null; then npm run lint 2>&1 || exit 4; fi")
            }
            if (runBuild) {
                if (runTsc) {
                    appendLine("  BUILD_TAIL=\"${'$'}(node -e \"const p=JSON.parse(require('fs').readFileSync('package.json','utf8'));const b=((p.scripts&&p.scripts.build)||'').trim();if(!b)process.exit(1);if(/^tsc(?:\\\\s+[^&;]+)?${'$'}/.test(b)){console.log('__SKIP_DUP_TSC__');process.exit(0);}const m=b.match(/^tsc(?:\\\\s+[^&;]+)?\\\\s*&&\\\\s*(.+)${'$'}/);if(m)console.log(m[1]);\" 2>/dev/null)\"; if [ ${'$'}? -eq 0 ]; then if [ \"${'$'}BUILD_TAIL\" = \"__SKIP_DUP_TSC__\" ]; then :; elif [ -n \"${'$'}BUILD_TAIL\" ]; then PATH=\"./node_modules/.bin:${'$'}PATH\" eval \"${'$'}BUILD_TAIL\" 2>&1 || exit 3; else npm run build 2>&1 || exit 3; fi; ${buildVmBundleStatsSnippet()}; fi")
                } else {
                    appendLine("  if node -e \"const p=JSON.parse(require('fs').readFileSync('package.json','utf8'));process.exit(p.scripts&&p.scripts.build?0:1)\" 2>/dev/null; then npm run build 2>&1 || exit 3; ${buildVmBundleStatsSnippet()}; fi")
                }
            }
            if (runTest) {
                appendLine("  TEST_SCRIPT=\"${'$'}(node -e \"const p=JSON.parse(require('fs').readFileSync('package.json','utf8'));console.log((p.scripts&&p.scripts.test)||'')\" 2>/dev/null)\"; if [ -n \"${'$'}TEST_SCRIPT\" ]; then case \"${'$'}TEST_SCRIPT\" in *vitest*) CI=true npm test -- --run 2>&1 || exit 5 ;; *jest*|*react-scripts*) CI=true npm test -- --watchAll=false 2>&1 || exit 5 ;; *) CI=true npm test 2>&1 || exit 5 ;; esac; else echo 'NO_TEST_SCRIPT'; fi")
            }
            appendLine(") || exit ${'$'}?; fi")
        }
        effPyRoots.forEach { pyDir ->
            val targetExpr = if (pyDir == ".") "\"${'$'}HOME/adam-app\"" else "\"${'$'}HOME/adam-app/$pyDir\""
            appendLine("if [ -f $targetExpr/requirements.txt ] || [ -f $targetExpr/pyproject.toml ]; then (")
            appendLine("  echo \"=== PYTHON CHECK [$pyDir] ===\"")
            appendLine("  cd $targetExpr || exit 1")
            appendLine("  PY_BIN=\"${'$'}([ -x .venv/bin/python ] && echo .venv/bin/python || command -v python3 || command -v python)\"")
            if (runTsc || runLint || runBuild) {
                appendLine("  if [ -n \"${'$'}PY_BIN\" ]; then \"${'$'}PY_BIN\" -m compileall -q -x '(^|/)(\\.venv|venv|env|node_modules|__pycache__|\\.git)(/|$)' . 2>&1 || exit 2; fi")
            }
            if (runTest) {
                appendLine(
                    "  if [ -x .venv/bin/pytest ]; then .venv/bin/pytest -q 2>&1 || exit 5; " +
                        "elif command -v pytest >/dev/null 2>&1; then pytest -q 2>&1 || exit 5; " +
                        "elif [ -d tests ] || find . -maxdepth 3 \\( -name 'test_*.py' -o -name '*_test.py' \\) ! -path './.venv/*' ! -path './venv/*' -print -quit 2>/dev/null | grep -q .; then " +
                        "if [ -z \"${'$'}PY_BIN\" ]; then echo 'NO_PYTHON_TEST_RUNNER' 2>&1; exit 5; fi; " +
                        "UNIT_DIR=\".\"; if [ -d tests ] && find tests -maxdepth 2 \\( -name 'test_*.py' -o -name '*_test.py' \\) -print -quit 2>/dev/null | grep -q .; then UNIT_DIR=\"tests\"; fi; " +
                        "UNIT_OUT=\"${'$'}(\"${'$'}PY_BIN\" -m unittest discover -s \"${'$'}UNIT_DIR\" -v 2>&1)\"; UNIT_RC=${'$'}?; " +
                        "printf '%s\\n' \"${'$'}UNIT_OUT\"; " +
                        "if [ \"${'$'}UNIT_RC\" -ne 0 ] || printf '%s' \"${'$'}UNIT_OUT\" | grep -q 'Ran 0 tests'; then exit 5; fi; " +
                        "elif [ -f pytest.ini ]; then echo 'NO_PYTEST' 2>&1; exit 5; " +
                        "else echo 'NO_PYTHON_TESTS'; fi",
                )
            }
            appendLine(") || exit ${'$'}?; fi")
        }
        appendLine("echo \"$okMarker\"")
    }.trimIndent()
}

internal fun WorkspaceToolHelpers.ProductionBundleReport.toJson(): JSONObject = JSONObject()
    .put("available", available)
    .put("totalJsKb", totalJsKb)
    .put("largestJsChunk", largestJsChunk)
    .put("largestJsKb", largestJsKb)
    .put("totalCssKb", totalCssKb)
    .put("assetCount", assetCount)
    .put("budgetExceeded", budgetExceeded)
    .put("heavyAssets", JSONArray(heavyAssets))
    .put("warnings", JSONArray(warnings))

internal fun WorkspaceToolHelpers.ProductionBundleReport.toCompactSummary(): String =
    if (!available) "" else "JS ${totalJsKb}KB (max ${largestJsChunk.ifBlank { "chunk" }} ${largestJsKb}KB), CSS ${totalCssKb}KB" +
        if (budgetExceeded) " [OVER BUDGET]" else ""
