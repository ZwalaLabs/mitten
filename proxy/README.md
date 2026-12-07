# mitten-api: the model proxy at api.askmitten.com

A Cloudflare Worker between Mitten and OpenRouter. The OpenRouter key lives only here, as a Worker secret; the APK holds none. Each install gets a token, and the hosted model is capped per install per UTC day, with a global ceiling behind it.

## Endpoints

| Route                       | What it does                                                                                                                                                                                                                                          |
| --------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `POST /v1/install`          | Mints a token `mt1.<install id>.<HMAC-SHA256>`. Verifying one needs only `TOKEN_SECRET`, no lookup. Rate-limited to 10 a minute per IPv4 address or IPv6 /64; over that, 429 `rate_limited`.                                                          |
| `POST /v1/chat/completions` | OpenAI-style chat, always streamed (SSE), passed through byte for byte. Needs `Authorization: Bearer <token>`. Rate-limited to 120 a minute per install; body at most 1 MB (413 over that); a call still open after 4 minutes is cut off and settled. |
| `GET`/`HEAD /v1/models`     | The pinned model. The app's warm-up opens its connection here while the Ask sheet is up.                                                                                                                                                              |

What `/v1/chat/completions` does to a request:

- **Pins** the model (`deepseek/deepseek-v4.1-flash-1017`), `reasoning.effort: none`, `provider: {require_parameters: true, quantizations: [fp8, bf16, fp16, fp32, int8, unknown]}`, `stream: true` and `stream_options.include_usage`. These match what `app/.../Chat.kt` sends, so a stolen token can't choose a pricier model or route.
- **Rebuilds** `messages`, `tools`, `tool_choice` and `session_id` field by field and drops everything else. OpenRouter runs paid server tools named in `tools` (web search, advisor with any model, image generation and others) and parses `file` content parts at a cost, so anything beyond what the app sends is refused with 400 `bad_request`:
  - messages: roles `system`, `user`, `assistant`, `tool`; `content` a string (or null on an assistant turn), never a list of parts; `tool_calls` only of type `function`; `tool_call_id` on tool turns;
  - tools: at most 16, each `type: "function"` with a name, description and parameters;
  - `tool_choice`: `auto`, `none`, `required` or one named function; `session_id`: a string of at most 128 characters.

  `session_id` keeps OpenRouter's sticky routing and the prompt cache working.

- **Caps prices** with `provider.max_price` set to the hold prices, so no routed host can charge more per token than a hold assumes. The docs don't say how `max_price` combines with `require_parameters` and `quantizations`; the go-live smoke test checks that requests still route.
- **Caps** `max_tokens` at `MAX_TOKENS` (1024); a smaller value from the client is kept.
- **Meters.** Before the call, it holds an estimate of the call's most expensive outcome against the install's day, then the global day. After the stream ends, it charges the `usage.cost` from the stream's last chunk and releases the hold. If a stream ends without usage (the client hung up, or the stream broke), it charges the whole hold, since OpenRouter may still bill a cancelled request.
- **Refuses** with 429 once a budget is used. Both bodies carry `resets_at` (the next 00:00 UTC), and the app shows the reset in the phone's own time:
  - `{"error": {"code": "daily_limit", "message": "You've used today's free allowance; it resets at 00:00 UTC.", "resets_at": "…"}}`
  - `{"error": {"code": "global_limit", …}}`
- **Hides our key's failures** from the app: an upstream 401 or 403 becomes 502 `upstream_auth`, and 402 becomes 503 `upstream_credits`, so the app never mistakes them for a bad install token and mints a new one. Other upstream errors pass through unchanged. The app retries 429 and 5xx, except the two limit codes.

Logs are one JSON line per request: a 12-hex-digit hash of the install id, status, cost, the routed provider and the duration. Prompts, completions, tokens and keys are never logged. Workers invocation logs are turned off because they would record request headers, including the bearer.

## Design

```
src/index.ts   routes, token check, request shaping, the streaming pump, charging
src/chat.ts    the pinned body, the hold estimate, the SSE usage scanner
src/meter.ts   Meter interface + MeterObject (Durable Object) + DurableObjectMeter
src/token.ts   mint / verify / idHash
```

**Metering sits behind a two-method interface**, so it can move off Durable Objects (to D1, Postgres or another host) without touching the request path:

```ts
interface Meter {
	allow(key: string, cap: number, amount: number, session?: Session): Promise<Verdict>; // { ok, hold: { id, day } } if spent + held < cap
	charge(key: string, hold: Hold, cost: number): Promise<void>; // releases the hold, adds the real cost to today
}
```

