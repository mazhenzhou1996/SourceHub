package com.example.sourcehub

import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.NativeArray
import org.mozilla.javascript.NativeJSON
import org.mozilla.javascript.NativeObject
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import org.mozilla.javascript.Wrapper
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.Charset

/** 阅读（Legado）格式书源的一条记录。 */
internal class LegadoBookSource(private val raw: JSONObject) {
    val name: String get() = raw.optString("bookSourceName").trim()
    val sourceUrl: String get() = raw.optString("bookSourceUrl").trim().trimEnd('/')
    val group: String get() = raw.optString("bookSourceGroup").trim()
    val bookType: Int get() = raw.optInt("bookSourceType", 0)
    val searchUrl: String get() = raw.optString("searchUrl").trim()
    val exploreRaw: String get() = raw.opt("exploreUrl")?.toString()?.trim().orEmpty().let { if (it == "null") "" else it }
    val headerRaw: String get() = raw.optString("header").trim()
    val comment: String get() = raw.optString("bookSourceComment").trim()
    val ruleSearch: JSONObject get() = optObject(raw.opt("ruleSearch"))
    val ruleExplore: JSONObject get() = optObject(raw.opt("ruleExplore"))
    val ruleBookInfo: JSONObject get() = optObject(raw.opt("ruleBookInfo"))
    val ruleToc: JSONObject get() = optObject(raw.opt("ruleToc"))
    val ruleContent: JSONObject get() = optObject(raw.opt("ruleContent"))

    private fun optObject(v: Any?): JSONObject = when (v) {
        is JSONObject -> v
        is String -> if (v.trimStart().startsWith("{")) runCatching { JSONObject(v) }.getOrNull() ?: JSONObject() else JSONObject()
        else -> JSONObject()
    }
    val rawJson: String get() = raw.toString()

    companion object {
        fun parse(json: String): LegadoBookSource? = runCatching {
            val obj = JSONObject(json)
            if (obj.has("bookSourceName") || obj.has("bookSourceUrl")) LegadoBookSource(obj) else null
        }.getOrNull()
    }
}

internal fun legadoTypeLabel(bookType: Int): String = when (bookType) {
    0 -> "书源·文本"
    1 -> "书源·音频"
    2 -> "书源·图片"
    3 -> "书源·文件"
    4 -> "书源·视频"
    else -> "书源"
}

private fun legadoHeaders(src: LegadoBookSource?, extra: Map<String, String> = emptyMap()): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    out["User-Agent"] = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
    out["Accept-Encoding"] = "identity"
    val raw = src?.headerRaw
    if (!raw.isNullOrBlank()) {
        runCatching {
            val obj = JSONObject(raw)
            obj.keys().forEach { k ->
                val v = obj.optString(k)
                if (k.isNotBlank() && v.isNotBlank()) out[k] = v
            }
        }
    }
    extra.forEach { (k, v) -> if (v.isNotBlank()) out[k] = v }
    return out
}

internal object LegadoHttp {
    fun get(url: String, headers: Map<String, String>, timeoutMs: Int): String =
        request(url, headers, timeoutMs, timeoutMs, "GET", null, null)

    /**
     * 通用请求：支持 GET/POST 表单，可指定请求体编码与响应解码字符集。
     * @param method GET/POST；@param body 已按表单模板拼好的请求体；@param charsetName 源站指定字符集（gbk/utf-8 等）
     */
    fun request(
        url: String,
        headers: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        method: String = "GET",
        body: String? = null,
        charsetName: String? = null
    ): String {
        if (url.isBlank()) throw IOException("地址为空")
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = connectMs
        conn.readTimeout = readMs
        conn.instanceFollowRedirects = true
        val isPost = method.equals("POST", true)
        conn.requestMethod = if (isPost) "POST" else "GET"
        headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) conn.setRequestProperty(k, v) }

        val bodyCharset = runCatching { charsetName?.let { Charset.forName(it.trim()) } }.getOrNull() ?: Charsets.UTF_8
        val bodyBytes = if (isPost && !body.isNullOrBlank()) {
            if (!conn.requestProperties.containsKey("Content-Type")) {
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=${bodyCharset.name()}")
            }
            body.toByteArray(bodyCharset)
        } else null

        try {
            if (bodyBytes != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(bodyBytes) }
            }
            val code = conn.responseCode
            if (code !in 200..299) throw IOException(httpStatusMessage(code))
            val bytes = conn.inputStream.use { it.readBytes() }
            val ct = conn.contentType.orEmpty()
            val ctCsName = Regex("charset=([\\w\\-]+)", RegexOption.IGNORE_CASE).find(ct)?.groupValues?.get(1)
            val decoderName = charsetName?.trim()?.takeIf { it.isNotBlank() } ?: ctCsName
            val charset = runCatching { Charset.forName(decoderName ?: "UTF-8") }.getOrDefault(Charsets.UTF_8)
            var text = String(bytes, charset)
            if (charset == Charsets.UTF_8 && text.contains('\uFFFD')) {
                runCatching { String(bytes, Charset.forName("GB18030")) }
                    .getOrNull()
                    ?.takeIf { !it.contains('\uFFFD') }
                    ?.let { text = it }
            }
            return text.removePrefix("\uFEFF")
        } finally {
            conn.disconnect()
        }
    }
}

/** Legado 地址描述符：`路径,{ "method":"POST", "body":"...", "charset":"gbk", "headers":{...} }` */
private data class LegadoRequestOptions(
    val method: String = "GET",
    val body: String? = null,
    val charset: String? = null,
    val headers: Map<String, String> = emptyMap()
)

/** 拆分 Legado 地址与其描述符后缀；单引号写法按容错 JSON 解析。 */
private fun parseLegadoDescriptor(rawIn: String): Pair<String, LegadoRequestOptions> {
    var raw = rawIn.trim().removePrefix("\uFEFF")
    if (raw.startsWith("<js>")) raw = raw.removePrefix("<js>").removeSuffix("</js>").trim()
    val m = Regex(",\\s*\\{").find(raw) ?: return raw to LegadoRequestOptions()
    val path = raw.substring(0, m.range.first)
    val braceStart = raw.indexOf('{', m.range.first)
    val braceEnd = raw.lastIndexOf('}')
    val optText = if (braceStart in 0..braceEnd) raw.substring(braceStart, braceEnd + 1) else ""
    val opts = runCatching {
        val normalized = optText.replace("'", "\"")
        val o = JSONObject(normalized)
        val method = o.optString("method").ifBlank { "GET" }
        val body = o.optString("body").ifBlank { null }
        val charset = o.optString("charset").ifBlank { null }
        val hdrObj = o.optJSONObject("headers")
        val hdr = if (hdrObj != null) {
            HashMap<String, String>().apply {
                hdrObj.keys().forEach { k -> this[k] = hdrObj.optString(k) }
            }
        } else emptyMap()
        LegadoRequestOptions(method, body, charset, hdr)
    }.getOrDefault(LegadoRequestOptions())
    return path to opts
}

/** 按指定字符集编码查询词（表单/URL 参数用）。 */
internal fun legadoEncode(value: String, charset: Charset): String =
    URLEncoder.encode(value, charset.name())

