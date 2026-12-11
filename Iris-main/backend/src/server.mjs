import { createServer as createHttpServer } from "node:http";
import { readFileSync } from "node:fs";
import { pathToFileURL } from "node:url";
import { loadConfig } from "./config.mjs";
import { UnifiedAiEngine, AiRequestError } from "./engine.mjs";
import { createProviderAdapters } from "./provider-adapters.mjs";
import { MemoryUsageLedger, RedisUsageLedger } from "./usage-ledger.mjs";

const json = (response, status, body) => {
  response.writeHead(status, { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" });
  response.end(JSON.stringify(body));
};

async function readBody(request, limit = 1_500_000) {
  const chunks = [];
  let size = 0;
  for await (const chunk of request) {
    size += chunk.length;
    if (size > limit) throw new AiRequestError(413, "request_too_large", "Request is too large");
    chunks.push(chunk);
  }
  try { return JSON.parse(Buffer.concat(chunks).toString("utf8")); }
  catch { throw new AiRequestError(400, "invalid_json", "Request body must be JSON"); }
}

function callerId(request, trustProxy) {
  if (trustProxy) {
    const forwarded = request.headers["x-forwarded-for"];
    if (typeof forwarded === "string") return forwarded.split(",").at(-1).trim().slice(0, 64) || "unknown";
  }
  return request.socket.remoteAddress || "unknown";
}

function createAppCheckVerifier(config) {
  let appCheckPromise;
  return async (token) => {
    if (!config.requireAppCheck) return true;
    if (!token || !config.firebaseProjectId) return false;
    try {
      appCheckPromise ??= import("firebase-admin/app").then(async ({ initializeApp, applicationDefault }) => {
        const app = initializeApp({ credential: applicationDefault(), projectId: config.firebaseProjectId }, "iris-ai-gateway");
        const { getAppCheck } = await import("firebase-admin/app-check");
        return getAppCheck(app);
      });
      await (await appCheckPromise).verifyToken(token);
      return true;
    } catch {
      return false;
    }
  };
}

export function createApplication({
  config = loadConfig(),
  adapters = createProviderAdapters(),
  ledger = config.redisUrl && config.redisToken
    ? new RedisUsageLedger({ url: config.redisUrl, token: config.redisToken })
    : new MemoryUsageLedger(),
  verifyAppCheck = createAppCheckVerifier(config),
  trustProxy = config.environment === "production",
} = {}) {
  if (config.environment === "production" && !config.requireAppCheck) {
    throw new Error("Production must require Firebase App Check");
  }
  if (config.environment === "production" && !(config.redisUrl && config.redisToken)) {
    throw new Error("Production requires a durable Upstash Redis usage store");
  }
  if (config.requireAppCheck && !config.firebaseProjectId) {
    throw new Error("FIREBASE_PROJECT_ID is required when App Check is enforced");
  }
  const engine = new UnifiedAiEngine({ config, adapters, ledger });
  const providers = Object.keys(config.providers);
  return createHttpServer(async (request, response) => {
    const pathname = new URL(request.url, "http://localhost").pathname;
    if (request.method === "GET" && pathname === "/healthz") return json(response, 200, { ok: true });
    if (!(["POST"].includes(request.method) && ["/v1/iri/respond", "/v1/iri/usage"].includes(pathname))) {
      return json(response, 404, { error: "not_found" });
    }
    const token = request.headers["x-firebase-appcheck"];
    if (!(await verifyAppCheck(token))) return json(response, 401, { error: "app_check_required" });
    if (!(await ledger.allowCaller(callerId(request, trustProxy), config.requestsPerMinute))) {
      return json(response, 429, { error: "client_rate_limited" });
    }
    if (pathname === "/v1/iri/usage") {
      try { return json(response, 200, { day: new Date().toISOString().slice(0, 10), providers: await ledger.report(providers) }); }
      catch { return json(response, 503, { error: "usage_store_unavailable" }); }
    }
    try {
      const body = await readBody(request);
      const result = await engine.respond(body);
      return json(response, 200, result);
    } catch (error) {
      if (error instanceof AiRequestError) return json(response, error.status, { error: error.code, message: error.message });
      console.error("AI gateway request failed", error?.code || error?.name || "unknown");
      return json(response, 503, { error: "ai_unavailable", message: "Iri cannot reach an AI provider right now" });
    }
  });
}

// Load local development credentials without adding a dotenv runtime dependency.
// Explicit process/deployment environment values always take precedence.
function loadLocalEnvironment() {
  let contents;
  try { contents = readFileSync(new URL("../.env", import.meta.url), "utf8"); }
  catch { return; }
  for (const rawLine of contents.split(/\r?\n/)) {
    const line = rawLine.trim().replace(/^export\s+/, "");
    if (!line || line.startsWith("#")) continue;
    const separator = line.indexOf("=");
    if (separator < 1) continue;
    const name = line.slice(0, separator).trim();
    if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(name) || process.env[name] !== undefined) continue;
    let value = line.slice(separator + 1).trim();
    if ((value.startsWith('"') && value.endsWith('"')) || (value.startsWith("'") && value.endsWith("'"))) {
      value = value.slice(1, -1);
      if (rawLine.includes('"')) value = value.replace(/\\n/g, "\n").replace(/\\r/g, "\r");
    } else {
      value = value.replace(/\s+#.*$/, "").trim();
    }
    process.env[name] = value;
  }
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? "").href) {
  loadLocalEnvironment();
  const config = loadConfig();
  const server = createApplication({ config });
  server.listen(config.port, "0.0.0.0", () => console.log(`IRIS AI gateway listening on ${config.port}`));
}
