const DAY_MS = 24 * 60 * 60 * 1000;
const utcDay = (now) => new Date(now).toISOString().slice(0, 10);

export class MemoryUsageLedger {
  constructor({ clock = Date.now } = {}) {
    this.clock = clock;
    this.days = new Map();
    this.cooldowns = new Map();
    this.minuteRequests = new Map();
  }

  #key(provider) { return `${utcDay(this.clock())}:${provider}`; }

  async reserve(provider, { dailyRequests, dailyTokens }, estimatedTokens) {
    const cooldown = this.cooldowns.get(provider) ?? 0;
    if (cooldown > this.clock()) return { allowed: false, reason: "cooldown" };
    const key = this.#key(provider);
    const entry = this.days.get(key) ?? { requests: 0, tokens: 0, inputTokens: 0, outputTokens: 0 };
    if (entry.requests >= dailyRequests) return { allowed: false, reason: "daily_requests" };
    if (entry.tokens + estimatedTokens > dailyTokens) return { allowed: false, reason: "daily_tokens" };
    entry.requests += 1;
    entry.tokens += estimatedTokens;
    this.days.set(key, entry);
    return { allowed: true, reservation: estimatedTokens };
  }

  async settle(provider, reservation, usage) {
    const entry = this.days.get(this.#key(provider));
    if (!entry) return;
    entry.tokens = Math.max(0, entry.tokens - reservation + usage.totalTokens);
    entry.inputTokens += usage.inputTokens;
    entry.outputTokens += usage.outputTokens;
  }

  async release(provider, reservation) {
    const entry = this.days.get(this.#key(provider));
    if (entry) entry.tokens = Math.max(0, entry.tokens - reservation);
  }

  async cooldown(provider, ms) { this.cooldowns.set(provider, this.clock() + ms); }

  async allowCaller(caller, limit) {
    const minute = Math.floor(this.clock() / 60000);
    const key = `${minute}:${caller}`;
    const count = (this.minuteRequests.get(key) ?? 0) + 1;
    this.minuteRequests.set(key, count);
    for (const old of this.minuteRequests.keys()) if (!old.startsWith(`${minute}:`)) this.minuteRequests.delete(old);
    return count <= limit;
  }

  async report(providers) {
    return Object.fromEntries(providers.map((name) => [name, this.days.get(`${utcDay(this.clock())}:${name}`) ?? {
      requests: 0, tokens: 0, inputTokens: 0, outputTokens: 0,
    }]));
  }
}

/** Upstash REST-backed ledger. All reservations are atomic across service instances. */
export class RedisUsageLedger {
  constructor({ url, token, fetchImpl = fetch, clock = Date.now }) {
    this.url = url.replace(/\/$/, "");
    this.token = token;
    this.fetchImpl = fetchImpl;
    this.clock = clock;
  }

  async #command(command) {
    const response = await this.fetchImpl(this.url, {
      method: "POST",
      headers: { authorization: `Bearer ${this.token}`, "content-type": "application/json" },
      body: JSON.stringify(command),
    });
    if (!response.ok) throw new Error("Usage store unavailable");
    const data = await response.json();
    if (data.error) throw new Error("Usage store command failed");
    return data.result;
  }

  #day() { return utcDay(this.clock()); }

  async reserve(provider, limits, estimate) {
    const key = `iris:usage:${this.#day()}:${provider}`;
    const cooldownKey = `iris:cooldown:${provider}`;
    const script = "local cd=redis.call('GET',KEYS[2]); if cd and tonumber(cd)>tonumber(ARGV[1]) then return {0,'cooldown'} end; local r=tonumber(redis.call('HGET',KEYS[1],'requests') or '0'); local t=tonumber(redis.call('HGET',KEYS[1],'tokens') or '0'); if r>=tonumber(ARGV[2]) then return {0,'daily_requests'} end; if t+tonumber(ARGV[3])>tonumber(ARGV[4]) then return {0,'daily_tokens'} end; redis.call('HINCRBY',KEYS[1],'requests',1); redis.call('HINCRBY',KEYS[1],'tokens',ARGV[3]); redis.call('EXPIRE',KEYS[1],ARGV[5]); return {1,ARGV[3]}";
    const result = await this.#command(["EVAL", script, 2, key, cooldownKey, this.clock(), limits.dailyRequests, estimate, limits.dailyTokens, Math.ceil(DAY_MS / 1000) * 2]);
    return result?.[0] === 1 ? { allowed: true, reservation: Number(result[1]) } : { allowed: false, reason: result?.[1] ?? "usage_store" };
  }

  async settle(provider, reservation, usage) {
    const key = `iris:usage:${this.#day()}:${provider}`;
    await this.#command(["EVAL", "redis.call('HINCRBY',KEYS[1],'tokens',ARGV[1]); redis.call('HINCRBY',KEYS[1],'inputTokens',ARGV[2]); redis.call('HINCRBY',KEYS[1],'outputTokens',ARGV[3]); return 1", 1, key,
      usage.totalTokens - reservation, usage.inputTokens, usage.outputTokens]);
  }

  async release(provider, reservation) {
    const key = `iris:usage:${this.#day()}:${provider}`;
    await this.#command(["HINCRBY", key, "tokens", -reservation]);
  }

  async cooldown(provider, ms) {
    await this.#command(["SET", `iris:cooldown:${provider}`, this.clock() + ms, "PX", Math.max(ms, 1000)]);
  }

  async allowCaller(caller, limit) {
    const key = `iris:caller:${this.#day()}:${Math.floor(this.clock() / 60000)}:${caller}`;
    const result = await this.#command(["EVAL", "local n=redis.call('INCR',KEYS[1]); if n==1 then redis.call('EXPIRE',KEYS[1],120) end; return n", 1, key]);
    return Number(result) <= limit;
  }

  async report(providers) {
    const data = {};
    for (const provider of providers) {
      const result = await this.#command(["HGETALL", `iris:usage:${this.#day()}:${provider}`]);
      const pairs = Array.isArray(result) ? result : [];
      data[provider] = Object.fromEntries(Array.from({ length: pairs.length / 2 }, (_, i) => [pairs[i * 2], Number(pairs[i * 2 + 1])]))
      for (const key of ["requests", "tokens", "inputTokens", "outputTokens"]) data[provider][key] ??= 0;
    }
    return data;
  }
}
