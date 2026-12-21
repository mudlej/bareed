export type CollectorEnv = {
  DB: D1Database;
  RATE_LIMITER?: RateLimit;
  ALLOWED_PACKAGES?: unknown;
  MAX_BODY_BYTES?: unknown;
  REPORTS_PER_CRASH?: unknown;
  REPORTS_PER_PACKAGE?: unknown;
  CRASHES_PER_PACKAGE?: unknown;
  DAILY_REPORTS_PER_PACKAGE?: unknown;
  KEEP_DAYS?: unknown;
  SEEN_KEEP_DAYS?: unknown;
  RATE_LIMIT_PERIOD_SECONDS?: unknown;
};

export type CollectorConfig = {
  allowedPackages: Set<string>;
  maxBodyBytes: number;
  reportsPerCrash: number;
  reportsPerPackage: number;
  crashesPerPackage: number;
  dailyReportsPerPackage: number;
  keepDays: number;
  seenKeepDays: number;
  rateLimitPeriodSeconds: number;
};

const DEFAULT_MAX_BODY_BYTES = 65536;
const DEFAULT_REPORTS_PER_CRASH = 50;
const DEFAULT_REPORTS_PER_PACKAGE = 5000;
const DEFAULT_CRASHES_PER_PACKAGE = 2000;
const DEFAULT_DAILY_REPORTS_PER_PACKAGE = 2000;
const DEFAULT_KEEP_DAYS = 365;
const MAX_KEEP_DAYS = 3650;
const DEFAULT_SEEN_KEEP_DAYS = 35;
const EXPIRED_DAILY_INTAKE_DAYS = 7;
const DEFAULT_RATE_LIMIT_PERIOD_SECONDS = 60;
const CLEANUP_BATCH_SIZE = 1000;
const CLEANUP_DELETE_BUDGET = 40;
const MAX_REPORT_ID_LENGTH = 64;
const MAX_EXCEPTION_LENGTH = 300;
const MAX_ROOT_CAUSE_LENGTH = 300;
const MAX_TEXT_FIELD_LENGTH = 100;
const ACCEPTED_KINDS: ReadonlySet<string> = new Set(["crash"]);
const DAY_MS = 86400000;
const EARLIER_VERSION =
  "excluded.first_version_code IS NOT NULL AND (crashes.first_version_code IS NULL OR excluded.first_version_code < crashes.first_version_code)";
const LATER_VERSION =
  "excluded.last_version_code IS NOT NULL AND (crashes.last_version_code IS NULL OR excluded.last_version_code >= crashes.last_version_code)";

function parsePositiveInt(value: unknown, fallback: number): number {
  if (typeof value === "number") {
    return Number.isSafeInteger(value) && value > 0 ? value : fallback;
  }
  if (typeof value === "string") {
    const trimmed = value.trim();
    if (/^\d+$/.test(trimmed)) {
      const parsed = Number(trimmed);
      if (Number.isSafeInteger(parsed) && parsed > 0) {
        return parsed;
      }
    }
  }
  return fallback;
}

export function parseConfig(env: CollectorEnv): CollectorConfig {
  const rawPackages = typeof env.ALLOWED_PACKAGES === "string" ? env.ALLOWED_PACKAGES : "";
  const allowedPackages = new Set(
    rawPackages
      .split(",")
      .map((entry) => entry.trim())
      .filter((entry) => entry.length > 0)
  );
  const parsedKeepDays = parsePositiveInt(env.KEEP_DAYS, DEFAULT_KEEP_DAYS);
  return {
    allowedPackages,
    maxBodyBytes: parsePositiveInt(env.MAX_BODY_BYTES, DEFAULT_MAX_BODY_BYTES),
    reportsPerCrash: parsePositiveInt(env.REPORTS_PER_CRASH, DEFAULT_REPORTS_PER_CRASH),
    reportsPerPackage: parsePositiveInt(env.REPORTS_PER_PACKAGE, DEFAULT_REPORTS_PER_PACKAGE),
    crashesPerPackage: parsePositiveInt(env.CRASHES_PER_PACKAGE, DEFAULT_CRASHES_PER_PACKAGE),
    dailyReportsPerPackage: parsePositiveInt(
      env.DAILY_REPORTS_PER_PACKAGE,
      DEFAULT_DAILY_REPORTS_PER_PACKAGE
    ),
    keepDays: parsedKeepDays > MAX_KEEP_DAYS ? DEFAULT_KEEP_DAYS : parsedKeepDays,
    seenKeepDays: parsePositiveInt(env.SEEN_KEEP_DAYS, DEFAULT_SEEN_KEEP_DAYS),
    rateLimitPeriodSeconds: parsePositiveInt(env.RATE_LIMIT_PERIOD_SECONDS, DEFAULT_RATE_LIMIT_PERIOD_SECONDS)
  };
}

