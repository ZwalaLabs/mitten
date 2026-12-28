import { DurableObject } from "cloudflare:workers";

// Daily spend per key (an install, or "global"), in US dollars, resetting at 00:00 UTC.
// The request path sees only this interface, so the store behind it can change without touching the proxy.
// Any replacement store must be strongly consistent per key (not Workers KV), or concurrent calls overrun the cap.
export interface Meter {
	// Holds `amount` against the key's budget when today's spend and live holds are under `cap`; a refusal holds nothing.
	// Holds make concurrent calls count before they finish, so a key can overshoot its cap by about one call at most.
	// A session admitted under the cap earlier today may go on past it, up to `session.hardCap`, so a task never stops
	// half-way because of the cap; new sessions are refused once the cap is reached.
	allow(key: string, cap: number, amount: number, session?: Session): Promise<Verdict>;
	// Settles a hold from allow: releases it and adds what the call really cost to today.
	charge(key: string, hold: Hold, cost: number): Promise<void>;
}

export type Hold = { id: string; day: string };
export type Session = { id: string; hardCap: number };
export type Verdict = { ok: true; hold: Hold } | { ok: false; spent: number; resetsAt: string };

// A hold nobody settles counts as spent after this; a model call ends well within it. Cloudflare cancels a request 30 seconds
// after its client hangs up, waitUntil or not, and the upstream may bill it all the same.
export const HOLD_TTL_MS = 5 * 60_000;

export const today = (now = Date.now()) => new Date(now).toISOString().slice(0, 10);

export function nextReset(now = Date.now()): string {
	const d = new Date(now);
	return new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate() + 1)).toISOString();
}

// holds maps a hold id to [amount, when it was taken]; sessions are the ones admitted today, oldest first.
type Day = {
	day: string;
	spent: number;
	holds: Record<string, [number, number]>;
	sessions: string[];
};
const MAX_SESSIONS = 500;

// One object per key. Its methods are synchronous over the SQLite-backed KV API, so each check-and-hold is atomic.
// `now` is a parameter only so tests can move the clock.
export class MeterObject extends DurableObject {
	private load(now: number): Day {
		const d = this.ctx.storage.kv.get<Day>("day");
		if (!d || d.day !== today(now)) return { day: today(now), spent: 0, holds: {}, sessions: [] };
		d.holds ??= {};
		d.sessions ??= [];
		for (const [id, [amount, at]] of Object.entries(d.holds))
			if (now - at > HOLD_TTL_MS) {
				d.spent += amount;
				delete d.holds[id];
			}
		return d;
	}

	// A refusal writes nothing, so a client that keeps asking past its cap costs reads only.
	allow(cap: number, amount: number, session?: Session, now = Date.now()): Verdict {
		const d = this.load(now);
		const held = Object.values(d.holds).reduce((sum, [a]) => sum + a, 0);
		const started = session !== undefined && d.sessions.includes(session.id);
		if (d.spent + held >= (started ? session!.hardCap : cap))
			return { ok: false, spent: d.spent, resetsAt: nextReset(now) };
		if (session && !started) d.sessions = [...d.sessions, session.id].slice(-MAX_SESSIONS);
		const id = crypto.randomUUID();
		d.holds[id] = [amount, now];
		this.ctx.storage.kv.put("day", d);
		return { ok: true, hold: { id, day: d.day } };
	}

	// A hold taken before midnight UTC went with its day, so only the cost lands on today.
	charge(hold: Hold, cost: number, now = Date.now()): void {
		const d = this.load(now);
		if (hold.day === d.day) delete d.holds[hold.id];
		d.spent += Math.max(0, cost);
		this.ctx.storage.kv.put("day", d);
	}
}

export class DurableObjectMeter implements Meter {
	constructor(private readonly ns: DurableObjectNamespace<MeterObject>) {}

	private stub(key: string) {
		return this.ns.get(this.ns.idFromName(key));
	}

	allow(key: string, cap: number, amount: number, session?: Session): Promise<Verdict> {
		return this.stub(key).allow(cap, amount, session) as Promise<Verdict>;
	}

	async charge(key: string, hold: Hold, cost: number): Promise<void> {
		await this.stub(key).charge(hold, cost);
	}
}
