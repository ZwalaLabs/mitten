import { bindings, defineConfig, exports, triggers } from "cf/config";
import * as entrypoint from "./src/index.ts" with { type: "cf-worker" };

// `--mode dev` is the second Worker, mitten-api-dev at api-dev.askmitten.com, with its own budgets and lower caps.
// `--mode fake` is that dev Worker with upstream calls sent to scripts/fake-provider.js on this machine (README, "Test locally").
export default defineConfig(({ mode }) => {
	const dev = mode === "dev" || mode === "fake";
	return {
		worker: {
			name: dev ? "mitten-api-dev" : "mitten-api",
			compatibilityDate: "2026-11-27",
			entrypoint,
			domains: [dev ? "api-dev.askmitten.com" : "api.askmitten.com"],
			// Invocation logs carry request headers, bearer included, so only the Worker's own redacted lines are kept.
			observability: { enabled: true, logs: { enabled: true, invocationLogs: false } },
			exports: {
				MeterObject: exports.durableObject({ storage: "sqlite" }),
				TraceLog: exports.durableObject({ storage: "sqlite" }),
			},
			// On a paid plan, a CPU limit stops one pathological request from running long: masking the worst 1 MB request
			// measured took about 25 ms (README, "Traces"). The free plan's 10 ms limit can't be changed, and a deploy with this
			// set may be refused there.
			// limits: { cpuMs: 1_000 },
			// Deletes stored traces as they reach TRACE_KEEP_DAYS (src/trace.ts).
			triggers: [triggers.scheduled({ schedule: "17 3 * * *" })],
			// LANGFUSE_PUBLIC_KEY and LANGFUSE_SECRET_KEY are secrets too, but declared only for `--mode fake`: cf deploy refuses
			// to deploy while a declared secret is unset, and the Worker must deploy, with tracing off, before they exist. Local
			// dev reads only declared secrets from .dev.vars, and only warns when one is missing.
			env: {
				OPENROUTER_KEY: bindings.secret(),
				TOKEN_SECRET: bindings.secret(),
				...(mode === "fake"
					? { LANGFUSE_PUBLIC_KEY: bindings.secret(), LANGFUSE_SECRET_KEY: bindings.secret() }
					: {}),
				// Rate-limit counters are shared by namespace id across Workers, so dev has its own.
				MINT_LIMIT: bindings.rateLimit({
					namespace: dev ? "8011" : "8001",
					simple: { limit: 10, period: 60 },
				}),
				// Per install; a run makes at most about one model call a second.
				CHAT_LIMIT: bindings.rateLimit({
					namespace: dev ? "8012" : "8002",
					simple: { limit: 120, period: 60 },
				}),
				UPSTREAM_URL: bindings.text(
					mode === "fake" ? "http://127.0.0.1:8799/v1" : "https://openrouter.ai/api/v1",
				),
				DAILY_CAP_USD: bindings.text(dev ? "0.2" : "0.5"),
				// A sideloaded app can't prove it is genuine, so anyone can mint tokens and a reinstall gets a fresh allowance; this bounds all of it.
				GLOBAL_DAILY_USD: bindings.text(dev ? "5" : "50"),
				MAX_TOKENS: bindings.text("1024"),
				// Must stay under the meter's 5-minute hold expiry.
				UPSTREAM_DEADLINE_MS: bindings.text("240000"),
				// Upper bounds on one call's price, used only to hold budget while it streams; the charge is OpenRouter's reported cost.
				// Well above what routed hosts charged in our runs ($0.0002–0.0008 a 4k-token turn), and never below what they charge: they are also max_price.
				HOLD_PRICE_IN_PER_M: bindings.text("1"),
				HOLD_PRICE_OUT_PER_M: bindings.text("4"),
				BUILD: bindings.text(dev ? "dev" : "prod"),
				// `--mode fake` sends traces to a stand-in on this machine (README, "Test locally").
				LANGFUSE_HOST: bindings.text(
					mode === "fake" ? "http://127.0.0.1:8796" : "https://cloud.langfuse.com",
				),
				// Characters masked and stored for one turn, across all its fields.
				TRACE_MAX_CHARS: bindings.text("100000"),
				// Langfuse Hobby never deletes traces by itself, so this does; kept 89 days to match "within 90 days" in the privacy copy.
				TRACE_KEEP_DAYS: bindings.text("89"),
			},
		},
	};
});