/** 把底层网络异常翻译成手机上易读的中文提示。 */
internal fun describeNetworkError(t: Throwable): String = when (t) {
    is java.net.UnknownHostException -> "无法解析域名，检查网络或该源站是否可访问"
    is java.net.SocketTimeoutException, is java.io.InterruptedIOException -> "连接超时，源站响应过慢，请稍后重试"
    is javax.net.ssl.SSLException, is java.security.cert.CertPathValidatorException -> "证书不受信任/TLS 连接失败，源站加密配置异常"
    else -> t.message ?: "网络请求失败"
}

/** 把 HTTP 状态码翻译成手机上易读的中文提示。 */
internal fun httpStatusMessage(code: Int): String = when (code) {
    400 -> "请求格式不被源站接受（HTTP 400）"
    401 -> "需要登录或凭证，源站拒绝访问（HTTP 401）"
    403 -> "源站拒绝访问（HTTP 403），可能开启了反爬或需要登录"
    404 -> "页面不存在（HTTP 404），该链接可能已失效"
    408, 444 -> "源站中断了连接（HTTP $code），可能是反爬拦截或站点不可用"
    429 -> "请求过于频繁被限流（HTTP 429），请稍后重试"
    in 500..599 -> "源站服务器错误（HTTP $code），稍后再试"
    else -> "请求失败（HTTP $code）"
}

internal data class RuleContext(
    val baseUrl: String,
    val key: String = "",
    val page: Int = 1,
    val headers: Map<String, String> = emptyMap(),
    val timeoutMs: Int = 20000,
    val source: LegadoBookSource? = null
)

internal data class RuleNode(
    val json: JSONObject? = null,
    val html: String? = null,
    val text: String = ""
) {
    fun jsonText(): String = json?.toString() ?: text
    fun htmlText(): String = html ?: text
    fun rawText(): String = json?.toString() ?: html ?: text
}

// ---------------- JSONPath 子集 ----------------

internal object JsonPath {
    private sealed interface Token {
        data class Key(val name: String) : Token
        data class Index(val idx: Int) : Token
        object Wildcard : Token
        data class Slice(val start: Int?, val end: Int?) : Token
        data class DeepKey(val name: String) : Token
        object DeepAll : Token
    }

    fun parseAny(text: String): Any? {
        val t = text.trim()
        return when {
            t.startsWith("{") -> runCatching { JSONObject(t) }.getOrNull() ?: t
            t.startsWith("[") -> runCatching { JSONArray(t) }.getOrNull() ?: t
            else -> t
        }
    }

    private fun unwrap(v: Any?): Any? = if (v is String) {
        val t = v.trim()
        if ((t.startsWith("{") && t.endsWith("}")) || (t.startsWith("[") && t.endsWith("]"))) {
            parseAny(t).takeIf { it !is String } ?: v
        } else v
    } else v

    private fun tokenize(path: String): List<Token> {
        val p = path.trim().removePrefix("@")
        val tokens = ArrayList<Token>()
        var i = if (p.startsWith("$")) 1 else 0
        while (i < p.length) {
            val c = p[i]
            when {
                c == '.' -> {
                    if (i + 1 < p.length && p[i + 1] == '.') {
                        i += 2
                        if (i >= p.length) break
                        if (p[i] == '*') {
                            tokens.add(Token.DeepAll); i++
                        } else if (p[i] == '[') {
                            // ..[...] 简化为 ..*
                            val end = p.indexOf(']', i)
                            tokens.add(Token.DeepAll)
                            i = if (end > 0) end + 1 else p.length
                        } else {
                            val start = i
                            while (i < p.length && p[i] != '.' && p[i] != '[') i++
                            tokens.add(Token.DeepKey(p.substring(start, i)))
                        }
                    } else {
                        i++
                        if (i >= p.length) break
                        if (p[i] == '*') {
                            tokens.add(Token.Wildcard); i++
                        } else {
                            val start = i
                            while (i < p.length && p[i] != '.' && p[i] != '[') i++
                            tokens.add(Token.Key(p.substring(start, i)))
                        }
                    }
                }
                c == '[' -> {
                    val end = p.indexOf(']', i)
                    if (end < 0) break
                    val inner = p.substring(i + 1, end).trim()
                    i = end + 1
                    when {
                        inner == "*" -> tokens.add(Token.Wildcard)
                        inner.startsWith("'") || inner.startsWith("\"") -> {
                            val q = inner.first()
                            val close = inner.lastIndexOf(q)
                            if (close > 0) tokens.add(Token.Key(inner.substring(1, close)))
                        }
                        inner.contains(':') -> {
                            val parts = inner.split(':')
                            val s = parts.getOrNull(0)?.trim()?.toIntOrNull()
                            val e = parts.getOrNull(1)?.trim()?.toIntOrNull()
                            tokens.add(Token.Slice(s, e))
                        }
                        inner.contains(',') -> {
                            inner.split(',').forEach { part ->
                                part.trim().toIntOrNull()?.let { tokens.add(Token.Index(it)) }
                            }
                        }
                        else -> inner.toIntOrNull()?.let { tokens.add(Token.Index(it)) }
                            ?: tokens.add(Token.Key(inner))
                    }
                }
                else -> i++
            }
        }
        return tokens
    }

    fun query(root: Any?, path: String): List<Any?> {
        val p = path.trim()
        if (p.isEmpty() || p == "$" || p == "@") return listOfNotNull(root)
        var current: List<Any?> = listOf(root)
        for (tok in tokenize(p)) {
            val next = ArrayList<Any?>()
            for (item in current) {
                val v = unwrap(item) ?: continue
                when (tok) {
                    is Token.Key -> when (v) {
                        is JSONObject -> if (v.has(tok.name)) next.add(v.opt(tok.name))
                        is JSONArray -> for (i in 0 until v.length()) {
                            val o = v.optJSONObject(i)
                            if (o != null && o.has(tok.name)) next.add(o.opt(tok.name))
                        }
                    }
                    is Token.Index -> when (v) {
                        is JSONArray -> {
                            val idx = if (tok.idx < 0) v.length() + tok.idx else tok.idx
                            if (idx in 0 until v.length()) next.add(v.opt(idx))
                        }
                        is JSONObject -> {
                            val keys = v.keys().asSequence().toList()
                            val idx = if (tok.idx < 0) keys.size + tok.idx else tok.idx
                            if (idx in keys.indices) next.add(v.opt(keys[idx]))
                        }
                    }
                    is Token.Wildcard -> when (v) {
                        is JSONArray -> for (i in 0 until v.length()) next.add(v.opt(i))
                        is JSONObject -> v.keys().forEach { k -> next.add(v.opt(k)) }
                        is List<*> -> next.addAll(v)
                        is Map<*, *> -> next.addAll(v.values)
                    }
                    is Token.Slice -> if (v is JSONArray) {
                        val len = v.length()
                        var s = tok.start ?: 0
                        var e = tok.end ?: len
                        if (s < 0) s += len
                        if (e < 0) e += len
                        s = s.coerceIn(0, len)
                        e = e.coerceIn(0, len)
                        for (i in s until e) next.add(v.opt(i))
                    }
                    is Token.DeepKey -> deepCollect(v, tok.name, next)
                    is Token.DeepAll -> deepCollectAll(v, next)
                }
            }
            current = next
        }
        return current
    }

