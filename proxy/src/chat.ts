// What the proxy lets through to OpenRouter, and what it reads back out of the stream.

// Pinned to what the app's own Chat.kt sends, where the values' reasons are, so a token can't choose a pricier model or route.
// The -1017 suffix matters: without it OpenRouter serves the older 0910 snapshot.
export const MODEL = "deepseek/deepseek-v4.1-flash-1017";
export const QUANTIZATIONS = ["fp8", "bf16", "fp16", "fp32", "int8", "unknown"];
// fp8 ZDR hosts, fastest first then by price; on the 14-case bench 28/28 at 24% less per run than the previous doubleword/together/crusoe (#312).
export const HOSTS = ["inference-net/us", "crusoe/fp8", "doubleword/fp8"];
// AgentLoop.kt sends a spare or retry as "<session>~N" so that it lands on another host; N starts HOSTS N places on, so ~3 is back at the first host.
export const ROUTE = /~(\d+)$/;
const hostsFor = (session: unknown, hosts: string[]) => {
	const n = Number((typeof session === "string" && session.match(ROUTE)?.[1]) || 0) % hosts.length;
	return [...hosts.slice(n), ...hosts.slice(0, n)];
};

export type ClientBody = Record<string, unknown>;
type Obj = Record<string, unknown>;

const isObj = (v: unknown): v is Obj => typeof v === "object" && v !== null && !Array.isArray(v);
const NAME = /^[A-Za-z0-9_-]{1,64}$/;
const ROLES = new Set(["system", "user", "assistant", "tool"]);
const MAX_MESSAGES = 1000;
const MAX_TOOLS = 16;

class Bad extends Error {}
const need = (ok: boolean, why: string) => {
	if (!ok) throw new Bad(why);
};

// Plain text only: an array of content parts could carry files, which OpenRouter parses at its own cost.
function content(v: unknown, nullable: boolean): string | null {
	if (v === null || v === undefined) {
		need(nullable, "content must be a string");
		return null;
	}
	need(typeof v === "string", "content must be a string");
	return v as string;
}

// History echoes whatever name the model produced ("" or "phone.do" included), and the app answers a bad one with a
// tool error so the model can recover, so only the length is checked here; tools and tool_choice keep the strict pattern.
function toolCall(v: unknown): Obj {
	need(
		isObj(v) && v.type === "function" && typeof v.id === "string" && isObj(v.function),
		"tool_calls must be function calls",
	);
	const f = (v as Obj).function as Obj;
	need(
		typeof f.name === "string" && f.name.length <= 128 && typeof f.arguments === "string",
		"tool_calls must be function calls",
	);
	return {
		id: (v as Obj).id,
		type: "function",
		function: { name: f.name, arguments: f.arguments },
	};
}

// Each message rebuilt from the fields Chat.kt sends, so nothing else reaches OpenRouter.
function message(v: unknown): Obj {
	need(
		isObj(v) && typeof v.role === "string" && ROLES.has(v.role),
		"each message needs a role of system, user, assistant or tool",
	);
	const m = v as Obj;
	if (m.role === "assistant") {
		const out: Obj = { role: "assistant", content: content(m.content, true) };
		if (m.tool_calls !== undefined && m.tool_calls !== null) {
			need(Array.isArray(m.tool_calls), "tool_calls must be a list");
			out.tool_calls = (m.tool_calls as unknown[]).map(toolCall);
		}
		return out;
	}
	if (m.role === "tool") {
		need(typeof m.tool_call_id === "string", "a tool message needs tool_call_id");
		return { role: "tool", tool_call_id: m.tool_call_id, content: content(m.content, false) };
	}
	return { role: m.role, content: content(m.content, false) };
}

// Only client-side function tools: OpenRouter's own server tools (web search, advisor, image generation …) run and bill on our key.
function tool(v: unknown): Obj {
	need(isObj(v) && v.type === "function" && isObj(v.function), "only function tools are allowed");
	const f = (v as Obj).function as Obj;
	need(typeof f.name === "string" && NAME.test(f.name), "a tool needs a name");
	need(
		f.description === undefined || typeof f.description === "string",
		"a tool's description must be a string",
	);
	need(f.parameters === undefined || isObj(f.parameters), "a tool's parameters must be an object");
	const out: Obj = { name: f.name };
	if (f.description !== undefined) out.description = f.description;
	if (f.parameters !== undefined) out.parameters = f.parameters;
	return { type: "function", function: out };
}

