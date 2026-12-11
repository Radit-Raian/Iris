export class ProviderError extends Error {
  constructor(provider, status, code, message, retryAfterMs = 0) {
    super(message);
    this.name = "ProviderError";
    this.provider = provider;
    this.status = status;
    this.code = code;
    this.retryAfterMs = retryAfterMs;
  }
}

const retryAfter = (headers) => {
  const raw = headers.get("retry-after") || headers.get("x-ratelimit-reset-requests") ||
    headers.get("x-ratelimit-reset-tokens");
  if (!raw) return 0;
  const seconds = Number(raw);
  if (Number.isFinite(seconds)) return Math.max(0, Math.min(seconds * 1000, 24 * 60 * 60 * 1000));
  const duration = [...raw.matchAll(/([0-9.]+)(ms|s|m|h)/g)];
  if (duration.length) {
    const scale = { ms: 1, s: 1000, m: 60_000, h: 3_600_000 };
    const total = duration.reduce((sum, match) => sum + Number(match[1]) * scale[match[2]], 0);
    return Math.max(0, Math.min(total, 24 * 60 * 60 * 1000));
  }
  const date = Date.parse(raw);
  return Number.isFinite(date) ? Math.max(0, Math.min(date - Date.now(), 24 * 60 * 60 * 1000)) : 0;
};

async function postJson({ provider, url, headers, body, fetchImpl, timeoutMs = 18000 }) {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const response = await fetchImpl(url, {
      method: "POST",
      headers: { "content-type": "application/json", ...headers },
      body: JSON.stringify(body),
      signal: controller.signal,
    });
    const data = await response.json().catch(() => ({}));
    if (!response.ok) {
      const error = data?.error ?? data;
      const code = String(error?.status ?? error?.code ?? error?.type ?? `http_${response.status}`).toLowerCase();
      throw new ProviderError(provider, response.status, code,
        String(error?.message ?? error?.error?.message ?? `HTTP ${response.status}`).slice(0, 300),
        retryAfter(response.headers));
    }
    return data;
  } catch (error) {
    if (error instanceof ProviderError) throw error;
    const timedOut = error?.name === "AbortError";
    throw new ProviderError(provider, timedOut ? 408 : 0, timedOut ? "timeout" : "network_error",
      timedOut ? "Provider request timed out" : "Provider network request failed");
  } finally {
    clearTimeout(timeout);
  }
}

const estimateTokens = (text) => Math.ceil(String(text).length / 4);

function extractUsage(usage = {}) {
  const inputTokens = Number(usage.prompt_tokens ?? usage.total_input_tokens ?? usage.promptTokenCount ?? 0) || 0;
  const outputTokens = Number(usage.completion_tokens ?? usage.total_output_tokens ?? usage.candidatesTokenCount ?? 0) || 0;
  const totalTokens = Number(usage.total_tokens ?? usage.totalTokenCount ?? (inputTokens + outputTokens)) || 0;
  return { inputTokens, outputTokens, totalTokens, estimated: totalTokens === 0 };
}

const textFromOpenAi = (data) => data?.choices?.[0]?.message?.content;

export function createProviderAdapters(fetchImpl = fetch) {
  return {
    async gemini(provider, request, systemInstruction) {
      const transcript = request.messages.map((m) => `${m.role === "assistant" ? "Iri" : "User"}: ${m.content}`).join("\n");
      const input = [{ type: "text", text: transcript }];
      if (request.image) input.push({ type: "image", data: request.image.data, mime_type: request.image.mimeType });
      const data = await postJson({
        provider: "gemini", url: provider.endpoint,
        headers: { "x-goog-api-key": provider.apiKey },
        body: {
          model: provider.model,
          store: false,
          system_instruction: systemInstruction,
          input,
          generation_config: { max_output_tokens: 400 },
        },
        fetchImpl,
      });
      const text = (data.steps ?? []).filter((step) => step.type === "model_output")
        .flatMap((step) => step.content ?? []).filter((part) => part.type === "text")
        .map((part) => part.text).join("\n").trim();
      if (!text) throw new ProviderError("gemini", 502, "empty_response", "Gemini returned no text");
      const usage = extractUsage(data.usage);
      if (usage.estimated) {
        usage.inputTokens = estimateTokens(transcript);
        usage.outputTokens = estimateTokens(text);
        usage.totalTokens = usage.inputTokens + usage.outputTokens;
      }
      return { text, usage, model: data.model || provider.model };
    },

    async openAiCompatible(provider, name, model, request, systemInstruction) {
      const messages = [{ role: "system", content: systemInstruction }, ...request.messages.map((message) => {
        if (message.role === "user" && request.image && message === request.messages.at(-1)) {
          return {
            role: "user",
            content: [
              { type: "text", text: message.content },
              { type: "image_url", image_url: { url: `data:${request.image.mimeType};base64,${request.image.data}` } },
            ],
          };
        }
        return { role: message.role, content: message.content };
      })];
      const data = await postJson({
        provider: name, url: provider.endpoint,
        headers: {
          authorization: `Bearer ${provider.apiKey}`,
          ...(name === "openrouter" ? { "http-referer": "https://iris.app", "x-title": "IRIS" } : {}),
        },
        body: {
          model, messages, max_completion_tokens: 400, temperature: 0.7,
          ...(name === "openrouter" ? { provider: { data_collection: "deny" } } : {}),
        },
        fetchImpl,
      });
      const text = textFromOpenAi(data);
      if (typeof text !== "string" || !text.trim()) {
        throw new ProviderError(name, 502, "empty_response", `${name} returned no text`);
      }
      const usage = extractUsage(data.usage);
      if (usage.estimated) {
        const inputText = request.messages.map((message) => message.content).join(" ");
        usage.inputTokens = estimateTokens(inputText);
        usage.outputTokens = estimateTokens(text);
        usage.totalTokens = usage.inputTokens + usage.outputTokens;
      }
      return { text: text.trim(), usage, model: data.model || model };
    },
  };
}

export function isFallbackError(error) {
  if (!(error instanceof ProviderError)) return false;
  if ([0, 401, 403, 404, 408, 429].includes(error.status) || error.status >= 500) return true;
  if (error.status === 400 && /model.*(not found|unavailable|unsupported)/i.test(error.message)) return true;
  return ["model_not_found", "not_found", "invalid_model", "model_unavailable", "service_unavailable"]
    .some((code) => error.code.includes(code));
}
