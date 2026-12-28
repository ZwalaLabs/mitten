package com.askmitten.app

import org.json.JSONArray
import org.json.JSONObject
import java.util.TreeMap

// OpenAI-style Chat Completions for the in-app loop: the request body, the message shapes, and a reply read from SSE lines.
object Chat {
    // The -1017 suffix matters: without it OpenRouter serves the older 0910 snapshot.
    const val MODEL = "deepseek/deepseek-v4.1-flash-1017"
    // Reads a client's chat or call. On six invented chats, five times each, it found 123 of 125 open items, and MODEL with a prompt of its own 98 for a tenth of the price.
    const val NOTES_MODEL = "google/gemini-3.8-flash"
    const val MAX_TOKENS = 1024
    private const val THINKING_TOKENS = 1024
    // Excludes fp4 hosts, which default routing picked for about 1 run in 3; "unknown" keeps hosts that don't say. Routing stays OpenRouter's default.
    val QUANTIZATIONS = listOf("fp8", "bf16", "fp16", "fp32", "int8", "unknown")

    val TOOLS: JSONArray = JSONArray().put(
        JSONObject().put("type", "function").put(
            "function",
            JSONObject()
                .put("name", "phone")
                .put("description", "Run one `phone` command on the user's Android phone and return what it prints. Write it as on a command line, quoting arguments the way a shell would, for example: phone do 'open Settings' 'tap \"Wi-Fi\"'. `phone help` lists every command. When you couldn't do the task, end with phone fail \"what went wrong and what the user can do\" instead of a plain reply.")
                .put(
                    "parameters",
                    JSONObject().put("type", "object")
                        .put("properties", JSONObject().put("command", JSONObject().put("type", "string").put("description", "One phone command, such as: phone tap \"Save\"")))
                        .put("required", JSONArray().put("command")),
                ),
        ),
    )

    // Nothing else goes in: under require_parameters an extra parameter can narrow the hosts (parallel_tool_calls left 4 of 55).
    fun body(messages: JSONArray, session: String, model: String = MODEL): JSONObject = JSONObject()
        .put("model", model)
        .put("messages", messages)
        .put("tools", TOOLS)
        .put("stream", true)
        .put("max_tokens", MAX_TOKENS)
        // Off held T1–T3 at 9 of 9 through pi and 8 of 9 in-app, and saved about 1.3 s a long turn against "high".
        .put("reasoning", JSONObject().put("effort", "none"))
        // No sort or order: they bypass default routing, which drops session stickiness and its cache, and latency sort measured no faster.
        .put("provider", JSONObject().put("require_parameters", true).put("quantizations", JSONArray(QUANTIZATIONS)))
        // One per task keeps its turns on one host, whose prompt cache then answers (99.6% hit, first token ~0.55 s against ~1 s cold).
        .put("session_id", session)

    // A rule's condition check: a system and a user message, no tools, room for one word.
    fun verdict(prompt: List<String>, model: String = MODEL, maxTokens: Int = 5): JSONObject = JSONObject()
        .put("model", model)
        .put("messages", JSONArray().put(system(prompt[0])).put(user(prompt[1])))
        .put("stream", true)
        // Google's hosts refuse a request with thinking off, and what is thought counts towards the limit.
        .put("max_tokens", if (model == NOTES_MODEL) maxTokens + THINKING_TOKENS else maxTokens)
        .put("reasoning", JSONObject().put("effort", if (model == NOTES_MODEL) "low" else "none"))
        .put("provider", JSONObject().put("require_parameters", true).put("quantizations", JSONArray(QUANTIZATIONS)))

    fun system(text: String): JSONObject = JSONObject().put("role", "system").put("content", text)

    fun user(text: String): JSONObject = JSONObject().put("role", "user").put("content", text)

    fun tool(id: String, text: String): JSONObject = JSONObject().put("role", "tool").put("tool_call_id", id).put("content", text)

    // Arguments go back exactly as they came, so the next request's prefix matches the cached one; invalid JSON goes back as {} because providers reject it.
    fun assistant(r: Reply): JSONObject {
        val m = JSONObject().put("role", "assistant").put("content", if (r.text.isEmpty() && r.calls.isNotEmpty()) JSONObject.NULL else r.text)
        if (r.calls.isNotEmpty()) {
            m.put("tool_calls", JSONArray(r.calls.map {
                val args = if (args(it.arguments) != null) it.arguments else "{}"
                JSONObject().put("id", it.id).put("type", "function").put("function", JSONObject().put("name", it.name).put("arguments", args))
            }))
        }
        return m
    }

    // The arguments as an object only when they are one strict JSON object and nothing else. Android's org.json reads
    // `{…}{…}`, `{…} junk`, single quotes and bare keys without complaint, and a strict host would reject them when echoed back.
    fun args(raw: String): JSONObject? = if (strictObject(raw)) runCatching { JSONObject(raw) }.getOrNull() else null