function toolChoice(v: unknown): unknown {
	if (v === "auto" || v === "none" || v === "required") return v;
	need(
		isObj(v) &&
			v.type === "function" &&
			isObj(v.function) &&
			typeof v.function.name === "string" &&
			NAME.test(v.function.name),
		"tool_choice must be auto, none, required or one function",
	);
	return { type: "function", function: { name: ((v as Obj).function as Obj).name } };
}

export type MaxPrice = { prompt: number; completion: number };

// For benchmarking the loop on stronger models: only the dev Worker (index.ts) honours the model a debug build asks for
// (files/model, Endpoint.kt), and only one listed here. Each price, per million tokens, is both its max_price and its hold
// price, so the meter still caps spend. Checked against OpenRouter's endpoint list on 2026-12-14.
export const BENCH_MODELS = new Map<string, MaxPrice>([
	// No full DeepSeek V4.1 on OpenRouter yet; V4 Pro is the largest. Its ZDR hosts above fp4 charge up to $1.98/$5.94.
	["deepseek/deepseek-v4-pro-0813", { prompt: 2, completion: 6 }],
	// The 2026-12-14 Flash update, aimed at agents and computer use; its ZDR hosts list up to $0.15/$0.60.
	["deepseek/deepseek-v4.1-flash-1214", { prompt: 0.3, completion: 1.2 }],
	// Anthropic's hosts list $2/$10 for Sonnet and $0.10/$0.50 for Haiku, cache writes at 1.25x the prompt price; Vertex and
	// Bedrock are their ZDR hosts.
	["anthropic/claude-sonnet-5.5", { prompt: 3, completion: 15 }],
	// On 2026-12-29 Vertex, the only ZDR host of Gemini 3.8 Flash, charged $0.75/$3.75, listed as half off. This is the full price: a
	// max_price below what it charges would fail every read of a client's chat.
	["google/gemini-3.8-flash", { prompt: 1.5, completion: 7.5 }],
	// Google's ZDR route lists $1.50/$7.50 (up to $2.70/$13.50 above 200k) for Gemini 4 Hydrogen.
	["google/gemini-4-hydrogen", { prompt: 3, completion: 15 }],
	// Its ZDR hosts list $1.20–$1.40/$4–$4.40.
	["z-ai/glm-5.4", { prompt: 2, completion: 6 }],
	["anthropic/claude-haiku-5.5", { prompt: 0.2, completion: 1 }],
]);

// Dev only, for comparing hosts: "<model>@<host>[,<host>,<host>]" runs MODEL or a bench model on just those hosts, tried in
// that order with fallbacks only among them, the way HOSTS pins MODEL; a widened bench run hopped across 7 hosts.
const HOST = /^[a-z0-9-]+(\/[a-z0-9-]+)*$/;
export type Bench = { model: string; price?: MaxPrice; hosts?: string[] };
export function benchModel(id: string): Bench | undefined {
	const [model, list, ...more] = id.split("@");
	const price = BENCH_MODELS.get(model);
	if (list === undefined) return price && { model, price };
	const hosts = list.split(",");
	const ok =
		(price || model === MODEL) &&
		!more.length &&
		hosts.length <= 3 &&
		hosts.every((h) => HOST.test(h));
	return ok ? { model, price, hosts } : undefined;
}

// Reads a client's chat or call for what's pending: the one model besides MODEL that production takes.
export const NOTES_MODEL = "google/gemini-3.8-flash";
const NOTES: Bench = { model: NOTES_MODEL, price: BENCH_MODELS.get(NOTES_MODEL) };

// Only for one question with its text, as the app sends such a read. A task's turns always have tools and a session.
export function notesModel(client: ClientBody): Bench | undefined {
	const roles = Array.isArray(client.messages) ? client.messages.map((m) => m?.role).join() : "";
	const read = client.tools === undefined && client.session_id === undefined;
	return client.model === NOTES_MODEL && read && roles === "system,user" ? NOTES : undefined;
}

// The request OpenRouter gets, rebuilt from the client's, or why the client's is refused. Everything not rebuilt here is
// dropped: with require_parameters, an extra parameter would also narrow the routes.
// Anthropic's and Google's routes refuse a request with reasoning off ("Reasoning is mandatory"); 1,024 is the smallest
// budget Anthropic takes. Only DeepSeek runs with it off.
export const THINKING_TOKENS = 1024;

// Room for the answer plus any thinking the model must do; the hold in index.ts uses the same number.
const thinks = (model: string) => !model.startsWith("deepseek/");

export function outTokens(model: string, maxTokens: number): number {
	return thinks(model) ? maxTokens + THINKING_TOKENS : maxTokens;
}