    private fun deepCollect(v: Any?, name: String, out: MutableList<Any?>) {
        val x = unwrap(v) ?: return
        when (x) {
            is JSONObject -> {
                if (x.has(name)) out.add(x.opt(name))
                x.keys().forEach { k -> deepCollect(x.opt(k), name, out) }
            }
            is JSONArray -> for (i in 0 until x.length()) deepCollect(x.opt(i), name, out)
        }
    }

    private fun deepCollectAll(v: Any?, out: MutableList<Any?>) {
        val x = unwrap(v) ?: return
        when (x) {
            is JSONObject -> x.keys().forEach { k ->
                val child = x.opt(k)
                out.add(child)
                deepCollectAll(child, out)
            }
            is JSONArray -> for (i in 0 until x.length()) {
                val child = x.opt(i)
                out.add(child)
                deepCollectAll(child, out)
            }
        }
    }

    fun stringify(v: Any?): String = when (v) {
        null -> ""
        is String -> v
        is Double -> if (v == Math.floor(v) && !v.isInfinite() && Math.abs(v) < 1e15) v.toLong().toString() else v.toString()
        is Float -> if (v == Math.floor(v.toDouble())) v.toLong().toString() else v.toString()
        is Number -> v.toString()
        is JSONObject, is JSONArray -> v.toString()
        else -> v.toString()
    }
}

// ---------------- JS 规则（Rhino） ----------------

internal class LegadoJsBridge(
    private val ctx: RuleContext,
    private val timeoutMs: Int
) {
    private val state = HashMap<String, Any?>()

    fun ajax(url: String): String = LegadoHttp.get(resolveUrl(ctx.baseUrl, url), ctx.headers, timeoutMs)
    fun connect(url: String): String = ajax(url)
    fun ajax(url: String, headers: String): String {
        val extra = runCatching {
            val o = JSONObject(headers)
            val m = HashMap<String, String>()
            o.keys().forEach { k -> m[k] = o.optString(k) }
            m
        }.getOrDefault(emptyMap())
        return LegadoHttp.get(resolveUrl(ctx.baseUrl, url), ctx.headers + extra, timeoutMs)
    }

    /** 简单的桥接状态存取：供 @js 规则在 java.put/java.get 之间传递中间值。 */
    fun put(key: String, value: Any?) { state[key] = value }
    fun get(key: String): Any? = state[key]
    fun getString(key: String): String = state[key]?.toString().orEmpty()

    fun encodeURI(s: String, charset: String?): String {
        val cs = runCatching { charset?.let { Charset.forName(it.trim()) } }.getOrNull() ?: Charsets.UTF_8
        return URLEncoder.encode(s, cs.name())
    }

    fun toast(msg: Any?) { Log.d("LegadoJs", msg?.toString().orEmpty()) }
    fun longToast(msg: Any?) { Log.d("LegadoJs", msg?.toString().orEmpty()) }

    fun log(msg: Any?) {
        Log.d("LegadoJs", msg?.toString().orEmpty())
    }
}

internal object LegadoJs {
    fun eval(script: String, ctx: RuleContext, content: String, evalTimeoutMs: Int = 8000): String {
        val deadline = System.currentTimeMillis() + evalTimeoutMs
        val factory = object : ContextFactory() {
            override fun makeContext(): Context {
                val c = super.makeContext()
                c.instructionObserverThreshold = 10000
                c.optimizationLevel = -1
                c.languageVersion = Context.VERSION_ES6
                return c
            }
            override fun observeInstructionCount(cx: Context, instructionCount: Int) {
                if (System.currentTimeMillis() > deadline) throw Error("JS 执行超时")
            }
        }
        val cx = factory.enterContext()
        try {
            val scope = cx.initStandardObjects()
            val bridge = LegadoJsBridge(ctx, ctx.timeoutMs)
            ScriptableObject.putProperty(scope, "java", Context.javaToJS(bridge, scope))
            ScriptableObject.putProperty(scope, "baseUrl", ctx.baseUrl)
            ScriptableObject.putProperty(scope, "result", content)
            ScriptableObject.putProperty(scope, "key", ctx.key)
            ScriptableObject.putProperty(scope, "page", ctx.page)
            val r = cx.evaluateString(scope, script, "legado_rule", 1, null)
            return when (r) {
                null, is Undefined -> ""
                is CharSequence -> r.toString()
                is NativeArray, is NativeObject -> (NativeJSON.stringify(cx, scope, r, null, null) as? String) ?: Context.toString(r)
                is Wrapper -> JsonPath.stringify(r.unwrap())
                is Double -> JsonPath.stringify(r)
                else -> Context.toString(r)
            }
        } finally {
            Context.exit()
        }
    }
}

// ---------------- 规则执行 ----------------

internal object LegadoRules {

    private fun cleanText(s: String): String {
        if (s.isBlank()) return ""
        val marked = s.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\u2028")
            .replace(Regex("</p\\s*>", RegexOption.IGNORE_CASE), "\u2028")
        val text = runCatching { Jsoup.parse(marked).text() }.getOrDefault(marked)
        return text.replace("\u2028", "\n")
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .trim()
    }

    fun stripHtml(s: String): String = cleanText(s)

    private fun evalSimpleExpr(expr: String, ctx: RuleContext, rootJson: Any?, node: RuleNode?, content: String): String {
        val e = expr.trim()
        if (e.isEmpty()) return ""
        when (e) {
            "key", "searchKey" -> return ctx.key
            "page" -> return ctx.page.toString()
            "baseUrl" -> return ctx.baseUrl
            "result" -> return content
        }
        if (e.startsWith("@@")) {
            val script = e.removePrefix("@@")
            return runCatching { LegadoJs.eval(script, ctx, node?.rawText() ?: content) }.getOrDefault("")
        }
        if (e.startsWith("$")) {
            val root = rootJson ?: JsonPath.parseAny(content)
            val res = JsonPath.query(root, e)
            val first = res.firstOrNull()
            return JsonPath.stringify(if (first is JSONArray) first.opt(0) else first)
        }
        // 简单算术：page-1 / (page-1)*20 / page+10 等
        val replaced = e.replace("page", ctx.page.toString())
        if (replaced.matches(Regex("[0-9+\\-*/(). ]+"))) {
            return runCatching {
                val v = calculate(replaced)
                if (v == Math.floor(v) && !v.isInfinite()) v.toLong().toString() else v.toString()
            }.getOrDefault(e)
        }
        return e
    }

