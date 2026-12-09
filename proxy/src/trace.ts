// Each model turn, masked, to Langfuse as one OpenTelemetry span, after the stream has ended. Tracing never touches the
// bytes the app gets, and any failure in it is swallowed and logged as one line without content.
import { DurableObject } from "cloudflare:workers";
import { MODEL, type TurnRecorder } from "./chat.ts";
import { maskJson, maskStored } from "./mask.ts";
import { today } from "./meter.ts";

export type TraceEnv = {
	LANGFUSE_PUBLIC_KEY?: string;
	LANGFUSE_SECRET_KEY?: string;
	LANGFUSE_HOST?: string;
	BUILD?: string;
	TRACE_MAX_CHARS?: string;
	TRACE_KEEP_DAYS?: string;
};
export type Langfuse = { host: string; auth: string };

// Off unless both keys and the host are set.
export function langfuse(env: TraceEnv): Langfuse | undefined {
	const pk = env.LANGFUSE_PUBLIC_KEY?.trim();
	const sk = env.LANGFUSE_SECRET_KEY?.trim();
	const host = env.LANGFUSE_HOST?.trim().replace(/\/+$/, "");
	if (!pk || !sk || !host) return undefined;
	try {
		return { host, auth: `Basic ${btoa(`${pk}:${sk}`)}` };
	} catch {
		return undefined;
	}
}

const int = (v: string | undefined, fallback: number, min: number, max: number) => {
	const n = Number(v);
	return Number.isInteger(n) && n >= min && n <= max ? n : fallback;
};
export const maxChars = (env: TraceEnv) => int(env.TRACE_MAX_CHARS, 100_000, 1_000, 1_000_000);
export const keepDays = (env: TraceEnv) => int(env.TRACE_KEEP_DAYS, 89, 1, 365);

export type Labels = { version?: string; source?: string; turn?: number };

const SOURCES = new Set(["user", "routine", "once", "rule"]);
const VERSION = /^\d{1,4}\.\d{1,4}\.\d{1,4}(?:-[0-9A-Za-z.]{1,16})?$/;

// What the app says about a call. Anything outside these shapes is dropped, never stored.
export function labels(h: Headers): Labels {
	const out: Labels = {};
	const v = h.get("X-Mitten-Version");
	if (v && VERSION.test(v)) out.version = v;
	const s = h.get("X-Mitten-Source");
	if (s && SOURCES.has(s)) out.source = s;
	const t = h.get("X-Mitten-Turn");
	if (t && /^\d{1,3}$/.test(t) && Number(t) > 0) out.turn = Number(t);
	return out;
}

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const hex = (b: Uint8Array) => Array.from(b, (x) => x.toString(16).padStart(2, "0")).join("");

// The session hashed with the install id, so another install can't write into this run's trace by sending the same
// session id. A call without a session (a rule's condition check) is a trace of its own.
export async function traceId(install: string, session: string | undefined): Promise<string> {
	if (!session) return hex(crypto.getRandomValues(new Uint8Array(16)));
	const d = await crypto.subtle.digest(
		"SHA-256",
		new TextEncoder().encode(`${install}:${session}`),
	);
	return hex(new Uint8Array(d)).slice(0, 32);
}

// A short stand-in for a client-chosen id: tool calls still pair up with their results, and nothing the client wrote is kept.
function shortHash(s: string): string {
	let h = 0x811c9dc5;
	for (let i = 0; i < s.length; i++) h = Math.imul(h ^ s.charCodeAt(i), 0x01000193);
	return `id-${(h >>> 0).toString(16).padStart(8, "0")}`;
}

// The app's run id is a UUID and is kept, so a trace can be found from it; anything else is replaced by a hash.
const storedSession = (s: string | undefined) =>
	s === undefined ? undefined : UUID.test(s) ? s.toLowerCase() : shortHash(s);

// Counts as well as characters, so a request of many tiny parts can't make a large span either; MAX_SPAN_BYTES is the
// last bound, whatever the request.
const MAX_STORED_MESSAGES = 60;
const MAX_CALLS_PER_MESSAGE = 30;
const MAX_STORED_CALLS = 120;
const MAX_STORED_TOOLS = 64;
export const MAX_SPAN_BYTES = 200_000;
const bytes = (s: string) => new TextEncoder().encode(s).byteLength;

