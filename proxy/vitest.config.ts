import { cloudflareTest } from "@cloudflare/vitest-plugin";
import { defineConfig } from "vite-plus";

export default defineConfig({
	plugins: [
		cloudflareTest({
			config: true,
			miniflare: {
				bindings: {
					TOKEN_SECRET: "test-token-secret",
					OPENROUTER_KEY: "sk-or-v1-test-upstream-key",
					UPSTREAM_URL: "https://upstream.test/api/v1",
				},
			},
		}),
	],
});