    private class ArithParser(private val s: String) {
        var pos = 0
        fun parseExpr(): Double {
            var v = parseTerm()
            while (pos < s.length && (s[pos] == '+' || s[pos] == '-')) {
                val op = s[pos++]
                val rhs = parseTerm()
                v = if (op == '+') v + rhs else v - rhs
            }
            return v
        }
        fun parseTerm(): Double {
            var v = parseFactor()
            while (pos < s.length && (s[pos] == '*' || s[pos] == '/')) {
                val op = s[pos++]
                val rhs = parseFactor()
                v = if (op == '*') v * rhs else v / rhs
            }
            return v
        }
        fun parseFactor(): Double {
            if (pos < s.length && s[pos] == '(') {
                pos++
                val v = parseExpr()
                if (pos < s.length && s[pos] == ')') pos++
                return v
            }
            if (pos < s.length && s[pos] == '-') {
                pos++
                return -parseFactor()
            }
            val start = pos
            while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
            return s.substring(start, pos).toDoubleOrNull() ?: 0.0
        }
    }

    private fun calculate(expr: String): Double = ArithParser(expr.replace(" ", "")).parseExpr()

    fun interpolate(text: String, ctx: RuleContext, node: RuleNode?, content: String): String {
        if (!text.contains("{{")) return text
        val rootJson: Any? = node?.json ?: if (content.trimStart().startsWith("{") || content.trimStart().startsWith("[")) JsonPath.parseAny(content) else null
        return Regex("\\{\\{([\\s\\S]*?)\\}\\}").replace(text) { m ->
            evalSimpleExpr(m.groupValues[1], ctx, rootJson, node, content)
        }
    }

    /** Legado 备选选择器：`a&&b` 或 `a||b` 表示依次尝试，首个非空结果生效。 */
    private fun splitAlternatives(rule: String): List<String> =
        rule.split(Regex("&&|\\|\\|")).map { it.trim() }.filter { it.isNotEmpty() }

    private fun splitRule(rule: String): Triple<String, String?, String?> {        val idx = rule.indexOf("##")
        if (idx < 0) return Triple(rule, null, null)
        val main = rule.substring(0, idx)
        val rest = rule.substring(idx + 2)
        val idx2 = rest.indexOf("##")
        return if (idx2 < 0) Triple(main, rest, "") else Triple(main, rest.substring(0, idx2), rest.substring(idx2 + 2))
    }

    private fun applyReplacement(value: String, pattern: String?, replacement: String?): String {
        if (pattern == null) return value
        return runCatching {
            if (pattern.isEmpty()) value else Regex(pattern).replace(value, replacement ?: "")
        }.getOrDefault(value)
    }

    private val LEGADO_ATTRS = setOf(
        "text", "owntext", "textnodes", "html", "outerhtml", "all", "href", "src",
        "content", "title", "alt", "value", "onclick", "data-src", "data-original"
    )

    /** 解析单个 Legado 简写片段：返回 (CSS 选择器, 选取下标, 排除下标)。 */
    private fun parseSegment(segRaw: String): Triple<String, List<Int>, List<Int>> {
        var seg = segRaw.trim()
        val excl = ArrayList<Int>()
        val bang = seg.indexOf('!')
        if (bang > 0) {
            excl.addAll(seg.substring(bang + 1).split(':').mapNotNull { it.trim().toIntOrNull() })
            seg = seg.substring(0, bang)
        }
        // 方括号下标 [0]
        val bracket = Regex("""\[(\d+)\]$""").find(seg)
        val bracketPick = bracket?.groupValues?.get(1)?.toIntOrNull()
        if (bracket != null) seg = seg.substring(0, bracket.range.first).trim()
        // 含括号 / 组合器 / id / CSS 属性选择器（带 =），按裸 CSS 处理
        if (seg.contains("(") || seg.contains(">") || seg.contains("#") ||
            (seg.contains("[") && seg.contains("="))
        ) {
            return Triple(seg, listOfNotNull(bracketPick), excl)
        }
        val picks = ArrayList<Int>()
        bracketPick?.let { picks.add(it) }
        var idx = seg.length
        while (idx > 0) {
            val cut = Regex("""[.:]-?\d+$""").find(seg.substring(0, idx)) ?: break
            picks.add(0, cut.value.trimStart('.', ':').toInt())
            idx = cut.range.first
        }
        val base = seg.substring(0, idx).trim().ifEmpty { seg }
        val css = when {
            base.startsWith("id.") -> "#" + base.removePrefix("id.")
            base.startsWith("class.") -> "." + collapseClass(base.removePrefix("class."))
            base.startsWith("tag.") -> base.removePrefix("tag.")
            base.startsWith(".") -> "." + collapseClass(base.removePrefix("."))
            else -> base
        }
        return Triple(css, picks, excl)
    }

    /** 多 class 空格写法 `s2 wid` 合并为 CSS `.s2.wid`。 */
    private fun collapseClass(name: String): String =
        name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(".")

    private fun applyPicks(els: List<Element>, picks: List<Int>, excl: List<Int>): List<Element> {
        if (els.isEmpty()) return els
        var pool = els
        if (excl.isNotEmpty()) pool = pool.filterIndexed { i, _ -> i !in excl }
        if (picks.isEmpty()) return pool
        val out = ArrayList<Element>()
        for (p in picks) {
            val i = if (p < 0) pool.size + p else p
            if (i in pool.indices) out.add(pool[i])
        }
        return out.ifEmpty { pool }
    }

    /** 按 `@` 分段的 Legado 选择器链逐级下钻，返回匹配元素集合。 */
    private fun legadoWalk(root: Element, chain: String): List<Element> {
        val segments = chain.split('@').map { it.trim() }.filter { it.isNotEmpty() }
        if (segments.isEmpty()) return listOf(root)
        var set: List<Element> = listOf(root)
        for (seg in segments) {
            val (css, picks, excl) = parseSegment(seg)
            val next = ArrayList<Element>()
            for (el in set) {
                val found = runCatching { el.select(css) }.getOrNull() ?: emptyList()
                next.addAll(applyPicks(found, picks, excl))
            }
            set = next
            if (set.isEmpty()) break
        }
        return set
    }

    private fun extractAttr(el: Element, attr: String?): String = when (attr?.lowercase()) {
        null, "text" -> el.text()
        "owntext" -> el.ownText()
        "textnodes" -> el.textNodes().joinToString("\n") { it.wholeText }
        "html" -> el.html()
        "outerhtml" -> el.outerHtml()
        "all" -> el.text()
        else -> el.attr(attr).ifBlank { "" }
    }

    private fun cssExtract(html: String, selectorRaw: String, baseUrl: String): String {
        val selector = selectorRaw.trim().ifEmpty { "body" }
        val doc: Document = Jsoup.parse(html, baseUrl)
        var attr: String? = null
        var chain = selector
        val at = selector.lastIndexOf('@')
        if (at > 0) {
            val tail = selector.substring(at + 1).trim()
            val tailOk = tail.isNotEmpty() && tail.matches(Regex("[A-Za-z_:][A-Za-z0-9_\\-:]*"))
            if (tailOk && (tail.lowercase() in LEGADO_ATTRS || tail.matches(Regex("[A-Za-z][A-Za-z0-9\\-]*")))) {
                attr = tail
                chain = selector.substring(0, at).trim()
            }
        }
        // 裸属性规则（如 `href`）：取当前行元素 / 首个锚点的对应属性
        val bareAttr = chain.lowercase()
        val bareIsAttr = chain.matches(Regex("[A-Za-z][A-Za-z0-9\\-]*")) &&
            bareAttr in LEGADO_ATTRS
        if (bareIsAttr) {
            val root = doc.body()
            val el = root.selectFirst("a") ?: root
            return extractAttr(el, chain)
        }
        val els = legadoWalk(doc.body(), chain)
        val el = els.firstOrNull() ?: return ""
        return extractAttr(el, attr)
    }

