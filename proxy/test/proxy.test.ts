import {
	SELF,
	createScheduledController,
	runDurableObjectAlarm,
	runInDurableObject,
} from "cloudflare:test";
import { env, exports } from "cloudflare:workers";
import { afterEach, beforeEach, expect, it, vi } from "vite-plus/test";
import {
	BENCH_MODELS,
	HOSTS,
	MODEL,
	NOTES_MODEL,
	QUANTIZATIONS,
	THINKING_TOKENS,
	holdFor,
} from "../src/chat.ts";
import worker, {
	LOOK_HOSTS,
	LOOK_MODEL,
	PHOTO_BRIEF,
	PHOTO_MODEL,
	TRANSCRIBE_MODEL,
	TRANSCRIBE_PER_SECOND,
	chat,
	look,
	photo,
	search,
	tooOld,
	transcribe,
	turns,
} from "../src/index.ts";
import { HOLD_TTL_MS, RUN_MS, type Meter } from "../src/meter.ts";
import { mint, networkHash } from "../src/token.ts";
import { CODE, clean, maskJson, maskNumbers, maskStored } from "../src/mask.ts";

let sent: Record<string, any>[] = [];
let cost = 0.001;
let reply = "hi";
// The speech service's answer.
let heard: unknown;
// A chunk put before the finish, for streams with tool calls.
let extra: unknown[] = [];
let finish = "stop";
// Statuses the fake OpenRouter answers with, one per request, before it streams again.
let refuse: number[] = [];
// What reached Langfuse, and how the fake Langfuse answers: a status, or "throw" for an unreachable host.
let traced: { method: string; url: string; headers: Headers; body: any; bytes: number }[] = [];
let langfuse: number | "throw" = 200;

const sse = (...events: unknown[]) =>
	events.map((e) => `data: ${typeof e === "string" ? e : JSON.stringify(e)}\n\n`).join("");

