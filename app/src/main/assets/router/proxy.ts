/**
 * VibeDroid Smart Fallback Proxy (Bun)
 * ------------------------------------
 * OpenAI-compatible endpoint on http://127.0.0.1:4097/v1 that pools free API keys
 * from OpenRouter, Google AI Studio (Gemini), NVIDIA NIM, Groq, Cerebras, Mistral,
 * local Ollama and custom OpenAI-compatible endpoints.
 *
 * When a provider answers with 429 (rate limit), 402 (payment required), 503
 * (unavailable) or another retryable error, the proxy transparently moves to the next
 * key/model in priority order. SSE streams are piped straight through once a provider
 * accepts the request, so the OpenCode session never notices the switch.
 *
 * Configuration: ~/.config/opencode/router.json (written by OpenCodeConfigManager).
 * Environment: VIBEDROID_ROUTER_CONFIG, VIBEDROID_ROUTER_PORT, VIBEDROID_ROUTER_HOST.
 */

import { existsSync, readFileSync } from "node:fs";

interface PoolEntry {
  id: string;
  providerId: string;
  name: string;
  baseUrl: string;
  apiKey: string;
  priority: number;
  local?: boolean;
  models: string[];
}

interface RouterConfig {
  version?: number;
  port?: number;
  providers?: PoolEntry[];
}

interface Candidate {
  entry: PoolEntry;
  model: string;
}

const HOST = process.env.VIBEDROID_ROUTER_HOST || "127.0.0.1";
const PORT = Number(process.env.VIBEDROID_ROUTER_PORT || 4097);
const CONFIG_PATH =
  process.env.VIBEDROID_ROUTER_CONFIG ||
  `${process.env.HOME || "."}/.config/opencode/router.json`;
const CONFIG_RELOAD_MS = 1000;

const RETRYABLE_STATUSES = new Set([401, 402, 403, 404, 408, 409, 425, 429, 500, 502, 503, 504]);
const STARTED_AT = Date.now();

const CORS_HEADERS: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "*",
};

let cachedConfig: RouterConfig = { providers: [] };
let cachedConfigMtime = -1;
let lastConfigRead = 0;

function loadConfig(force = false): RouterConfig {
  const now = Date.now();
  if (!force && now - lastConfigRead < CONFIG_RELOAD_MS) return cachedConfig;
  lastConfigRead = now;
  try {
    if (!existsSync(CONFIG_PATH)) {
      cachedConfig = { providers: [] };
      cachedConfigMtime = -1;
      return cachedConfig;
    }
    const stat = Bun.file(CONFIG_PATH);
    const mtime = stat.lastModified || 0;
    if (!force && mtime === cachedConfigMtime) return cachedConfig;
    const parsed = JSON.parse(readFileSync(CONFIG_PATH, "utf8")) as RouterConfig;
    cachedConfig = parsed && typeof parsed === "object" ? parsed : { providers: [] };
    cachedConfigMtime = mtime;
  } catch (error) {
    console.error(`[router] cannot read ${CONFIG_PATH}: ${String(error)}`);
  }
  return cachedConfig;
}

function entries(): PoolEntry[] {
  const config = loadConfig();
  const list = Array.isArray(config.providers) ? config.providers : [];
  return list
    .filter((entry) => entry && typeof entry.baseUrl === "string" && entry.baseUrl.length > 0)
    .map((entry) => ({
      ...entry,
      models: Array.isArray(entry.models) ? entry.models.filter((m) => typeof m === "string" && m.length > 0) : [],
      priority: typeof entry.priority === "number" ? entry.priority : 999,
    }))
    .sort((a, b) => a.priority - b.priority);
}

function normalizeRequestedModel(rawModel: unknown): string {
  if (typeof rawModel !== "string") return "auto";
  let model = rawModel.trim();
  if (model.startsWith("vibedroid/")) model = model.slice("vibedroid/".length);
  return model || "auto";
}

