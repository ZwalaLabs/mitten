// What the proxy lets through to OpenRouter, and what it reads back out of the stream.

// Pinned to what the app's own Chat.kt sends, where the values' reasons are, so a token can't choose a pricier model or route.
// The -1017 suffix matters: without it OpenRouter serves the older 0910 snapshot.
export const MODEL = "deepseek/deepseek-v4.1-flash-1017";
export const QUANTIZATIONS = ["fp8", "bf16", "fp16", "fp32", "int8", "unknown"];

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

// The request OpenRouter gets, rebuilt from the client's, or why the client's is refused. Everything not rebuilt here is
// dropped: with require_parameters, an extra parameter would also narrow the routes.
export function upstreamBody(
	client: ClientBody,
	maxTokens: number,
	maxPrice: MaxPrice,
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
		return {
			body: {
				...out,
				model: MODEL,
				stream: true,
				stream_options: { include_usage: true },
				max_tokens: Math.min(Math.floor(asked ?? maxTokens), maxTokens),
				reasoning: { effort: "none" },
				// max_price keeps every routed host within the prices the hold assumes, so a hold is a real upper bound.
				provider: { require_parameters: true, quantizations: QUANTIZATIONS, max_price: maxPrice },
			},
		};
	} catch (e) {
		if (e instanceof Bad) return { error: e.message };
		throw e;
	}
}

// About the most one call can cost at the hold prices: a prompt token per 3 body bytes (Mitten's prompts run 3.4–4) and every allowed output token.
// Tokenizers can do worse on unusual text, so this bounds Mitten's own traffic rather than every possible body.
export function holdFor(
	bodyBytes: number,
	maxTokens: number,
	inPerM: number,
	outPerM: number,
): number {
	return ((bodyBytes / 3) * inPerM + maxTokens * outPerM) / 1e6;
}

export type Usage = { cost?: number; prompt?: number; completion?: number };

// Reads SSE bytes as they pass and keeps the last usage and provider seen; it never holds back or changes a byte.
export class UsageScanner {
	usage: Usage | undefined;
	provider: string | undefined;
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
		if (!payload.includes('"usage"') && !payload.includes('"provider"')) return;
		let o: { usage?: Record<string, unknown>; provider?: unknown };
		try {
			o = JSON.parse(payload);
		} catch {
			return;
		}
		if (typeof o.provider === "string" && o.provider) this.provider = o.provider;
		const u = o.usage;
		if (u && typeof u === "object") {
			this.usage = {
				cost: typeof u.cost === "number" ? u.cost : undefined,
				prompt: typeof u.prompt_tokens === "number" ? u.prompt_tokens : undefined,
				completion: typeof u.completion_tokens === "number" ? u.completion_tokens : undefined,
			};
		}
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