// Shaped like OpenRouter's: a comment line, a delta with the provider, a finish, a usage chunk with the cost, [DONE].
const stream = (c: number) =>
	": OPENROUTER PROCESSING\n\n" +
	sse(
		{
			id: "gen-1",
			provider: "Morph",
			choices: [{ index: 0, delta: { role: "assistant", content: reply } }],
		},
		...extra,
		{ id: "gen-1", provider: "Morph", choices: [{ index: 0, delta: {}, finish_reason: finish }] },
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
	reply = "hi";
	extra = [];
	finish = "stop";
	refuse = [];
	traced = [];
	langfuse = 200;
	const real = globalThis.fetch;
	vi.spyOn(globalThis, "fetch").mockImplementation(
		async (input: RequestInfo | URL, init?: RequestInit) => {
			const req = new Request(input, init);
			if (req.url.startsWith("https://langfuse.test/")) {
				const text = await req.text();
				traced.push({
					method: req.method,
					url: req.url,
					headers: req.headers,
					body: text ? JSON.parse(text) : null,
					bytes: new TextEncoder().encode(text).byteLength,
				});
				if (langfuse === "throw") throw new TypeError("fetch failed");
				return Response.json({}, { status: langfuse });
			}
			if (!req.url.startsWith("https://upstream.test/")) return real(input, init);
			sent.push({ auth: req.headers.get("Authorization"), body: JSON.parse(await req.text()) });
			const no = refuse.shift();
			if (no)
				return Response.json(
					{ error: { message: "No endpoints found", code: no } },
					{ status: no },
				);
			if (req.url.endsWith("/audio/transcriptions")) return Response.json(heard);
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
	headers: Record<string, string> = {},
) {
	const r = await SELF.fetch("https://api.test/v1/chat/completions", {
		method: "POST",
		headers: t ? { Authorization: `Bearer ${t}`, ...headers } : headers,
		body: JSON.stringify(body),
	});
	const before = traced.length;
	const text = await r.text();
	// The charge is settled just after the stream ends, and a traced turn is exported after that.
	await new Promise((ok) => setTimeout(ok, 50));
	if (r.status === 200 && headers["X-Mitten-Version"])
		for (let i = 0; i < 100 && traced.length === before; i++)
			await new Promise((ok) => setTimeout(ok, 20));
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

it("refuses an app below the lowest version and keeps nothing of it, and refuses no app when either version is missing or odd", async () => {
	for (const [app, min] of [
		["0.0.9", "0.0.10"],
		["0.9.9", "1.0.0"],
	])
		expect(tooOld(app, min), `${app} < ${min}`).toBe(true);
	for (const [app, min] of [
		["0.0.10", "0.0.9"],
		["0.0.3", "0.0.3"],
		["0.0.2", ""],
		["0.0.2", "0.1"],
		["0.0.2", "v0.0.3"],
		[null, "0.0.3"],
		["0.0.2-beta", "0.0.3"],
	] as const)
		expect(tooOld(app, min), `${app} < ${min}`).toBe(false);

	const t = await token();
	const logged = vi.spyOn(console, "log");
	const call = async (path: string, version: string) => {
		const req = new Request<unknown, IncomingRequestCfProperties>(`https://api.test/v1/${path}`, {
			method: "POST",
			headers: { Authorization: `Bearer ${t}`, "X-Mitten-Version": version },
			body: JSON.stringify({ task: "text Amara", messages: [{ role: "user", content: "hi" }] }),
		});
		const waits: Promise<unknown>[] = [];
		const r = await worker.fetch(
			req,
			{ ...env, MIN_VERSION: "0.0.3" as string } as typeof env,
			{ exports, waitUntil: (p: Promise<unknown>) => waits.push(p) } as unknown as ExecutionContext,
		);
		const body = await r.text();
		await Promise.all(waits);
		return { status: r.status, code: () => JSON.parse(body).error.code };
	};
	for (const path of ["chat/completions", "search", "look", "transcribe", "runs/end"]) {
		const no = await call(path, "0.0.2");
		expect([no.status, no.code()]).toEqual([426, "too_old"]);
	}
	expect(sent).toHaveLength(0);
	expect(traced).toHaveLength(0);
	expect(new Set(logged.mock.calls.map((c) => c.join(" ")))).toEqual(
		new Set([JSON.stringify({ at: "too_old", status: 426, version: "0.0.2" })]),
	);
	expect((await call("chat/completions", "0.0.3")).status).toBe(200);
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
		service_tier: "default",
		provider: {
			order: HOSTS,
			only: HOSTS,
			allow_fallbacks: true,
			require_parameters: true,
			quantizations: QUANTIZATIONS,
			max_price: { prompt: 1, completion: 4 },
			zdr: true,
			data_collection: "deny",
		},
	});
	// A spare or retry from the app ("~N") starts N hosts further on, so it doesn't land on the same host again.
	const [a, b, c] = HOSTS;
	for (const [session, order] of [
		["task-1~1", [b, c, a]],
		["task-1~2", [c, a, b]],
		["task-1~3", [a, b, c]],
	] as const) {
		expect(
			(await ask(t, { messages: [{ role: "user", content: "hi" }], session_id: session })).status,
		).toBe(200);
		expect(sent.at(-1)!.body.provider.order).toEqual(order);
	}
	// When none of HOSTS is left, the Worker asks once more with every other filter but open to other hosts.
	sent = [];
	refuse = [404];
	expect((await ask(t)).status).toBe(200);
	const { order: _, only: __, ...rest } = sent[0].body.provider;
	expect(sent[1].body.provider).toEqual({ ...rest, ignore: ["morph"] });
	sent = [];
	refuse = [503, 503];
	expect((await ask(t)).status).toBe(503);
	expect(sent).toHaveLength(2);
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
	expect(sent).toHaveLength(2);
});

it("lets only the dev Worker choose a listed model, and holds at that model's prices", async () => {
	const t = await token();
	const sonnet = "anthropic/claude-sonnet-5.5";
	const messages = [{ role: "user", content: "hi" }];
	// This config is the prod Worker, which keeps its pinned model whatever is asked.
	expect((await ask(t, { model: sonnet, messages })).status).toBe(200);
	expect(sent[0].body.model).toBe(MODEL);
	expect(sent[0].body.provider.max_price).toEqual({ prompt: 1, completion: 4 });
	const held: number[] = [];
	const meter: Meter = {
		allow: async (_key, _cap, amount) => {
			held.push(amount);
			return { ok: true, hold: { id: "h", day: "d" }, started: false };
		},
		charge: async () => {},
	};
	const dev = async (model: string, msgs: unknown[] = messages) => {
		const waits: Promise<unknown>[] = [];
		const req = new Request("https://api.test/v1/chat/completions", {
			method: "POST",
			headers: { Authorization: `Bearer ${t}` },
			body: JSON.stringify({ model, messages: msgs }),
		});
		const r = await chat(
			req,
			{ ...env, BUILD: "dev" } as Cloudflare.Env,
			{ waitUntil: (p) => waits.push(p) },
			meter,
		);
		await r.text();
		await Promise.all(waits);
		const body = sent.at(-1)!.body;
		return { body, bytes: new TextEncoder().encode(JSON.stringify(body)).byteLength };
	};
	const s = await dev(sonnet);
	expect(s.body.model).toBe(sonnet);
	expect(s.body.provider.max_price).toEqual(BENCH_MODELS.get(sonnet));
	expect(s.body.provider.only).toBeUndefined();
	expect(s.body.reasoning).toEqual({ max_tokens: THINKING_TOKENS });
	expect(s.body.max_tokens).toBe(1024 + THINKING_TOKENS);
	expect(held.at(-1)).toBe(holdFor(s.bytes, 1024 + THINKING_TOKENS, 3, 15));
	// Anthropic models get cache breakpoints on the system prompt and the last message, and nothing else changes.
	const run = [
		{ role: "system", content: "brief" },
		{ role: "user", content: "task" },
		{
			role: "assistant",
			content: null,
			tool_calls: [{ id: "c1", type: "function", function: { name: "phone", arguments: "{}" } }],
		},
		{ role: "tool", tool_call_id: "c1", content: "screen" },
	];
	const marked = (text: string) => [{ type: "text", text, cache_control: { type: "ephemeral" } }];
	expect((await dev(sonnet, run)).body.messages).toEqual([
		{ role: "system", content: marked("brief") },
		run[1],
		run[2],
		{ role: "tool", tool_call_id: "c1", content: marked("screen") },
	]);
	expect((await dev("deepseek/deepseek-v4-pro-0813", run)).body.messages).toEqual(run);
	// A host-pinned id runs on just those hosts, MODEL at the default prices, and a 503 isn't retried elsewhere.
	const p = await dev(`${MODEL}@cohere/fp8,deepinfra/fp8`);
	expect(p.body.model).toBe(MODEL);
	expect(p.body.provider.only).toEqual(["cohere/fp8", "deepinfra/fp8"]);
	expect(p.body.provider.order).toEqual(["cohere/fp8", "deepinfra/fp8"]);
	expect(held.at(-1)).toBe(holdFor(p.bytes, 1024, 1, 4));
	const flash = "deepseek/deepseek-v4.1-flash-1214";
	refuse = [503];
	const before = sent.length;
	const f = await dev(`${flash}@inference-net/fp8`);
	expect(sent.length - before).toBe(1);
	expect(f.body.model).toBe(flash);
	expect(f.body.provider.only).toEqual(["inference-net/fp8"]);
	expect(f.body.provider.max_price).toEqual(BENCH_MODELS.get(flash));
	// An unlisted model, or none, or a malformed pin, gets the pinned one at the default prices.
	for (const m of [
		"openai/gpt-5.5-pro",
		"constructor",
		"openai/gpt-5.5-pro@cohere/fp8",
		`${MODEL}@a,b,c,d`,
	]) {
		const d = await dev(m);
		expect(d.body.model).toBe(MODEL);
		expect(d.body.provider.only).toEqual(HOSTS);
		expect(held.at(-1)).toBe(holdFor(d.bytes, 1024, 1, 4));
	}
});

it("lets production read a client's chat with one other model, at its own price and hold, and nothing else with it", async () => {
	const t = await token();
	const held: number[] = [];
	const meter: Meter = {
		allow: async (_key, _cap, amount) => {
			held.push(amount);
			return { ok: true, hold: { id: "h", day: "d" }, started: false };
		},
		charge: async () => {},
	};
	const prod = async (body: Record<string, unknown>) => {
		const waits: Promise<unknown>[] = [];
		const req = new Request("https://api.test/v1/chat/completions", {
			method: "POST",
			headers: { Authorization: `Bearer ${t}` },
			body: JSON.stringify(body),
		});
		await (await chat(req, env, { waitUntil: (p) => waits.push(p) }, meter)).text();
		await Promise.all(waits);
		return sent.at(-1)!.body;
	};
	const messages = [
		{ role: "system", content: "list what is open" },
		{ role: "user", content: "1 | client | 0123456789" },
	];
	const read = { model: NOTES_MODEL, messages, max_tokens: 9999 };
	const b = await prod(read);
	const bytes = new TextEncoder().encode(JSON.stringify(b)).byteLength;
	expect(b.model).toBe(NOTES_MODEL);
	expect(b.max_tokens).toBe(1024 + THINKING_TOKENS);
	expect(b.reasoning).toEqual({ effort: "low" });
	expect(b.provider).toEqual({
		allow_fallbacks: true,
		require_parameters: true,
		quantizations: QUANTIZATIONS,
		max_price: { prompt: 1.5, completion: 7.5 },
		zdr: true,
		data_collection: "deny",
		ignore: ["morph"],
	});
	// One token a byte at the most, on the install's, its network's and everyone's total.
	const most = (bytes * 1.5 + (1024 + THINKING_TOKENS) * 7.5) / 1e6;
	expect(held).toEqual([most, most, most]);
	const phone = { type: "function", function: { name: "phone" } };
	for (const other of [
		{ ...read, tools: [phone] },
		{ ...read, session_id: "s" },
		{ ...read, messages: messages.slice(1) },
		{ ...read, messages: [...messages, messages[1]] },
		{ ...read, model: "google/gemini-4-hydrogen" },
		{ ...read, model: `${NOTES_MODEL}@google-vertex/global` },
		{ ...read, model: [NOTES_MODEL] },
		{ messages },
	]) {
		const o = await prod(other);
		expect(o.model).toBe(MODEL);
		expect(o.provider.only).toEqual(HOSTS);
		expect(o.provider.max_price).toEqual({ prompt: 1, completion: 4 });
	}
});

it("answers a web search with the pinned model and Exa, and charges the search on top of the tokens", async () => {
	const t = await token();
	const charged: number[] = [];
	const meter: Meter = {
		allow: async () => ({ ok: true, hold: { id: "h", day: "d" }, started: false }),
		charge: async (_key, _hold, amount) => {
			charged.push(amount);
		},
	};
	const find = async (body: unknown) => {
		const waits: Promise<unknown>[] = [];
		const r = await search(
			new Request("https://api.test/v1/search", {
				method: "POST",
				headers: { Authorization: `Bearer ${t}` },
				body: JSON.stringify(body),
			}),
			env,
			{ waitUntil: (p) => waits.push(p) },
			meter,
		);
		await Promise.all(waits);
		return { status: r.status, json: (await r.json()) as any };
	};
	reply = "Sunny, 14 °C. Sources: bbc.co.uk";
	const ok = await find({ query: "weather in Lisbon" });
	expect(ok.status).toBe(200);
	expect(ok.json.answer).toBe(reply);
	const body = sent.at(-1)!.body;
	expect(body.model).toBe(MODEL);
	expect(body.plugins).toEqual([{ id: "web", engine: "exa", max_results: 3 }]);
	expect(body.provider.zdr).toBe(true);
	expect(body.messages.at(-1)).toEqual({ role: "user", content: "weather in Lisbon" });
	expect(charged).toEqual([0.001, 0.001, 0.001]);
	for (const bad of [{}, { query: "" }, { query: "x".repeat(301) }])
		expect((await find(bad)).status).toBe(400);
	expect(sent).toHaveLength(1);
});

it("answers a look at a screenshot with the pinned vision model, and returns its tap point apart from its words", async () => {
	const t = await token();
	const charged: number[] = [];
	const meter: Meter = {
		allow: async () => ({ ok: true, hold: { id: "h", day: "d" }, started: false }),
		charge: async (_key, _hold, amount) => {
			charged.push(amount);
		},
	};
	const see = async (body: unknown) => {
		const waits: Promise<unknown>[] = [];
		const r = await look(
			new Request("https://api.test/v1/look", {
				method: "POST",
				headers: { Authorization: `Bearer ${t}` },
				body: JSON.stringify(body),
			}),
			{ ...env, BUILD: "prod" } as Cloudflare.Env,
			{ waitUntil: (p) => waits.push(p) },
			meter,
		);
		await Promise.all(waits);
		return { status: r.status, json: (await r.json()) as any };
	};
	const image = "/9j/4AAQSkZJRgABAQAAAQABAAD";
	reply = 'tap: 5, 5\nAn orange tile labelled "Laksa", left of centre.\ntap: 262, 548';
	const ok = await see({
		question: "Where is Laksa?",
		image,
		model: "google/gemini-3.1-flash-lite",
	});
	expect(ok.status).toBe(200);
	expect(ok.json).toEqual({
		answer: 'An orange tile labelled "Laksa", left of centre.',
		point: [262, 548],
	});
	const body = sent.at(-1)!.body;
	expect(body.model).toBe(LOOK_MODEL);
	expect(body.provider).toMatchObject({ only: LOOK_HOSTS, zdr: true, data_collection: "deny" });
	expect(body.messages.at(-1).content).toEqual([
		{ type: "image_url", image_url: { url: `data:image/jpeg;base64,${image}` } },
		{ type: "text", text: "Where is Laksa?" },
	]);
	expect(charged).toEqual([0.001, 0.001, 0.001]);
	reply = "There is no Laksa button on this screen.";
	expect((await see({ question: "Where is Laksa?", image })).json).toEqual({ answer: reply });
	for (const bad of [
		{ image },
		{ question: "x".repeat(301), image },
		{ question: "Where?" },
		{ question: "Where?", image: "iVBORw0KGgo" },
	])
		expect((await see(bad)).status).toBe(400);
	expect(sent).toHaveLength(2);
});

it("reads a shared photo whole with the pinned model, says when its text was cut, and lets only dev compare readers", async () => {
	const t = await token();
	const charged: number[] = [];
	const meter: Meter = {
		allow: async () => ({ ok: true, hold: { id: "h", day: "d" }, started: false }),
		charge: async (_key, _hold, amount) => {
			charged.push(amount);
		},
	};
	const logged = vi.spyOn(console, "log");
	const read = async (body: unknown, build = "prod") => {
		const waits: Promise<unknown>[] = [];
		const r = await photo(
			new Request("https://api.test/v1/photo", {
				method: "POST",
				headers: { Authorization: `Bearer ${t}`, "X-Mitten-Version": "0.0.2" },
				body: JSON.stringify(body),
			}),
			{ ...env, BUILD: build } as Cloudflare.Env,
			{ waitUntil: (p) => waits.push(p) },
			meter,
		);
		await Promise.all(waits);
		return { status: r.status, json: (await r.json()) as any };
	};
	// More than a screenshot may be.
	const image = "/9j/4AAQSkZJRgABAQAAAQABAAD" + "A".repeat(600 * 1024);
	// A printed line that looks like a tap point is still part of the letter.
	reply = "A bill from Energía Valdoria.\nTOTAL A PAGAR 84,37 €\ntap: 12, 30";
	expect(await read({ image, model: LOOK_MODEL })).toEqual({
		status: 200,
		json: { answer: reply },
	});
	const body = sent.at(-1)!.body;
	expect(body.model).toBe(PHOTO_MODEL);
	expect(body.provider).toMatchObject({ zdr: true, data_collection: "deny" });
	expect(body.messages).toEqual([
		{ role: "system", content: PHOTO_BRIEF },
		{
			role: "user",
			content: [{ type: "image_url", image_url: { url: `data:image/jpeg;base64,${image}` } }],
		},
	]);
	expect(charged).toEqual([0.001, 0.001, 0.001]);
	finish = "length";
	expect((await read({ image })).json.answer).toBe(
		`${reply}\n[the photo holds more text than this]`,
	);
	// Cut off before its first word, it has read nothing.
	[reply, finish] = ["", "length"];
	expect((await read({ image })).status).toBe(502);
	[reply, finish] = ["A parcel slip.", "stop"];
	for (const model of [LOOK_MODEL, NOTES_MODEL]) {
		expect((await read({ image, model }, "dev")).json).toMatchObject({ model, cost: 0.001 });
		expect(sent.at(-1)!.body.model).toBe(model);
	}
	for (const bad of [{}, { image: "iVBORw0KGgo" }]) expect((await read(bad)).status).toBe(400);
	expect((await read({ image: image.repeat(6) })).status).toBe(413);
	expect(sent).toHaveLength(5);
	expect(JSON.stringify(logged.mock.calls)).not.toContain("Valdoria");
	expect(traced).toHaveLength(0);
});

// An Ogg Opus file of these packets, up to 200 a page. A packet of [0x48] plays 20 ms and one of [0x1b, 2] plays 120.
function ogg(
	packets: number[][],
	{ time = 0n, flags = 0, tail = [] as number[], version = 1 } = {},
): string {
	const text = (s: string) => s.split("").map((c) => c.charCodeAt(0));
	const page = (list: number[][], flag: number) => {
		const head = new Uint8Array(27 + list.length);
		head.set([...text("OggS"), 0, flag]);
		new DataView(head.buffer).setBigInt64(6, time, true);
		head.set([list.length, ...list.map((p) => p.length)], 26);
		return [...head, ...list.flat()];
	};
	const out = [
		...page([[...text("OpusHead"), version, 1, 0, 0, 0x80, 0x3e, 0, 0, 0, 0, 0]], 2),
		...page([[...text("OpusTags"), 0, 0, 0, 0, 0, 0, 0, 0]], 0),
	];
	for (let i = 0; i < packets.length; i += 200) out.push(...page(packets.slice(i, i + 200), flags));
	return btoa([...out, ...tail].map((c) => String.fromCharCode(c)).join(""));
}
const quiet = (seconds: number) => Array<number[]>(seconds * 50).fill([0x48]);

it("writes out a call with the pinned speech model, charges its real cost, and traces and logs none of it", async () => {
	const t = await token();
	const held: number[] = [];
	const caps: number[] = [];
	const charged: number[] = [];
	const meter: Meter = {
		allow: async (_key, cap, amount) => {
			held.push(amount);
			caps.push(cap);
			return { ok: true, hold: { id: "h", day: "d" }, started: false };
		},
		charge: async (_key, _hold, amount) => {
			charged.push(amount);
		},
	};
	const hear = async (body: unknown, bearer = t, m = meter, e = env) => {
		const waits: Promise<unknown>[] = [];
		const r = await transcribe(
			new Request("https://api.test/v1/transcribe", {
				method: "POST",
				headers: { Authorization: `Bearer ${bearer}`, "X-Mitten-Version": "0.0.2" },
				body: JSON.stringify(body),
			}),
			e,
			{ waitUntil: (p) => waits.push(p) },
			m,
		);
		await Promise.all(waits);
		return { status: r.status, json: (await r.json()) as any };
	};
	const logged = vi.spyOn(console, "log");
	const audio = ogg(quiet(2));
	const w = (word: string, start: number, end: number, speaker: number) => ({
		word,
		start,
		end,
		speaker,
	});
	heard = {
		text: "Saturday at eleven? Perfect.",
		language: "en",
		words: [
			w("Saturday", 0, 0.5, 1),
			w("at", 0.5, 0.6, 1),
			w("eleven?", 0.6, 1.1, 1),
			w("Perfect.", 1.4, 2, 0),
		],
		usage: { seconds: 2, cost: 0.004 },
	};
	const ok = await hear({ audio, format: "ogg", terms: ["Aisha [Lakeview]", " "], model: "x" });
	expect(ok.status).toBe(200);
	expect(ok.json).toEqual({
		language: "en",
		seconds: 2,
		segments: [
			{ start: 0, end: 1.1, speaker: 0, text: "Saturday at eleven?" },
			{ start: 1.4, end: 2, speaker: 1, text: "Perfect." },
		],
	});
	expect(sent[0].body).toEqual({
		model: TRANSCRIBE_MODEL,
		input_audio: { data: audio, format: "ogg" },
		response_format: "verbose_json",
		diarize: true,
		keyterms: ["Aisha Lakeview"],
		provider: {
			only: ["elevenlabs"],
			zdr: true,
			data_collection: "deny",
			options: { elevenlabs: { num_speakers: 2, tag_audio_events: false } },
		},
	});
	expect(held).toEqual(Array(6).fill(2 * TRANSCRIBE_PER_SECOND));
	// The install's day and its network's, then the calls' part of the install's, the network's and everyone's, then everyone's day.
	expect(caps).toEqual([1, 20, 0.5, 4, 10, 50]);
	expect(charged).toEqual(Array(6).fill(0.004));
	expect(traced).toHaveLength(0);
	const lines = JSON.stringify(logged.mock.calls);
	expect(lines).toContain("transcribe");
	for (const secret of ["Saturday", "Perfect", "Aisha", audio]) expect(lines).not.toContain(secret);
	expect((await hear({ audio, format: "ogg" }, "nonsense")).json.error.code).toBe("bad_token");
	for (const format of ["m4a", undefined])
		expect((await hear({ audio, format })).json.error.code).toBe("bad_format");
	for (const bad of [
		{ format: "ogg" },
		{ audio: "not base64!", format: "ogg" },
		{ audio, format: "ogg", terms: "Aisha" },
	])
		expect((await hear(bad)).status).toBe(400);
	expect((await hear({ audio: "A".repeat(4 * 1024 * 1024), format: "ogg" })).status).toBe(413);
	const full: Meter = {
		...meter,
		allow: async (_key, cap) => ({
			ok: false,
			busy: false,
			spent: cap,
			resetsAt: new Date().toISOString(),
		}),
	};
	expect((await hear({ audio, format: "ogg" }, t, full)).json.error.code).toBe("daily_limit");
	const calls = (busy: boolean): Meter => ({
		...meter,
		allow: async (key, cap, amount) =>
			key === "calls"
				? { ok: false, busy, spent: cap, resetsAt: new Date().toISOString() }
				: meter.allow(key, cap, amount),
	});
	expect((await hear({ audio, format: "ogg" }, t, calls(false))).json.error.code).toBe(
		"calls_limit",
	);
	// Money only held is back once those calls end, so the phone must not take it for the day's limit.
	const soon = await hear({ audio, format: "ogg" }, t, calls(true));
	expect([soon.status, soon.json.error.code, soon.json.error.resets_at]).toEqual([
		429,
		"busy",
		undefined,
	]);
	// What is held is the whole length, however small the file and whatever its pages say.
	const hour = Array<number[]>(30_000).fill([0x1b, 2]);
	for (const [sound, code] of [
		[ogg(hour), "too_long"],
		[ogg(quiet(1), { time: 48_000n * 3600n }), "too_long"],
		[ogg(quiet(1), { time: -(48_000n * 3600n) }), "bad_audio"],
		[ogg(quiet(1), { flags: 1 }), "bad_audio"],
		[ogg([[0x48, 0x4f, 0x67, 0x67, 0x53, 0]]), "bad_audio"],
		[ogg(quiet(1), { tail: [0] }), "bad_audio"],
		[ogg(Array<number[]>(50).fill([0x48, ...Array<number>(250).fill(1)])), "bad_audio"],
		[ogg(quiet(1), { version: 16 }), "bad_audio"],
		["AAAAGGZ0eXBNNEEg", "bad_audio"],
	] as const)
		expect((await hear({ audio: sound, format: "ogg" })).json.error.code).toBe(code);
	expect(sent).toHaveLength(1);
	held.length = 0;
	expect((await hear({ audio: ogg(quiet(600)), format: "ogg" })).status).toBe(200);
	expect(held).toEqual(Array(6).fill(600 * TRANSCRIBE_PER_SECOND));
	// Refused by the service, a call costs nothing, and its own 401 never looks like the install's token failing.
	charged.length = 0;
	for (const [no, status, code] of [
		[400, 502, "transcribe_failed"],
		[401, 502, "upstream_auth"],
		[402, 503, "upstream_credits"],
		[504, 504, "too_slow"],
	] as const) {
		refuse = [no];
		const r = await hear({ audio, format: "ogg" });
		expect([r.status, r.json.error.code]).toEqual([status, code]);
	}
	expect(charged).toEqual(Array(24).fill(0));
	// Why it refused is logged on dev only, since it can repeat a contact's name.
	for (const BUILD of ["prod", "dev"]) {
		logged.mockClear();
		refuse = [404];
		await hear({ audio, format: "ogg" }, t, meter, { ...env, BUILD } as typeof env);
		expect(JSON.stringify(logged.mock.calls).includes("No endpoints found")).toBe(BUILD === "dev");
	}
	// A name the service refuses costs the name, not the call. It may count more words in one than its spaces show.
	refuse = [400];
	const names = ["Lucía Anne-Marie de la Cruz-Santos", "प्रिया नायर", "+55 11 98765-4321"];
	expect((await hear({ audio, format: "ogg", terms: names })).status).toBe(200);
	expect(sent.at(-2)?.body.keyterms).toEqual([
		"Lucía Anne-Marie de la",
		"प्रिया नायर",
		"+55 11 98765-4321",
	]);
	expect(sent.at(-1)?.body.keyterms).toBeUndefined();
	heard = { text: "", usage: { seconds: 3, cost: 0.0002 } };
	expect((await hear({ audio, format: "ogg" })).json).toEqual({ seconds: 3, segments: [] });
	heard = { text: "Hello.", usage: { cost: 0.0002 } };
	expect((await hear({ audio, format: "ogg" })).json.error.code).toBe("transcribe_failed");
	const unsure = [
		{ word: "Hi", start: 0, end: 1, speaker_label: "a" },
		{ word: "Mei", start: 1, end: 2 },
		{ word: "Hello", start: 2, end: 3, speaker_label: "b" },
	];
	expect(turns({ text: "Hi Mei Hello", words: unsure }).map((x) => [x.speaker, x.text])).toEqual([
		[0, "Hi Mei"],
		[1, "Hello"],
	]);
	const kenji = [w("土曜", 0, 1, 0), w("の", 1, 1.2, 0), w("十一時", 1.2, 2, 0), w("OK", 2, 3, 0)];
	expect(turns({ text: "土曜の十一時 OK", words: kenji })[0].text).toBe("土曜の十一時 OK");
});

it.each([
	// Bodies of 3.5 and 3 MB, so five and six fit in the 20 MB that may wait at once.
	["call", transcribe, { audio: ogg(quiet(2)), format: "ogg" }, 3_500_000, 5],
	["photo", photo, { image: "/9j/4AAQSkZJRgABAQAAAQABAAD" }, 3_000_000, 6],
] as const)(
	"turns a %s away while too much is already waiting, and takes it once that is done",
	async (_, route, json, size, fit) => {
		const t = await token();
		const body = JSON.stringify(json).padEnd(size);
		heard = { text: "" };
		let answer!: () => void;
		const open = new Promise<void>((ok) => (answer = ok));
		const meter: Meter = {
			allow: async () => {
				await open;
				return { ok: true, hold: { id: "h", day: "d" }, started: false };
			},
			charge: async () => {},
		};
		const send = () =>
			route(
				new Request("https://api.test/", {
					method: "POST",
					headers: { Authorization: `Bearer ${t}` },
					body,
				}),
				env,
				{ waitUntil: () => {} },
				meter,
			);
		const calls = Array.from({ length: fit + 2 }, send);
		const refused = await Promise.race(calls);
		expect(refused.status).toBe(429);
		expect(((await refused.json()) as any).error.code).toBe("busy");
		answer();
		const all = (await Promise.all(calls)).filter((r) => r.status === 200);
		expect(all).toHaveLength(fit);
		expect((await send()).status).toBe(200);
	},
);

it("counts a hold nobody settled as spent, once", async () => {
	const meter = exports.MeterObject.get(exports.MeterObject.idFromName("cut-off"));
	const noon = Date.UTC(2026, 11, 28, 12);
	expect((await meter.allow(0.5, 0.5, undefined, noon)).ok).toBe(true);
	const later = noon + HOLD_TTL_MS + 1;
	for (const at of [later, later + 1])
		expect(await meter.allow(0.5, 0.5, undefined, at)).toMatchObject({ ok: false, spent: 0.5 });
	expect((await meter.allow(0.75, 0.25, undefined, later)).ok).toBe(true);
	expect(await meter.allow(0.75, 0.25, undefined, later)).toMatchObject({ ok: false, spent: 0.5 });
});

// Everyone's limits made small, on meters of their own, with a clock the test moves.
function world(name: string, vars: Record<string, string>) {
	const e = { ...env, ...vars } as typeof env;
	const w = { now: Date.UTC(2026, 11, 28, 12), charged: 0 };
	const at = (key: string) =>
		exports.MeterObject.get(exports.MeterObject.idFromName(`${name} ${key}`));
	const meter: Meter = {
		allow: async (key, cap, amount, run) => at(key).allow(cap, amount, run, w.now),
		charge: async (key, hold, paid) => {
			if (key === "global") w.charged += paid;
			await at(key).charge(hold, paid, w.now);
		},
	};
	const send = async (
		call: typeof chat,
		who: { t: string; ip: string },
		body: Record<string, unknown>,
	) => {
		const waits: Promise<unknown>[] = [];
		const r = await call(
			new Request("https://api.test/", {
				method: "POST",
				headers: { Authorization: `Bearer ${who.t}`, "CF-Connecting-IP": who.ip },
				body: JSON.stringify(body),
			}),
			e,
			{ waitUntil: (p) => waits.push(p) },
			meter,
		);
		const text = await r.text();
		await Promise.all(waits);
		const error = r.ok ? undefined : JSON.parse(text).error;
		return r.ok ? "ok" : `${error.code}/${error.limit}`;
	};
	const someone = async (ip: string) => ({ t: (await mint(env.TOKEN_SECRET)).token, ip });
	const turn = (who: { t: string; ip: string }, session_id: string) =>
		send(chat, who, { messages: [{ role: "user", content: "hi" }], session_id });
	return Object.assign(w, { at, send, someone, turn });
}

it("gives one network a share of the day, and tells its installs apart from everyone else's", async () => {
	const w = world("network", {
		GLOBAL_DAILY_USD: "0.2",
		NETWORK_SHARE: "0.3",
		NETWORK_SHARE_V6: "0.15",
		FINISH_ROOM: "2",
	});
	cost = 0.02;
	const same = ["2001:db8:1:2::1", "2001:db8:1:2:ffff::9"];
	const [aisha, kenji] = [await w.someone(same[0]), await w.someone(same[1])];
	expect(await w.turn(aisha, "a")).toBe("ok");
	expect(await w.turn(kenji, "k")).toBe("ok");
	// $0.04 of the network's $0.03: a new install there gets nothing, one on another network does.
	expect(await w.turn(await w.someone(same[0]), "x")).toBe("global_limit/network_limit");
	expect(await w.turn(await w.someone("2001:db8:1:3::1"), "x")).toBe("ok");
	// A started run goes on to the network's top, $0.06, and no further.
	expect(await w.turn(aisha, "a")).toBe("ok");
	expect(await w.turn(aisha, "a")).toBe("global_limit/network_limit");
	// An IPv4 address has a larger share: $0.06 to start in.
	for (const run of ["1", "2", "3"])
		expect(await w.turn(await w.someone("192.0.2.1"), run)).toBe("ok");
	expect(await w.turn(await w.someone("192.0.2.1"), "4")).toBe("global_limit/network_limit");
	await runInDurableObject(w.at("global"), async (_, state) => {
		expect(state.storage.kv.get("day")).toMatchObject({ runs: [] });
	});
	expect(await networkHash("s", "n", "2026-12-28")).not.toBe(
		await networkHash("s", "n", "2026-12-29"),
	);
});

it("holds one install's calls, and one network's, to their part of the calls", async () => {
	const w = world("calls", { CALLS_CAP_USD: "0.02", CALLS_DAILY_USD: "0.1", NETWORK_SHARE: "0.3" });
	heard = { text: "", usage: { seconds: 2, cost: 0.02 } };
	const call = (who: { t: string; ip: string }) =>
		w.send(transcribe, who, { audio: ogg(quiet(2)), format: "ogg" });
	const mei = await w.someone("192.0.2.1");
	expect(await call(mei)).toBe("ok");
	expect(await call(mei)).toBe("daily_limit/your_calls_limit");
	expect(await call(await w.someone("192.0.2.1"))).toBe("ok");
	expect(await call(await w.someone("192.0.2.1"))).toBe("calls_limit/network_calls_limit");
	expect(await w.turn(mei, "m")).toBe("ok");
});

it("lets a started run finish once everyone's day is used up, refuses new ones, and starts again at midnight UTC", async () => {
	const w = world("finish", { GLOBAL_DAILY_USD: "0.1", NETWORK_SHARE: "1", FINISH_ROOM: "1.5" });
	const [lucia, amara] = [await w.someone("192.0.2.1"), await w.someone("192.0.2.2")];
	const find = (who: { t: string; ip: string }) => w.send(search, who, { query: "tide in Lagos" });
	cost = 0.05;
	expect(await w.turn(lucia, "l")).toBe("ok");
	expect(await w.turn(amara, "a")).toBe("ok");
	cost = 0.01;
	expect(await w.turn(lucia, "l")).toBe("ok");
	// A run's searches and checks carry no session, so they go by its last turn.
	expect(await find(lucia)).toBe("ok");
	// Asked twice, since a refused run must not count as started.
	for (let i = 0; i < 2; i++) expect(await w.turn(lucia, "new")).toBe("global_limit/global_limit");
	expect(await find(await w.someone("192.0.2.3"))).toBe("global_limit/global_limit");
	w.now += RUN_MS;
	expect(await find(lucia)).toBe("global_limit/global_limit");
	w.now = Date.UTC(2026, 11, 28, 23, 59, 59, 999);
	expect(await w.turn(lucia, "new")).toBe("global_limit/global_limit");
	w.now += 1;
	expect(await w.turn(lucia, "new")).toBe("ok");
});

it("reads no photo for a task the day has no room for, and lets one that began with a photo finish", async () => {
	const w = world("photo", {});
	const aisha = await w.someone("192.0.2.1");
	const see = (session_id: string) =>
		w.send(photo, aisha, { image: "/9j/4AAQSkZJRgABAQAAAQABAAD", session_id });
	cost = 0.99;
	expect(await w.turn(aisha, "a")).toBe("ok");
	cost = 0.02;
	expect(await see("b")).toBe("ok");
	expect(await w.turn(aisha, "b")).toBe("ok");
	expect(await see("c")).toBe("daily_limit/daily_limit");
});

it("never lets a day's total past its top, however many started runs go on at once", async () => {
	const w = world("top", { GLOBAL_DAILY_USD: "0.1", NETWORK_SHARE: "1", FINISH_ROOM: "1.1" });
	cost = 0.004;
	const people = await Promise.all(Array.from({ length: 8 }, (_, i) => w.someone(`192.0.2.${i}`)));
	const round = () => Promise.all(people.map((p) => w.turn(p, "run")));
	const seen: string[] = [];
	for (let i = 0; i < 6; i++) seen.push(...(await round()));
	expect(seen).toContain("ok");
	expect(seen.at(-1)).toBe("global_limit/global_limit");
	expect(w.charged).toBeGreaterThan(0.1);
	expect(w.charged).toBeLessThanOrEqual(0.11);
});

it("deletes a meter a day after its last use", async () => {
	const stub = exports.MeterObject.get(exports.MeterObject.idFromName("gone"));
	await stub.allow(1, 0.5);
	await runInDurableObject(stub, async (_, state) => {
		const at = (await state.storage.getAlarm())! - Date.now();
		expect(Math.abs(at - 86_400_000)).toBeLessThan(60_000);
	});
	expect(await runDurableObjectAlarm(stub)).toBe(true);
	await runInDurableObject(stub, async (_, state) => {
		expect((await state.storage.list()).size).toBe(0);
	});
});

it("passes the stream through byte for byte", async () => {
	const r = await ask(await token());
	expect(r.status).toBe(200);
	expect(r.text).toBe(stream(0.001));
});

it("refuses a new task once the install is at its cap, but lets a started task finish", async () => {
	const t = await token();
	const turn = (session: string) =>
		ask(
			t,
			{ messages: [{ role: "user", content: "hi" }], session_id: session },
			{ "X-Mitten-Version": "0.9.0" },
		);
	// $1 a day. Task A starts under the cap and its first two turns take the day to $1.60.
	cost = 0.8;
	expect((await turn("A")).status).toBe(200);
	expect((await turn("A")).status).toBe(200);
	// A new task is refused with the reset time, while task A carries on past the cap.
	const b = await turn("B");
	expect(b.status).toBe(429);
	expect(b.code()).toBe("daily_limit");
	expect(JSON.parse(b.text).error.resets_at).toMatch(/T00:00:00\.000Z$/);
	// A spare or retry the app sends under another session suffix is still task A.
	expect((await turn("A~1")).status).toBe(200);
	// Not past twice the cap, though: at $2.40 even task A stops.
	expect((await turn("A")).status).toBe(429);
	expect(sent).toHaveLength(3);
	// Only the calls that went to the model are traced, so a refused one leaves nothing to delete.
	expect(traced).toHaveLength(3);
});

// The app's own cases for Memory.maskNumbers (GateTest.notificationSecretsAreMaskedForTheModel), so the port can't drift.
it("masks codes and long numbers the way the app does", () => {
	for (const t of [
		"Your PIN code is 482913",
		"Use 482 913 to continue",
		"Doğrulama şifreniz 48-29-13",
		"验证码482913，请勿泄露",
		"رمز التحقق ٤٨٢٩١٣",
		"Code 𝟒𝟖𝟐𝟗𝟏𝟑",
		"code 482​913",
		"48·29·13",
		"(482) 913",
		"[4][8][2][9][1][3]",
		"48 291 3",
		"Your code is 482",
		"Your PIN is 123",
		"OTP123 for login",
		"WhatsApp code 123-456",
		"Your OTP 482 913",
		"PIN 48 29",
		"code: 12 / 3",
		'code 482"913',
		"my cvv is 123",
		"CVV 123, card 4111 1111 1111 1111, exp 12/27",
	])
		expect(maskNumbers(t), t).not.toMatch(/\p{Nd}/u);
	for (const t of [
		"password is hunter2",
		"Your temporary password is Xk4tRq9z",
		"WiFi password: sunflower42",
		"Your Steam Guard code is R7KXQ",
		"Your code: G7K-2PQ",
		"Your code is 4F8A2C",
	])
		expect(maskNumbers(t).endsWith(CODE), t).toBe(true);
	expect(maskNumbers("how much for 2400 units? 2 colours")).toBe(
		"how much for [number] units? 2 colours",
	);
	expect(maskNumbers("Order 58213 is out for delivery")).toBe("Order [number] is out for delivery");
});

// Strings of code words, separators, quotes, brackets and digits in several scripts and cases, from a fixed seed.
function soups(n: number, seed: number): string[] {
	const parts = [
		..."code Code CODE CÓDIGO código codeſ pin PIN otp OTP cvv cvv2 tan pass password Passwort pwd passcode verification clave codice kod is es est lautet är è to".split(
			" ",
		),
		"\u212Aod",
		"mot de passe",
		"sign-in code",
		..." : = -> - , ; . ! … · / * ` \" ' “ ” « » ( ) [ ] { } < >".split(" "),
		" ",
		" - ",
		"  ",
		"\n",
		"\t",
		"\u200B",
		"\u00A0",
		..."482 913 29 4 1 12-34 4F8A2C R7KXQ G7K-2PQ hunter2 Xk4tRq9z sunflower 𝟒𝟖𝟐 ٤٨٢ ４８２ ²³ ① Abc the your formal 验证码 密码 x y1 4️⃣ [1]".split(
			" ",
		),
	];
	const out: string[] = [];
	for (let i = 0; i < n; i++) {
		let s = "";
		for (let j = 2 + ((Math.imul(seed, i + 1) >>> 7) % 10); j > 0; j--) {
			seed = (Math.imul(seed ^ (seed >>> 15), 2_654_435_761) + 1_013_904_223) | 0;
			s += parts[(seed >>> 0) % parts.length];
		}
		out.push(s);
	}
	return out;
}

it("hides in the stored copy everything the app's masking hides", () => {
	const digits = (s: string) => s.match(/\p{Nd}/gu)?.length ?? 0;
	const kept: string[] = [];
	// The app masks cleaned text (NotifReader), as the stored copy is of cleaned text.
	for (const s of soups(20_000, 7))
		if (digits(maskStored(s)) > digits(maskNumbers(clean(s)))) kept.push(s);
	const words =
		"code Code password Password PIN OTP passcode verification CÓDIGO Código CONTRASEÑA pwd pass cvv";
	const seps = [": ", " is ", " ", "=", " = ", ":", " - ", " -> ", ":\n"];
	const wraps = ["", '""', "''", "“”", "()", "[]", "<>", "**", "``", "«»"];
	const values = "R7KXQ G7K-2PQ hunter2 Xk4tRq9z sunflower42 4F8A2C Tr0ub4dor&3 482 12-34-56".split(
		" ",
	);
	for (const k of words.split(" "))
		for (const sep of seps)
			for (const w of wraps)
				for (const v of values) {
					const s = `Hi, your ${k}${sep}${w.slice(0, w.length / 2)}${v}${w.slice(w.length / 2)}. Do not share it.`;
					if (!maskNumbers(s).includes(v) && maskStored(s).includes(v)) kept.push(s);
				}
	expect(kept).toEqual([]);
}, 120_000);

it("hides secrets by their keys, in JSON, broken JSON and headers, and leaves other text alone", () => {
	for (const [text, stored] of [
		[
			'{"cvv2":"123","newPassword":"hunter2","APIKey":"abcdefghij"}',
			'{"cvv2":"[code]","newPassword":"[code]","APIKey":"[code]"}',
		],
		[
			'{"backup_codes":["abcd-efgh","ijkl-mnop"],"refreshToken":"abcdefghij"}',
			'{"backup_codes":["[code]","[code]"],"refreshToken":"[code]"}',
		],
		['[{"key":"pin","value":"482"}]', '[{"key":"pin","value":"[code]"}]'],
		[
			'{"error":{"code":"ERR_NETWORK"},"max_tokens":12,"zip_code":"N1","keyCode":"Enter","card":{"title":"Weather","exp":"12/27"}}',
			'{"error":{"code":"ERR_NETWORK"},"max_tokens":12,"zip_code":"N1","keyCode":"Enter","card":{"title":"Weather","exp":"[code]"}}',
		],
		['Result: {"password":"hunter2","otp":"482"}', 'Result: {"password":"[code]","otp":"[code]"}'],
		['{"password":"hunter2","note":"cut he', '{"password":"[code]","note":"cut he'],
		["{'password': 'hunter2'}", "{'password': '[code]'}"],
		[
			"X-Api-Key: abcdefghijklmnop\nCookie: sid=abcdefgh; other=1",
			"X-Api-Key: [code]\nCookie: [code]",
		],
		["export API_KEY=abcdefghijklmnop", "export API_KEY=[code]"],
		['{"a":1,"secret":"' + "x".repeat(300) + '","cut":"he', '{"a":1,"secret":"[code]","cut":"he'],
		["Authorization: Custom " + "ab ".repeat(400) + "\nok", "Authorization: [code]\nok"],
		[
			'"new password": "hunter2", "Wi-Fi password": "sunflower"',
			'"new password": "[code]", "Wi-Fi password": "[code]"',
		],
		['phone type "Passwort" "hunter2"', 'phone type "Passwort" "[code]"'],
		[
			'[5] text "Password: [Tap to view"\n[6] text "Recipe for dal"',
			'[5] text "Password: [code]\n[6] text "Recipe for dal"',
		],
		['"backup_codes": [\n  "abcd-efgh",\n  "ijkl-mnop"', '"backup_codes": [code]'],
		["CÓDIGO: R7KXQ", "CÓDIGO: [code]"],
		["Your code:\nR7KX2", "Your code:\n[code]"],
		["点击链接https://x.test/reset?token=ab12cd34ef56", "点击链接(link hidden)"],
		["密钥AKIAIOSFODNN7EXAMPLE", "密钥[token]"],
		["key sk-or-v1-abcdef0123456789 invalid", "key [token] invalid"],
	])
		expect(maskStored(text), text).toBe(stored);
	expect(maskStored("pin%3D482")).not.toContain("482");
	for (const text of [
		"明天下午3点提醒我去B2停车场取车，然后给妈妈发消息说我今晚8点到家",
		"今日はiPhone15を買いましたとても使いやすいのでおすすめです",
		"กรุณาเปิดแอปLINEแล้วส่งข้อความหาแม่ว่าจะถึงบ้าน2ทุ่ม",
		"कल दोपहर 3 बजे B2 पार्किंग से गाड़ी लेने की याद दिलाना",
		"ذكرني غدا الساعة 3 بأخذ السيارة من موقف B2",
		"오늘 오후 3시에 B2 회의실 예약해줘",
		"Use WhatsApp to sign in. Your password must be 8 characters.",
		"open com.whatsapp/com.whatsapp.HomeActivity",
		"skateboarding-is-fun and skip_permission_check, 2 left",
		"Cookie: chocolate chip, 2 packs",
		'phone type "Email" "bob@example.com"',
		'phone type "Passenger name" "Ann Lee"',
	])
		expect(maskStored(text)).toBe(text);
	const typed = '{"command":"phone do \'tap 5\' \'type \\"hunter2\\"\'"}';
	expect(maskJson(typed)).toContain("hunter2");
	expect(maskJson(typed, true)).not.toContain("hunter2");
	const ask = '{"command":"phone ask \\"What type of pizza?\\""}';
	expect(maskJson(ask, true)).toBe(ask);
});

const spans = (body: any): any[] => body.resourceSpans[0].scopeSpans[0].spans;
const attrs = (body: any, i = 0) => {
	const span = spans(body)[i];
	const a: Record<string, unknown> = {};
	for (const { key, value } of span.attributes)
		a[key] =
			value.stringValue ??
			value.intValue ??
			value.doubleValue ??
			value.boolValue ??
			value.arrayValue?.values.map((v: any) => v.stringValue);
	return { span, a };
};

it("traces each turn of a run, masked, without changing the stream, and only for app builds that send their version", async () => {
	const t = await token();
	const run = "6f1c2a9e-4b7d-4e21-9a3c-0d5e8f7b2a10";
	const app = { "X-Mitten-Version": "0.9.0", "X-Mitten-Source": "user" };
	const notif = "HDFC Bank: 482913 is your OTP for card 4111 1111 1111 1111. Do not share.";
	const call = {
		id: "call_1",
		type: "function",
		function: { name: "phone", arguments: '{"command":"phone notifications"}' },
	};
	const turn1 = [
		{ role: "system", content: "You are Mitten." },
		{ role: "user", content: "what's the code my bank sent?" },
	];
	const turn2 = [
		...turn1,
		{ role: "assistant", content: null, tool_calls: [call] },
		{ role: "tool", tool_call_id: "call_1", content: notif },
	];
	reply = "Your code is 482913.";
	expect((await ask(t, { messages: turn1, session_id: run })).text).toBe(stream(0.001));
	expect(traced).toHaveLength(0);
	for (const [n, messages] of [turn1, turn2].entries()) {
		const r = await ask(t, { messages, session_id: run }, { ...app, "X-Mitten-Turn": `${n + 1}` });
		expect(r.text).toBe(stream(0.001));
	}
	expect(traced).toHaveLength(2);
	const [one, two] = traced.map((x) => attrs(x.body));
	expect(traced[0].url).toBe("https://langfuse.test/api/public/otel/v1/traces");
	expect(traced[0].headers.get("Authorization")).toBe(`Basic ${btoa("pk-lf-test:sk-lf-test")}`);
	expect(traced[0].headers.get("x-langfuse-ingestion-version")).toBe("4");
	expect(one.span.traceId).toMatch(/^[0-9a-f]{32}$/);
	expect(two.span.traceId).toBe(one.span.traceId);
	expect([one.span.name, two.span.name]).toEqual(["turn-1", "turn-2"]);
	expect(two.a).toMatchObject({
		"langfuse.observation.type": "generation",
		"langfuse.trace.name": "run",
		"langfuse.session.id": run,
		"langfuse.environment": "prod",
		"langfuse.trace.tags": ["source:user", "version:0.9.0", "build:prod"],
		"langfuse.observation.model.name": MODEL,
		"langfuse.observation.metadata.provider": "Morph",
		"langfuse.observation.cost_details": JSON.stringify({ total: 0.001 }),
		"langfuse.observation.usage_details": JSON.stringify({ input: 4000, output: 3 }),
		"langfuse.observation.level": "DEFAULT",
	});
	expect(two.a["langfuse.user.id"]).toMatch(/^[0-9a-f]{12}$/);
	const input = JSON.parse(two.a["langfuse.observation.input"] as string);
	expect(input.messages[3].content).toBe(
		"HDFC Bank: [code] is your OTP for card [number]. Do not share.",
	);
	expect(input.messages[2].tool_calls[0].function.name).toBe("phone");
	// Client-chosen ids are replaced by hashes that still pair a call with its result.
	expect(input.messages[2].tool_calls[0].id).toMatch(/^id-[0-9a-f]{8}$/);
	expect(input.messages[3].tool_call_id).toBe(input.messages[2].tool_calls[0].id);
	expect(JSON.parse(two.a["langfuse.observation.output"] as string)).toEqual({
		role: "assistant",
		content: "Your code is [code].",
	});

	// A Langfuse that fails or can't be reached changes nothing for the app.
	for (const failure of [500, "throw"] as const) {
		langfuse = failure;
		const r = await ask(t, { messages: turn1, session_id: run }, { ...app, "X-Mitten-Turn": "1" });
		expect(r.status).toBe(200);
		expect(r.text).toBe(stream(0.001));
	}
	expect(traced).toHaveLength(4);

	// Another install sending the same session id gets a trace of its own.
	langfuse = 200;
	await ask(await token(), { messages: turn1, session_id: run }, app);
	expect(attrs(traced[4].body).span.traceId).not.toBe(one.span.traceId);

	// A tool-call chunk the recorder can't place changes nothing for the app, and the turn is still charged and traced.
	extra = [
		{ choices: [{ index: 0, delta: { tool_calls: [{ index: 0.5, function: { name: "x" } }] } }] },
		{ choices: [{ index: 0, delta: { tool_calls: [{ index: 1e9, id: "c" }] } }] },
	];
	const odd = await ask(t, { messages: turn1, session_id: run }, app);
	expect(odd.text).toBe(stream(0.001));
	expect(attrs(traced[5].body).a["langfuse.observation.cost_details"]).toBe(
		JSON.stringify({ total: 0.001 }),
	);
	extra = [];

	// A spare or retry under `~N` stays in the run's session and trace.
	const spare = await ask(
		t,
		{ messages: turn1, session_id: `${run}~1` },
		{ ...app, "X-Mitten-Turn": "1" },
	);
	expect(spare.text).toBe(stream(0.001));
	expect(attrs(traced[6].body).span.traceId).toBe(one.span.traceId);
	expect(attrs(traced[6].body).a["langfuse.session.id"]).toBe(run);

	// At 89 days the daily sweep deletes the traces by id, once.
	const ids = new Set(traced.map((x) => attrs(x.body).span.traceId as string));
	expect(ids.size).toBe(2);
	traced = [];
	const later = Date.now() + 89 * 86_400_000;
	// The handler only needs ctx.exports.
	const sweep = (at: number) =>
		worker.scheduled(createScheduledController({ scheduledTime: at, cron: "17 3 * * *" }), env, {
			exports,
		} as unknown as ExecutionContext);
	await sweep(later - 86_400_000);
	expect(traced).toHaveLength(0);
	// A 404 (a wrong host or path) deletes nothing, so the ids are kept for the next sweep.
	langfuse = 404;
	await sweep(later);
	langfuse = 200;
	await sweep(later);
	expect(traced.map((x) => [x.method, x.url])).toEqual([
		["DELETE", "https://langfuse.test/api/public/traces"],
		["DELETE", "https://langfuse.test/api/public/traces"],
	]);
	expect(traced[1].body.traceIds).toEqual(traced[0].body.traceIds);
	expect(traced[1].body.traceIds).toEqual(expect.arrayContaining([...ids]));
	await sweep(later);
	expect(traced).toHaveLength(2);
});

it("files a run's turns and phone commands under one run, sent once, with nothing the model didn't see", async () => {
	const t = await token();
	const run = "0b7d3c52-91aa-4c1e-8f0e-5a6b7c8d9e0f";
	const app = { "X-Mitten-Version": "0.9.0", "X-Mitten-Source": "user" };
	const call = (id: string, command: string) => ({
		id,
		type: "function",
		function: { name: "phone", arguments: JSON.stringify({ command }) },
	});
	const end = async (body: Record<string, unknown>) => {
		const before = traced.length;
		const r = await SELF.fetch("https://api.test/v1/runs/end", {
			method: "POST",
			headers: { Authorization: `Bearer ${t}`, ...app },
			body: JSON.stringify(body),
		});
		for (let i = 0; i < 25 && traced.length === before; i++)
			await new Promise((ok) => setTimeout(ok, 20));
		return r.status;
	};
	const over = {
		session_id: run,
		task: "text Kenji the code 482913",
		answer: "Sent 482913 to Kenji.",
		outcome: "done",
		reason: "answered",
		started: 9_000,
		ended: 100,
		steps: [
			{
				name: "phone",
				arguments: '{"command":"phone type 5 \\"hunter2\\""}',
				started: 800,
				ended: 300,
				failed: false,
				result: "never stored",
			},
		],
	};
	const turn1 = [{ role: "user", content: "text Kenji the code 482913" }];
	const turn2 = [
		...turn1,
		{
			role: "assistant",
			content: null,
			tool_calls: [call("a", "phone screen"), call("b", "phone tap Send"), call("c", "phone back")],
		},
		{ role: "tool", tool_call_id: "a", content: '[1] text "OTP 482913"' },
		{ role: "tool", tool_call_id: "b", content: 'error: nothing on screen matches "Send"' },
		{ role: "tool", tool_call_id: "c", content: "error: not run: the user didn't approve" },
	];
	await ask(
		t,
		{ messages: turn1, session_id: run },
		{ ...app, "X-Mitten-Turn": "1", "X-Mitten-Steps": "none" },
	);
	const second = { ...app, "X-Mitten-Turn": "2", "X-Mitten-Steps": "5000-3000,2900-2400,90-90" };
	// A turn that failed is sent again with the same results, which only the turn that worked reports.
	extra = [{ error: { message: "upstream broke" } }];
	await ask(t, { messages: turn2, session_id: run }, second);
	extra = [];
	finish = "error";
	await ask(t, { messages: turn2, session_id: run }, second);
	finish = "stop";
	await ask(t, { messages: turn2, session_id: run }, second);
	expect(traced.map((x) => spans(x.body).map((s) => s.name))).toEqual([
		["turn-1"],
		["turn-2"],
		["turn-2"],
		["turn-2", "phone screen", "phone tap", "phone back"],
	]);
	const at = (s: any, k: string) => Number(BigInt(s[k]) / 1_000_000n);
	const [gen, screen, tap] = spans(traced[3].body);
	expect(at(gen, "startTimeUnixNano") - at(screen, "startTimeUnixNano")).toBe(5000);
	expect(at(screen, "endTimeUnixNano") - at(screen, "startTimeUnixNano")).toBe(2000);
	expect(at(tap, "endTimeUnixNano") - at(tap, "startTimeUnixNano")).toBe(500);
	expect([1, 2, 3].map((i) => attrs(traced[3].body, i).a["langfuse.observation.level"])).toEqual([
		"DEFAULT",
		"ERROR",
		"WARNING",
	]);
	expect(attrs(traced[3].body, 1).a).toMatchObject({
		"langfuse.observation.type": "tool",
		"langfuse.observation.input": '{"command":"phone screen"}',
		"langfuse.observation.output": '[1] text "OTP [code]"',
		"langfuse.session.id": run,
	});

	expect(await end(over)).toBe(204);
	expect(traced).toHaveLength(5);
	const root = attrs(traced[4].body);
	expect(root.span.name).toBe("run");
	expect(root.span.parentSpanId).toBeUndefined();
	expect(at(root.span, "endTimeUnixNano") - at(root.span, "startTimeUnixNano")).toBe(8900);
	expect(root.a).toMatchObject({
		"langfuse.observation.type": "agent",
		"langfuse.observation.input": "text Kenji the code [code]",
		"langfuse.observation.metadata.outcome": "done",
		"langfuse.observation.metadata.reason": "answered",
	});
	const all = traced.flatMap((x) => spans(x.body));
	expect(new Set(all.map((s) => s.traceId)).size).toBe(1);
	expect(new Set(all.map((s) => s.spanId)).size).toBe(all.length);
	for (const s of all) if (s !== root.span) expect(s.parentSpanId).toBe(root.span.spanId);
	const last = JSON.stringify(traced[4].body);
	for (const kept of ["482913", "hunter2", "never stored"]) expect(last).not.toContain(kept);

	// Sent again, or for a run with no stored turn, an end stores nothing.
	expect(await end(over)).toBe(204);
	expect(await end({ ...over, session_id: "1b7d3c52-91aa-4c1e-8f0e-5a6b7c8d9e0f" })).toBe(204);
	expect(traced).toHaveLength(5);
}, 20_000);

it("sends nothing to Langfuse for an app whose user turned usage stats off", async () => {
	const t = await token();
	const run = "3c9e1f20-7a4b-4d5c-9e8f-1a2b3c4d5e6f";
	const app = { "X-Mitten-Version": "0.9.0", "X-Mitten-Source": "user", "X-Mitten-Steps": "none" };
	const off = { ...app, "X-Mitten-Trace": "off" };
	const messages = [{ role: "user", content: "what's on my calendar?" }];
	const end = (headers: Record<string, string>) =>
		SELF.fetch("https://api.test/v1/runs/end", {
			method: "POST",
			headers: { Authorization: `Bearer ${t}`, ...headers },
			body: JSON.stringify({ session_id: run, task: "what's on my calendar?", outcome: "done" }),
		});
	const r = await ask(t, { messages, session_id: run }, { ...off, "X-Mitten-Turn": "1" });
	expect(r.status).toBe(200);
	expect(r.text).toBe(stream(0.001));
	await ask(t, { messages }, { ...off, "X-Mitten-Source": "rule" });
	expect(traced).toHaveLength(0);
	// A run whose first turn was traced still sends no end once the switch is off.
	await ask(t, { messages, session_id: run }, { ...app, "X-Mitten-Turn": "2" });
	expect(traced).toHaveLength(1);
	expect((await end(off)).status).toBe(204);
	await new Promise((ok) => setTimeout(ok, 600));
	expect(traced).toHaveLength(1);
	expect((await end(app)).status).toBe(204);
	for (let i = 0; i < 50 && traced.length === 1; i++) await new Promise((ok) => setTimeout(ok, 20));
	expect(traced).toHaveLength(2);
}, 20_000);

it("stores a small span for any request, however many parts it has", async () => {
	const t = await token();
	const call = { id: "", type: "function", function: { name: "", arguments: "" } };
	const r = await ask(
		t,
		{
			messages: [
				{ role: "system", content: '"'.repeat(90_000) },
				{ role: "assistant", content: null, tool_calls: Array(12_000).fill(call) },
				{ role: "user", content: "<".repeat(20_000) },
			],
		},
		{ "X-Mitten-Version": "0.9.0" },
	);
	expect(r.status).toBe(200);
	expect(traced).toHaveLength(1);
	expect(traced[0].bytes).toBeLessThanOrEqual(200_000);
	const input = JSON.parse(attrs(traced[0].body).a["langfuse.observation.input"] as string);
	expect(input.messages[1].tool_calls).toHaveLength(30);
	expect(input.messages[1].tool_calls_left_out).toBe(11_970);
});

it("hides what is typed on a password screen, and stores a tool schema too deep to mask as JSON", async () => {
	const t = await token();
	const deep = JSON.parse('{"a":'.repeat(70) + "12345" + "}".repeat(70));
	const r = await ask(
		t,
		{
			messages: [
				{ role: "tool", tool_call_id: "c1", content: '[5] input "(password field)"' },
				{
					role: "assistant",
					content: null,
					tool_calls: [
						{
							id: "c2",
							type: "function",
							function: { name: "phone", arguments: '{"command":"phone type 5 \\"hunter2\\""}' },
						},
					],
				},
			],
			tools: [{ type: "function", function: { name: "phone", parameters: deep } }],
		},
		{ "X-Mitten-Version": "0.9.0" },
	);
	expect(r.status).toBe(200);
	expect(traced).toHaveLength(1);
	const input = attrs(traced[0].body).a["langfuse.observation.input"] as string;
	expect(input).not.toContain("hunter2");
	expect(typeof JSON.parse(input).tools[0].function.parameters).toBe("string");
});

// workerd's clock moves only across I/O, so a timer before and after reads how long the isolate was busy; the best of 5
// runs, so a busy machine doesn't fail the test. Each shape takes under 30 ms of CPU time; one that grew with the square
// of its length would take seconds.
async function busy(f: () => unknown): Promise<number> {
	let best = Infinity;
	for (let i = 0; i < 5; i++) {
		await new Promise((ok) => setTimeout(ok, 0));
		const a = Date.now();
		f();
		await new Promise((ok) => setTimeout(ok, 0));
		best = Math.min(best, Date.now() - a);
	}
	return best;
}

it("masks 100,000 characters of any repeated shape quickly", async () => {
	const units = [
		..." !\"#$%&'()*+,-./0123456789:;<=>?@AZaz[\\]^_`{|}~\n".split(""),
		"é",
		"字",
		"ก",
		"क",
		"ع",
		"한",
		"٤",
		"①",
		"²",
		"😀",
		"　",
		"a-",
		"sk-",
		"6f1c2a9e-4b7d-4e21-9a3c-0d5e8f7b2a10-",
		"a.",
		"a@",
		"a+",
		"a1",
		"aB3",
		"a_",
		"a/",
		"a:1",
		"user:pw@",
		"1 -- ",
		"1-",
		"1 ",
		"1    ",
		'"1" ',
		"[1]",
		"(1)",
		"④ ",
		"-a.a",
		"+a.aa",
		"ab-cd.ef-",
		"x://",
		"www.",
		"a.com/",
		"code ",
		"code: ",
		"code is ",
		"code:x1 ",
		"pin ",
		"password ",
		"password a ",
		"bearer ",
		"eyJa.",
		"enter x1yz to ",
		"Ab1 is your x y z w pin ",
		'{"a":',
		'["1",',
		"点击链接https://x.test/a?b=1 ",
		"กดลิงก์ 482 ",
		"पासवर्ड: x1 ",
		"رمز التحقق ٤٨٢ ",
		"code:\n",
		'"password":"',
		"x-api-key: ",
		"a_key=",
		"[1] button ",
		"pw=[",
		"pw:{",
		"pin={",
		"pin%3D[",
		"pw='",
		"Cookie: a",
		'type "Password" "',
		'"new password": ',
	];
	const slow: string[] = [];
	for (const u of units) {
		const s = u.repeat(Math.ceil(100_000 / u.length)).slice(0, 100_000);
		const ms = await busy(() => maskStored(s));
		if (ms > 100) slow.push(`${JSON.stringify(u)}: ${ms} ms`);
	}
	expect(slow).toEqual([]);
}, 120_000);