    private fun xpathExtract(html: String, xpath: String, baseUrl: String): String {
        return runCatching {
            val doc = Jsoup.parse(html, baseUrl)
            val w3c = org.jsoup.helper.W3CDom().fromJsoup(doc)
            val expr = javax.xml.xpath.XPathFactory.newInstance().newXPath().compile(xpath)
            val node = expr.evaluate(w3c, javax.xml.xpath.XPathConstants.NODE) as? org.w3c.dom.Node
            if (node == null) "" else {
                val sb = StringBuilder()
                val kids = node.childNodes
                for (i in 0 until kids.length) sb.append(kids.item(i).textContent ?: "")
                sb.toString().ifBlank { node.textContent.orEmpty() }
            }
        }.getOrDefault("")
    }

    private fun jsonField(node: RuleNode?, content: String, path: String): String {
        val root: Any? = node?.json ?: JsonPath.parseAny(node?.jsonText() ?: content)
        val results = JsonPath.query(root, path)
        val first = results.firstOrNull() ?: return ""
        return JsonPath.stringify(if (first is JSONArray) first.opt(0) else first)
    }

    private fun jsonFieldList(node: RuleNode?, content: String, path: String): List<Any?> {
        val root: Any? = node?.json ?: JsonPath.parseAny(node?.jsonText() ?: content)
        return JsonPath.query(root, path)
    }

    /** 在给定内容上取单个文本字段。 */
    fun evalField(ruleRaw: String?, content: String, ctx: RuleContext, node: RuleNode = RuleNode(text = content)): String {
        val rule = ruleRaw?.trim().orEmpty()
        if (rule.isEmpty()) return ""
        for (alt in splitAlternatives(rule)) {
            val v = evalFieldSingle(alt, content, ctx, node)
            if (v.isNotBlank()) return v
        }
        return ""
    }

    private fun evalFieldSingle(rule: String, content: String, ctx: RuleContext, node: RuleNode): String {
        val (mainRaw, pattern, replacement) = splitRule(rule)
        var main = mainRaw.trim()
        if (main.isEmpty()) return ""
        var out: String
        val contentIsJson = (node.json != null) || content.trimStart().let { it.startsWith("{") || it.startsWith("[") }
        val htmlSource = node.html ?: content

        when {
            main.startsWith("@js:") || main.startsWith("<js>") || main.startsWith("@js>") -> {
                val script = when {
                    main.startsWith("@js:") || main.startsWith("@js>") -> main.substring(4)
                    else -> main.removePrefix("<js>").removeSuffix("</js>")
                }
                val src = interpolate(script, ctx, node, content)
                out = LegadoJs.eval(src, ctx, node.rawText().ifBlank { content })
            }
            main.startsWith("@json:") || main.startsWith("$") -> {
                val interpolated = interpolate(main, ctx, node, content)
                val path = interpolated.removePrefix("@json:").trim()
                if (path.startsWith("$")) {
                    out = jsonField(node, content, path)
                } else {
                    // {{$.id}} 模板
                    out = interpolated
                }
            }
            main.startsWith("@css:") -> {
                val sel = interpolate(main.removePrefix("@css:"), ctx, node, content)
                out = cssExtract(htmlSource, sel, ctx.baseUrl)
            }
            main.startsWith("@xpath:") || main.startsWith("//") -> {
                val xp = interpolate(main.removePrefix("@xpath:"), ctx, node, content)
                out = xpathExtract(htmlSource, xp, ctx.baseUrl)
            }
            main.startsWith("@regex:") -> {
                val pat = interpolate(main.removePrefix("@regex:"), ctx, node, content)
                out = runCatching {
                    val m = Regex(pat).find(content)
                    if (m == null) "" else if (m.groupValues.size > 1) m.groupValues[1] else m.value
                }.getOrDefault("")
            }
            else -> {
                val hadTemplate = main.contains("{{")
                val interpolated = interpolate(main, ctx, node, content)
                if (hadTemplate && (main.startsWith("http", true) || interpolated.startsWith("http", true) ||
                            (!main.startsWith("$") && !main.startsWith("@") && !main.contains("@css") && !main.contains("@xpath")))
                ) {
                    out = interpolated
                } else {
                    main = interpolated
                    when {
                        main.startsWith("@js:") -> out = LegadoJs.eval(main.substring(4), ctx, node.rawText().ifBlank { content })
                        main.startsWith("@css:") -> out = cssExtract(htmlSource, main.removePrefix("@css:"), ctx.baseUrl)
                        main.startsWith("@json:") -> out = jsonField(node, content, main.removePrefix("@json:").trim())
                        main.startsWith("$") -> out = if (node.json != null) jsonField(node, content, main) else jsonField(null, content, main)
                        contentIsJson && node.json != null && main.matches(Regex("[A-Za-z_][A-Za-z0-9_\\-]*")) ->
                            out = node.json?.optString(main, "").orEmpty().let { if (it == "null") "" else it }
                        contentIsJson && node.json == null && main.matches(Regex("[A-Za-z_][A-Za-z0-9_\\-]*")) ->
                            out = runCatching { (JsonPath.parseAny(content) as? JSONObject)?.optString(main, "").orEmpty() }.getOrDefault("")
                        contentIsJson && main.startsWith("$.") -> out = jsonField(null, content, main)
                        else -> out = cssExtract(htmlSource, main, ctx.baseUrl)
                    }
                }
            }
        }
        out = applyReplacement(out, pattern, replacement)
        return out.trim()
    }

    /** 取列表规则，如 bookList / chapterList。 */
    fun evalList(ruleRaw: String?, content: String, ctx: RuleContext): List<RuleNode> {
        val rule = ruleRaw?.trim().orEmpty()
        val trimmed = content.trim()
        val contentIsJson = trimmed.startsWith("{") || trimmed.startsWith("[")
        if (rule.isEmpty()) {
            if (!contentIsJson) return emptyList()
            val parsed = JsonPath.parseAny(trimmed) ?: return emptyList()
            return when (parsed) {
                is JSONArray -> (0 until parsed.length()).mapNotNull { i -> nodeFromJson(parsed.opt(i)) }
                else -> emptyList()
            }
        }
        for (alt in splitAlternatives(rule)) {
            val res = evalListSingle(alt, content, ctx)
            if (res.isNotEmpty()) return res
        }
        return emptyList()
    }

