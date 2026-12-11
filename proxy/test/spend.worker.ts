// The Worker as spend.system.ts runs it on @anomaly/tear-cloudflare, which has no ctx.exports or rate-limit bindings.
// POST /__hangup/<turn> is the client of the request sent with that x-turn going away before its answer; it answers,
// once the turn's work is done, with the status that client would have seen.
import worker, { MeterObject } from "../src/index.ts";

export { MeterObject };

const open = { limit: async () => ({ success: true }) };
const turns = new Map<
	string,
	{ hang: () => void; answer: Promise<Response>; work: Promise<unknown>[] }
>();

export default {
	async fetch(req: Request, env: Record<string, unknown>, ctx: ExecutionContext) {
		const path = new URL(req.url).pathname;
		if (path.startsWith("/__hangup/")) {
			const t = turns.get(path.slice(10));
			if (!t) return Response.json({ hung: false });
			t.hang();
			const { status } = await t.answer;
			await Promise.all(t.work);
			return Response.json({ hung: true, status });
		}
		const id = req.headers.get("x-turn") ?? "";
		const work: Promise<unknown>[] = [];
		let hang!: () => void;
		const gone = new Promise<null>((ok) => (hang = () => ok(null)));
		const answer = worker.fetch(
			req as Parameters<typeof worker.fetch>[0],
			{ ...env, CHAT_LIMIT: open, MINT_LIMIT: open } as unknown as Cloudflare.Env,
			{
				waitUntil: (p: Promise<unknown>) => {
					work.push(p.catch(() => {}));
					ctx.waitUntil(p);
				},
				exports: { MeterObject: env.METER },
			} as unknown as ExecutionContext,
		);
		turns.set(id, { hang, answer, work });
		const res = await Promise.race([answer, gone]);
		if (res) {
			turns.delete(id);
			return res;
		}
		ctx.waitUntil(answer.then((r) => r.body?.cancel()));
		return new Response(null, { status: 499 });
	},
};