const marker = (n: number) => `…[${n} characters cut from the stored copy]`;
// Masked a little past the cut, and further to the end of the word or digit group there, so nothing straddling the cut is
// half-masked.
const SLACK = 64;
function cutAt(s: string, at: number): number {
	const limit = Math.min(s.length, at + 1024);
	while (at < limit) {
		if (!/\s/.test(s[at])) at++;
		else if (/\p{Nd}/u.test(s[at - 1] ?? "") && /\p{Nd}/u.test(s.slice(at, at + 5))) at++;
		else break;
	}
	return at;
}

// Every string stored is masked through one budget, so a turn masks and stores at most `max` characters, however large
// the request. Past the budget, text is cut with a marker.
export class Budget {
	// Tool calls stored in all, so many empty ones can't make a large span.
	calls = MAX_STORED_CALLS;
	// The turn's screen shows a password field, so what the agent types may be a password.
	typed = false;
	constructor(public left: number) {}

	text(s: string, cap = Infinity, json = false): string {
		if (!s) return s;
		const room = Math.max(0, Math.min(cap, this.left));
		this.left -= Math.min(s.length, room);
		const mask = (x: string) => (json ? maskJson(x, this.typed) : maskStored(x));
		if (s.length <= room) return mask(s);
		if (room === 0) return marker(s.length);
		return mask(s.slice(0, cutAt(s, room + SLACK))).slice(0, room) + marker(s.length - room);
	}
}

type Obj = Record<string, unknown>;
const isObj = (v: unknown): v is Obj => typeof v === "object" && v !== null && !Array.isArray(v);
const str = (v: unknown) => (typeof v === "string" ? v : "");

// The app shows a password field as "(password field)" on the screen.
function showsPassword(messages: unknown[]): boolean {
	return messages.some(
		(m) =>
			isObj(m) &&
			(Array.isArray(m.content) ? m.content : [m.content]).some((c) =>
				str(isObj(c) ? c.text : c).includes("(password field)"),
			),
	);
}

// About what a message costs the budget, without masking it.
function weight(m: unknown): number {
	if (!isObj(m)) return 0;
	let n = str(m.content).length + 16;
	if (Array.isArray(m.tool_calls))
		for (const c of m.tool_calls)
			if (isObj(c) && isObj(c.function))
				n += str(c.function.arguments).length + str(c.function.name).length;
	return n;
}

function storedCall(c: unknown, b: Budget): Obj {
	const f = isObj(c) && isObj(c.function) ? c.function : {};
	return {
		id: shortHash(isObj(c) ? str(c.id) : ""),
		type: "function",
		function: {
			name: b.text(str(f.name), 64),
			arguments: b.text(str(f.arguments), Infinity, true),
		},
	};
}

// The first MAX_CALLS_PER_MESSAGE calls of a message, while the turn's MAX_STORED_CALLS last; a count of the rest.
function storedCalls(calls: unknown[], b: Budget, out: Obj): void {
	const n = Math.max(0, Math.min(calls.length, MAX_CALLS_PER_MESSAGE, b.calls));
	b.calls -= n;
	out.tool_calls = calls.slice(0, n).map((c) => storedCall(c, b));
	if (calls.length > n) out.tool_calls_left_out = calls.length - n;
}

function storedMessage(m: unknown, b: Budget, cap = Infinity): Obj {
	if (!isObj(m)) return {};
	const out: Obj = {
		role: typeof m.role === "string" ? m.role.slice(0, 16) : undefined,
		content: typeof m.content === "string" ? b.text(m.content, cap) : null,
	};
	if (typeof m.tool_call_id === "string") out.tool_call_id = shortHash(m.tool_call_id);
	if (Array.isArray(m.tool_calls) && m.tool_calls.length) storedCalls(m.tool_calls, b, out);
	return out;
}

// The first message (the system prompt, cut to a quarter of the budget) and as many of the newest as fit; the newest is
// always kept, cut if it must be. A run's earlier turns already hold the ones left out, since each turn's request repeats
// the whole history.
export function storedMessages(messages: unknown[], b: Budget): Obj[] {
	if (messages.length === 0) return [];
	const first = storedMessage(messages[0], b, Math.floor(b.left / 4));
	let room = b.left;
	let from = messages.length;
	while (
		from > 1 &&
		messages.length - from < MAX_STORED_MESSAGES &&
		(from === messages.length || room - weight(messages[from - 1]) >= 0)
	)
		room -= weight(messages[--from]);
	const gap =
		from > 1
			? [
					{
						role: "system",
						content: `…[${from - 1} earlier messages left out of the stored copy; earlier turns of this run hold them]`,
					},
				]
			: [];
	return [first, ...gap, ...messages.slice(from).map((m) => storedMessage(m, b))];
}

