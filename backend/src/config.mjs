const list = (value, fallback) => {
  const parsed = String(value ?? "").split(",").map((x) => x.trim().toLowerCase()).filter(Boolean);
  return parsed.length ? parsed : fallback;
};

const positiveInt = (value, fallback) => {
  const number = Number.parseInt(value ?? "", 10);
  return Number.isFinite(number) && number > 0 ? number : fallback;
};

export function loadConfig(env = process.env) {
  const providers = {
    gemini: {
      name: "gemini",
      apiKey: env.GEMINI_API_KEY ?? "",
      model: env.GEMINI_MODEL || "gemini-3.8-flash",
      endpoint: "https://generativelanguage.googleapis.com/v1beta/interactions",
      dailyRequests: positiveInt(env.GEMINI_DAILY_REQUEST_LIMIT, 20),
      dailyTokens: positiveInt(env.GEMINI_DAILY_TOKEN_LIMIT, 10000),
      capabilities: ["text", "image"],
    },
    groq: {
      name: "groq",
      apiKey: env.GROQ_API_KEY ?? "",
      model: env.GROQ_MODEL || "openai/gpt-oss-20b",
      endpoint: "https://api.groq.com/openai/v1/chat/completions",
      dailyRequests: positiveInt(env.GROQ_DAILY_REQUEST_LIMIT, 20),
      dailyTokens: positiveInt(env.GROQ_DAILY_TOKEN_LIMIT, 10000),
      capabilities: ["text"],
    },
    openrouter: {
      name: "openrouter",
      apiKey: env.OPENROUTER_API_KEY ?? "",
      model: env.OPENROUTER_MODEL || "openrouter/free",
      visionModel: env.OPENROUTER_VISION_MODEL || env.OPENROUTER_MODEL || "openrouter/free",
      endpoint: "https://openrouter.ai/api/v1/chat/completions",
      dailyRequests: positiveInt(env.OPENROUTER_DAILY_REQUEST_LIMIT, 20),
      dailyTokens: positiveInt(env.OPENROUTER_DAILY_TOKEN_LIMIT, 10000),
      capabilities: ["text", "image"],
    },
  };
  const defaultOrder = ["gemini", "groq", "openrouter"];
  const validOrder = (value, fallback) => [...new Set(list(value, fallback).filter((name) => name in providers))];
  return {
    port: positiveInt(env.PORT, 8080),
    environment: env.NODE_ENV || "development",
    requireAppCheck: env.REQUIRE_APP_CHECK === "true",
    firebaseProjectId: env.FIREBASE_PROJECT_ID || "",
    maxInputChars: positiveInt(env.IRIS_MAX_INPUT_CHARS, 6000),
    maxImageBytes: positiveInt(env.IRIS_MAX_IMAGE_BYTES, 700000),
    requestsPerMinute: positiveInt(env.IRIS_REQUESTS_PER_MINUTE, 20),
    providers,
    priorities: {
      conversation: validOrder(env.IRIS_PROVIDER_PRIORITY, defaultOrder),
      fast_chat: validOrder(env.IRIS_FAST_PRIORITY, ["groq", "openrouter", "gemini"]),
      object_explanation: validOrder(env.IRIS_OBJECT_PRIORITY, ["openrouter", "groq", "gemini"]),
      image_understanding: validOrder(env.IRIS_IMAGE_PRIORITY, ["gemini", "openrouter"]),
      multi_ai: validOrder(env.IRIS_MULTI_AI_PRIORITY, defaultOrder),
    },
    redisUrl: env.UPSTASH_REDIS_REST_URL || "",
    redisToken: env.UPSTASH_REDIS_REST_TOKEN || "",
  };
}