    fun strictObject(s: String): Boolean {
        var i = 0
        fun ws() { while (i < s.length && s[i] in " \t\n\r") i++ }
        fun lit(w: String) = s.startsWith(w, i).also { if (it) i += w.length }
        fun str(): Boolean {
            if (i >= s.length || s[i] != '"') return false
            i++
            while (i < s.length) {
                val c = s[i++]
                when {
                    c == '"' -> return true
                    c < ' ' -> return false
                    c == '\\' -> {
                        if (i >= s.length) return false
                        val e = s[i++]
                        if (e == 'u') {
                            if (i + 4 > s.length || !s.substring(i, i + 4).all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return false
                            i += 4
                        } else if (e !in "\"\\/bfnrt") return false
                    }
                }
            }
            return false
        }
        fun num() = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?").matchAt(s, i)?.also { i = it.range.last + 1 } != null
        // Items of an object or array up to its closing bracket; the opening one is already read.
        fun items(close: Char, item: () -> Boolean): Boolean {
            ws()
            if (i < s.length && s[i] == close) return true.also { i++ }
            while (true) {
                ws()
                if (!item()) return false
                ws()
                if (i >= s.length) return false
                val c = s[i++]
                if (c == close) return true
                if (c != ',') return false
            }
        }
        fun value(depth: Int): Boolean {
            ws()
            if (i >= s.length || depth > 32) return false
            return when (s[i]) {
                '{' -> { i++; items('}') { str() && run { ws(); i < s.length && s[i++] == ':' } && value(depth + 1) } }
                '[' -> { i++; items(']') { value(depth + 1) } }
                '"' -> str()
                't' -> lit("true")
                'f' -> lit("false")
                'n' -> lit("null")
                else -> num()
            }
        }
        ws()
        if (i >= s.length || s[i] != '{' || !value(0)) return false
        ws()
        return i == s.length
    }

    class ToolCall(val id: String, val name: String, val arguments: String)

    class Usage(val prompt: Int, val completion: Int, val cached: Int, val cost: Double?)

    class Reply(val text: String, val calls: List<ToolCall>, val finish: String?, val usage: Usage?, val provider: String?, val error: String?, val model: String? = null)

    // Why a stream can't be used, with the HTTP-like code an error chunk carried, if any.
    class Failure(val code: Int?, val message: String)

    private fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k)

    // Reads one streamed reply line by line. Tool calls may come as deltas keyed by index, or whole in one chunk.
    class Stream {
        private val text = StringBuilder()
        private val calls = TreeMap<Int, Array<String>>()
        private var finish: String? = null
        private var usage: Usage? = null
        private var provider: String? = null
        private var model: String? = null
        private var error: String? = null
        private var errorCode: Int? = null
        private var last = -1
        private var done = false
        var data = 0
            private set

        // False once the stream says [DONE].
        fun line(raw: String): Boolean {
            val l = raw.trimEnd('\r')
            if (!l.startsWith("data:")) return true
            val payload = l.substring(5).trim()
            if (payload == "[DONE]") {
                done = true
                return false
            }
            if (payload.isEmpty()) return true
            val o = runCatching { JSONObject(payload) }.getOrNull() ?: return true
            data++
            when (val e = o.opt("error")) {
                is JSONObject -> {
                    error = e.str("message") ?: e.toString()
                    errorCode = e.opt("code")?.toString()?.toIntOrNull()
                }
                is String -> error = e
            }
            // OpenRouter sends no provider header; the routed host is only in each chunk.
            o.str("provider")?.takeIf { it.isNotEmpty() }?.let { provider = it }
            // The model that answered, which a proxy may have swapped for the one requested.
            o.str("model")?.takeIf { it.isNotEmpty() }?.let { model = it }
            o.optJSONObject("usage")?.let { u ->
                usage = Usage(
                    u.optInt("prompt_tokens"), u.optInt("completion_tokens"),
                    u.optJSONObject("prompt_tokens_details")?.optInt("cached_tokens") ?: 0,
                    if (u.has("cost") && !u.isNull("cost")) u.optDouble("cost") else null,
                )
            }
            val choice = o.optJSONArray("choices")?.optJSONObject(0) ?: return true
            choice.str("finish_reason")?.let { finish = it }
            val part = choice.optJSONObject("delta") ?: choice.optJSONObject("message") ?: return true
            part.str("content")?.let { text.append(it) }
            val tc = part.optJSONArray("tool_calls") ?: return true
            for (i in 0 until tc.length()) add(tc.optJSONObject(i) ?: continue)
            return true
        }

        private fun add(c: JSONObject) {
            val id = c.str("id")?.takeIf { it.isNotEmpty() }
            val at = when {
                c.has("index") && !c.isNull("index") -> c.optInt("index")
                id != null -> calls.entries.firstOrNull { it.value[0] == id }?.key ?: if (calls.isEmpty()) 0 else calls.lastKey() + 1
                else -> if (last >= 0) last else 0
            }
            last = at
            val slot = calls.getOrPut(at) { arrayOf("", "", "") }
            if (id != null && slot[0].isEmpty()) slot[0] = id
            val f = c.optJSONObject("function") ?: return
            f.str("name")?.takeIf { it.isNotEmpty() }?.let { if (slot[1].isEmpty() || (it.startsWith(slot[1]) && it.length > slot[1].length)) slot[1] = it }
            f.str("arguments")?.let { slot[2] += it }
        }

        // Why the stream can't be taken as a whole reply, or null: an error chunk, finish "error", or an end with neither [DONE] nor a finish reason.
        fun failure(): Failure? = when {
            error != null -> Failure(errorCode, "model error: $error")
            finish == "error" -> Failure(null, "model error: the stream finished with an error")
            !done && finish == null -> Failure(null, "the stream ended before the reply was complete")
            else -> null
        }

        fun reply(): Reply = Reply(
            text.toString(),
            calls.entries.map { (i, s) -> ToolCall(s[0].ifEmpty { "call_$i" }, s[1], s[2]) },
            finish, usage, provider, error, model,
        )
    }
}