/** Builds the ordered attempt list: requested model across all keys first, then the rest of the pool. */
function buildCandidates(requested: string): Candidate[] {
  const pool = entries();
  const all: Candidate[] = [];
  const primary: Candidate[] = [];
  const seen = new Set<string>();

  const add = (target: Candidate[], entry: PoolEntry, model: string) => {
    const key = `${entry.id}::${model}`;
    if (seen.has(key)) return;
    seen.add(key);
    target.push({ entry, model });
  };

  for (const entry of pool) {
    const models = entry.models.length > 0 ? entry.models : ["auto"];
    for (const model of models) {
      if (requested !== "auto" && model === requested) add(primary, entry, model);
    }
  }
  for (const candidate of primary) all.push(candidate);
  for (const candidate of primary) seen.delete(`${candidate.entry.id}::${candidate.model}`);

  // Everything else in priority order (other models of the same key, then other keys).
  for (const entry of pool) {
    const models = entry.models.length > 0 ? entry.models : ["auto"];
    for (const model of models) add(all, entry, model);
  }
  return all;
}

function upstreamUrl(baseUrl: string): string {
  const trimmed = baseUrl.replace(/\/+$/, "");
  if (trimmed.endsWith("/chat/completions")) return trimmed;
  return `${trimmed}/chat/completions`;
}

function upstreamHeaders(entry: PoolEntry, stream: boolean): Record<string, string> {
  const headers: Record<string, string> = {
    "Content-Type": "application/json",
    Accept: stream ? "text/event-stream" : "application/json",
  };
  if (entry.apiKey) {
    headers["Authorization"] = `Bearer ${entry.apiKey}`;
  }
  if (entry.baseUrl.includes("openrouter.ai")) {
    headers["HTTP-Referer"] = "https://vibedroid.app";
    headers["X-Title"] = "VibeDroid";
  }
  if (entry.providerId === "openrouter" || entry.baseUrl.includes("openrouter.ai")) {
    // OpenRouter recommends these headers but works without them for :free models.
    headers["X-OpenRouter-Title"] = "VibeDroid";
  }
  return headers;
}

function upstreamModelName(entry: PoolEntry, model: string): string {
  const prefix = `${entry.providerId}/`;
  if (entry.providerId !== "custom" && model.startsWith(prefix)) {
    return model.slice(prefix.length);
  }
  return model;
}

function preparePayload(original: Record<string, unknown>, entry: PoolEntry, model: string): Record<string, unknown> {
  const payload: Record<string, unknown> = {
    ...original,
    model: upstreamModelName(entry, model),
    stream: original.stream === true,
  };
  if (entry.providerId === "gemini") {
    // Gemini's OpenAI compatibility layer rejects some optional OpenAI fields.
    delete payload.stream_options;
  }
  return payload;
}

function jsonResponse(data: unknown, status = 200, extraHeaders: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      ...CORS_HEADERS,
      ...extraHeaders,
    },
  });
}

function errorBody(message: string, type: string, code: string, attempts?: unknown[]): Record<string, unknown> {
  const error: Record<string, unknown> = { message, type, code };
  if (attempts && attempts.length > 0) error.attempts = attempts;
  return { error };
}

function modelsResponse(): Response {
  const created = Math.floor(STARTED_AT / 1000);
  const data: Array<Record<string, unknown>> = [
    { id: "auto", object: "model", created, owned_by: "vibedroid" },
  ];
  const seen = new Set<string>(["auto"]);
  for (const entry of entries()) {
    for (const model of entry.models) {
      if (seen.has(model)) continue;
      seen.add(model);
      data.push({ id: model, object: "model", created, owned_by: entry.name || entry.providerId });
    }
  }
  return jsonResponse({ object: "list", data });
}

async function readJsonBody(request: Request): Promise<Record<string, unknown> | null> {
  try {
    const parsed = await request.json();
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
      return parsed as Record<string, unknown>;
    }
  } catch {
    // handled below
  }
  return null;
}