    private fun evalListSingle(rule: String, content: String, ctx: RuleContext): List<RuleNode> {
        val (mainRaw, pattern, replacement) = splitRule(rule)
        val main = mainRaw.trim()
        return when {
            main.startsWith("@js:") || main.startsWith("@js>") || main.startsWith("<js>") -> {
                val script = when {
                    main.startsWith("@js:") || main.startsWith("@js>") -> main.substring(4)
                    else -> main.removePrefix("<js>").removeSuffix("</js>")
                }
                val result = LegadoJs.eval(interpolate(script, ctx, null, content), ctx, content)
                parseJsListResult(result)
            }
            main.startsWith("$") || main.startsWith("@json:") -> {
                val path = main.removePrefix("@json:").trim()
                val root = JsonPath.parseAny(content)
                val matches = JsonPath.query(root, path)
                val out = ArrayList<RuleNode>()
                matches.forEach { m -> flattenInto(m, out) }
                out
            }
            main.startsWith("@regex:") -> {
                val pat = main.removePrefix("@regex:").trim()
                runCatching { Regex(pat).findAll(content).map { RuleNode(text = it.value) }.toList() }.getOrDefault(emptyList())
            }
            main.startsWith("@xpath:") || main.startsWith("//") -> {
                val xp = main.removePrefix("@xpath:").trim()
                val doc = Jsoup.parse(content, ctx.baseUrl)
                val w3c = org.jsoup.helper.W3CDom().fromJsoup(doc)
                runCatching {
                    val expr = javax.xml.xpath.XPathFactory.newInstance().newXPath().compile(xp)
                    val nodes = expr.evaluate(w3c, javax.xml.xpath.XPathConstants.NODESET) as? org.w3c.dom.NodeList
                    val out = ArrayList<RuleNode>()
                    if (nodes != null) for (i in 0 until nodes.length) {
                        val n = nodes.item(i)
                        val txt = n.textContent.orEmpty().trim()
                        out.add(RuleNode(html = "<div>${escapeHtml(txt)}</div>", text = txt))
                    }
                    out
                }.getOrDefault(emptyList())
            }
            else -> {
                var sel = main.removePrefix("@css:").trim()
                var attr: String? = null
                val at = sel.lastIndexOf('@')
                if (at > 0) {
                    val tail = sel.substring(at + 1).trim()
                    if (tail.matches(Regex("[A-Za-z_:][A-Za-z0-9_\\-:]*"))) {
                        attr = tail
                        sel = sel.substring(0, at).trim()
                    }
                }
                val doc = Jsoup.parse(content, ctx.baseUrl)
                val els = runCatching { legadoWalk(doc.body(), sel) }.getOrNull() ?: emptyList()
                els.map { el ->
                    val valText = if (attr != null) extractAttr(el, attr) else el.text()
                    RuleNode(html = if (attr == null) el.outerHtml() else "<div>${escapeHtml(valText)}</div>", text = valText)
                }.let { nodes ->
                    if (pattern != null) nodes.map { n ->
                        RuleNode(html = n.html?.let { applyReplacement(it, pattern, replacement) }, text = applyReplacement(n.text, pattern, replacement))
                    } else nodes
                }
            }
        }
    }

    private fun escapeHtml(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun nodeFromJson(v: Any?): RuleNode? = when (v) {
        null, JSONObject.NULL -> null
        is JSONObject -> RuleNode(json = v, text = v.toString())
        is JSONArray -> null
        is String -> RuleNode(text = v, html = if (v.trimStart().startsWith("<")) v else null)
        else -> RuleNode(text = JsonPath.stringify(v))
    }

    private fun flattenInto(v: Any?, out: MutableList<RuleNode>) {
        when (v) {
            null, JSONObject.NULL -> {}
            is JSONArray -> for (i in 0 until v.length()) {
                val e = v.opt(i)
                if (e is JSONArray) flattenInto(e, out) else nodeFromJson(e)?.let { out.add(it) }
            }
            else -> nodeFromJson(v)?.let { out.add(it) }
        }
    }

    private fun parseJsListResult(result: String): List<RuleNode> {
        val t = result.trim()
        if (t.isEmpty()) return emptyList()
        val out = ArrayList<RuleNode>()
        if (t.startsWith("[") || t.startsWith("{")) {
            val parsed = JsonPath.parseAny(t)
            flattenInto(parsed, out)
            if (out.isNotEmpty()) return out
        }
        if (t.contains("\n")) {
            t.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { out.add(RuleNode(text = it)) }
        } else {
            out.add(RuleNode(text = t, html = if (t.startsWith("<")) t else null))
        }
        return out
    }
}

// ---------------- 书源业务：搜索 / 目录 / 正文 ----------------

internal data class LegadoChapter(val name: String, val url: String)

/** 书源「发现/分类」的一条分类：名称 + 列表页地址（可含 {{page}}）。 */
internal data class LegadoCategory(val title: String, val url: String)

internal object LegadoExplore {

    private fun cleanTitle(raw: String): String =
        raw.trim().split("##").map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" · ")

    /** 解析 exploreUrl：支持 JSON 数组字符串，或逐行「分类名::地址」文本。 */
    fun parseCategories(exploreRaw: String): List<LegadoCategory> {
        val t = exploreRaw.trim().removePrefix("\uFEFF")
        if (t.isEmpty() || t == "null") return emptyList()
        val out = ArrayList<LegadoCategory>()
        if (t.startsWith("[")) {
            val arr = runCatching { JSONArray(t) }.getOrNull() ?: return emptyList()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val title = cleanTitle(o.optString("title"))
                val url = o.optString("url").trim()
                if (title.isNotBlank() && url.isNotBlank()) out.add(LegadoCategory(title, url))
            }
            return out
        }
        t.lines().forEach { line ->
            val l = line.trim()
            if (l.isEmpty() || l.startsWith("#") || l.startsWith("[")) return@forEach
            val idx = l.indexOf("::")
            if (idx > 0) {
                val title = cleanTitle(l.substring(0, idx))
                val url = l.substring(idx + 2).trim()
                if (title.isNotBlank() && url.isNotBlank()) out.add(LegadoCategory(title, url))
            }
        }
        return out
    }
}

internal object LegadoService {

    private fun parseBookSource(source: SourceItem): LegadoBookSource {
        if (source.bookSourceJson.isBlank()) throw IOException("书源规则缺失")
        return LegadoBookSource.parse(source.bookSourceJson) ?: throw IOException("书源 JSON 无法解析")
    }

    private fun ctxFor(src: LegadoBookSource, baseUrl: String, query: String, page: Int, timeoutMs: Int): RuleContext =
        RuleContext(
            baseUrl = baseUrl,
            key = query,
            page = page,
            headers = legadoHeaders(src),
            timeoutMs = timeoutMs,
            source = src
        )

