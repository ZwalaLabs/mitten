import { cloudflare } from "@cloudflare/vite-plugin";
import { defineConfig } from "vite-plus";

export default defineConfig({
	plugins: [cloudflare()],
	fmt: { useTabs: true },
	lint: {
		// Model tests run in Bun under tear, not in the Workers types this project checks against.
		ignorePatterns: ["test/*.system.ts"],
		options: { typeAware: true, typeCheck: true },
	},
});