async function handleChatCompletions(request: Request): Promise<Response> {
  const body = await readJsonBody(request);
  if (!body) {
    return jsonResponse(errorBody("Request body must be a JSON object", "invalid_request_error", "invalid_json"), 400);
  }
  const requestedModel = normalizeRequestedModel(body.model);
  const stream = body.stream === true;
  const candidates = buildCandidates(requestedModel);

  if (candidates.length === 0) {
    return jsonResponse(
      errorBody(
        "No API keys are configured in the VibeDroid key pool. Add a key in the Engine tab.",
        "router_error",
        "no_providers",
      ),
      503,
    );
  }

  const attempts: Array<Record<string, unknown>> = [];

  for (const candidate of candidates) {
    const { entry, model } = candidate;
    const payload = preparePayload(body, entry, model);
    const url = upstreamUrl(entry.baseUrl);
    const controller = new AbortController();
    const connectTimer = setTimeout(() => controller.abort(), 90_000);
    let upstream: Response;
    try {
      upstream = await fetch(url, {
        method: "POST",
        headers: upstreamHeaders(entry, stream),
        body: JSON.stringify(payload),
        signal: controller.signal,
      });
    } catch (error) {
      clearTimeout(connectTimer);
      const reason = error instanceof Error ? error.message : String(error);
      attempts.push({ provider: entry.name, providerId: entry.providerId, model, error: reason });
      console.error(`[router] ${entry.providerId}/${model} network error: ${reason}`);
      continue;
    }
    clearTimeout(connectTimer);

    if (upstream.ok) {
      const contentType = upstream.headers.get("content-type") || (stream ? "text/event-stream; charset=utf-8" : "application/json");
      const headers: Record<string, string> = {
        "Content-Type": contentType,
        "Cache-Control": "no-cache",
        "X-VibeDroid-Provider": entry.id,
        "X-VibeDroid-Provider-Id": entry.providerId,
        "X-VibeDroid-Model": model,
        "X-VibeDroid-Attempts": String(attempts.length + 1),
        ...CORS_HEADERS,
      };
      if (stream) headers["Connection"] = "keep-alive";
      console.log(`[router] ${entry.providerId}/${model} -> ${upstream.status} (attempt ${attempts.length + 1})`);
      if (stream && upstream.body) {
        return new Response(upstream.body, { status: upstream.status, headers });
      }
      return new Response(upstream.body, { status: upstream.status, headers });
    }

    // Retryable failure: drain/cancel the body and move to the next key or model.
    let detail = "";
    try {
      detail = (await upstream.text()).slice(0, 500);
    } catch {
      // ignore
    }
    attempts.push({
      provider: entry.name,
      providerId: entry.providerId,
      model,
      status: upstream.status,
      detail,
    });
    console.error(`[router] ${entry.providerId}/${model} -> ${upstream.status}, trying next candidate`);

    if (!RETRYABLE_STATUSES.has(upstream.status)) {
      // The request itself is likely invalid (400/413/422): return the provider error as-is.
      const isJson = (upstream.headers.get("content-type") || "").includes("json");
      const message = isJson ? detail : JSON.stringify({ error: { message: detail, status: upstream.status } });
      return new Response(
        detail,
        {
          status: upstream.status,
          headers: {
            "Content-Type": upstream.headers.get("content-type") || "application/json",
            ...CORS_HEADERS,
            "X-VibeDroid-Provider": entry.id,
            "X-VibeDroid-Model": model,
          },
        },
      );
    }
  }

  return jsonResponse(
    errorBody(
      "All providers in the VibeDroid pool failed or are rate limited. Try again later or add another key.",
      "router_error",
      "all_providers_failed",
      attempts,
    ),
    503,
    { "X-VibeDroid-Attempts": String(attempts.length) },
  );
}

const server = Bun.serve({
  hostname: HOST,
  port: PORT,
  idleTimeout: 255,
  async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);
    const path = url.pathname.replace(/\/+$/, "") || "/";

    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }

    if (request.method === "GET" && (path === "/health" || path === "/")) {
      const pool = entries();
      return jsonResponse({
        ok: true,
        service: "vibedroid-fallback-router",
        port: PORT,
        uptimeSec: Math.floor((Date.now() - STARTED_AT) / 1000),
        providers: pool.length,
        models: pool.reduce((sum, entry) => sum + entry.models.length, 0),
        configPath: CONFIG_PATH,
      });
    }

    if (request.method === "GET" && (path === "/v1/models" || path === "/models")) {
      return modelsResponse();
    }

    if (request.method === "POST" && (path === "/v1/chat/completions" || path === "/chat/completions")) {
      return handleChatCompletions(request);
    }

    return jsonResponse(errorBody(`Unknown route ${request.method} ${path}`, "invalid_request_error", "not_found"), 404);
  },
});

console.log(`[router] VibeDroid fallback router listening on http://${HOST}:${server.port}`);
console.log(`[router] config: ${CONFIG_PATH}`);