function stackLines(stackTrace: string): string[] {
  return stackTrace.split(/\r\n|\r|\n/);
}

function classBeforeFirstColon(text: string): string {
  const colon = text.indexOf(":");
  return (colon === -1 ? text : text.slice(0, colon)).trim();
}

export function normalizeStackTrace(stackTrace: string): string[] {
  const lines = stackLines(stackTrace);
  const normalized: string[] = [];
  let firstContentLine = true;
  for (const rawLine of lines) {
    const line = rawLine.trim();
    if (line.length === 0) {
      continue;
    }
    if (/^\.\.\. \d+ more$/.test(line)) {
      continue;
    }
    if (firstContentLine) {
      firstContentLine = false;
      const exceptionClass = classBeforeFirstColon(line);
      if (exceptionClass.length > 0) {
        normalized.push(exceptionClass);
      }
      continue;
    }
    if (line.startsWith("Caused by: ")) {
      const exceptionClass = classBeforeFirstColon(line.slice("Caused by: ".length));
      if (exceptionClass.length > 0) {
        normalized.push(`Caused by: ${exceptionClass}`);
      }
      continue;
    }
    if (line.startsWith("Suppressed: ")) {
      const exceptionClass = classBeforeFirstColon(line.slice("Suppressed: ".length));
      if (exceptionClass.length > 0) {
        normalized.push(`Suppressed: ${exceptionClass}`);
      }
      continue;
    }
    if (line.startsWith("at ")) {
      const paren = line.indexOf("(");
      const symbol = (paren === -1 ? line.slice(3) : line.slice(3, paren)).trim();
      if (symbol.length > 0) {
        normalized.push(`at ${symbol}`);
      }
      continue;
    }
  }
  return normalized;
}

async function sha256Hex(text: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, "0")).join("");
}

export async function computeSignature(packageName: string, stackTrace: string): Promise<string> {
  return sha256Hex([packageName, ...normalizeStackTrace(stackTrace)].join("\n"));
}

function firstExceptionClass(stackTrace: string): string {
  const firstLine = stackLines(stackTrace).map((line) => line.trim()).find((line) => line.length > 0) ?? "";
  return classBeforeFirstColon(firstLine);
}

function lastRootCauseClass(stackTrace: string): string | null {
  let rootCause: string | null = null;
  for (const rawLine of stackLines(stackTrace)) {
    const line = rawLine.trim();
    if (line.startsWith("Caused by: ")) {
      const exceptionClass = classBeforeFirstColon(line.slice("Caused by: ".length));
      rootCause = exceptionClass.length > 0 ? exceptionClass : null;
    }
  }
  return rootCause;
}

export function extractMapId(stackTrace: string): string | null {
  const match = stackTrace.match(/r8-map-id-[0-9a-fA-F]+/);
  return match ? match[0] : null;
}

function textField(value: unknown, maxLength: number): string | null {
  if (typeof value === "string") {
    return value.slice(0, maxLength);
  }
  if (typeof value === "number" && Number.isFinite(value)) {
    return String(value).slice(0, maxLength);
  }
  return null;
}

function reportIdField(value: unknown): string | null {
  let reportId: string | null = null;
  if (typeof value === "string") {
    reportId = value.length > 0 ? value : null;
  } else if (typeof value === "number" && Number.isFinite(value)) {
    reportId = String(value);
  }
  if (reportId === null || reportId.length > MAX_REPORT_ID_LENGTH) {
    return null;
  }
  return reportId;
}

function versionCodeField(value: unknown): number | null {
  if (typeof value === "number") {
    return Number.isSafeInteger(value) && value >= 0 ? value : null;
  }
  if (typeof value === "string") {
    const trimmed = value.trim();
    if (/^\d+$/.test(trimmed)) {
      const parsed = Number(trimmed);
      return Number.isSafeInteger(parsed) ? parsed : null;
    }
  }
  return null;
}

