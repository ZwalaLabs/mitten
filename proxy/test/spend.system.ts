import { plugin } from "bun";
import { cloudflare } from "@anomaly/tear-cloudflare";
import {
	assert,
	choice,
	g,
	generated,
	knownBug,
	reply,
	test,
	type Choice,
	type ServicePart,
	type World,
} from "@anomaly/tear/mbt";
import { holdFor, upstreamBody } from "../src/chat.ts";

// tear-cloudflare has neither cloudflare:workers nor the synchronous ctx.storage.kv; this stands in for both over the
// object's own SQLite, as workerd's kv is.
plugin({
	name: "cloudflare-workers",
	setup(build) {
		build.module("cloudflare:workers", () => ({
			loader: "object",
			exports: {
				DurableObject: class {
					ctx: any;
					env: unknown;
					constructor(ctx: any, env: unknown) {
						this.ctx = ctx;
						this.env = env;
						const sql = () => ctx.storage.sql;
						sql().exec(
							"create table if not exists _cf_KV (key text primary key, value text not null)",
						);
						ctx.storage.kv = {
							get: (k: string) => {
								const row = sql().exec("select value from _cf_KV where key = ?", k).toArray()[0];
								return row ? JSON.parse(row.value) : undefined;
							},
							put: (k: string, v: unknown) =>
								void sql().exec(
									"insert into _cf_KV (key, value) values (?, ?) on conflict(key) do update set value = excluded.value",
									k,
									JSON.stringify(v),
								),
						};
					}
				},
			},
		}));
	},
});

const SECRET = "tear-token-secret";
const CAP = 0.01;
const HARD_CAP = 2 * CAP;
const GLOBAL = 0.025;
const MAX_TOKENS = 1024;
const TTL_MS = 5 * 60_000;
const DAY_MS = 86_400_000;
const EPS = 1e-12;
const WHO = ["A", "B", "C"] as const;
const SIZES = [0, 3_000, 30_000] as const;

const enc = new TextEncoder();
const hmac = await crypto.subtle.importKey(
	"raw",
	enc.encode(SECRET),
	{ name: "HMAC", hash: "SHA-256" },
	false,
	["sign"],
);
const TOKENS: Record<string, string> = {};
for (const w of WHO) {
	const id = w.repeat(22);
	const sig = new Uint8Array(await crypto.subtle.sign("HMAC", hmac, enc.encode(`mt1.${id}`)));
	TOKENS[w] = `mt1.${id}.${Buffer.from(sig).toString("base64url")}`;
}

export const worker = cloudflare({
	main: new URL("./spend.worker.ts", import.meta.url),
	bindings: [{ name: "METER", className: "MeterObject" }],
	env: ({ urls }) => ({
		TOKEN_SECRET: SECRET,
		OPENROUTER_KEY: "sk-or-v1-tear",
		UPSTREAM_URL: urls["openrouter"] ?? "",
		DAILY_CAP_USD: String(CAP),
		GLOBAL_DAILY_USD: String(GLOBAL),
		MAX_TOKENS: String(MAX_TOKENS),
		UPSTREAM_DEADLINE_MS: "240000",
		HOLD_PRICE_IN_PER_M: "1",
		HOLD_PRICE_OUT_PER_M: "4",
	}),
	observe: (node, cf) => {
		if (!node.startsWith("do:MeterObject/")) return {};
		const row = cf.storageFile(node).sql`select value from _cf_KV where key = 'day'`[0] as
			| { value: string }
			| undefined;
		return row ? JSON.parse(row.value) : null;
	},
});

type Send = "usage" | "tokens" | "partial" | "error" | "credits" | "cut";
type Env =
	| { kind: "advance"; by: { ms: number } }
	| { kind: "hold" | "release" | "cut"; link: string }
	| { kind: "evict"; node: string };
type Act =
	| { worker: { start: { who: string; session: string; size: number } } | { hangup: string } }
	| { openrouter: { call: string; send: Send; frac: number } }
	| { env: Env };

type Turn = {
	id: string;
	who: string;
	amount: number;
	from: string;
	hung?: boolean;
	status?: number;
	cost?: number;
	day?: string;
};
type State = { turns: Turn[]; held: string[]; cut: string[] };
type Day = { day: string; spent: number; holds: Record<string, [number, number]> } | null;

type Seen = Pick<World, "nowNs" | "snapshots" | "calls">;
const nowMs = (w: Seen) => Number(w.nowNs / 1_000_000n);
const today = (ms: number) => new Date(ms).toISOString().slice(0, 10);
const meter = (w: Seen, key: string) => w.snapshots[`do:MeterObject/${key}`] as Day | undefined;
const turnOf = (body: unknown) =>
	(body as any)?.messages?.[0]?.content?.split(" ")[0] as string | undefined;
const finished = (w: Seen, t: Turn) =>
	t.status !== undefined && !w.calls.some((c) => turnOf(c.body) === t.id);

// What index.ts and TurnRecorder.cost promise to charge for a turn once it has ended: OpenRouter's cost, else its tokens
// at the hold prices, else the whole hold; nothing for a refusal, a failed call or a meter error (500 with no upstream
// answer). A call the deadline cut is held whole.
const owed = (t: Turn) => t.cost ?? (t.status === 429 || t.status === 500 ? 0 : t.amount);

