import { SELF } from "cloudflare:test";
import { afterEach, beforeEach, expect, it, vi } from "vite-plus/test";
import { MODEL, QUANTIZATIONS } from "../src/chat.ts";

let sent: Record<string, any>[] = [];
let cost = 0.001;

const sse = (...events: unknown[]) =>
	events.map((e) => `data: ${typeof e === "string" ? e : JSON.stringify(e)}\n\n`).join("");

// Shaped like OpenRouter's: a comment line, a delta with the provider, a finish, a usage chunk with the cost, [DONE].
const stream = (c: number) =>
	": OPENROUTER PROCESSING\n\n" +
	sse(
		{
			id: "gen-1",
			provider: "Morph",
			choices: [{ index: 0, delta: { role: "assistant", content: "hi" } }],
		},
		{ id: "gen-1", provider: "Morph", choices: [{ index: 0, delta: {}, finish_reason: "stop" }] },
		{
			id: "gen-1",
			provider: "Morph",
			choices: [],
			usage: { prompt_tokens: 4000, completion_tokens: 3, cost: c },
		},
		"[DONE]",
	);

beforeEach(() => {
	sent = [];
	cost = 0.001;
	const real = globalThis.fetch;
	vi.spyOn(globalThis, "fetch").mockImplementation(
		async (input: RequestInfo | URL, init?: RequestInit) => {
			const req = new Request(input, init);
			if (!req.url.startsWith("https://upstream.test/")) return real(input, init);
			sent.push({ auth: req.headers.get("Authorization"), body: JSON.parse(await req.text()) });
			return new Response(stream(cost), { headers: { "Content-Type": "text/event-stream" } });
		},
	);
});

afterEach(() => {
	vi.restoreAllMocks();
});

let ip = 0;
async function token(): Promise<string> {
	const r = await SELF.fetch("https://api.test/v1/install", {
		method: "POST",
		headers: { "CF-Connecting-IP": `10.0.0.${++ip}` },
	});
	expect(r.status).toBe(201);
	return ((await r.json()) as { token: string }).token;
}

async function ask(
	t: string | null,
	body: Record<string, unknown> = { messages: [{ role: "user", content: "hi" }] },
) {
	const r = await SELF.fetch("https://api.test/v1/chat/completions", {
		method: "POST",
		headers: t ? { Authorization: `Bearer ${t}` } : {},
		body: JSON.stringify(body),
	});
	const text = await r.text();
	// The charge is settled just after the stream ends.
	await new Promise((ok) => setTimeout(ok, 50));
	return { status: r.status, text, code: () => JSON.parse(text).error?.code };
}

it("accepts a minted token and refuses a missing, forged or tampered one", async () => {
	const t = await token();
	expect(t).toMatch(/^mt1\.[A-Za-z0-9_-]{22}\.[A-Za-z0-9_-]{43}$/);
	expect((await ask(t)).status).toBe(200);
	const [p, id, sig] = t.split(".");
	const flipped = `${p}.${id}.${(sig[0] === "A" ? "B" : "A") + sig.slice(1)}`;
	for (const bad of [null, "nonsense", `${p}.${"A".repeat(22)}.${sig}`, flipped]) {
		const r = await ask(bad);
		expect(r.status).toBe(401);
		expect(r.code()).toBe("bad_token");
	}
	expect(sent).toHaveLength(1);
});

it("rebuilds the request with the pinned model and routing, and refuses OpenRouter's server tools and file parts", async () => {
	const t = await token();
	const tool = {
		type: "function",
		function: { name: "phone", description: "d", parameters: { type: "object" } },
	};
	await ask(t, {
		model: "openai/gpt-5-pro",
		messages: [{ role: "user", content: "hi", name: "x" }],
		tools: [tool],
		session_id: "task-1",
		max_tokens: 100000,
		provider: { only: ["openai"] },
		temperature: 2,
	});
	expect(sent[0].auth).toBe("Bearer sk-or-v1-test-upstream-key");
	expect(sent[0].body).toEqual({
		messages: [{ role: "user", content: "hi" }],
		tools: [tool],
		session_id: "task-1",
		model: MODEL,
		stream: true,
		stream_options: { include_usage: true },
		max_tokens: 1024,
		reasoning: { effort: "none" },
		provider: {
			require_parameters: true,
			quantizations: QUANTIZATIONS,
			max_price: { prompt: 1, completion: 4 },
		},
	});
	const user = { role: "user", content: "hi" };
	for (const body of [
		{
			messages: [user],
			tools: [{ type: "openrouter:advisor", parameters: { model: "openai/gpt-5-pro" } }],
		},
		{
			messages: [user],
			tools: [{ type: "openrouter:web_search", parameters: { max_results: 25 } }],
		},
		{
			messages: [
				{ role: "user", content: [{ type: "file", file: { file_data: "https://x.test/a.pdf" } }] },
			],
		},
	]) {
		const r = await ask(t, body);
		expect(r.status).toBe(400);
		expect(r.code()).toBe("bad_request");
	}
	expect(sent).toHaveLength(1);
});

it("passes the stream through byte for byte", async () => {
	const r = await ask(await token());
	expect(r.status).toBe(200);
	expect(r.text).toBe(stream(0.001));
});

it("refuses a new task once the install is at its cap, but lets a started task finish", async () => {
	const t = await token();
	const turn = (session: string) =>
		ask(t, { messages: [{ role: "user", content: "hi" }], session_id: session });
	// $0.50 a day. Task A starts under the cap and its first two turns take the day to $0.80.
	cost = 0.4;
	expect((await turn("A")).status).toBe(200);
	expect((await turn("A")).status).toBe(200);
	// A new task is refused with the reset time, while task A carries on past the cap.
	const b = await turn("B");
	expect(b.status).toBe(429);
	expect(b.code()).toBe("daily_limit");
	expect(JSON.parse(b.text).error.resets_at).toMatch(/T00:00:00\.000Z$/);
	expect((await turn("A")).status).toBe(200);
	// Not past twice the cap, though: at $1.20 even task A stops.
	expect((await turn("A")).status).toBe(429);
	expect(sent).toHaveLength(3);
});
