package com.campus.schedule.ui.screens

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.campus.schedule.data.CourseEntity
import com.campus.schedule.ui.ScheduleViewModel
import com.campus.schedule.ui.theme.CoursePalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.coroutines.resume
import kotlin.math.max

/**
 * 教务系统自动导入（陇东学院 KINGOSOFT 青果教务）。
 *
 * 设计要点：
 * - 登录用内嵌 WebView 打开学校真实登录页：账号/密码/验证码都直接输在学校页面里，
 *   密码混淆加密由学校自己的 loginbar.js 完成，Cookie 由 WebView 管理。
 *   本 App 不读取、不保存账号密码，只提供"清除登录状态"（清 Cookie）。
 * - 不猜课表页 URL：登录后 App 每隔几秒在各同源 frame 里探测"星期表头"的课表表格，
 *   同时尽力自动点击门户菜单"教学安排 → 个人课表"；用户也可以手动点进去。
 * - 探测到表格后，用 JS 把每个格子拆成课程块（课程名/教师/周次[节次]/教室），
 *   解析成 CourseEntity 草稿，走现有校对页（review）确认后入库。
 */
private const val JWXT_HOME = "https://jwxt.ldxy.edu.cn/"

/** 桌面 UA：教务登录页/门户按桌面版渲染，与学校页面 JS 兼容最稳 */
private const val DESKTOP_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun JwxtImportScreen(vm: ScheduleViewModel, nav: NavController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val appSettings by vm.settings.collectAsStateWithLifecycle()

    var loggedIn by remember { mutableStateOf(false) }
    var foundCount by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val webView = remember {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.javaScriptCanOpenWindowsAutomatically = true
            settings.userAgentString = DESKTOP_UA
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    // 登录成功后学校会跳到 frame/homes.action 门户
                    if (url != null && (url.contains("homes.action") || url.contains("/frame/"))) {
                        loggedIn = true
                    } else if (url != null && url.startsWith(JWXT_HOME)) {
                        // 登录页是桌面布局：登录框被 padding-left 推到屏外且 body 禁滚。
                        // 注入纯视觉适配 CSS 把登录框居中收进手机屏幕（不改任何登录逻辑）。
                        view?.evaluateJavascript(JS_LOGIN_MOBILE_FIX, null)
                    }
                }
            }
            loadUrl(JWXT_HOME)
        }
    }
    DisposableEffect(webView) {
        onDispose { webView.destroy() }
    }

    // 系统返回键：优先网页后退，退无可退再退出本页
    BackHandler {
        if (webView.canGoBack()) webView.goBack() else nav.popBackStack()
    }

    // 轮询探测课表表格（课表内容常在 iframe 里异步加载，onPageFinished 不可靠）
    LaunchedEffect(webView) {
        var autoTries = 0
        var sinceMenuClick = 99
        while (isActive) {
            delay(2500)
            val raw = evalJs(webView, JS_EXTRACT)
            val obj = parseEvalJson(raw)
            if (obj != null && obj.optBoolean("found")) {
                foundCount = obj.optJSONArray("courses")?.length() ?: 0
            } else {
                foundCount = 0
                // 已登录但还没看到课表：尽力自动点门户菜单（最多尝试 8 次，防反复折叠）
                if (loggedIn && autoTries < 8) {
                    sinceMenuClick++
                    val r = evalJs(webView, JS_OPEN_MENU)?.trim('"') ?: "none"
                    when (r) {
                        "kb" -> autoTries++           // 点到了"个人课表"，等表格加载
                        "menu" -> {                    // 点开了"教学安排"，隔一轮再动
                            if (sinceMenuClick >= 2) { autoTries++; sinceMenuClick = 0 }
                        }
                        else -> autoTries++
                    }
                }
            }
        }
    }

    val statusText = when {
        foundCount > 0 -> "已识别到课表页面，共 $foundCount 条课程记录，点下方“提取为草稿”"
        loggedIn -> "已登录，正在自动寻找“个人课表”…也可在页面里手动点：教学安排 → 个人课表"
        else -> "第 1 步：在下方学校页面输入教务账号、密码和验证码登录（密码只提交给学校网站，App 不读取不保存）"
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("教务系统导入") },
            navigationIcon = {
                IconButton(onClick = { nav.popBackStack() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                }
            }
        )
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            // 状态提示条
            Surface(
                color = if (foundCount > 0) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (foundCount > 0) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }

            // 学校真实页面
            AndroidView(factory = { webView }, modifier = Modifier.weight(1f).fillMaxWidth())

            // 底部操作条
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(onClick = {
                    CookieManager.getInstance().removeAllCookies(null)
                    CookieManager.getInstance().flush()
                    WebStorage.getInstance().deleteAllData()
                    loggedIn = false
                    foundCount = 0
                    webView.clearHistory()
                    webView.loadUrl(JWXT_HOME)
                }) { Text("清除登录") }
                Button(
                    onClick = {
                        scope.launch {
                            busy = true
                            try {
                                val raw = evalJs(webView, JS_EXTRACT)
                                val drafts = parseCourses(raw, appSettings.totalWeeks)
                                if (drafts.isEmpty()) {
                                    errorMsg = "没提取到课程。请确认页面已打开“个人课表”的二维表视图，再试一次"
                                } else {
                                    vm.setDrafts(
                                        drafts,
                                        listOf(
                                            "已从教务系统“个人课表”网页自动提取 ${drafts.size} 条记录",
                                            "请确认网页上方选中的学年学期是要导入的学期，并核对周次、节次和教室"
                                        )
                                    )
                                    nav.navigate("review")
                                }
                            } catch (e: Exception) {
                                errorMsg = "提取失败（${e.message ?: "未知错误"}），可重试或改用截图识别"
                            } finally {
                                busy = false
                            }
                        }
                    },
                    enabled = foundCount > 0 && !busy,
                    modifier = Modifier.weight(1f)
                ) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.Download, null, Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(if (foundCount > 0) "提取为草稿（$foundCount 条）" else "提取为草稿")
                }
            }
        }
    }

    errorMsg?.let { msg ->
        AlertDialog(
            onDismissRequest = { errorMsg = null },
            title = { Text("未能导入") },
            text = { Text(msg) },
            confirmButton = { TextButton(onClick = { errorMsg = null }) { Text("知道了") } }
        )
    }
}