export function upstreamBody(
	client: ClientBody,
	maxTokens: number,
	maxPrice: MaxPrice,
	model = MODEL,
	hosts?: string[],
): { body: Obj } | { error: string } {
	try {
		need(
			Array.isArray(client.messages) && client.messages.length > 0,
			"messages must be a non-empty list",
		);
		const messages = client.messages as unknown[];
		need(messages.length <= MAX_MESSAGES, "too many messages");
		const out: Obj = { messages: messages.map(message) };
		if (client.tools !== undefined) {
			need(
				Array.isArray(client.tools) && client.tools.length <= MAX_TOOLS,
				`tools must be a list of at most ${MAX_TOOLS}`,
			);
			out.tools = (client.tools as unknown[]).map(tool);
		}
		if (client.tool_choice !== undefined) out.tool_choice = toolChoice(client.tool_choice);
		if (client.session_id !== undefined) {
			need(
				typeof client.session_id === "string" && client.session_id.length <= 128,
				"session_id must be a string of at most 128 characters",
			);
			out.session_id = client.session_id;
		}
		const asked = [client.max_tokens, client.max_completion_tokens].find(
			(v): v is number => typeof v === "number" && v > 0,
		);
		const body: Obj = {
			...out,
			model,
			stream: true,
			stream_options: { include_usage: true },
			max_tokens: outTokens(model, Math.min(Math.floor(asked ?? maxTokens), maxTokens)),
			// Gemini turned some turns down with a fixed budget, so other thinking models get the lowest effort instead.
			reasoning: model.startsWith("anthropic/")
				? { max_tokens: THINKING_TOKENS }
				: thinks(model)
					? { effort: "low" }
					: { effort: "none" },
			// A base host slug also covers the host's priority tier at 3x the price; checked not to drop any of HOSTS.
			service_tier: "default",
			// max_price keeps every routed host within the prices the hold assumes, so a hold is a real upper bound.
			// zdr and data_collection hold even if the OpenRouter account's privacy settings change: hosts see screen text.
			// Tried in this order, falling back only among these when one answers with an error.
			provider: {
				order: hostsFor(out.session_id, hosts ?? HOSTS),
				only: hosts ?? HOSTS,
				allow_fallbacks: true,
				require_parameters: true,
				quantizations: QUANTIZATIONS,
				max_price: maxPrice,
				zdr: true,
				data_collection: "deny",
			},
		};
		// HOSTS serve MODEL only, so a bench model may go to any host the other filters allow.
		return { body: model === MODEL || hosts ? body : widened(body) };
	} catch (e) {
		if (e instanceof Bad) return { error: e.message };
		throw e;
	}
}

// Anthropic models cache only at marked breakpoints, which OpenRouter doesn't add, and a long run costs about 10x more
// without them: one on the system prompt and one on the last message, which moves forward each turn. Applied only to the
// bytes sent, so the stored trace keeps plain-text messages.
export function cacheMarks(body: Obj): Obj {
	if (typeof body.model !== "string" || !body.model.startsWith("anthropic/")) return body;
	const messages = body.messages as Obj[];
	const mark = (m: Obj) =>
		typeof m.content === "string" && m.content
			? { ...m, content: [{ type: "text", text: m.content, cache_control: { type: "ephemeral" } }] }
			: m;
	return {
		...body,
		messages: messages.map((m, i) =>
			(i === 0 && m.role === "system") || i === messages.length - 1 ? mark(m) : m,
		),
	};
}

// The same request open to every host the other filters allow but Morph, which cut replies off: for when OpenRouter
// finds none of HOSTS (a slug renamed, a ZDR flag lost, the snapshot retired) and every run would otherwise fail.
export function widened(body: Obj): Obj {
	const provider: Obj = { ...(body.provider as Obj), ignore: ["morph"] };
	delete provider.order;
	delete provider.only;
	return { ...body, provider };
}

// About the most one call can cost at the hold prices: a prompt token per 3 body bytes (Mitten's prompts run 3.4–4) and every allowed output token.
// Tokenizers can do worse on unusual text, so this bounds Mitten's own traffic rather than every possible body. NOTES_MODEL takes one
// token per digit, and a chat full of numbers came to 1.3 bytes a token, so its hold counts every byte as one.
export function holdFor(
	bodyBytes: number,
	maxTokens: number,
	inPerM: number,
	outPerM: number,
	model = MODEL,
): number {
	const tokens = model === NOTES_MODEL ? bodyBytes : bodyBytes / 3;
	return (tokens * inPerM + maxTokens * outPerM) / 1e6;
}

export type Usage = { cost?: number; prompt?: number; completion?: number };

export type ToolCall = { id: string; name: string; arguments: string };

