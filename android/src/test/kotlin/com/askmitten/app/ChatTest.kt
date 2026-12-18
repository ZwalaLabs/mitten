package com.askmitten.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTest {
    private fun read(vararg lines: String): Chat.Reply {
        val s = Chat.Stream()
        for (l in lines) if (!s.line(l)) break
        return s.reply()
    }

    private fun chunk(delta: String, finish: String? = null, extra: String = "") =
        "data: {\"id\":\"g1\",\"provider\":\"Fireworks\",\"choices\":[{\"index\":0,\"delta\":$delta,\"finish_reason\":${finish?.let { "\"$it\"" } ?: "null"}}]$extra}"

    @Test
    fun toolCallArgumentsArriveAsDeltas() {
        val r = read(
            ": OPENROUTER PROCESSING",
            "",
            chunk("{\"role\":\"assistant\",\"content\":null,\"tool_calls\":[{\"index\":0,\"id\":\"call_a\",\"type\":\"function\",\"function\":{\"name\":\"phone\",\"arguments\":\"\"}}]}"),
            chunk("{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"{\\\"comm\"}}]}"),
            chunk("{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"and\\\":\\\"phone tap 3\\\"}\"}}]}"),
            chunk("{\"tool_calls\":[{\"index\":1,\"id\":\"call_b\",\"function\":{\"name\":\"phone\",\"arguments\":\"{\\\"command\\\":\\\"phone screen\\\"}\"}}]}"),
            chunk("{}", "tool_calls"),
            "data: {\"id\":\"g1\",\"provider\":\"Fireworks\",\"choices\":[],\"usage\":{\"prompt_tokens\":17868,\"completion_tokens\":21,\"prompt_tokens_details\":{\"cached_tokens\":17792},\"cost\":0.00042}}",
            "data: [DONE]",
            chunk("{\"content\":\"after done\"}"),
        )
        assertEquals("", r.text)
        assertEquals(listOf("call_a", "call_b"), r.calls.map { it.id })
        assertEquals("{\"command\":\"phone tap 3\"}", r.calls[0].arguments)
        assertEquals("{\"command\":\"phone screen\"}", r.calls[1].arguments)
        assertEquals("tool_calls", r.finish)
        assertEquals("Fireworks", r.provider)
        assertEquals(17792, r.usage!!.cached)
        assertEquals(17868, r.usage!!.prompt)
        assertEquals(0.00042, r.usage!!.cost!!, 1e-9)
    }

    @Test
    fun wholeToolCallsWithoutAnIndexStaySeparate() {
        val r = read(
            chunk("{\"tool_calls\":[{\"id\":\"c1\",\"type\":\"function\",\"function\":{\"name\":\"phone\",\"arguments\":\"{\\\"command\\\":\\\"phone back\\\"}\"}}]}"),
            chunk("{\"tool_calls\":[{\"id\":\"c2\",\"type\":\"function\",\"function\":{\"name\":\"phone\",\"arguments\":\"{\\\"command\\\":\\\"phone home\\\"}\"}}]}", "tool_calls"),
            "data: [DONE]",
        )
        assertEquals(2, r.calls.size)
        assertEquals("{\"command\":\"phone back\"}", r.calls[0].arguments)
        assertEquals("c2", r.calls[1].id)
    }

    @Test
    fun aPlainReplyIsTheAnswer() {
        val r = read(chunk("{\"role\":\"assistant\",\"content\":\"Hi\"}"), chunk("{\"content\":\" there.\"}"), chunk("{}", "stop"), "data: [DONE]")
        assertEquals("Hi there.", r.text)
        assertTrue(r.calls.isEmpty())
        assertEquals("stop", r.finish)
        assertNull(r.error)
    }

    @Test
    fun aStreamErrorIsKept() {
        val r = read("data: {\"error\":{\"code\":502,\"message\":\"Provider returned error\"},\"choices\":[{\"index\":0,\"delta\":{\"content\":\"\"},\"finish_reason\":\"error\"}]}")
        assertEquals("Provider returned error", r.error)
        assertEquals("error", r.finish)
    }

    @Test
    fun anErrorAfterSomeTextIsAFailedStream() {
        val s = Chat.Stream()
        s.line(chunk("{\"content\":\"Your alarms are\"}"))
        s.line("data: {\"error\":{\"code\":502,\"message\":\"Provider disconnected\"},\"choices\":[{\"index\":0,\"delta\":{\"content\":\"\"},\"finish_reason\":\"error\"}]}")
        s.line("data: [DONE]")
        assertEquals("model error: Provider disconnected", s.failure()!!.message)
        assertEquals(502, s.failure()!!.code)
        val f = Chat.Stream()
        f.line(chunk("{\"content\":\"Partly\"}", "error"))
        f.line("data: [DONE]")
        assertTrue(f.failure()!!.message.startsWith("model error"))
        val plain = Chat.Stream()
        plain.line("data: {\"error\":\"Insufficient credits\"}")
        assertEquals("model error: Insufficient credits", plain.failure()!!.message)
        val coded = Chat.Stream()
        coded.line("data: {\"error\":{\"code\":\"402\",\"message\":\"Insufficient credits\"}}")
        assertEquals(402, coded.failure()!!.code)
    }

    @Test
    fun aStreamCutOffWithoutDoneOrFinishIsAFailedStream() {
        val s = Chat.Stream()
        s.line(chunk("{\"tool_calls\":[{\"index\":0,\"id\":\"call_a\",\"function\":{\"name\":\"phone\",\"arguments\":\"{\\\"command\\\":\\\"phone ta\"}}]}"))
        assertEquals("the stream ended before the reply was complete", s.failure()!!.message)
        val ok = Chat.Stream()
        ok.line(chunk("{\"content\":\"Hi\"}", "stop"))
        assertNull(ok.failure())
        ok.line("data: [DONE]")
        assertNull(ok.failure())
    }

    // Android's org.json accepts all of the rejected ones, so the check can't lean on it.
    @Test
    fun argumentsMustBeOneStrictObjectAndNothingElse() {
        listOf(
            "{\"command\":\"phone tap \\\"Send\\\"\"}",
            "  {\"command\": \"phone screen\", \"n\": [1, -2.5e3, true, null, {}]}\n",
            "{\"command\":\"caf\\u00e9 \\n ok\"}",
            "{}",
        ).forEach { assertTrue(it, Chat.strictObject(it)) }
        listOf(
            "{\"command\":\"phone tap \\\"Send\\\"\"}{\"command\":\"phone screen\"}",
            "{\"command\":\"phone screen\"} x",
            "{\"command\":\"phone screen\"},",
            "{command:\"phone screen\"}",
            "{'command':'phone screen'}",
            "{\"command\":\"phone screen\",}",
            "{\"command\"=\"phone screen\"}",
            "{\"command\":\"phone ta",
            "[\"phone screen\"]",
            "",
            "{\"a\":01}",
        ).forEach { assertFalse(it, Chat.strictObject(it)) }
        assertEquals("phone screen", Chat.args("{\"command\":\"phone screen\"}")!!.getString("command"))
        assertNull(Chat.args("{\"command\":\"phone screen\"} x"))
    }

    @Test
    fun theBodyHoldsTheRoutingAndReasoningDecisions() {
        val messages = JSONArray().put(Chat.system("# Rules")).put(Chat.user("Task: say hi"))
        val b = JSONObject(Chat.body(messages, "session-1").toString())
        assertEquals("deepseek/deepseek-v4.1-flash-1017", b.getString("model"))
        assertTrue(b.getBoolean("stream"))
        assertEquals(Chat.MAX_TOKENS, b.getInt("max_tokens"))
        assertEquals("none", b.getJSONObject("reasoning").getString("effort"))
        assertEquals("session-1", b.getString("session_id"))
        val provider = b.getJSONObject("provider")
        assertTrue(provider.getBoolean("require_parameters"))
        val quants = provider.getJSONArray("quantizations").let { a -> (0 until a.length()).map { a.getString(it) } }
        assertFalse(quants.any { "fp4" in it })
        assertTrue("unknown" in quants)
        assertFalse(provider.has("order") || provider.has("sort") || provider.has("only"))
        // parallel_tool_calls would shut out most endpoints under require_parameters; usage comes without stream_options.
        assertFalse(b.has("parallel_tool_calls") || b.has("stream_options"))
        val tools = b.getJSONArray("tools")
        assertEquals(1, tools.length())
        val f = tools.getJSONObject(0).getJSONObject("function")
        assertEquals("phone", f.getString("name"))
        assertEquals("command", f.getJSONObject("parameters").getJSONArray("required").getString(0))
        assertEquals("system", b.getJSONArray("messages").getJSONObject(0).getString("role"))
    }

    @Test
    fun anAssistantTurnGoesBackWithItsArgumentsUnchanged() {
        val r = read(chunk("{\"tool_calls\":[{\"index\":0,\"id\":\"call_a\",\"function\":{\"name\":\"phone\",\"arguments\":\"{\\\"command\\\": \\\"phone tap 3\\\"}\"}}]}", "tool_calls"))
        val m = JSONObject(Chat.assistant(r).toString())
        assertTrue(m.isNull("content"))
        val call = m.getJSONArray("tool_calls").getJSONObject(0)
        assertEquals("call_a", call.getString("id"))
        assertEquals("{\"command\": \"phone tap 3\"}", call.getJSONObject("function").getString("arguments"))
        val t = Chat.tool("call_a", "tapped [3]")
        val cut = read(chunk("{\"tool_calls\":[{\"index\":0,\"id\":\"call_b\",\"function\":{\"name\":\"phone\",\"arguments\":\"{\\\"command\\\": \\\"phone ta\"}}]}", "length"))
        val twice = read(chunk("{\"tool_calls\":[{\"index\":0,\"id\":\"call_c\",\"function\":{\"name\":\"phone\",\"arguments\":\"{\\\"command\\\":\\\"phone back\\\"}{\\\"command\\\":\\\"phone home\\\"}\"}}]}", "tool_calls"))
        assertEquals("{}", JSONObject(Chat.assistant(twice).toString()).getJSONArray("tool_calls").getJSONObject(0).getJSONObject("function").getString("arguments"))
        assertEquals("{}", JSONObject(Chat.assistant(cut).toString()).getJSONArray("tool_calls").getJSONObject(0).getJSONObject("function").getString("arguments"))
        assertEquals("call_a", t.getString("tool_call_id"))
    }
}
