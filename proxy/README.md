# mitten-api: the model proxy at api.askmitten.com

A Cloudflare Worker between Mitten and OpenRouter. The OpenRouter key lives only here, as a Worker secret; the APK holds none. Each install gets a token, and the hosted model is capped per install per UTC day, with a global ceiling behind it.

## Endpoints

- `POST /v1/install` mints an install token.
- `POST /v1/chat/completions` passes a streamed chat call to OpenRouter after pinning the model and route, metering it against the install's and the global daily budget, and refusing anything the app doesn't send. A budget that is used up gives 429 `daily_limit` or `global_limit` with `resets_at`.
- `GET`/`HEAD /v1/models` returns the pinned model; the app's warm-up opens its connection here.

The rules and the reasons for them are in `src/` and `cloudflare.config.ts`.

## Settings

Limits, prices and the deadline are in `cloudflare.config.ts`; change one and redeploy. Set `GLOBAL_DAILY_USD` before going live.

Secrets: `OPENROUTER_KEY` and `TOKEN_SECRET`. Rotating `TOKEN_SECRET` invalidates every token. The app gets a 401, mints a new token once and carries on, but every install also starts a fresh daily allowance.

## Develop and test

```sh
cd proxy
pnpm install
pnpm test        # vitest in the Workers runtime: tokens, pinning, streaming, metering, caps
pnpm check       # format, lint, types
```

### Test locally against a fake OpenRouter

The repo's `scripts/fake-provider.js` stands in for OpenRouter. A plan turn's `"cost"` sets the usage cost it reports.

```sh
mkdir -p /tmp/fake && node scripts/fake-provider.js /tmp/fake 8799 &   # from the repo root
cd proxy
printf 'TOKEN_SECRET=local-only\nOPENROUTER_KEY=sk-or-v1-not-a-real-key\n' > .dev.vars   # gitignored
cf dev --mode fake --port 8787 --strictPort --host 127.0.0.1
```

To point a debug build on the emulator at it, without touching `files/model-key`:

```sh
export ANDROID_SERIAL=emulator-5554
adb reverse tcp:8787 tcp:8787
echo 'http://127.0.0.1:8787/v1' | adb shell "run-as com.askmitten.app sh -c 'cat > files/proxy-base-url'"
echo '[{"text":"hello via the proxy","cost":0.1}]' > /tmp/fake/plan.json
# ask something in the sheet; the third $0.10 answer is the last before "You've used today's free allowance"
adb shell run-as com.askmitten.app rm -f files/proxy-base-url files/install-token
adb reverse --remove tcp:8787
```

`files/proxy-base-url` (debuggable builds only) wins over a dev key. Without it, a dev key in `files/model-key` sends the app straight to OpenRouter, and with neither, the app uses `https://api.askmitten.com/v1`.

## Go live

These steps are for the owner. Production is already live, so they apply to a rebuild or a new account. They need a `cf` login on the account that holds the `askmitten.com` zone (`cf auth whoami`).

1. **Create the OpenRouter key.** Use a dedicated key for this Worker, with a credit limit as the last backstop (OpenRouter → Keys). Keep the account's privacy setting that excludes providers who train on paid traffic: it keeps screen contents away from them, though it also rules out DeepSeek's own endpoint.

2. **Write the secrets to a file outside the repo.** Use your editor, so the key never lands in shell history:

   ```sh
   umask 077; mkdir -p ~/.mitten-deploy
   openssl rand -base64 48 | tr -d '\n' | sed 's/^/TOKEN_SECRET=/' > ~/.mitten-deploy/secrets.env
   echo >> ~/.mitten-deploy/secrets.env
   $EDITOR ~/.mitten-deploy/secrets.env   # add a line: OPENROUTER_KEY=sk-or-v1-…
   ```

   Keep a copy of `TOKEN_SECRET` in the password manager: losing it means every install mints a new token.

3. **Set `GLOBAL_DAILY_USD`** in `cloudflare.config.ts` to what you're willing to spend a day.

4. **Check the build, then deploy.** The Worker is created with its secrets, and `api.askmitten.com` is attached as a Custom Domain. `cf` creates its DNS record in the `askmitten.com` zone. `askmitten.com` itself is untouched.

   ```sh
   cd proxy
   pnpm install && pnpm test
   cf deploy --dry-run
   cf deploy --secrets-file ~/.mitten-deploy/secrets.env --message "first deploy"
   rm ~/.mitten-deploy/secrets.env
   ```

5. **Smoke test.** This spends a fraction of a cent:

   ```sh
   curl -s https://api.askmitten.com/v1/models
   T=$(curl -s -X POST https://api.askmitten.com/v1/install | jq -r .token)
   curl -sN https://api.askmitten.com/v1/chat/completions -H "Authorization: Bearer $T" \
     -H 'Content-Type: application/json' -d '{"messages":[{"role":"user","content":"say hi"}]}'
   cf observability tail --worker mitten-api   # one JSON line per request, no prompts
   ```

6. **Point a phone at it.** A release build uses the proxy whenever `files/model-key` is absent. On a dev device, `ANDROID_SERIAL=… scripts/dev-key.sh remove` drops the dev key.

**Later changes:**

- **Change one secret.** This creates a new version; the value is prompted for, masked:
  ```sh
  cf workers secrets update OPENROUTER_KEY --worker mitten-api
  ```
- **Redeploy after a code or setting change:** `cf deploy --message "…"`.
- **The Worker's workers.dev URL** stays on by default; it needs a token like the domain does. Set `workersDev: false` in `cloudflare.config.ts` to turn it off.

## Roll back

```sh
cf workers deployments list --worker mitten-api   # the first entry is live
cf workers versions list --worker mitten-api      # find the previous version_id
cf workers deployments create --worker mitten-api --strategy percentage \
  --versions '[{"version_id":"<PREVIOUS_VERSION_ID>","percentage":100}]'
```

If a secret changed since that version, add `--bypass-deployment-checks`.

**To take the proxy off the air entirely,** detach the domain: remove `domains` from `cloudflare.config.ts`, then run `cf workers triggers deploy`. Or disable the OpenRouter key. Installs then fail with a plain "couldn't get an answer" message, and dev keys keep working.