// A schema whose masked text no longer parses (a masked key, a cut) is stored as that text, never dropping the turn.
function parsed(s: string): unknown {
	try {
		return JSON.parse(s);
	} catch {
		return s;
	}
}
function storedTools(tools: unknown, b: Budget): unknown {
	if (!Array.isArray(tools)) return undefined;
	const kept = tools.slice(0, MAX_STORED_TOOLS).map((t) => {
		const f = isObj(t) && isObj(t.function) ? t.function : {};
		const params = f.parameters === undefined ? "" : JSON.stringify(f.parameters);
		return {
			type: "function",
			function: {
				name: b.text(str(f.name), 64),
				description: b.text(str(f.description), 2_000),
				parameters: !params
					? undefined
					: params.length <= Math.min(4_000, b.left)
						? parsed(b.text(params, 4_000, true))
						: marker(params.length),
			},
		};
	});
	return tools.length > kept.length
		? [...kept, { left_out: `${tools.length - kept.length} more tools` }]
		: kept;
}

export type Turn = {
	install: string;
	who: string;
	session: string | undefined;
	labels: Labels;
	build: string;
	maxChars: number;
	body: Obj;
	start: number;
	end: number;
	status: number;
	whole: boolean;
	code?: string;
	error?: string;
	generation?: string;
	rec: TurnRecorder;
};

type Attr = { key: string; value: Obj };
function value(v: unknown): Obj {
	if (typeof v === "string") return { stringValue: v };
	if (typeof v === "boolean") return { boolValue: v };
	if (typeof v === "number")
		return Number.isInteger(v) ? { intValue: String(v) } : { doubleValue: v };
	if (Array.isArray(v)) return { arrayValue: { values: v.map(value) } };
	return { stringValue: JSON.stringify(v) };
}
const nanos = (ms: number) => `${Math.round(ms)}000000`;