function textResponse(status: number, body: string, extraHeaders?: Record<string, string>): Response {
  const headers = new Headers(extraHeaders);
  headers.set("content-type", "text/plain; charset=utf-8");
  return new Response(body, { status, headers });
}

async function readBoundedBody(request: Request, maxBytes: number): Promise<ArrayBuffer | Response> {
  if (request.body === null) {
    return textResponse(400, "bad request\n");
  }
  const reader = request.body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) {
        break;
      }
      if (value === undefined) {
        continue;
      }
      total += value.byteLength;
      if (total > maxBytes) {
        await reader.cancel().catch(() => {});
        return textResponse(413, "payload too large\n");
      }
      chunks.push(value);
    }
  } catch {
    return textResponse(400, "bad request\n");
  }
  const body = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    body.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return body.buffer;
}

export async function handleFetch(request: Request, env: CollectorEnv): Promise<Response> {
  const url = new URL(request.url);
  if (url.pathname !== "/report") {
    return textResponse(404, "not found\n");
  }
  if (request.method !== "POST") {
    return textResponse(405, "method not allowed\n", { allow: "POST" });
  }

  const config = parseConfig(env);

  if (env.RATE_LIMITER) {
    const clientIp = request.headers.get("CF-Connecting-IP") || "unknown";
    try {
      const outcome = await env.RATE_LIMITER.limit({ key: clientIp });
      if (!outcome.success) {
        return textResponse(429, "rate limited\n", { "Retry-After": String(config.rateLimitPeriodSeconds) });
      }
    } catch {
      return textResponse(503, "service unavailable\n");
    }
  }

  const contentLength = request.headers.get("content-length");
  if (contentLength !== null) {
    const declaredLength = Number(contentLength.trim());
    if (Number.isFinite(declaredLength) && declaredLength > config.maxBodyBytes) {
      return textResponse(413, "payload too large\n");
    }
  }

  const body = await readBoundedBody(request, config.maxBodyBytes);
  if (body instanceof Response) {
    return body;
  }

  const bodyText = new TextDecoder().decode(body);
  let parsed: unknown;
  try {
    parsed = JSON.parse(bodyText);
  } catch {
    return textResponse(400, "bad request\n");
  }
  if (typeof parsed !== "object" || parsed === null || Array.isArray(parsed)) {
    return textResponse(400, "bad request\n");
  }

  const payload = parsed as Record<string, unknown>;
  const rawKind = payload.KIND;
  const kind = rawKind === undefined ? "crash" : rawKind;
  if (typeof kind !== "string" || !ACCEPTED_KINDS.has(kind)) {
    return textResponse(400, "bad request\n");
  }
  const packageName = payload.PACKAGE_NAME;
  if (typeof packageName !== "string" || !config.allowedPackages.has(packageName)) {
    return textResponse(400, "bad request\n");
  }
  const stackTrace = payload.STACK_TRACE;
  if (typeof stackTrace !== "string" || stackTrace.trim().length === 0) {
    return textResponse(400, "bad request\n");
  }

  const reportId = reportIdField(payload.REPORT_ID);
  const nowMs = Date.now();
  const receivedAt = new Date(nowMs).toISOString();
  const day = receivedAt.slice(0, 10);
  const versionCode = versionCodeField(payload.APP_VERSION_CODE);
  const versionName = textField(payload.APP_VERSION_NAME, MAX_TEXT_FIELD_LENGTH);
  const crashDate = textField(payload.USER_CRASH_DATE, MAX_TEXT_FIELD_LENGTH);
  const androidVersion = textField(payload.ANDROID_VERSION, MAX_TEXT_FIELD_LENGTH);
  const phoneModel = textField(payload.PHONE_MODEL, MAX_TEXT_FIELD_LENGTH);
  const mapId = extractMapId(stackTrace);
  const signature = await computeSignature(packageName, stackTrace);
  const exception = firstExceptionClass(stackTrace).slice(0, MAX_EXCEPTION_LENGTH);
  const rawRootCause = lastRootCauseClass(stackTrace);
  const rootCause = rawRootCause === null ? null : rawRootCause.slice(0, MAX_ROOT_CAUSE_LENGTH);

  try {
    if (reportId !== null) {
      const existing = await env.DB.prepare(
        "SELECT 1 FROM seen_reports WHERE package = ? AND report_id = ? LIMIT 1"
      )
        .bind(packageName, reportId)
        .first();
      if (existing !== null) {
        return textResponse(200, "ok\n");
      }
    }

    const stats = await env.DB.prepare(
      `SELECT COALESCE((SELECT accepted FROM daily_intake WHERE package = ? AND day = ?), 0) AS accepted`
    )
      .bind(packageName, day)
      .first<{ accepted: number }>();
    const accepted = Number(stats?.accepted ?? 0);
    const nextMidnightMs = (Math.floor(nowMs / DAY_MS) + 1) * DAY_MS;
    const dailyRetryAfter = Math.min(3600, Math.ceil((nextMidnightMs - nowMs) / 1000));
    if (accepted >= config.dailyReportsPerPackage) {
      return textResponse(429, "daily limit reached\n", { "Retry-After": String(dailyRetryAfter) });
    }

    const insertReport = env.DB.prepare(
      `INSERT INTO reports (
        package, signature, report_id, kind, received_at, crash_date, version_code, version_name,
        android_version, phone_model, map_id, stack_trace, body
      )
      SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?
      WHERE (SELECT COUNT(*) FROM reports WHERE package = ? AND signature = ?) < ?
        AND COALESCE((SELECT stored_reports FROM package_stats WHERE package = ?), 0) < ?
        AND (
          EXISTS (SELECT 1 FROM crashes WHERE package = ? AND signature = ?)
          OR COALESCE((SELECT crash_groups FROM package_stats WHERE package = ?), 0) < ?
        )
        AND COALESCE((SELECT accepted FROM daily_intake WHERE package = ? AND day = ?), 0) < ?`
    ).bind(
      packageName,
      signature,
      reportId,
      kind,
      receivedAt,
      crashDate,
      versionCode,
      versionName,
      androidVersion,
      phoneModel,
      mapId,
      stackTrace,
      bodyText,
      packageName,
      signature,
      config.reportsPerCrash,
      packageName,
      config.reportsPerPackage,
      packageName,
      signature,
      packageName,
      config.crashesPerPackage,
      packageName,
      day,
      config.dailyReportsPerPackage
    );

    const upsertCrash = env.DB.prepare(
      `INSERT INTO crashes (
        package, signature, exception, root_cause, count, first_seen, last_seen,
        first_version_code, first_version_name, last_version_code, last_version_name
      )
      SELECT ?, ?, ?, ?, 1, ?, ?, ?, ?, ?, ?
      WHERE (
          EXISTS (SELECT 1 FROM crashes WHERE package = ? AND signature = ?)
          OR COALESCE((SELECT crash_groups FROM package_stats WHERE package = ?), 0) < ?
        )
        AND COALESCE((SELECT accepted FROM daily_intake WHERE package = ? AND day = ?), 0) < ?
      ON CONFLICT(package, signature) DO UPDATE SET
        count = crashes.count + 1,
        last_seen = excluded.last_seen,
        first_version_code = CASE WHEN ${EARLIER_VERSION} THEN excluded.first_version_code ELSE crashes.first_version_code END,
        first_version_name = CASE WHEN ${EARLIER_VERSION} THEN excluded.first_version_name ELSE crashes.first_version_name END,
        last_version_code = CASE WHEN ${LATER_VERSION} THEN excluded.last_version_code ELSE crashes.last_version_code END,
        last_version_name = CASE WHEN ${LATER_VERSION} THEN excluded.last_version_name ELSE crashes.last_version_name END`
    ).bind(
      packageName,
      signature,
      exception,
      rootCause,
      receivedAt,
      receivedAt,
      versionCode,
      versionName,
      versionCode,
      versionName,
      packageName,
      signature,
      packageName,
      config.crashesPerPackage,
      packageName,
      day,
      config.dailyReportsPerPackage
    );

    const insertDaily = env.DB.prepare(
      `INSERT INTO daily_intake (package, day, accepted)
      SELECT ?, ?, 1
      WHERE COALESCE((SELECT accepted FROM daily_intake WHERE package = ? AND day = ?), 0) < ?
      ON CONFLICT(package, day) DO UPDATE SET accepted = daily_intake.accepted + 1`
    ).bind(
      packageName,
      day,
      packageName,
      day,
      config.dailyReportsPerPackage
    );

    const statements: D1PreparedStatement[] = [];
    if (reportId !== null) {
      statements.push(
        env.DB.prepare(
          `INSERT INTO seen_reports (package, report_id, received_at)
           SELECT ?, ?, ?
           WHERE COALESCE((SELECT accepted FROM daily_intake WHERE package = ? AND day = ?), 0) < ?`
        ).bind(packageName, reportId, receivedAt, packageName, day, config.dailyReportsPerPackage)
      );
    }
    statements.push(insertReport, upsertCrash, insertDaily);
    const batchResults = await env.DB.batch(statements);
    const dailyResult = batchResults[batchResults.length - 1];
    if ((dailyResult?.meta.changes ?? 0) === 0) {
      return textResponse(429, "daily limit reached\n", { "Retry-After": String(dailyRetryAfter) });
    }
  } catch {
    if (reportId !== null) {
      try {
        const existing = await env.DB.prepare(
          "SELECT 1 FROM seen_reports WHERE package = ? AND report_id = ? LIMIT 1"
        )
          .bind(packageName, reportId)
          .first();
        if (existing !== null) {
          return textResponse(200, "ok\n");
        }
      } catch {
        return textResponse(503, "service unavailable\n");
      }
    }
    return textResponse(503, "service unavailable\n");
  }

  return textResponse(200, "ok\n");
}

