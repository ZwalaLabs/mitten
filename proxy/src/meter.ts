import { DurableObject } from "cloudflare:workers";

// Daily spend per key (an install, a network, or everyone), in US dollars, resetting at 00:00 UTC.
// The request path sees only this interface, so the store behind it can change without touching the proxy.
// Any replacement store must be strongly consistent per key (not Workers KV), or concurrent calls overrun the cap.
export interface Meter {
	// Holds `amount` against the key's budget when today's spend and live holds are under `cap`; a refusal holds nothing.
	// Holds make concurrent calls count before they finish, so a key can overshoot its cap by about one call at most.
	// A run that started today may go on past it, up to `run.top`, so a task never stops half-way because of the cap; new
	// runs are refused once the cap is reached. No run's hold goes past `run.top`.
	allow(key: string, cap: number, amount: number, run?: Run): Promise<Verdict>;
	// Settles a hold from allow: releases it and adds what the call really cost to today.
	charge(key: string, hold: Hold, cost: number): Promise<void>;
}

export type Hold = { id: string; day: string; run?: string };
// The install's own meter knows which runs have started, so the others are told by `started`. A call without an id, like a
// search or a check, counts as part of the run going on.
export type Run = { id?: string; top: number; started?: boolean };
// busy: only money held for calls still running is in the way, so there is room again in seconds or minutes.
export type Verdict =
	| { ok: true; hold: Hold; started: boolean }
	| { ok: false; busy: boolean; spent: number; resetsAt: string };

// A hold nobody settles counts as spent after this; a model call ends well within it. Cloudflare cancels a request 30 seconds
// after its client hangs up, waitUntil or not, and the upstream may bill it all the same.
export const HOLD_TTL_MS = 5 * 60_000;

// How long after a model turn a call without an id still belongs to its run: a question to the user waits 5 minutes.
export const RUN_MS = 10 * 60_000;
const DAY_MS = 86_400_000;

export const today = (now = Date.now()) => new Date(now).toISOString().slice(0, 10);

export function nextReset(now = Date.now()): string {
	const d = new Date(now);
	return new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate() + 1)).toISOString();
}

// holds maps a hold id to [amount, when it was taken]; runs are the ones charged for a turn today, oldest first, and ranAt
// is the last such turn.
type Day = {
	day: string;
	spent: number;
	holds: Record<string, [number, number]>;
	runs: string[];
	ranAt: number;
};
const MAX_RUNS = 500;

// One object per key. Its methods are synchronous over the SQLite-backed KV API, so each check-and-hold is atomic.
// `now` is a parameter only so tests can move the clock.
export class MeterObject extends DurableObject {
	private load(now: number): Day {
		const d = this.ctx.storage.kv.get<Day>("day");
		if (!d || d.day !== today(now))
			return { day: today(now), spent: 0, holds: {}, runs: [], ranAt: -Infinity };
		d.runs ??= [];
		d.ranAt ??= -Infinity;
		for (const [id, [amount, at]] of Object.entries(d.holds))
			if (now - at > HOLD_TTL_MS) {
				d.spent += amount;
				delete d.holds[id];
			}
		return d;
	}

	private save(d: Day): void {
		// Fires a day after the first write of the last day used, when nothing in it counts any more.
		if (this.ctx.storage.kv.get<Day>("day")?.day !== d.day)
			void this.ctx.storage.setAlarm(Date.now() + DAY_MS);
		this.ctx.storage.kv.put("day", d);
	}

	async alarm(): Promise<void> {
		await this.ctx.storage.deleteAll();
	}

	// A refusal writes nothing, so a client that keeps asking past its cap costs reads only.
	allow(cap: number, amount: number, run?: Run, now = Date.now()): Verdict {
		const d = this.load(now);
		const held = Object.values(d.holds).reduce((sum, [a]) => sum + a, 0);
		const started =
			run !== undefined &&
			(run.started ?? (run.id ? d.runs.includes(run.id) : now - d.ranAt < RUN_MS));
		const top = run?.top ?? Infinity;
		const fits = (used: number) => used < (started ? top : cap) && used + amount <= top;
		if (!fits(d.spent + held))
			return { ok: false, busy: fits(d.spent), spent: d.spent, resetsAt: nextReset(now) };
		const id = crypto.randomUUID();
		d.holds[id] = [amount, now];
		this.save(d);
		// Only the install's own meter needs the ids of its runs; everyone's and a network's keep just the money.
		const own = run?.started === undefined ? run?.id : undefined;
		return { ok: true, hold: { id, day: d.day, run: own }, started };
	}

	// A hold taken before midnight UTC went with its day, so only the cost lands on today. A run has started once a turn of it
	// was paid for, not when this meter let it in: another one may still have refused it.
	charge(hold: Hold, cost: number, now = Date.now()): void {
		const d = this.load(now);
		if (hold.day === d.day) delete d.holds[hold.id];
		d.spent += Math.max(0, cost);
		if (hold.run && cost > 0) {
			if (!d.runs.includes(hold.run)) d.runs = [...d.runs, hold.run].slice(-MAX_RUNS);
			d.ranAt = now;
		}
		this.save(d);
	}
}

export class DurableObjectMeter implements Meter {
	constructor(private readonly ns: DurableObjectNamespace<MeterObject>) {}

	private stub(key: string) {
		return this.ns.get(this.ns.idFromName(key));
	}

	allow(key: string, cap: number, amount: number, run?: Run): Promise<Verdict> {
		return this.stub(key).allow(cap, amount, run) as Promise<Verdict>;
	}

	async charge(key: string, hold: Hold, cost: number): Promise<void> {
		await this.stub(key).charge(hold, cost);
	}
}
