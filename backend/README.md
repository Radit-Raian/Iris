# IRIS AI gateway

This small Node service owns all Gemini, Groq, and OpenRouter credentials. The Android app talks only to this gateway. Provider calls happen one at a time; the selected task priority determines the first provider, and transient/model/rate-limit failures move to the next configured provider. The gateway supplies the same Iri instructions and the app sends the same rolling conversation history after a provider switch.

## Local setup

Requirements: Node.js 20 or newer.

```sh
cd backend
npm install
cp .env.example .env
# Add provider keys to .env, then:
npm test
npm start
```

Configure the Android build with Gradle properties (for example in an ignored local `~/.gradle/gradle.properties`):

```properties
irisAiBaseUrl=http://10.0.2.2:8080
```

Use your machine's LAN address for a physical device. For App Check in development, configure the Firebase app values using `firebaseAppId`, `firebaseApiKey`, and `firebaseProjectId`; register the debug token in Firebase. The app remains usable without these settings, but cloud responses stay disabled when the gateway URL is absent.

## Production deployment

Deploy behind HTTPS. Set `NODE_ENV=production`, `REQUIRE_APP_CHECK=true`, `FIREBASE_PROJECT_ID`, and a durable Upstash Redis REST URL/token. The service refuses to start in production without App Check and Redis. Configure service-account credentials using the host's standard Google Application Default Credentials mechanism. Set provider keys and optional model/priority/limit overrides as deployment secrets/environment variables. Never put provider keys in Gradle properties or the Android app.

The default provider priorities specialize across all three AIs: `conversation` and `image_understanding` prefer Gemini (falling back to Groq/OpenRouter), `fast_chat` prefers Groq for low-latency replies, `object_explanation` prefers OpenRouter for card descriptions, and `multi_ai` queries all configured text providers in parallel and merges distinct insights into one reply with per-provider `contributions` so Iri can learn from all three. Groq is text-only in the default capability map. Priority and per-provider daily request/token ceilings can be changed with the variables in `.env.example`. These are conservative gateway ceilings, not guarantees about a provider's free tier. The Redis ledger shares request counts, token reservations, cooldowns, and caller rate limits across service instances. Without Redis, development uses a process-local ledger that resets on restart and is unsuitable for production.

### Routes

- `GET /healthz`: liveness check.
- `POST /v1/iri/respond`: `{ "task": "conversation|fast_chat|object_explanation|image_understanding|multi_ai", "messages": [{"role":"user|assistant","content":"..."}], "memory": "...", "image": {"mimeType":"image/jpeg","data":"base64"} }`.
- `POST /v1/iri/usage`: provider daily counters; requires App Check when enabled.

Images are accepted only for `image_understanding`. IRIS asks the user before sending the selected card crop; it never uploads live camera frames. Avoid logging request bodies at the hosting/proxy layer.

## Operational notes

- Provider/model IDs, API behavior, quotas, and free access change. Confirm configured models and provider terms before deployment.
- No real provider keys, Firebase project values, backend URL, or service-account credentials are included in this repository. Live provider requests and production App Check must be configured and tested in the deployment environment.
- The gateway returns only generated text and non-sensitive provider/model/usage metadata. Provider failures are deliberately collapsed to a generic message at the Android app boundary so local and offline features can continue.