// One OTLP/JSON request holding the turn as a Langfuse generation (https://langfuse.com/integrations/native/opentelemetry).
export function span(t: Turn, trace: string, chars = t.maxChars): string {
	const r = t.rec;
	const b = new Budget(chars);
	const sent = Array.isArray(t.body.messages) ? t.body.messages : [];
	b.typed = showsPassword(sent);
	// The reply first, since it is the turn's point; at most a quarter of the budget.
	const reply: Obj = {
		role: "assistant",
		content:
			r.text || r.cut ? b.text(r.text, Math.floor(chars / 4)) + (r.cut ? marker(r.cut) : "") : null,
	};
	if (r.calls.length)
		storedCalls(
			r.calls.map((c) => ({ id: c.id, function: { name: c.name, arguments: c.arguments } })),
			b,
			reply,
		);
	const err = t.error ?? r.error;
	const ok = t.status === 200 && t.whole && !err;
	const why = ok
		? undefined
		: b.text(
				err ??
					(t.status !== 200 ? `HTTP ${t.status}${t.code ? ` ${t.code}` : ""}` : "stream cut off"),
				500,
			);
	const messages = storedMessages(sent, b);
	const input = JSON.stringify({ messages, tools: storedTools(t.body.tools, b) });
	const { source, version, turn } = t.labels;
	const tags = [source && `source:${source}`, version && `version:${version}`, `build:${t.build}`];
	const a: [string, unknown][] = [
		["langfuse.observation.type", "generation"],
		["langfuse.trace.name", t.session ? "run" : "rule-check"],
		["langfuse.user.id", t.who],
		["langfuse.session.id", storedSession(t.session)],
		["langfuse.environment", t.build],
		["langfuse.release", version],
		["langfuse.trace.tags", tags.filter(Boolean)],
		["langfuse.trace.metadata.source", source],
		["langfuse.trace.metadata.app_version", version],
		["langfuse.trace.metadata.build", t.build],
		["langfuse.observation.metadata.turn", turn],
		// The provider, finish reason, generation id and model come from OpenRouter, not the client: cut, not masked.
		["langfuse.observation.metadata.provider", r.provider?.slice(0, 64)],
		["langfuse.observation.metadata.status", t.status],
		["langfuse.observation.metadata.finish_reason", r.finish?.slice(0, 32)],
		["langfuse.observation.metadata.whole", t.whole],
		["langfuse.observation.metadata.error", why],
		["langfuse.observation.metadata.generation_id", t.generation?.slice(0, 128)],
		["langfuse.observation.input", input],
		["langfuse.observation.output", JSON.stringify(reply)],
		["langfuse.observation.model.name", r.model?.slice(0, 128) || MODEL],
		[
			"langfuse.observation.model.parameters",
			JSON.stringify({ max_tokens: t.body.max_tokens, reasoning_effort: "none" }),
		],
		[
			"langfuse.observation.usage_details",
			r.usage?.prompt !== undefined
				? JSON.stringify({ input: r.usage.prompt, output: r.usage.completion ?? 0 })
				: undefined,
		],
		[
			"langfuse.observation.cost_details",
			r.usage?.cost !== undefined ? JSON.stringify({ total: r.usage.cost }) : undefined,
		],
		[
			"langfuse.observation.completion_start_time",
			r.firstAt !== undefined ? new Date(r.firstAt).toISOString() : undefined,
		],
		["langfuse.observation.level", ok ? "DEFAULT" : "ERROR"],
		["langfuse.observation.status_message", why],
	];
	const attributes: Attr[] = a
		.filter(([, v]) => v !== undefined && v !== null && v !== "")
		.map(([key, v]) => ({ key, value: value(v) }));
	return JSON.stringify({
		resourceSpans: [
			{
				resource: { attributes: [{ key: "service.name", value: { stringValue: "mitten-api" } }] },
				scopeSpans: [
					{
						scope: { name: "mitten-api" },
						spans: [
							{
								traceId: trace,
								spanId: hex(crypto.getRandomValues(new Uint8Array(8))),
								name: turn ? `turn-${turn}` : t.session ? "turn" : "rule-check",
								kind: 3,
								startTimeUnixNano: nanos(t.start),
								endTimeUnixNano: nanos(Math.max(t.end, t.start)),
								attributes,
								status: ok ? { code: 1 } : { code: 2, message: why },
							},
						],
					},
				],
			},
		],
	});
}

type Log = (o: Record<string, unknown>) => void;
const DAY_MS = 86_400_000;
const INDEX = "index";
// The day this isolate last put in the index, and when, so a turn usually costs one Durable Object call, not two. It is
// written again every hour, in case the sweep has since taken the day out.
const indexed = { day: "", at: 0 };

