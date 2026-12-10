# mitten-api: the model proxy at api.askmitten.com

A Cloudflare Worker between Mitten and OpenRouter. The OpenRouter key lives only here, as a Worker secret; the APK holds none. Each install gets a token, and the hosted model is capped per install per UTC day, with a global ceiling behind it.

There are two deployments of the same code: `mitten-api` at `api.askmitten.com` (prod) and `mitten-api-dev` at `api-dev.askmitten.com` (dev, `--mode dev`). Each has its own secrets, budgets, rate-limit counters and trace log, so a token from one is refused by the other.

## Endpoints

- `POST /v1/install` mints an install token.
- `POST /v1/chat/completions` passes a streamed chat call to OpenRouter after pinning the model and route, metering it against the install's and the global daily budget, and refusing anything the app doesn't send. A budget that is used up gives 429 `daily_limit` or `global_limit` with `resets_at`.
- `GET`/`HEAD /v1/models` returns the pinned model; the app's warm-up opens its connection here.

The rules and the reasons for them are in `src/` and `cloudflare.config.ts`.

## Traces

Calls from app builds that send `X-Mitten-Version` are stored in Langfuse Cloud (EU), masked, when the Worker has both Langfuse keys: the messages and tools the model saw, its reply and tool calls, usage, cost, timing and the routed provider. Calls from older builds, which still tell the user the server keeps nothing, and calls refused before reaching the model are never stored. The model always gets the real text. The details are in `src/trace.ts` and `src/mask.ts`; in short:

- **Never in the way.** One OTLP span per turn goes to `LANGFUSE_HOST/api/public/otel/v1/traces` after the stream has ended and the call is charged. A Langfuse that fails, hangs (10 s timeout) or can't be reached changes nothing for the app, and costs one content-free log line, `{"at":"trace",…}`.
- **One trace per run, one generation per turn.** The trace id hashes the install with `session_id`; the session is the app's run id; the user is the install's `idHash`.
- **Masked:** everything the app's own masking (`Memory.maskNumbers`) hides, which a test checks on 20,000 generated strings and 12,000 templates, and more: one-time codes, PINs and passwords after their word in any case (`CÓDIGO:`), with or without a colon, in quotes or brackets or on the next line; card numbers and every number of 4 or more digits, phone numbers included; sign-in and reset links; tokens and keys; values under secret keys (`password2`, `otp_code`, `api_key`, `refreshToken`, `backup_codes`, a card's number and expiry) in JSON, in JSON cut short or inside other text, in `KEY=value` text and under quoted keys of several words (`"new password": …`), and `Cookie`, `Authorization` and `X-Api-Key` headers, each hidden to the end of its value however long (a JSON array or object whole; an unclosed one to the end of its line, or of the text when the bracket ends its line); on a turn whose screen shows a password field, what `phone type` types; and on any turn, what it types into a field labelled as a password, passcode or PIN (`type "Passwort" "…"`). Keys such as `code`, `status_code`, `zip_code` and `max_tokens` are not secrets. Client-chosen tool-call ids become hashes.
- **Known gaps,** which still reach the stored copy: digits spelled out or in CJK numerals; a code typed one digit per tool call, split across messages or across JSON fields with other values between; a 3-digit code on its own line or with no word before it (`ending in 123`); digits interleaved with letters (`4a8b2c`); a code after a word in another script (`验证码R7KXQ`, `密码是hunter2`), unless it is a number of 4 or more digits; a number of up to 4 digits in brackets at the start of a line before a word (`[4829] is your code`), which is how the screen numbers its elements; what `phone type` types on a turn whose screen shows no password field, into a field whose label is in another script (`type "密码" "…"`) or doesn't say it is secret; and, in JSON, a short number under a plain `code` key (`"code":429`), which is far more often an error code.
- **Size.** A turn masks and stores at most `TRACE_MAX_CHARS` characters, at most 60 messages, 120 tool calls and 64 tools, and its span is at most 200 KB. Masking is linear in the text's length. Over 340 shapes of about 100,000 characters (each repeated unit in the test, the reviewers' adversarial shapes such as `eyJ` repeated, and large JSON), the slowest took 25 to 37 ms of CPU time across runs (`process.cpuUsage` around `maskStored` in Node 24, whose V8 workerd also runs, best of 3); earlier versions took up to 150 ms. Storing the span of each of 90 adversarial 1 MB requests took at most 25 ms in workerd (timers around the work, read across `setTimeout` ticks since workerd's clock moves only across I/O, best of 5). Both on a laptop at load average 50 to 150, so wall-clock times there ran several times higher.
- **Deletion.** A daily cron deletes every trace once it is `TRACE_KEEP_DAYS` old (89, to match the privacy page's "within 90 days"; Langfuse's free plan shows only the last 30 days and never deletes by itself), oldest day first, keeping the ids of any failed deletion for the next day. Its log line counts what is left and is `level: error` once anything is a day overdue, or when Langfuse refuses the deletion. Without the keys it logs that it skipped.

## Settings

Limits, prices and the deadline are in `cloudflare.config.ts`; change one and redeploy. Set `GLOBAL_DAILY_USD` before going live.

`--mode dev` (and `--mode fake`) deploys `mitten-api-dev` at `api-dev.askmitten.com`, with its own rate-limit namespaces, lower caps and `BUILD=dev`.

Secrets: `OPENROUTER_KEY` and `TOKEN_SECRET`, plus `LANGFUSE_PUBLIC_KEY` and `LANGFUSE_SECRET_KEY` for traces. The Langfuse keys aren't declared in `cloudflare.config.ts` (except in `--mode fake`), because `cf deploy` refuses to deploy while a declared secret is unset. Rotating `TOKEN_SECRET` invalidates every token. The app gets a 401, mints a new token once and carries on, but every install also starts a fresh daily allowance.

## Develop and test

```sh
cd proxy
pnpm install
pnpm test        # vitest in the Workers runtime: tokens, pinning, streaming, metering, caps, masking, traces, the sweep
pnpm check       # format, lint, types
```

### Test locally against a fake OpenRouter

The repo's `scripts/fake-provider.js` stands in for OpenRouter. A plan turn's `"cost"` sets the usage cost it reports. `--mode fake` runs the dev Worker's settings with traces going to `http://127.0.0.1:8796`, so any small server that records POSTs there stands in for Langfuse; tracing stays off unless `.dev.vars` has both Langfuse keys (any values).

```sh
mkdir -p /tmp/fake && node scripts/fake-provider.js /tmp/fake 8799 &   # from the repo root
cd proxy
printf 'TOKEN_SECRET=local-only\nOPENROUTER_KEY=sk-or-v1-not-a-real-key\n' > .dev.vars   # gitignored
printf 'LANGFUSE_PUBLIC_KEY=pk-lf-local\nLANGFUSE_SECRET_KEY=sk-lf-local\n' >> .dev.vars   # optional: turns tracing on
cf dev --mode fake --port 8787 --strictPort --host 127.0.0.1
```

To point a debug build on the emulator at it, without touching `files/model-key`:

```sh
export ANDROID_SERIAL=emulator-5554
adb reverse tcp:8787 tcp:8787
echo 'http://127.0.0.1:8787/v1' | adb shell "run-as com.askmitten.app.dev sh -c 'cat > files/proxy-base-url'"
echo '[{"text":"hello via the proxy","cost":0.1}]' > /tmp/fake/plan.json
# ask something in the sheet; the second $0.10 answer is the last before "You've used today's free allowance" (dev cap: $0.20)
adb shell run-as com.askmitten.app.dev rm -f files/proxy-base-url files/install-token
adb reverse --remove tcp:8787
```

`files/proxy-base-url` (debuggable builds only) wins over a dev key. Without it, a dev key in `files/model-key` sends the app straight to OpenRouter, and with neither, the app uses `https://api.askmitten.com/v1`.

## Deploy

These steps are for the owner. Dev already exists: at the owner's request an agent deployed `mitten-api-dev` on `api-dev.askmitten.com`. It runs version `23560615` with its own `TOKEN_SECRET` and the owner's OpenRouter key, so chat works, and no Langfuse keys, so it traces nothing. The owner keeps dev's secret values in the password manager; no secrets file for dev is left on disk. No agent has deployed prod. The steps need a `cf` login on the account that holds the `askmitten.com` zone (`cf auth whoami`). Deploy dev first, check it, then prod. Prod traces nothing until a release build sends `X-Mitten-Version`, so its order relative to the app release doesn't matter.

Both Workers are live with their `TOKEN_SECRET` and `OPENROUTER_KEY`, and these steps keep them. `cf deploy` keeps every secret of the Worker that the upload doesn't name (it uploads with `keep_bindings` for secrets), so a deploy of code or settings alone needs no secrets file. `--secrets-file` is only for adding the Langfuse keys, and each file names `LANGFUSE_PUBLIC_KEY` and `LANGFUSE_SECRET_KEY` and nothing else: any secret it names replaces the live value, so a placeholder `OPENROUTER_KEY` would break chat, and a new `TOKEN_SECRET` would invalidate every token of that Worker.

Three rules for every deploy here:

- **Never deploy with `--mode fake`.** It sends model calls to `127.0.0.1` and traces to a local stand-in; it is for `cf dev` only.
- **Deploy through `env -u …`** as below, so a key exported in your shell (from another project, or a test) can't override the file's value.
- **No `$` in a secrets file.** `cf` expands `$VAR` in `.env` values from the shell's environment; escape a literal one as `\$`.

1. **Create the keys.**
   - **OpenRouter:** both Workers keep their keys. Dev's is best a dedicated one (`mitten-dev`) with a credit limit as the last backstop (OpenRouter → Keys); to swap one in, see "Change one secret" below. In Settings → Observability, keep Input & Output Logging and Broadcast off. Keep the account's privacy setting that excludes providers who train on paid traffic: it keeps screen contents away from them, though it also rules out DeepSeek's own endpoint.
   - **Langfuse Cloud EU** (https://cloud.langfuse.com): one organisation, two projects, `mitten-prod` and `mitten-dev`. In each, Settings → API Keys → create a key pair (`pk-lf-…`, `sk-lf-…`).

2. **Write each Worker's Langfuse keys to a file outside the repo.** Use your editor, so no key lands in shell history:

   ```sh
   umask 077; mkdir -p ~/.mitten-deploy
   $EDITOR ~/.mitten-deploy/langfuse-dev.env    # LANGFUSE_PUBLIC_KEY= and LANGFUSE_SECRET_KEY= (dev values), nothing else
   $EDITOR ~/.mitten-deploy/langfuse-prod.env   # the same, prod values
   grep -vcE '^(LANGFUSE_PUBLIC_KEY|LANGFUSE_SECRET_KEY)=' ~/.mitten-deploy/langfuse-*.env   # each must print 0
   ```

3. **Set `GLOBAL_DAILY_USD`** (and the dev values next to it) in `cloudflare.config.ts` to what you're willing to spend a day.

4. **Deploy dev.** Its first deploy created `mitten-api-dev` with its two Durable Objects and the daily cron, and attached `api-dev.askmitten.com` as a Custom Domain; this one updates its code and adds the Langfuse keys.

   ```sh
   cd proxy
   pnpm install && pnpm test
   cf workers secrets list --worker mitten-api-dev   # TOKEN_SECRET and OPENROUTER_KEY must be listed
   cf deploy --mode dev --dry-run
   env -u TOKEN_SECRET -u OPENROUTER_KEY -u LANGFUSE_PUBLIC_KEY -u LANGFUSE_SECRET_KEY -u LANGFUSE_HOST \
     cf deploy --mode dev --secrets-file ~/.mitten-deploy/langfuse-dev.env --message "dev: traces to Langfuse"
   ```

5. **Smoke-test dev.** This spends a fraction of a cent and stores one trace in `mitten-dev`:

   ```sh
   A=https://api-dev.askmitten.com/v1
   curl -s $A/models
   T=$(curl -s -X POST $A/install | jq -r .token)
   curl -sN $A/chat/completions -H "Authorization: Bearer $T" -H 'Content-Type: application/json' \
     -H 'X-Mitten-Version: 0.0.1' -H 'X-Mitten-Source: user' -H 'X-Mitten-Turn: 1' \
     -d '{"messages":[{"role":"user","content":"say hi, my code is 482913"}],"session_id":"'$(uuidgen | tr A-Z a-z)'"}'
   cf observability tail --worker mitten-api-dev   # one line per request; a "trace" line only if the export failed
   ```

   In Langfuse → `mitten-dev` → Tracing, a `run` trace appears within a minute, with one `turn-1` generation, environment `dev`, and `[code]` where the code was. A call without `X-Mitten-Version` must not appear.

6. **Deploy prod.** Its existing `TOKEN_SECRET` and `OPENROUTER_KEY` stay as they are:

   ```sh
   cf workers secrets list --worker mitten-api   # TOKEN_SECRET and OPENROUTER_KEY must be listed
   cf deploy --dry-run
   env -u TOKEN_SECRET -u OPENROUTER_KEY -u LANGFUSE_PUBLIC_KEY -u LANGFUSE_SECRET_KEY -u LANGFUSE_HOST \
     cf deploy --secrets-file ~/.mitten-deploy/langfuse-prod.env --message "prod: traces to Langfuse"
   rm ~/.mitten-deploy/langfuse-dev.env ~/.mitten-deploy/langfuse-prod.env
   ```

   Repeat step 5 against `https://api.askmitten.com/v1` and `--worker mitten-api`, and check `mitten-prod`.

7. **Point a phone at it.** A release build uses `api.askmitten.com` whenever `files/model-key` is absent. On a dev device, `ANDROID_SERIAL=… scripts/dev-key.sh remove` drops the dev key.

**Later changes:**

- **Change one secret.** This creates a new version; the value is prompted for, masked:
  ```sh
  cf workers secrets update OPENROUTER_KEY --worker mitten-api        # or LANGFUSE_PUBLIC_KEY, LANGFUSE_SECRET_KEY
  cf workers secrets update LANGFUSE_SECRET_KEY --worker mitten-api-dev
  ```
- **Turn tracing off** on one Worker: `cf workers secrets delete LANGFUSE_SECRET_KEY --worker mitten-api`. That also stops its sweep from deleting anything (it logs `"skipped"` daily), so traces already stored stay until you delete them in Langfuse (or the project). Put the key back to let the sweep catch up: it deletes every overdue day it still has.
- **Redeploy after a code or setting change,** with no secrets file: `env -u TOKEN_SECRET -u OPENROUTER_KEY -u LANGFUSE_PUBLIC_KEY -u LANGFUSE_SECRET_KEY -u LANGFUSE_HOST cf deploy --message "…"` (prod), or the same with `--mode dev` (dev). Never `--mode fake`.
- **The Workers' workers.dev URLs** stay on by default; they need a token like the domains do. Set `workersDev: false` in `cloudflare.config.ts` to turn them off.

## Roll back

For dev, use `--worker mitten-api-dev`.

```sh
cf workers deployments list --worker mitten-api   # the first entry is live
cf workers versions list --worker mitten-api      # find the previous version_id
cf workers deployments create --worker mitten-api --strategy percentage \
  --versions '[{"version_id":"<PREVIOUS_VERSION_ID>","percentage":100}]'
```

If a secret changed since that version, add `--bypass-deployment-checks`.

**To take the proxy off the air entirely,** detach the domain: remove `domains` from `cloudflare.config.ts`, then run `cf workers triggers deploy`. Or disable the OpenRouter key. Installs then fail with a plain "couldn't get an answer" message, and dev keys keep working.