const sse = (...events: unknown[]) =>
	": OPENROUTER PROCESSING\n\n" +
	events.map((e) => `data: ${typeof e === "string" ? e : JSON.stringify(e)}\n\n`).join("");
const delta = {
	id: "gen-1",
	provider: "Morph",
	choices: [{ index: 0, delta: { role: "assistant", content: "hi" } }],
};
const stop = {
	id: "gen-1",
	provider: "Morph",
	choices: [{ index: 0, delta: {}, finish_reason: "stop" }],
};

function answer(t: Turn, send: Send, frac: number): [ServicePart, number] {
	const stream = (text: string): ServicePart => ({
		status: 200,
		text,
		headers: { "content-type": "text/event-stream" },
	});
	const usage = (u: object) => stream(sse(delta, stop, { choices: [], usage: u }, "[DONE]"));
	switch (send) {
		case "usage":
			return [
				usage({ prompt_tokens: 900, completion_tokens: 40, cost: t.amount * frac }),
				t.amount * frac,
			];
		case "tokens":
			return [usage({ prompt_tokens: 2000, completion_tokens: 100 }), (2000 * 1 + 100 * 4) / 1e6];
		case "partial":
			return [stream(sse(delta)), t.amount];
		case "error":
			return [reply.json(500, { error: { message: "provider error" } }), 0];
		case "credits":
			return [reply.json(402, { error: { message: "insufficient credits" } }), 0];
		case "cut":
			return [reply.cut(), 0];
	}
}