// Records the trace id under the day it was first seen (and that day in the index of pending days), so the sweep can
// delete it by id, then exports the turn. A turn whose id couldn't be recorded isn't exported, so nothing is stored that
// the sweep can't find.
export async function exportTurn(
	lf: Langfuse,
	log: DurableObjectNamespace<TraceLog>,
	t: Turn,
	say: Log,
): Promise<void> {
	try {
		const trace = await traceId(t.install, t.session);
		let body = span(t, trace);
		for (let chars = t.maxChars; bytes(body) > MAX_SPAN_BYTES && chars > 0;) {
			chars = chars > 3_000 ? Math.floor(chars / 3) : 0;
			body = span(t, trace, chars);
		}
		if (bytes(body) > MAX_SPAN_BYTES) body = span({ ...t, body: {} }, trace, 0);
		const day = today(t.start);
		const now = Date.now();
		if (indexed.day !== day || now - indexed.at > 3_600_000) {
			await log.get(log.idFromName(INDEX)).add(day);
			indexed.day = day;
			indexed.at = now;
		}
		await log.get(log.idFromName(day)).add(trace);
		const r = await fetch(`${lf.host}/api/public/otel/v1/traces`, {
			method: "POST",
			headers: {
				Authorization: lf.auth,
				"Content-Type": "application/json",
				"x-langfuse-ingestion-version": "4",
			},
			body,
			signal: AbortSignal.timeout(10_000),
		});
		const answer = r.ok ? await r.text() : (await r.body?.cancel(), "");
		const rejected = r.ok ? Number(/"rejectedSpans"\s*:\s*"?(\d+)/.exec(answer)?.[1] ?? 0) : 0;
		if (!r.ok || rejected > 0)
			say({ at: "trace", install: t.who, status: r.status, ...(rejected ? { rejected } : {}) });
	} catch (e) {
		say({ at: "trace", install: t.who, error: e instanceof Error ? e.name : "unknown" });
	}
}

// One object per UTC day holds the trace ids first seen that day; the object named "index" holds the days still pending.
export class TraceLog extends DurableObject {
	add(key: string): void {
		if (this.ctx.storage.kv.get(key) === undefined) this.ctx.storage.kv.put(key, 1);
	}

	take(limit: number): string[] {
		return Array.from(this.ctx.storage.kv.list({ limit }), ([k]) => k);
	}

	count(): number {
		let n = 0;
		for (const _ of this.ctx.storage.kv.list()) n++;
		return n;
	}

	// What is left after dropping these keys; an object left empty is cleared.
	async drop(keys: string[]): Promise<number> {
		for (const k of keys) this.ctx.storage.kv.delete(k);
		const left = this.count();
		if (left === 0) await this.ctx.storage.deleteAll();
		return left;
	}
}

const BATCH = 1000;
// Durable Object calls and fetches together, under the free plan's 50 subrequests an invocation.
const MAX_CALLS = 45;

// The daily sweep: every pending day at least `keep` days old, oldest first, is deleted from Langfuse by id, in batches,
// until the day is empty or the sweep has used its subrequests. An id is forgotten only once Langfuse accepted its deletion.
// Langfuse queues the deletion without looking the ids up, so ids it never stored (an export that failed still records
// its id) are accepted with a 200 like any others (web/src/pages/api/public/traces/index.ts, traceDeletionProcessor.ts).
// Any other answer, 404 included (a wrong host or path), keeps the ids and is logged as an error.
export async function sweep(
	lf: Langfuse | undefined,
	log: DurableObjectNamespace<TraceLog>,
	now: number,
	keep: number,
	say: Log,
): Promise<void> {
	const due = today(now - keep * DAY_MS);
	const late = today(now - (keep + 1) * DAY_MS);
	let deleted = 0;
	let batches = 0;
	let calls = 0;
	let status: number | undefined;
	let error: string | undefined;
	let pending: string[] = [];
	const left: Record<string, number> = {};
	try {
		const index = log.get(log.idFromName(INDEX));
		pending = (await index.take(10_000)).filter((d) => d <= due);
		calls++;
		if (lf)
			days: for (const day of pending) {
				const stub = log.get(log.idFromName(day));
				for (;;) {
					if (calls + 4 > MAX_CALLS) break days;
					const ids = await stub.take(BATCH);
					calls++;
					if (ids.length === 0) {
						left[day] = 0;
						break;
					}
					const r = await fetch(`${lf.host}/api/public/traces`, {
						method: "DELETE",
						headers: { Authorization: lf.auth, "Content-Type": "application/json" },
						body: JSON.stringify({ traceIds: ids }),
						signal: AbortSignal.timeout(20_000),
					});
					calls++;
					await r.body?.cancel();
					if (!r.ok) {
						status = r.status;
						break days;
					}
					batches++;
					deleted += ids.length;
					left[day] = await stub.drop(ids);
					calls++;
					if (left[day] === 0) break;
				}
				if (left[day] === 0) {
					await index.drop([day]);
					calls++;
				}
			}
		for (const day of pending)
			if (left[day] === undefined && calls < MAX_CALLS) {
				left[day] = await log.get(log.idFromName(day)).count();
				calls++;
			}
	} catch (e) {
		error = e instanceof Error ? e.name : "unknown";
	}
	const remaining = pending.filter((d) => left[d] !== 0);
	const overdue = remaining.filter((d) => d <= late);
	const failed = !lf || status !== undefined || error !== undefined;
	say({
		at: "sweep",
		level:
			overdue.length > 0 || status !== undefined || error !== undefined
				? "error"
				: failed
					? "warn"
					: "info",
		...(lf ? {} : { skipped: "no Langfuse keys" }),
		keep_days: keep,
		deleted,
		batches,
		remaining_days: remaining.length,
		remaining_ids: remaining.reduce((n, d) => n + (left[d] ?? 0), 0),
		unknown_days: remaining.filter((d) => left[d] === undefined).length,
		overdue_days: overdue.length,
		oldest: remaining[0],
		status,
		error,
	});
}