// What the trace keeps of a reply is bounded, so a runaway stream can't grow the Worker's memory.
export const MAX_REPLY = 64_000;
const MAX_CALLS = 16;

// Reads SSE bytes as they pass: the last usage and provider seen, and the reply assembled the way Chat.kt does (text,
// tool calls by index, finish reason, the first token's time). It never holds back or changes a byte.
export class TurnRecorder {
	usage: Usage | undefined;
	provider: string | undefined;
	model: string | undefined;
	text = "";
	// Reply characters past MAX_REPLY, counted but not kept.
	cut = 0;
	calls: ToolCall[] = [];
	finish: string | undefined;
	done = false;
	error: string | undefined;
	firstAt: number | undefined;
	private buf = "";
	private readonly dec = new TextDecoder();

	push(chunk: Uint8Array): void {
		this.buf += this.dec.decode(chunk, { stream: true });
		let nl: number;
		while ((nl = this.buf.indexOf("\n")) >= 0) {
			this.line(this.buf.slice(0, nl));
			this.buf = this.buf.slice(nl + 1);
		}
	}

	end(): void {
		this.buf += this.dec.decode();
		if (this.buf) this.line(this.buf);
		this.buf = "";
	}

	private line(raw: string): void {
		const l = raw.trimEnd();
		if (!l.startsWith("data:")) return;
		const payload = l.slice(5).trim();
		if (payload === "[DONE]") this.done = true;
		if (!payload.startsWith("{")) return;
		let o: Obj;
		try {
			o = JSON.parse(payload);
		} catch {
			return;
		}
		if (!isObj(o)) return;
		if (typeof o.provider === "string" && o.provider) this.provider = o.provider;
		if (typeof o.model === "string" && o.model) this.model = o.model.slice(0, 128);
		const u = o.usage;
		if (isObj(u)) {
			this.usage = {
				cost: typeof u.cost === "number" ? u.cost : undefined,
				prompt: typeof u.prompt_tokens === "number" ? u.prompt_tokens : undefined,
				completion: typeof u.completion_tokens === "number" ? u.completion_tokens : undefined,
			};
		}
		const e = o.error;
		if (isObj(e))
			this.error = (typeof e.message === "string" ? e.message : JSON.stringify(e)).slice(0, 500);
		else if (typeof e === "string") this.error = e.slice(0, 500);
		// The reply is kept for the trace only; nothing in it may stop usage being read or the stream being forwarded.
		try {
			this.reply(o);
		} catch {
			this.cut++;
		}
	}

	private reply(o: Obj): void {
		const choice = Array.isArray(o.choices) ? o.choices[0] : undefined;
		if (!isObj(choice)) return;
		if (typeof choice.finish_reason === "string") this.finish = choice.finish_reason;
		const part = isObj(choice.delta)
			? choice.delta
			: isObj(choice.message)
				? choice.message
				: undefined;
		if (!part) return;
		if (typeof part.content === "string" && part.content) {
			this.firstAt ??= Date.now();
			const room = MAX_REPLY - this.text.length;
			this.text += part.content.slice(0, Math.max(0, room));
			this.cut += Math.max(0, part.content.length - Math.max(0, room));
		}
		if (Array.isArray(part.tool_calls)) {
			this.firstAt ??= Date.now();
			for (const c of part.tool_calls) if (isObj(c)) this.call(c);
		}
	}

	// Tool calls may come as deltas keyed by index, or whole in one chunk.
	private call(c: Obj): void {
		const at = Number.isInteger(c.index) ? (c.index as number) : this.calls.length;
		if (at < 0 || at >= MAX_CALLS) return;
		while (this.calls.length <= at) this.calls.push({ id: "", name: "", arguments: "" });
		const slot = this.calls[at];
		if (typeof c.id === "string" && c.id && !slot.id) slot.id = c.id.slice(0, 128);
		const f = isObj(c.function) ? c.function : undefined;
		if (typeof f?.name === "string" && f.name) slot.name = f.name.slice(0, 128);
		if (typeof f?.arguments === "string" && slot.arguments.length < MAX_REPLY)
			slot.arguments += f.arguments.slice(0, MAX_REPLY - slot.arguments.length);
	}

	// What to charge: OpenRouter's cost, else the tokens at the hold prices, else the whole hold (a cut-off stream may still be billed).
	cost(hold: number, inPerM: number, outPerM: number): number {
		const u = this.usage;
		if (u?.cost !== undefined) return u.cost;
		if (u?.prompt !== undefined && u.completion !== undefined)
			return (u.prompt * inPerM + u.completion * outPerM) / 1e6;
		return hold;
	}
}