/** 在主线程执行 JS 并挂起等待返回值（evaluateJavascript 回调的是 JSON 编码后的字符串） */
private suspend fun evalJs(webView: WebView, script: String): String? =
    suspendCancellableCoroutine { cont ->
        webView.post {
            webView.evaluateJavascript(script) { value ->
                if (cont.isActive) cont.resume(value)
            }
        }
    }

/** evaluateJavascript 返回值 → JSONObject（先解开外层 JSON 字符串编码） */
private fun parseEvalJson(raw: String?): JSONObject? {
    if (raw.isNullOrBlank() || raw == "null") return null
    return try {
        val inner = JSONTokener(raw).nextValue() as? String ?: return null
        JSONObject(inner)
    } catch (e: Exception) {
        null
    }
}

/** 提取结果 JSON → 课程草稿：同名课程同色，重复记录去重，周次走现有多段解析 */
private fun parseCourses(raw: String?, totalWeeks: Int): List<CourseEntity> {
    val obj = parseEvalJson(raw) ?: return emptyList()
    if (!obj.optBoolean("found")) return emptyList()
    val arr = obj.optJSONArray("courses") ?: return emptyList()
    val colorByName = LinkedHashMap<String, Int>()
    val seen = HashSet<String>()
    val out = mutableListOf<CourseEntity>()
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val name = o.optString("name").trim()
        if (name.isEmpty()) continue
        val day = o.optInt("day", 1).coerceIn(1, 7)
        val sp = o.optInt("sp", 1).coerceIn(1, 14)
        val ep = max(sp, o.optInt("ep", sp)).coerceIn(sp, 14)
        val weeks = o.optString("weeks")
        val wt = o.optInt("wt", 0).coerceIn(0, 2)
        val key = "$name|$day|$sp|$ep|$weeks|$wt"
        if (!seen.add(key)) continue
        val ranges = CourseEntity.parseWeekRanges(weeks)
        val sw = ranges.firstOrNull()?.first ?: 1
        val ew = ranges.lastOrNull()?.last ?: totalWeeks
        val color = colorByName.getOrPut(name) {
            CoursePalette.colors[colorByName.size % CoursePalette.colors.size]
        }
        out += CourseEntity(
            name = name,
            teacher = o.optString("teacher").trim(),
            location = o.optString("location").trim(),
            dayOfWeek = day,
            startPeriod = sp,
            endPeriod = ep,
            startWeek = sw,
            endWeek = ew,
            weekType = wt,
            colorArgb = color,
            weekRanges = CourseEntity.formatWeekRanges(ranges)
        )
    }
    return out
}

/** 登录页移动端视觉适配：去掉桌面版把登录框推出屏外的 padding，居中并允许滚动 */
private val JS_LOGIN_MOBILE_FIX = """
(function() {
  var css = 'html,body{overflow:auto !important;}' +
    '.mainbanner{margin-top:0 !important;}' +
    '.mainbanner img{display:none !important;}' +
    '.main-div{margin-top:80px !important;height:auto !important;}' +
    '.login-div-float{width:380px !important;margin:0 auto !important;}' +
    '.login-div-title{width:380px !important;}' +
    '.login-info-div{padding-left:0 !important;margin:0 auto !important;}';
  var s = document.createElement('style');
  s.textContent = css;
  document.head.appendChild(s);
})()
""".trimIndent()

/**
 * 课表探测 + 提取脚本（在页面主 frame 执行，递归遍历同源 iframe）。
 *
 * 课表 DOM（已实测确认）：表头行含"星期一..星期日"；正文每行末尾 7 个 td 对应周一到周日；
 * 每门课一块：<font style="font-weight:bolder">课程名</font><br>教师<br>周次[节次]<br>教室，
 * 同一格多门课 = 多个块；空格子是 div.div_nokb。周次例："4-13,16-18 双 [3-4]"、"11[5-6]"。
 */