- **The one implementation is a Durable Object per key:** each install id, plus `"global"`. Its methods are synchronous over the SQLite-backed KV API, so every check-and-hold is atomic.
- **Concurrent calls are counted before they finish.** A call starts only while today's spend plus in-flight holds is under the cap, so parallel calls can overshoot by about one call at most.
- **Every hold is settled.** Everything from the first hold to the last charge runs as one `ctx.waitUntil` task with the charges in a `finally`, so a client hanging up at any point can't cancel it. A hold that is still never settled (a crash) stops counting after 5 minutes. A call still streaming after `UPSTREAM_DEADLINE_MS` (4 minutes) is cut off first and charged its hold, so its settlement comes before that expiry.
- **A task is never cut off half-way by the install cap.** The app sends one `session_id` per task. A session admitted while the install was under its cap is remembered for the day, and its later calls may go past the cap, up to twice the cap (an abuse stop). Once the install is at its cap, new sessions are refused with 429 `daily_limit`. The global ceiling applies to every call. A call without a `session_id` counts as a new task each time.
- **A call that crosses midnight UTC** charges its cost to the new day; its hold went with the old one.
- **The install is checked first, then the global key.** A capped install never touches the global object, and refusals write nothing. The cost is one extra Durable Object round trip per call.
- **The global key is one Durable Object for all traffic.** That is fine at this scale (one object handles about a thousand requests a second). Shard it, or move it to the OpenRouter key limit alone, if it ever becomes hot.

**Body limit: 1 MB.** A long run sends about 575 KB (30 turns of two 8,000-character tool results), and screens in scripts such as Devanagari take 3 bytes a character. A 1 MB body holds about $0.35 at the default prices; holds settle or expire, so a large hold costs nothing once the call is done.

**Hold estimate:** upstream body bytes / 3 prompt tokens × `HOLD_PRICE_IN_PER_M`, plus `MAX_TOKENS` × `HOLD_PRICE_OUT_PER_M`. The defaults, $1 and $4 per million, are deliberately above what the routed hosts charged in our runs (about $0.0002–0.0008 for a 4k-token turn, docs/research/agent-harness.md §10). Lower them once real prices are known, but not below what the hosts charge: they are also the `max_price` routing limit. Holds gate concurrency and price a cut-off stream. Text that tokenizes denser than 3 bytes a token can cost more than its hold; `max_price` and the 1 MB body limit still bound one call to about $1.05.

**Abuse.** A sideloaded app can't prove it is genuine (no Play Integrity), so anyone can mint tokens. The limits are:

- the per-address mint rate;
- the per-install request rate;
- the per-install cap (twice that for tasks already started);
- the global ceiling;
- the OpenRouter key's own credit limit.

Reinstalling, or clearing data, gets a fresh allowance. The global ceiling is what bounds that.

## Settings

In `cloudflare.config.ts`; change and redeploy:

| Name                                          | Default                        | Meaning                                                                                     |
| --------------------------------------------- | ------------------------------ | ------------------------------------------------------------------------------------------- |
| `DAILY_CAP_USD`                               | `0.5`                          | per install per UTC day; a started task may go to 2×                                        |
| `GLOBAL_DAILY_USD`                            | `50`                           | all installs together per UTC day; **set this before going live**                           |
| `MAX_TOKENS`                                  | `1024`                         | output cap per call (the app asks for 1024)                                                 |
| `HOLD_PRICE_IN_PER_M`, `HOLD_PRICE_OUT_PER_M` | `1`, `4`                       | upper-bound prices for holds                                                                |
| `MINT_LIMIT`                                  | 10 / 60 s                      | `namespace: "8001"` must be unique among this account's rate-limit namespaces               |
| `CHAT_LIMIT`                                  | 120 / 60 s per install         | `namespace: "8002"`, likewise                                                               |
| `UPSTREAM_DEADLINE_MS`                        | `240000`                       | a call still open after this is cut off and settled; keep it under the 5-minute hold expiry |
| `UPSTREAM_URL`                                | `https://openrouter.ai/api/v1` | `--mode fake` points it at `http://127.0.0.1:8799/v1`                                       |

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

These steps are for the owner; nothing here has been deployed. They need a `cf` login on the account that holds the `askmitten.com` zone (`cf auth whoami`).

1. **Create the OpenRouter key.** Use a dedicated key for this Worker, with a credit limit as the last backstop (OpenRouter → Keys). Keep the account's privacy setting as it is (docs §9).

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
