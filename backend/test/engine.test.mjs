import test from "node:test";
import assert from "node:assert/strict";
import { loadConfig } from "../src/config.mjs";
import { UnifiedAiEngine, validateRequest } from "../src/engine.mjs";
import { createProviderAdapters, ProviderError } from "../src/provider-adapters.mjs";
import { MemoryUsageLedger } from "../src/usage-ledger.mjs";

const raw = (overrides = {}) => ({
  task: "conversation",
  messages: [
    { role: "user", content: "What is a ceiling fan?" },
    { role: "assistant", content: "It moves air around a room." },
    { role: "user", content: "Why do its blades have a pitch?" },
  ],
  memory: "The user likes physics.",
  ...overrides,
});

const response = (body, status = 200, headers = {}) => new Response(JSON.stringify(body), { status, headers });

function configFor(env = {}) {
  return loadConfig({
    GEMINI_API_KEY: "g-test", GROQ_API_KEY: "q-test", OPENROUTER_API_KEY: "o-test",
    ...env,
  });
}

test("Gemini adapter sends stateless history and extracts Interactions API output", async () => {
  let sent;
  const adapters = createProviderAdapters(async (url, options) => {
    sent = { url, options, body: JSON.parse(options.body) };
    return response({
      model: "gemini-test",
      steps: [{ type: "model_output", content: [{ type: "text", text: "A fan moves air." }] }],
      usage: { total_input_tokens: 30, total_output_tokens: 8, total_tokens: 38 },
    });
  });
  const result = await adapters.gemini(configFor().providers.gemini, raw(), "Iri system prompt");
  assert.equal(sent.url, "https://generativelanguage.googleapis.com/v1beta/interactions");
  assert.equal(sent.options.headers["x-goog-api-key"], "g-test");
  assert.equal(sent.body.store, false);
  assert.equal(sent.body.system_instruction, "Iri system prompt");
  assert.match(sent.body.input[0].text, /Iri: It moves air around a room/);
  assert.equal(result.text, "A fan moves air.");
  assert.equal(result.usage.totalTokens, 38);
});

test("Groq adapter uses its OpenAI-compatible endpoint and auth", async () => {
  let sent;
  const adapters = createProviderAdapters(async (url, options) => {
    sent = { url, options, body: JSON.parse(options.body) };
    return response({ choices: [{ message: { content: "Quick answer" } }], usage: { prompt_tokens: 12, completion_tokens: 3 } });
  });
  const result = await adapters.openAiCompatible(configFor().providers.groq, "groq", "openai/gpt-oss-20b", raw(), "system");
  assert.equal(sent.url, "https://api.groq.com/openai/v1/chat/completions");
  assert.equal(sent.options.headers.authorization, "Bearer q-test");
  assert.equal(sent.body.model, "openai/gpt-oss-20b");
  assert.equal(result.text, "Quick answer");
  assert.equal(result.usage.totalTokens, 15);
});

test("OpenRouter adapter supports a consented base64 crop", async () => {
  let sent;
  const adapters = createProviderAdapters(async (url, options) => {
    sent = { url, options, body: JSON.parse(options.body) };
    return response({ choices: [{ message: { content: "The crop shows a fan." } }], usage: { prompt_tokens: 100, completion_tokens: 8 } });
  });
  const provider = configFor().providers.openrouter;
  const result = await adapters.openAiCompatible(provider, "openrouter", provider.visionModel,
    raw({ task: "image_understanding", image: { mimeType: "image/jpeg", data: "YWJj" } }), "system");
  assert.equal(sent.url, "https://openrouter.ai/api/v1/chat/completions");
  assert.equal(sent.options.headers.authorization, "Bearer o-test");
  assert.match(sent.body.messages.at(-1).content[1].image_url.url, /^data:image\/jpeg;base64,YWJj$/);
  assert.equal(result.text, "The crop shows a fan.");
});