async function cleanup(
  env: CollectorEnv,
  now: number,
  batchSize: number,
  deleteBudget: number
): Promise<void> {
  const config = parseConfig(env);
  const cutoff = new Date(now - config.keepDays * DAY_MS).toISOString();
  const seenCutoff = new Date(now - config.seenKeepDays * DAY_MS).toISOString();
  const dailyCutoff = new Date(now - EXPIRED_DAILY_INTAKE_DAYS * DAY_MS).toISOString().slice(0, 10);
  const targets = [
    {
      table: "reports",
      cutoff,
      sql: "DELETE FROM reports WHERE id IN (SELECT id FROM reports WHERE received_at < ? LIMIT ?)"
    },
    {
      table: "seen_reports",
      cutoff: seenCutoff,
      sql: `DELETE FROM seen_reports
            WHERE (package, report_id) IN (
              SELECT package, report_id FROM seen_reports WHERE received_at < ? LIMIT ?
            )`
    },
    {
      table: "crashes",
      cutoff,
      sql: `DELETE FROM crashes
            WHERE (package, signature) IN (
              SELECT package, signature FROM crashes WHERE last_seen < ? LIMIT ?
            )`
    },
    {
      table: "daily_intake",
      cutoff: dailyCutoff,
      sql: `DELETE FROM daily_intake
            WHERE (package, day) IN (
              SELECT package, day FROM daily_intake WHERE day < ? LIMIT ?
            )`
    }
  ];
  const active = targets.map(() => true);
  let activeCount = targets.length;
  let nextIndex = 0;
  let spent = 0;
  while (spent < deleteBudget && activeCount > 0) {
    if (!active[nextIndex]) {
      nextIndex = (nextIndex + 1) % targets.length;
      continue;
    }
    const target = targets[nextIndex];
    const result = await env.DB.prepare(target.sql).bind(target.cutoff, batchSize).run();
    spent += 1;
    const changes = result.meta.changes ?? 0;
    if (changes < batchSize) {
      active[nextIndex] = false;
      activeCount -= 1;
    }
    nextIndex = (nextIndex + 1) % targets.length;
  }
}

export async function handleScheduled(
  env: CollectorEnv,
  now: number = Date.now(),
  batchSize: number = CLEANUP_BATCH_SIZE,
  deleteBudget: number = CLEANUP_DELETE_BUDGET
): Promise<void> {
  await cleanup(env, now, batchSize, deleteBudget);
}

export default {
  async fetch(request, env) {
    return handleFetch(request, env);
  },
  async scheduled(_controller, env, _ctx) {
    return handleScheduled(env);
  }
} satisfies ExportedHandler<Env>;