export default test<Act, State>({
	id: "spend-limit",
	description:
		"per-install daily caps, the global ceiling and hold settlement through the real Worker and MeterObject",
	maxSteps: 40,
	allowPending: true,
	hosts: { worker },
	links: { worker: ["do:MeterObject/*", "openrouter"] },
	services: ["openrouter"],
	state: () => ({ turns: [], held: [], cut: [] }),

	choices(w) {
		const s = w.state;
		const out: Choice<Act>[] = [
			generated(
				"start",
				g.object({
					worker: g.object({
						start: g.object({
							who: g.element(WHO),
							session: g.element(["s1", "s2", "s3"]),
							size: g.element(SIZES),
						}),
					}),
				}),
				4,
			),
		];
		const live = s.turns.filter((t) => !finished(w, t));
		const toMidnight = DAY_MS - (nowMs(w) % DAY_MS);
		if (s.held.length === 0) {
			out.push(choice({ env: { kind: "advance", by: { ms: 60_000 } } }));
			out.push(
				choice({ env: { kind: "advance", by: { ms: 2_000 } } }, toMidnight <= 5_000 ? 4 : 1),
			);
			if (live.length === 0 && toMidnight > 3_000)
				out.push(choice({ env: { kind: "advance", by: { ms: toMidnight - 3_000 } } }));
		}
		const calls = w.calls.map((c) => c.id);
		if (calls.length > 0)
			out.push(
				generated(
					"answer",
					g.object({
						openrouter: g.object({
							call: g.element(calls),
							send: g.frequency<Send>(
								[6, g.constant("usage")],
								[1, g.constant("tokens")],
								[2, g.constant("partial")],
								[1, g.constant("error")],
								[1, g.constant("credits")],
								[1, g.constant("cut")],
							),
							frac: g.element([0, 0.3, 1]),
						}),
					}),
					4,
				),
			);
		const hangable = s.turns.filter((t) => t.status === undefined && !t.hung).map((t) => t.id);
		if (hangable.length > 0)
			out.push(
				generated("hangup", g.object({ worker: g.object({ hangup: g.element(hangable) }) })),
			);
		const meters = ["global", ...WHO.map((x) => x.repeat(22))].filter(
			(k) => meter(w, k) !== undefined,
		);
		const link = (k: string) => `worker>do:MeterObject/${k}`;
		const free = meters.filter((k) => !s.held.includes(k)).map(link);
		if (free.length > 0)
			out.push(
				generated(
					"hold",
					g.object({ env: g.object({ kind: "hold" as const, link: g.element(free) }) }),
				),
			);
		if (s.held.length > 0)
			out.push(
				generated(
					"release",
					g.object({
						env: g.object({ kind: "release" as const, link: g.element(s.held.map(link)) }),
					}),
					2,
				),
			);
		// tear-cloudflare 0.3.1 fails with a protocol error when a cut meets another held link (worker/N has no connection).
		if (s.held.length === 1)
			out.push(
				generated(
					"cut",
					g.object({ env: g.object({ kind: "cut" as const, link: g.element(s.held.map(link)) }) }),
				),
			);
		if (live.length === 0 && s.held.length === 0 && meters.length > 0)
			out.push(
				generated(
					"evict",
					g.object({
						env: g.object({
							kind: "evict" as const,
							node: g.element(meters.map((k) => `do:MeterObject/${k}`)),
						}),
					}),
				),
			);
		return out;
	},

	act(w, a) {
		const s = w.state;
		if (s.held.length === 0)
			for (const t of s.turns) if (t.day === undefined && finished(w, t)) t.day = today(nowMs(w));
		if ("worker" in a && "start" in a.worker) {
			const { start } = a.worker;
			const id = `t${s.turns.length + 1}`;
			const b = {
				messages: [{ role: "user", content: `${id} ${"x".repeat(start.size)}` }],
				session_id: start.session,
			};
			const shaped = upstreamBody(b, MAX_TOKENS, { prompt: 1, completion: 4 }) as { body: unknown };
			const amount = holdFor(enc.encode(JSON.stringify(shaped.body)).byteLength, MAX_TOKENS, 1, 4);
			s.turns.push({ id, who: start.who, amount, from: today(nowMs(w)) });
			w.hosts.worker.send({
				method: "POST",
				path: "/v1/chat/completions",
				headers: { Authorization: `Bearer ${TOKENS[start.who]}`, "x-turn": id },
				body: b,
			});
		} else if ("worker" in a && "hangup" in a.worker) {
			w.hosts.worker.send({ method: "POST", path: `/__hangup/${a.worker.hangup}` });
		} else if ("openrouter" in a) {
			const call = w.calls.find((c) => c.id === a.openrouter.call)!;
			const t = s.turns.find((x) => x.id === turnOf(call.body))!;
			const [res, cost] = answer(t, a.openrouter.send, a.openrouter.frac);
			t.cost = cost;
			w.services.openrouter.reply(call.id, res);
		} else if ("env" in a) {
			const e = a.env;
			if (e.kind === "advance") w.env.advance(e.by.ms);
			else if (e.kind === "evict") w.env.evict(e.node);
			else {
				const k = e.link.split("/")[1];
				if (e.kind === "cut") {
					s.cut = [...s.cut, k];
					w.env.cut(e.link);
				} else {
					s.held = e.kind === "hold" ? [...s.held, k] : s.held.filter((x) => x !== k);
					if (e.kind === "hold") w.env.hold(e.link);
					else w.env.release(e.link);
				}
			}
		}
	},

	reply(w, sent, value) {
		const req = sent.action as { path: string; headers?: Record<string, string> };
		const hangup = req.path.startsWith("/__hangup/");
		const t = w.state.turns.find(
			(x) => x.id === (hangup ? req.path.slice(10) : req.headers?.["x-turn"]),
		);
		if (!t) return;
		const r = hangup
			? { status: (value as any).body.status as number, body: undefined }
			: (value as { status: number; body: any });
		if (hangup && !(value as any).body.hung) return;
		if (r.status === 499) {
			t.hung = true;
			return;
		}
		t.status = r.status;
		assert(
			[200, 429, 500, 502, 503].includes(r.status),
			"known-status",
			`${t.id} answered ${r.status}`,
		);
		if (r.status === 429 && !hangup)
			assert(
				["daily_limit", "global_limit"].includes(r.body?.error?.code),
				"limit-code",
				JSON.stringify(r.body),
			);
	},

	check(w) {
		const now = nowMs(w);
		const day = today(now);
		const ended = w.state.turns
			.filter((t) => finished(w, t))
			.map((t) => ({ ...t, day: t.day ?? day }));
		const idle = ended.length === w.state.turns.length;
		const maxHold = Math.max(0, ...w.state.turns.map((t) => t.amount));
		const keys: [string, string | undefined, number][] = [
			["global", undefined, GLOBAL],
			...WHO.map((x): [string, string, number] => [x.repeat(22), x, HARD_CAP]),
		];
		for (const [key, who, limit] of keys) {
			const m = meter(w, key);
			if (!m) continue;
			const held = Object.values(m.holds)
				.filter(([, at]) => now - at <= TTL_MS)
				.reduce((n, [a]) => n + a, 0);
			const mine = w.state.turns.filter((t) => who === undefined || t.who === who);
			// meter.ts: a hold taken before midnight isn't counted on the new day, where its cost lands.
			const carried = mine
				.filter((t) => t.from < m.day && (t.day ?? day) === m.day)
				.reduce((n, t) => n + t.amount, 0);
			assert(
				m.spent + held <= limit + maxHold + carried + EPS,
				"cap",
				`${key} ${m.day}: spent ${m.spent} + held ${held} is over ${limit} + one call (${maxHold}) + ${carried} carried from the day before`,
			);
			if (w.state.held.length > 0) continue;
			const owes = ended
				.filter((t) => t.day === m.day && (who === undefined || t.who === who))
				.reduce((n, t) => n + owed(t), 0);
			const released = !(idle && m.day === day) || Object.keys(m.holds).length === 0;
			if (w.state.cut.includes(key) && (!released || Math.abs(m.spent - owes) >= EPS))
				knownBug("charge-lost-when-meter-call-fails");
			assert(
				Math.abs(m.spent - owes) < EPS,
				"ledger",
				`${key} ${m.day}: spent ${m.spent}, its ended turns owe ${owes}`,
			);
			assert(
				released,
				"holds-released",
				`${key} keeps ${Object.keys(m.holds).length} hold(s) with no turn in flight`,
			);
		}
	},
});