test("routing tries Gemini first and falls back sequentially without fan-out", async () => {
  const config = configFor();
  const calls = [];
  const adapters = {
    async gemini(provider, request) {
      calls.push(["gemini", request.messages.map((m) => m.content)]);
      throw new ProviderError("gemini", 429, "rate_limit", "limited", 1000);
    },
    async openAiCompatible(provider, name, model, request) {
      calls.push([name, request.messages.map((m) => m.content)]);
      return { text: "Iri answer", model, usage: { inputTokens: 5, outputTokens: 3, totalTokens: 8 } };
    },
  };
  const ledger = new MemoryUsageLedger();
  const engine = new UnifiedAiEngine({ config, adapters, ledger, sleep: async () => {} });
  const result = await engine.respond(raw());
  assert.deepEqual(calls.map(([name]) => name), ["gemini", "groq"]);
  assert.deepEqual(calls[0][1], calls[1][1]);
  assert.equal(result.provider, "groq");
  assert.equal(result.fallbackUsed, true);
  assert.deepEqual(await ledger.report(["gemini", "groq"]), {
    gemini: { requests: 1, tokens: 0, inputTokens: 0, outputTokens: 0 },
    groq: { requests: 1, tokens: 8, inputTokens: 5, outputTokens: 3 },
  });
});

test("network failures retry once, while provider outages fall through", async () => {
  const config = configFor();
  const calls = [];
  const adapters = {
    async gemini() { calls.push("gemini"); throw new ProviderError("gemini", 0, "network_error", "down"); },
    async openAiCompatible(_provider, name, model) {
      calls.push(name);
      return { text: "recovered", model, usage: { inputTokens: 1, outputTokens: 1, totalTokens: 2 } };
    },
  };
  const result = await new UnifiedAiEngine({ config, adapters, ledger: new MemoryUsageLedger(), sleep: async () => {} }).respond(raw());
  assert.deepEqual(calls, ["gemini", "gemini", "groq"]);
  assert.equal(result.text, "recovered");
});

test("image requests never route to text-only Groq and require a crop", async () => {
  const config = configFor();
  const calls = [];
  const adapters = {
    async gemini() { calls.push("gemini"); throw new ProviderError("gemini", 404, "model_not_found", "missing"); },
    async openAiCompatible(_provider, name, model) {
      calls.push([name, model]);
      return { text: "Looks like a fan", model, usage: { inputTokens: 2, outputTokens: 2, totalTokens: 4 } };
    },
  };
  const request = raw({ task: "image_understanding", image: { mimeType: "image/jpeg", data: "YWJj" } });
  const result = await new UnifiedAiEngine({ config, adapters, ledger: new MemoryUsageLedger(), sleep: async () => {} }).respond(request);
  assert.deepEqual(calls, ["gemini", ["openrouter", "openrouter/free"]]);
  assert.equal(result.text, "Looks like a fan");
  assert.throws(() => validateRequest(raw({ task: "image_understanding" }), config), { code: "image_required" });
  assert.throws(() => validateRequest(raw({ image: { mimeType: "image/jpeg", data: "YWJj" } }), config), { code: "unexpected_image" });
});

test("daily limits stop before making provider calls", async () => {
  const config = configFor({ GEMINI_DAILY_REQUEST_LIMIT: "1", GROQ_DAILY_REQUEST_LIMIT: "1", OPENROUTER_DAILY_REQUEST_LIMIT: "1" });
  const calls = [];
  const adapters = {
    async gemini() { calls.push("gemini"); return { text: "ok", model: "g", usage: { inputTokens: 1, outputTokens: 1, totalTokens: 2 } }; },
    async openAiCompatible(_p, name, model) { calls.push(name); return { text: "ok", model, usage: { inputTokens: 1, outputTokens: 1, totalTokens: 2 } }; },
  };
  const engine = new UnifiedAiEngine({ config, adapters, ledger: new MemoryUsageLedger(), sleep: async () => {} });
  await engine.respond(raw());
  await engine.respond(raw());
  await engine.respond(raw());
  await assert.rejects(() => engine.respond(raw()), { code: "usage_limit" });
  assert.deepEqual(calls, ["gemini", "groq", "openrouter"]);
});

test("production gateway refuses to start without App Check", async () => {
  const { createApplication } = await import("../src/server.mjs");
  const unsafe = configFor({ NODE_ENV: "production", REQUIRE_APP_CHECK: "false", UPSTASH_REDIS_REST_URL: "https://redis.invalid", UPSTASH_REDIS_REST_TOKEN: "token" });
  assert.throws(() => createApplication({ config: unsafe }), /Production must require Firebase App Check/);
});
