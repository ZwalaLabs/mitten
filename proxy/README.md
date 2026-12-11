# mitten-api: the model proxy at api.askmitten.com

A Cloudflare Worker between Mitten and OpenRouter, so the APK holds no model key. What it accepts, pins, meters and traces is in `src/`; its limits, prices and secrets, each with its reason, are in `cloudflare.config.ts`; what the stored traces hide, and the known gaps, is in `src/mask.ts`.

`pnpm test` and `pnpm check` need nothing but `pnpm install`.

`pnpm test:tear` runs the Tear model test of the spend caps and hold settlement (`test/spend.system.ts`); it needs Bun on PATH.

## Run it locally

Against `scripts/fake-provider.js` in place of OpenRouter, from the repo root:

```sh
mkdir -p /tmp/fake && node scripts/fake-provider.js /tmp/fake 8799 &
cd proxy
printf 'TOKEN_SECRET=local-only\nOPENROUTER_KEY=sk-or-v1-not-a-real-key\n' > .dev.vars
cf dev --mode fake --port 8787 --strictPort --host 127.0.0.1
```

With any `LANGFUSE_PUBLIC_KEY` and `LANGFUSE_SECRET_KEY` in `.dev.vars` too, traces are posted to `LANGFUSE_HOST`, where any small server can record them.

To point a debug build at it, and back:

```sh
adb reverse tcp:8787 tcp:8787
echo 'http://127.0.0.1:8787/v1' | adb shell "run-as com.askmitten.app.dev sh -c 'cat > files/proxy-base-url'"
adb shell run-as com.askmitten.app.dev rm -f files/proxy-base-url files/install-token
```

## Deploy

For the owner, with a `cf` login on the account that holds askmitten.com: `./deploy.sh dev`, then `./deploy.sh prod`. Its header says how secrets are kept and changed.

## Roll back

```sh
cf workers versions list --worker mitten-api
cf workers deployments create --worker mitten-api --strategy percentage \
  --versions '[{"version_id":"<PREVIOUS_VERSION_ID>","percentage":100}]'   # add --bypass-deployment-checks if a secret changed since
```

To take the proxy off the air, disable its OpenRouter key, or remove `domains` from `cloudflare.config.ts` and run `cf workers triggers deploy`.