private val JS_EXTRACT = """
(function() {
  function collectDocs(win, out, depth) {
    if (depth > 3) return;
    try { if (win.document) out.push(win.document); } catch (e) { return; }
    try { for (var i = 0; i < win.frames.length; i++) collectDocs(win.frames[i], out, depth + 1); } catch (e) {}
  }
  function findTable(doc) {
    var tables = doc.querySelectorAll('table');
    for (var i = 0; i < tables.length; i++) {
      var t = tables[i];
      if (!t.rows || t.rows.length < 2) continue;
      var head = t.rows[0].innerText || '';
      if (head.indexOf('星期一') >= 0 && (head.indexOf('星期日') >= 0 || head.indexOf('星期天') >= 0)) return t;
    }
    return null;
  }
  function blocksOf(td) {
    var blocks = [], cur = [];
    function flush() { if (cur.length) { blocks.push(cur.slice()); cur = []; } }
    function walk(node) {
      if (node.nodeType === 3) { var t = (node.textContent || '').trim(); if (t) cur.push(t); return; }
      if (node.nodeType !== 1) return;
      var tag = node.tagName;
      if (tag === 'BR' || tag === 'SCRIPT' || tag === 'STYLE') return;
      if (tag === 'FONT' && /bold/i.test((node.style && node.style.fontWeight) || '')) {
        flush();
        var n = (node.textContent || '').trim();
        if (n) cur.push(n);
        return;
      }
      if (tag === 'DIV' || tag === 'P') {
        flush();
        for (var i = 0; i < node.childNodes.length; i++) walk(node.childNodes[i]);
        flush();
        return;
      }
      for (var j = 0; j < node.childNodes.length; j++) walk(node.childNodes[j]);
    }
    for (var k = 0; k < td.childNodes.length; k++) walk(td.childNodes[k]);
    flush();
    return blocks;
  }
  var docs = [];
  collectDocs(window, docs, 0);
  for (var d = 0; d < docs.length; d++) {
    var table = findTable(docs[d]);
    if (!table) continue;
    var courses = [];
    for (var r = 1; r < table.rows.length; r++) {
      var row = table.rows[r];
      var cells = [];
      for (var c = 0; c < row.cells.length; c++) {
        if (row.cells[c].tagName === 'TD') cells.push(row.cells[c]);
      }
      if (cells.length < 7) continue;
      var week7 = cells.slice(cells.length - 7);
      for (var ci = 0; ci < 7; ci++) {
        var blocks = blocksOf(week7[ci]);
        for (var b = 0; b < blocks.length; b++) {
          var lines = blocks[b];
          if (!lines.length) continue;
          var pIdx = -1, pStart = 0, pEnd = 0;
          for (var li = 0; li < lines.length; li++) {
            var m = lines[li].match(/\[\s*(\d{1,2})\s*(?:-\s*(\d{1,2}))?\s*\]/);
            if (m && /\d/.test(lines[li].split('[')[0])) {
              pIdx = li;
              pStart = parseInt(m[1], 10);
              pEnd = m[2] ? parseInt(m[2], 10) : pStart;
              break;
            }
          }
          if (pIdx < 0) continue;
          var weeksPart = lines[pIdx].split('[')[0];
          var weekType = weeksPart.indexOf('单') >= 0 ? 1 : (weeksPart.indexOf('双') >= 0 ? 2 : 0);
          var ranges = weeksPart.replace(/[单双全\s]/g, '');
          courses.push({
            name: lines[0],
            teacher: pIdx >= 2 ? lines[1] : '',
            location: lines.slice(pIdx + 1).join(' '),
            day: ci + 1, sp: pStart, ep: pEnd,
            weeks: ranges, wt: weekType
          });
        }
      }
    }
    return JSON.stringify({ found: true, courses: courses });
  }
  return JSON.stringify({ found: false, courses: [] });
})()
""".trimIndent()

/** 尽力自动打开门户菜单：先找"个人课表"直接点；找不到再点"教学安排"展开。找不到返回 none */
private val JS_OPEN_MENU = """
(function() {
  function collectDocs(win, out, depth) {
    if (depth > 3) return;
    try { if (win.document) out.push(win.document); } catch (e) { return; }
    try { for (var i = 0; i < win.frames.length; i++) collectDocs(win.frames[i], out, depth + 1); } catch (e) {}
  }
  var docs = [];
  collectDocs(window, docs, 0);
  function pick(text) {
    var best = null, bestSize = 1e9;
    for (var d = 0; d < docs.length; d++) {
      var els = docs[d].querySelectorAll('a,span,li,div,td,font');
      for (var i = 0; i < els.length; i++) {
        var t = (els[i].textContent || '').trim();
        if (t === text) {
          var size = els[i].getElementsByTagName('*').length;
          if (size < bestSize) { best = els[i]; bestSize = size; }
        }
      }
    }
    return best;
  }
  try {
    var kb = pick('个人课表');
    if (kb) { kb.click(); return 'kb'; }
    var menu = pick('教学安排');
    if (menu) { menu.click(); return 'menu'; }
  } catch (e) {}
  return 'none';
})()
""".trimIndent()