    /** 按 Legado 描述符（method/body/charset/headers）请求一个地址，返回最终绝对地址与响应正文。 */
    private fun fetchDescriptor(
        src: LegadoBookSource,
        baseUrl: String,
        rawIn: String,
        ctx: RuleContext,
        timeoutMs: Int
    ): Pair<String, String> {
        var raw = rawIn.trim()
        if (raw.startsWith("<js>")) raw = raw.removePrefix("<js>").removeSuffix("</js>").trim()
        val (path0, opts) = parseLegadoDescriptor(raw)
        val charset = runCatching { opts.charset?.let { Charset.forName(it.trim()) } }.getOrNull() ?: Charsets.UTF_8
        val filledPath = LegadoRules.interpolate(path0, ctx, null, "")
            .replace("{{key}}", legadoEncode(ctx.key, charset))
            .replace("{{page}}", ctx.page.toString())
        val url = resolveUrl(baseUrl, filledPath)
        val headers = ctx.headers + opts.headers
        val body = opts.body?.let {
            LegadoRules.interpolate(it, ctx, null, "")
                .replace("{{key}}", legadoEncode(ctx.key, charset))
                .replace("{{page}}", ctx.page.toString())
        }
        val resp = LegadoHttp.request(
            url = url,
            headers = headers,
            connectMs = timeoutMs,
            readMs = timeoutMs,
            method = opts.method,
            body = body,
            charsetName = opts.charset
        )
        return url to resp
    }

    /** 解析列表页（搜索/发现/分类通用）：按 bookList 等字段规则取出资源条目。 */
    private fun parseListPage(
        source: SourceItem,
        rule: JSONObject,
        body: String,
        pageUrl: String,
        ctx: RuleContext,
        missingListMessage: String
    ): List<ResourceItem> {
        val listRule = rule.optString("bookList").ifBlank {
            // 没有规则时，尝试常见列表字段
            when {
                body.trimStart().startsWith("{") -> "$.list[*]"
                else -> throw IOException(missingListMessage)
            }
        }
        val evalCtx = ctx.copy(baseUrl = pageUrl)
        val nodes = LegadoRules.evalList(listRule, body, evalCtx)
        val out = ArrayList<ResourceItem>()
        for (node in nodes) {
            val name = LegadoRules.evalField(rule.optString("name"), body, evalCtx, node).trim()
            if (name.isBlank()) continue
            val author = LegadoRules.evalField(rule.optString("author"), body, evalCtx, node).trim()
            val cover = resolveUrl(pageUrl, LegadoRules.evalField(rule.optString("coverUrl"), body, evalCtx, node).trim())
            val intro = LegadoRules.stripHtml(LegadoRules.evalField(rule.optString("intro"), body, evalCtx, node))
            val kind = LegadoRules.evalField(rule.optString("kind"), body, evalCtx, node)
            val lastChapter = LegadoRules.evalField(rule.optString("lastChapter"), body, evalCtx, node).trim()
            val bookUrlRaw = LegadoRules.evalField(rule.optString("bookUrl"), body, evalCtx, node).trim()
            val tocUrlRaw = LegadoRules.evalField(rule.optString("tocUrl"), body, evalCtx, node).trim()
            val bookUrl = resolveUrl(pageUrl, bookUrlRaw.ifBlank { tocUrlRaw })
            val tags = kind.split(',', '，', '/', '|').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            val links = ArrayList<ResourceLink>()
            if (bookUrl.isNotBlank()) {
                links.add(ResourceLink(LinkType.PAGE, bookUrl, "查看详情 / 选集"))
            }
            val desc = buildString {
                if (intro.isNotBlank()) append(intro)
                if (lastChapter.isNotBlank()) {
                    if (isNotEmpty()) append("\n")
                    append("最新：").append(lastChapter)
                }
            }
            val item = buildResource(
                source = source,
                title = name,
                author = author,
                description = desc,
                cover = cover,
                tags = tags,
                links = links,
                sizeText = "",
                publishedAt = "",
                pageUrl = bookUrl,
                tocUrl = resolveUrl(pageUrl, tocUrlRaw)
            )
            if (item != null) out.add(item)
        }
        return out
    }

    suspend fun search(source: SourceItem, query: String, timeoutMs: Int): List<ResourceItem> =
        withContext(Dispatchers.IO) {
            val src = parseBookSource(source)
            var raw = src.searchUrl
            if (raw.isBlank()) {
                throw IOException("该书源未配置 searchUrl，无法搜索")
            }
            val ctx = ctxFor(src, src.sourceUrl.ifBlank { raw }, query, 1, timeoutMs)

            // <js> 包裹先解包；@js: 脚本在 Rhino 里预处理出最终地址（可能仍带描述符后缀）
            var work = raw
            if (work.startsWith("<js>")) work = work.removePrefix("<js>").removeSuffix("</js>").trim()
            if (work.startsWith("@js:")) {
                work = runCatching {
                    LegadoJs.eval(work.substring(4), ctx, "")
                }.getOrDefault(work)
            }
            raw = work

            val (path0, opts) = parseLegadoDescriptor(raw)
            val charset = runCatching { opts.charset?.let { Charset.forName(it.trim()) } }.getOrNull() ?: Charsets.UTF_8
            val filledPath = LegadoRules.interpolate(path0, ctx, null, "")
                .replace("{{key}}", legadoEncode(ctx.key, charset))
                .replace("{{page}}", ctx.page.toString())
            val url = resolveUrl(src.sourceUrl, filledPath)
            val headers = ctx.headers + opts.headers
            val body = opts.body?.let {
                LegadoRules.interpolate(it, ctx, null, "")
                    .replace("{{key}}", legadoEncode(ctx.key, charset))
                    .replace("{{page}}", ctx.page.toString())
            }
            val resp = LegadoHttp.request(
                url = url,
                headers = headers,
                connectMs = timeoutMs,
                readMs = timeoutMs,
                method = opts.method,
                body = body,
                charsetName = opts.charset
            )
            parseListPage(source, src.ruleSearch, resp, url, ctx, "书源缺少 ruleSearch.bookList")
        }

    /** 读取书源的分类列表：解析 exploreUrl（若 exploreUrl 是指向列表的链接则先抓取）。 */
    suspend fun loadCategories(source: SourceItem, timeoutMs: Int): List<LegadoCategory> =
        withContext(Dispatchers.IO) {
            val src = parseBookSource(source)
            var raw = src.exploreRaw
            if (raw.isBlank()) return@withContext emptyList()
            val trimmed = raw.trim()
            val looksLikeList = trimmed.startsWith("[") || trimmed.contains("::") || trimmed.contains("\n")
            if (!looksLikeList && (trimmed.startsWith("http://") || trimmed.startsWith("https://"))) {
                val ctx = ctxFor(src, src.sourceUrl, "", 1, timeoutMs)
                raw = runCatching { fetchDescriptor(src, src.sourceUrl, trimmed, ctx, timeoutMs).second }.getOrDefault("")
            }
            LegadoExplore.parseCategories(raw)
        }

    /** 进入某个分类，抓取该分类第 1 页的资源列表。 */
    suspend fun explore(source: SourceItem, category: LegadoCategory, timeoutMs: Int): List<ResourceItem> =
        withContext(Dispatchers.IO) {
            val src = parseBookSource(source)
            val base = src.sourceUrl.ifBlank { category.url }
            val ctx = ctxFor(src, base, "", 1, timeoutMs)
            val (pageUrl, body) = fetchDescriptor(src, base, category.url.trim(), ctx, timeoutMs)
            val rule = if (src.ruleExplore.length() > 0) src.ruleExplore else src.ruleSearch
            parseListPage(source, rule, body, pageUrl, ctx, "书源缺少分类列表规则（ruleExplore.bookList）")
        }

