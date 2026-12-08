import { bindings, defineConfig, exports } from "cf/config";
import * as entrypoint from "./src/index.ts" with { type: "cf-worker" };

// `--mode fake` sends upstream calls to scripts/fake-provider.js on this machine instead of OpenRouter (README, "Test locally").
export default defineConfig(({ mode }) => ({
	worker: {
		name: "mitten-api",
		compatibilityDate: "2026-11-27",
		entrypoint,
		domains: ["api.askmitten.com"],
		// Invocation logs carry request headers, bearer included, so only the Worker's own redacted lines are kept.
		observability: { enabled: true, logs: { enabled: true, invocationLogs: false } },
		exports: {
			MeterObject: exports.durableObject({ storage: "sqlite" }),
		},
		env: {
			OPENROUTER_KEY: bindings.secret(),
			TOKEN_SECRET: bindings.secret(),
			// Rate-limit namespaces must be unique across the account's Workers.
			MINT_LIMIT: bindings.rateLimit({ namespace: "8001", simple: { limit: 10, period: 60 } }),
			// Per install; a run makes at most about one model call a second.
			CHAT_LIMIT: bindings.rateLimit({ namespace: "8002", simple: { limit: 120, period: 60 } }),
			UPSTREAM_URL: bindings.text(
				mode === "fake" ? "http://127.0.0.1:8799/v1" : "https://openrouter.ai/api/v1",
			),
			DAILY_CAP_USD: bindings.text("0.5"),
			// A sideloaded app can't prove it is genuine, so anyone can mint tokens and a reinstall gets a fresh allowance; this bounds all of it.
			GLOBAL_DAILY_USD: bindings.text("50"),
			MAX_TOKENS: bindings.text("1024"),
			// Must stay under the meter's 5-minute hold expiry.
			UPSTREAM_DEADLINE_MS: bindings.text("240000"),
			// Upper bounds on one call's price, used only to hold budget while it streams; the charge is OpenRouter's reported cost.
			// Well above what routed hosts charged in our runs ($0.0002–0.0008 a 4k-token turn), and never below what they charge: they are also max_price.
			HOLD_PRICE_IN_PER_M: bindings.text("1"),
			HOLD_PRICE_OUT_PER_M: bindings.text("4"),
		},
	},
}));
