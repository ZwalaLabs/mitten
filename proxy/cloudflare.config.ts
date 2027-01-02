import { bindings, defineConfig, exports, triggers } from "cf/config";
import * as entrypoint from "./src/index.ts" with { type: "cf-worker" };

// `--mode dev` is the second Worker, mitten-api-dev at api-dev.askmitten.com, with its own budgets and lower caps.
// `--mode fake` is that dev Worker with upstream calls sent to scripts/fake-provider.js on this machine (README, "Run it locally").
// Never deploy it: its model calls and traces go to 127.0.0.1. ./deploy.sh deploys the other two.
export default defineConfig(({ mode }) => {
	const dev = mode === "dev" || mode === "fake";
	return {
		worker: {
			name: dev ? "mitten-api-dev" : "mitten-api",
			compatibilityDate: "2026-11-27",
			entrypoint,
			// The workers.dev URLs answer too, with the same token checks; workersDev: false would turn them off.
			domains: [dev ? "api-dev.askmitten.com" : "api.askmitten.com"],
			// Invocation logs carry request headers, bearer included, so only the Worker's own redacted lines are kept.
			observability: { enabled: true, logs: { enabled: true, invocationLogs: false } },
			exports: {
				MeterObject: exports.durableObject({ storage: "sqlite" }),
				TraceLog: exports.durableObject({ storage: "sqlite" }),
			},
			// On a paid plan, a CPU limit stops one pathological request from running long: masking the worst 1 MB request
			// measured took about 25 ms. The free plan's 10 ms limit can't be changed, and a deploy with this
			// set may be refused there.
			// limits: { cpuMs: 1_000 },
			// Deletes stored traces as they reach TRACE_KEEP_DAYS (src/trace.ts).
			triggers: [triggers.scheduled({ schedule: "17 3 * * *" })],
			// LANGFUSE_PUBLIC_KEY and LANGFUSE_SECRET_KEY are secrets too, but declared only for `--mode fake`: cf deploy refuses
			// to deploy while a declared secret is unset, and the Worker must deploy, with tracing off, before they exist. Local
			// dev reads only declared secrets from .dev.vars, and only warns when one is missing.
			env: {
				// On its OpenRouter account keep Input & Output Logging and Broadcast off: either copies users' prompts elsewhere. A
				// credit limit on the key is the last backstop on spend.
				OPENROUTER_KEY: bindings.secret(),
				// Changing it makes every install mint a new token, and with it start a fresh daily allowance.
				TOKEN_SECRET: bindings.secret(),
				...(mode === "fake"
					? { LANGFUSE_PUBLIC_KEY: bindings.secret(), LANGFUSE_SECRET_KEY: bindings.secret() }
					: {}),
				// Rate-limit counters are shared by namespace id across Workers, so dev has its own.
				// Per network. The spending limits hold a greedy one, so this leaves room for a crowd on one carrier's address.
				MINT_LIMIT: bindings.rateLimit({
					namespace: dev ? "8011" : "8001",
					simple: { limit: 60, period: 60 },
				}),
				// Per install; a run makes at most about one model call a second.
				CHAT_LIMIT: bindings.rateLimit({
					namespace: dev ? "8012" : "8002",
					simple: { limit: 120, period: 60 },
				}),
				UPSTREAM_URL: bindings.text(
					mode === "fake" ? "http://127.0.0.1:8799/v1" : "https://openrouter.ai/api/v1",
				),
				// Each install's day. 2,083 eval runs cost $0.002 on average, reading a chat costs $0.003 and a 10-minute call $0.04.
				// dev is our own test phones, so one may use the whole dev total.
				DAILY_CAP_USD: bindings.text(dev ? "15" : "1"),
				// The part of it recorded calls may use, about two hours of them, so tasks keep the rest.
				CALLS_CAP_USD: bindings.text(dev ? "5" : "0.5"),
				// Everyone's day. A sideloaded app can't prove it is genuine, so anyone can mint tokens and a reinstall gets a fresh allowance; this bounds all of it.
				GLOBAL_DAILY_USD: bindings.text(dev ? "15" : "50"),
				// The part of that total recorded calls may use, so tasks always keep the rest.
				CALLS_DAILY_USD: bindings.text(dev ? "5" : "10"),
				// The part of everyone's day, and of its calls, that one IPv4 address may use: $20 and $4. A mobile carrier or an office
				// puts many people behind one, and this is 200 of them at $0.10 each.
				NETWORK_SHARE: bindings.text(dev ? "1" : "0.4"),
				// The same for an IPv6 /64, $5 and $1: that is one phone, home or office network, never a carrier's crowd.
				NETWORK_SHARE_V6: bindings.text(dev ? "1" : "0.1"),
				// Runs that have started may take everyone's day, or a network's, to this multiple of it, so a day stops at $55.
				FINISH_ROOM: bindings.text("1.1"),
				MAX_TOKENS: bindings.text("1024"),
				// Must stay under the meter's 5-minute hold expiry.
				UPSTREAM_DEADLINE_MS: bindings.text("240000"),
				// Upper bounds on one call's price, used only to hold budget while it streams; the charge is OpenRouter's reported cost.
				// Well above what routed hosts charged in our runs ($0.0002–0.0008 a 4k-token turn), and never below what they charge: they are also max_price.
				HOLD_PRICE_IN_PER_M: bindings.text("1"),
				HOLD_PRICE_OUT_PER_M: bindings.text("4"),
				// The lowest app version let in, such as "0.0.3"; "" lets in every one. Older apps can only send people to the download
				// page, so deploy.sh takes only a version that is out. To undo a wrong one, put "" back and run ./deploy.sh prod.
				MIN_VERSION: bindings.text(""),
				BUILD: bindings.text(dev ? "dev" : "prod"),
				LANGFUSE_HOST: bindings.text(
					mode === "fake" ? "http://127.0.0.1:8796" : "https://cloud.langfuse.com",
				),
				// Characters masked and stored for one turn, across all its fields.
				TRACE_MAX_CHARS: bindings.text("100000"),
				// Langfuse Hobby never deletes traces by itself, so this does; kept 89 days to match "within 90 days" in the privacy copy.
				// The daily sweep needs the Langfuse keys: deleting one to stop tracing also stops deletion, so traces already stored
				// outlive that promise unless you delete them in Langfuse.
				TRACE_KEEP_DAYS: bindings.text("89"),
			},
		},
	};
});