    suspend fun loadToc(source: SourceItem, bookUrl: String, timeoutMs: Int): List<LegadoChapter> =
        withContext(Dispatchers.IO) {
            val src = parseBookSource(source)
            val tocUrl = bookUrl
            if (tocUrl.isBlank()) throw IOException("缺少目录地址")
            val ctx = ctxFor(src, tocUrl, "", 1, timeoutMs)
            val (tocFinal, body) = fetchDescriptor(src, tocUrl, tocUrl, ctx, timeoutMs)
            val ruleToc = src.ruleToc
            val listRule = ruleToc.optString("chapterList").ifBlank {
                if (body.trimStart().startsWith("{")) "$.list[*]" else throw IOException("书源缺少 ruleToc.chapterList")
            }
            val nodes = LegadoRules.evalList(listRule, body, ctx)
            val nameRule = ruleToc.optString("chapterName").ifBlank { "name" }
            val urlRule = ruleToc.optString("chapterUrl").ifBlank { "url" }
            val chapters = ArrayList<LegadoChapter>()
            for (node in nodes) {
                val n = LegadoRules.evalField(nameRule, body, ctx, node).trim()
                val uRaw = LegadoRules.evalField(urlRule, body, ctx, node).trim()
                val u = resolveUrl(tocFinal, uRaw)
                if (n.isBlank() && u.isBlank()) continue
                chapters.add(LegadoChapter(n.ifBlank { "第${chapters.size + 1}章" }, u))
            }
            chapters
        }

    /** 取章节正文；视频/音频书源通常返回可播放地址。 */
    suspend fun loadContent(source: SourceItem, chapterUrl: String, timeoutMs: Int): String =
        withContext(Dispatchers.IO) {
            val src = parseBookSource(source)
            val contentRule = src.ruleContent.optString("content").trim()
            if (contentRule.isBlank()) {
                // 没有正文规则时直接把章节地址当作正文/播放地址
                return@withContext chapterUrl
            }
            // @js:baseUrl 之类直接返回章节地址，不用再请求
            if (contentRule.startsWith("@js:") && contentRule.substring(4).trim() == "baseUrl") {
                return@withContext chapterUrl
            }
            val ctx = ctxFor(src, chapterUrl, "", 1, timeoutMs)
            val body = fetchContentOrEmpty(src, chapterUrl, ctx, timeoutMs)
            val raw = LegadoRules.evalField(contentRule, body, ctx)
            if (raw.isBlank()) return@withContext ""
            if (raw.startsWith("http://") || raw.startsWith("https://")) {
                return@withContext raw.trim()
            }
            // 正文 HTML → 纯文本
            return@withContext LegadoRules.stripHtml(raw)
        }

    private fun fetchContentOrEmpty(
        src: LegadoBookSource,
        chapterUrl: String,
        ctx: RuleContext,
        timeoutMs: Int
    ): String =
        runCatching { fetchDescriptor(src, chapterUrl, chapterUrl, ctx, timeoutMs).second }.getOrElse {
            // 有些视频源没有可读页面，正文规则会直接基于 baseUrl 返回
            ""
        }
}

// ---------------- 导入 ----------------

internal data class LegadoImportResult(
    val items: List<SourceItem>,
    val total: Int,
    val skipped: Int,
    val collection: String = ""
)

internal object LegadoImport {

    private fun extractArray(text: String): JSONArray {
        val t = text.trim().removePrefix("\uFEFF")
        if (t.startsWith("[")) return JSONArray(t)
        val obj = JSONObject(t)
        val keys = listOf("bookSources", "sources", "data", "items", "list")
        keys.firstNotNullOfOrNull { k -> obj.optJSONArray(k) }?.let { return it }
        if (obj.has("bookSourceName") || obj.has("bookSourceUrl")) {
            return JSONArray().put(obj)
        }
        throw IOException("不是有效的书源 JSON（既不是数组，也找不到 bookSources/sources/data 列表）")
    }

    // 合集下载是一次性整包拉取，使用独立于搜索超时的更长时限，避免慢站大包被搜索超时误杀。
    private const val FETCH_CONNECT_MS = 15_000
    private const val FETCH_READ_MS = 60_000

    private fun fetchIfUrl(input: String): String {
        val t = input.trim()
        if (!t.startsWith("http://") && !t.startsWith("https://")) return t
        val headers = mapOf(
            "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36",
            "Accept" to "application/json, text/plain, */*",
            "Accept-Encoding" to "identity"
        )
        return try {
            LegadoHttp.request(t, headers, FETCH_CONNECT_MS, FETCH_READ_MS, "GET")
        } catch (t: Throwable) {
            throw IOException(describeNetworkError(t), t)
        }
    }

    /** 从返回体、书源本身或链接里推断源合集名称：单条书源用其自身名称，多条或仓库用集合名/域名。 */
    private fun extractCollectionName(body: String, input: String, arr: JSONArray): String {
        val t = body.trim().removePrefix("\uFEFF")
        if (t.startsWith("{")) {
            runCatching {
                val o = JSONObject(t)
                listOf("name", "title", "collectionName", "bookSourceCollectionName")
                    .firstNotNullOfOrNull { k -> o.optString(k).trim().takeIf { it.isNotBlank() } }
                    ?.let { return it }
                val single = o.optString("bookSourceName").trim()
                if (single.isNotBlank()) return single
            }
        }
        val trimmed = input.trim()
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            val host = runCatching { java.net.URL(trimmed).host }.getOrNull().orEmpty().removePrefix("www.")
            if (host.isNotBlank()) return host
        }
        if (arr.length() == 1) {
            val single = arr.optJSONObject(0)?.optString("bookSourceName").orEmpty().trim()
            if (single.isNotBlank()) return single
        }
        return "导入的书源"
    }

    suspend fun importText(
        input: String,
        existing: List<SourceItem>,
        preferredCollection: String = ""
    ): LegadoImportResult =
        withContext(Dispatchers.IO) {
            val body = fetchIfUrl(input)
            val arr = extractArray(body)
            val collection = preferredCollection.trim().ifBlank { extractCollectionName(body, input, arr) }
            val existingKeys = existing.map { "${it.name}|${it.address}" }.toMutableSet()
            val added = ArrayList<SourceItem>()
            var skipped = 0
            var baseId = System.currentTimeMillis()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("bookSourceName").trim()
                val url = o.optString("bookSourceUrl").trim()
                if (name.isBlank() || url.isBlank()) { skipped++; continue }
                val key = "$name|$url"
                if (!existingKeys.add(key)) { skipped++; continue }
                val bookType = o.optInt("bookSourceType", 0)
                added.add(
                    SourceItem(
                        id = baseId + i + 1,
                        name = name,
                        type = legadoTypeLabel(bookType),
                        address = url,
                        enabled = o.optBoolean("enabled", true),
                        group = o.optString("bookSourceGroup").trim(),
                        collection = collection,
                        bookType = bookType,
                        bookSourceJson = o.toString()
                    )
                )
            }
            LegadoImportResult(added, arr.length(), skipped, collection)
        }
}