import { createExecutionContext, createScheduledController, env } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";
import worker, {
  computeSignature,
  handleFetch,
  handleScheduled,
  parseConfig,
  type CollectorEnv
} from "../src/index";

const DAY_MS = 86400000;
const PACKAGE = "com.example.app";
const OTHER_PACKAGE = "com.example.other";

const STACK_TRACE = [
  "com.example.crash.IllegalStateException: boom",
  "\tat com.example.crash.Exploder.explode(Exploder.java:42)",
  "\tat com.example.crash.Renderer.draw(Renderer.java:17)",
  "\tat ko.p(r8-map-id-c21c48deadbeef:52)",
  "Caused by: java.lang.IllegalArgumentException: bad value",
  "\tat com.example.crash.Parser.parse(Parser.java:9)",
  "\t... 2 more"
].join("\n");

const OTHER_STACK_TRACE = [
  "com.example.crash.IllegalStateException: a different message",
  "\tat com.example.crash.Exploder.explode(Exploder.java:84)",
  "\tat com.example.crash.Renderer.draw(Renderer.java:33)",
  "\tat ko.p(r8-map-id-c21c48deadbeef:99)",
  "Caused by: java.lang.IllegalArgumentException: another value",
  "\tat com.example.crash.Parser.parse(Parser.java:18)",
  "\t... 7 more"
].join("\n");

const VALID_PAYLOAD = {
  PACKAGE_NAME: PACKAGE,
  REPORT_ID: "report-1",
  STACK_TRACE,
  USER_CRASH_DATE: "2026-12-19T10:00:00.000Z",
  APP_VERSION_CODE: "123",
  APP_VERSION_NAME: "1.2.3",
  ANDROID_VERSION: "14",
  PHONE_MODEL: "Example Phone"
};

function testEnv(overrides: Partial<CollectorEnv> = {}): CollectorEnv {
  return {
    DB: env.DB,
    RATE_LIMITER: undefined,
    ALLOWED_PACKAGES: PACKAGE,
    MAX_BODY_BYTES: "65536",
    REPORTS_PER_CRASH: "50",
    KEEP_DAYS: "365",
    ...overrides
  };
}

function reportRequest(payload: unknown, headers: Record<string, string> = {}, rawBody?: string): Request {
  const body = rawBody ?? JSON.stringify(payload);
  return new Request("https://collector.test/report", {
    method: "POST",
    headers: {
      "content-type": "application/json",
      "CF-Connecting-IP": "203.0.113.10",
      ...headers
    },
    body
  });
}

async function countRows(table: "reports" | "crashes" | "seen_reports" | "package_stats" | "daily_intake"): Promise<number> {
  const row = await env.DB.prepare(`SELECT COUNT(*) AS total FROM ${table}`).first<{ total: number }>();
  return row?.total ?? 0;
}

function staleStatsDb(staleAccepted: number, onBatch: () => Promise<void>): D1Database {
  return {
    prepare(sql: string) {
      let params: unknown[] = [];
      const statement = {
        bind(...values: unknown[]) {
          params = values;
          return statement;
        },
        async run() {
          return env.DB.prepare(sql).bind(...params).run();
        },
        async first() {
          if (sql.includes("FROM daily_intake") && sql.includes("AS accepted")) {
            return { crash_groups: 0, crash_exists: 0, accepted: staleAccepted };
          }
          return env.DB.prepare(sql).bind(...params).first();
        },
        async all() {
          return env.DB.prepare(sql).bind(...params).all();
        },
        toReal() {
          return env.DB.prepare(sql).bind(...params);
        }
      };
      return statement as unknown as D1PreparedStatement;
    },
    async batch(statements: D1PreparedStatement[]) {
      await onBatch();
      return env.DB.batch(
        statements.map((statement) => (statement as D1PreparedStatement & { toReal: () => D1PreparedStatement }).toReal())
      );
    }
  } as unknown as D1Database;
}

function recordingDb(log: Array<{ sql: string; params: unknown[] }>): D1Database {
  return {
    prepare(sql: string) {
      let params: unknown[] = [];
      const statement = {
        bind(...values: unknown[]) {
          params = values;
          return statement;
        },
        async run() {
          log.push({ sql, params });
          return env.DB.prepare(sql).bind(...params).run();
        },
        async first() {
          return env.DB.prepare(sql).bind(...params).first();
        },
        async all() {
          return env.DB.prepare(sql).bind(...params).all();
        },
        toReal() {
          log.push({ sql, params });
          return env.DB.prepare(sql).bind(...params);
        }
      };
      return statement as unknown as D1PreparedStatement;
    },
    async batch(statements: D1PreparedStatement[]) {
      return env.DB.batch(
        statements.map((statement) => {
          const recorded = statement as unknown as { toReal: () => D1PreparedStatement };
          return recorded.toReal();
        })
      );
    }
  } as unknown as D1Database;
}

beforeEach(async () => {
  await env.DB.batch([
    env.DB.prepare("DELETE FROM reports"),
    env.DB.prepare("DELETE FROM seen_reports"),
    env.DB.prepare("DELETE FROM crashes"),
    env.DB.prepare("DELETE FROM package_stats"),
    env.DB.prepare("DELETE FROM daily_intake")
  ]);
});

describe("POST /report", () => {
  it("stores a report and its crash", async () => {
    const bodyText = JSON.stringify(VALID_PAYLOAD);
    const response = await handleFetch(reportRequest(VALID_PAYLOAD, {}, bodyText), testEnv());

    expect(response.status).toBe(200);
    expect(await response.text()).toBe("ok\n");
    expect(await countRows("reports")).toBe(1);
    expect(await countRows("crashes")).toBe(1);

    const report = await env.DB.prepare("SELECT * FROM reports").first<Record<string, unknown>>();
    expect(report).toMatchObject({
      package: PACKAGE,
      report_id: "report-1",
      crash_date: "2026-12-19T10:00:00.000Z",
      version_code: 123,
      version_name: "1.2.3",
      android_version: "14",
      phone_model: "Example Phone",
      map_id: "r8-map-id-c21c48deadbeef",
      stack_trace: STACK_TRACE,
      body: bodyText
    });
    expect(report?.received_at).toMatch(/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z$/);
    expect(report?.signature).toBe(await computeSignature(PACKAGE, STACK_TRACE));

    const crash = await env.DB.prepare("SELECT * FROM crashes").first<Record<string, unknown>>();
    expect(crash).toMatchObject({
      package: PACKAGE,
      signature: await computeSignature(PACKAGE, STACK_TRACE),
      exception: "com.example.crash.IllegalStateException",
      root_cause: "java.lang.IllegalArgumentException",
      count: 1,
      first_version_code: 123,
      first_version_name: "1.2.3",
      last_version_code: 123,
      last_version_name: "1.2.3"
    });
    expect(crash?.first_seen).toBe(report?.received_at);
    expect(crash?.last_seen).toBe(report?.received_at);
  });

  it("defaults the report kind to crash", async () => {
    const response = await handleFetch(reportRequest(VALID_PAYLOAD), testEnv());

    expect(response.status).toBe(200);
    const report = await env.DB.prepare("SELECT kind FROM reports").first<{ kind: string }>();
    expect(report?.kind).toBe("crash");
  });

  it("accepts an explicit crash kind", async () => {
    const response = await handleFetch(reportRequest({ ...VALID_PAYLOAD, KIND: "crash" }), testEnv());

    expect(response.status).toBe(200);
    const report = await env.DB.prepare("SELECT kind FROM reports").first<{ kind: string }>();
    expect(report?.kind).toBe("crash");
  });

  it("rejects an unknown or non-string kind without storing anything", async () => {
    for (const KIND of ["feedback", 1, null]) {
      const response = await handleFetch(reportRequest({ ...VALID_PAYLOAD, KIND }), testEnv());
      expect(response.status).toBe(400);
    }
    expect(await countRows("reports")).toBe(0);
    expect(await countRows("crashes")).toBe(0);
  });

  it("returns 200 for a duplicate report id without changing anything", async () => {
    const first = await handleFetch(reportRequest(VALID_PAYLOAD), testEnv());
    const second = await handleFetch(reportRequest(VALID_PAYLOAD), testEnv());

    expect(first.status).toBe(200);
    expect(second.status).toBe(200);
    expect(await countRows("reports")).toBe(1);
    expect(await countRows("crashes")).toBe(1);
    const crash = await env.DB.prepare("SELECT count FROM crashes").first<{ count: number }>();
    expect(crash?.count).toBe(1);
  });

  it("merges the same crash with a different message and line numbers", async () => {
    const first = await handleFetch(reportRequest(VALID_PAYLOAD), testEnv());
    const second = await handleFetch(
      reportRequest({ ...VALID_PAYLOAD, REPORT_ID: "report-2", STACK_TRACE: OTHER_STACK_TRACE }),
      testEnv()
    );

    expect(first.status).toBe(200);
    expect(second.status).toBe(200);
    expect(await countRows("reports")).toBe(2);
    expect(await countRows("crashes")).toBe(1);
    const crash = await env.DB.prepare("SELECT signature, count FROM crashes").first<Record<string, unknown>>();
    expect(crash?.count).toBe(2);
    expect(crash?.signature).toBe(await computeSignature(PACKAGE, STACK_TRACE));
  });

  it("keeps the lowest first version and the highest last version", async () => {
    const versions: Array<[string, string]> = [
      ["123", "1.2.3"],
      ["120", "1.2.0"],
      ["125", "1.2.5"],
      ["121", "1.2.1"]
    ];
    for (const [index, [code, name]] of versions.entries()) {
      const response = await handleFetch(
        reportRequest({ ...VALID_PAYLOAD, REPORT_ID: `report-v${index}`, APP_VERSION_CODE: code, APP_VERSION_NAME: name }),
        testEnv()
      );
      expect(response.status).toBe(200);
    }

    const crash = await env.DB.prepare(
      "SELECT count, first_version_code, first_version_name, last_version_code, last_version_name FROM crashes"
    ).first<Record<string, unknown>>();
    expect(crash).toEqual({
      count: 4,
      first_version_code: 120,
      first_version_name: "1.2.0",
      last_version_code: 125,
      last_version_name: "1.2.5"
    });
  });

  it("stores a second crash for a different exception", async () => {
    const first = await handleFetch(reportRequest(VALID_PAYLOAD), testEnv());
    const second = await handleFetch(
      reportRequest({
        ...VALID_PAYLOAD,
        REPORT_ID: "report-2",
        STACK_TRACE: "com.example.crash.SecurityException: denied\n\tat com.example.crash.Guard.check(Guard.java:7)"
      }),
      testEnv()
    );

    expect(first.status).toBe(200);
    expect(second.status).toBe(200);
    expect(await countRows("reports")).toBe(2);
    expect(await countRows("crashes")).toBe(2);
    const crashes = await env.DB.prepare("SELECT exception, count FROM crashes ORDER BY exception").all<Record<string, unknown>>();
    expect(crashes.results).toEqual([
      { exception: "com.example.crash.IllegalStateException", count: 1 },
      { exception: "com.example.crash.SecurityException", count: 1 }
    ]);
  });

  it("does not count a retry once the stored reports cap is full", async () => {
    const cappedEnv = testEnv({ REPORTS_PER_CRASH: "2" });
    for (const id of ["report-1", "report-2"]) {
      const response = await handleFetch(reportRequest({ ...VALID_PAYLOAD, REPORT_ID: id }), cappedEnv);
      expect(response.status).toBe(200);
    }
    const first = await handleFetch(reportRequest({ ...VALID_PAYLOAD, REPORT_ID: "report-3" }), cappedEnv);
    const second = await handleFetch(reportRequest({ ...VALID_PAYLOAD, REPORT_ID: "report-3" }), cappedEnv);

    expect(first.status).toBe(200);
    expect(second.status).toBe(200);
    expect(await countRows("reports")).toBe(2);
    expect(await countRows("seen_reports")).toBe(3);
    const crash = await env.DB.prepare("SELECT count FROM crashes").first<{ count: number }>();
    expect(crash?.count).toBe(3);
  });

  it("stops storing reports once the package limit is reached", async () => {
    const cappedEnv = testEnv({ REPORTS_PER_PACKAGE: "2" });
    const traces = ["a.A", "b.B", "c.C"].map((name) => `java.lang.IllegalStateException: boom\n\tat ${name}.run(Source.kt:1)`);
    for (const [index, trace] of traces.entries()) {
      const response = await handleFetch(
        reportRequest({ ...VALID_PAYLOAD, STACK_TRACE: trace, REPORT_ID: `report-${index}` }),
        cappedEnv
      );
      expect(response.status).toBe(200);
    }

    expect(await countRows("reports")).toBe(2);
    expect(await countRows("crashes")).toBe(3);
    const daily = await env.DB.prepare(
      "SELECT COALESCE(SUM(accepted), 0) AS accepted FROM daily_intake WHERE package = ?"
    )
      .bind(PACKAGE)
      .first<{ accepted: number }>();
    expect(daily).toEqual({ accepted: 3 });
  });

  it("counts a crash after reaching the stored reports cap", async () => {
    const cappedEnv = testEnv({ REPORTS_PER_CRASH: "2" });
    for (const id of ["report-1", "report-2", "report-3"]) {
      const response = await handleFetch(reportRequest({ ...VALID_PAYLOAD, REPORT_ID: id }), cappedEnv);
      expect(response.status).toBe(200);
    }

    expect(await countRows("reports")).toBe(2);
    expect(await countRows("crashes")).toBe(1);
    const crash = await env.DB.prepare("SELECT count FROM crashes").first<{ count: number }>();
    expect(crash?.count).toBe(3);
    const daily = await env.DB.prepare(
      "SELECT COALESCE(SUM(accepted), 0) AS accepted FROM daily_intake WHERE package = ?"
    )
      .bind(PACKAGE)
      .first<{ accepted: number }>();
    expect(daily).toEqual({ accepted: 3 });
  });

  it("keeps the same trace from two packages separate", async () => {
    const twoPackageEnv = testEnv({ ALLOWED_PACKAGES: `${PACKAGE},${OTHER_PACKAGE}` });
    const first = await handleFetch(reportRequest({ ...VALID_PAYLOAD, REPORT_ID: "a-1" }), twoPackageEnv);
    const second = await handleFetch(
      reportRequest({ ...VALID_PAYLOAD, PACKAGE_NAME: OTHER_PACKAGE, REPORT_ID: "b-1" }),
      twoPackageEnv
    );

    expect(first.status).toBe(200);
    expect(second.status).toBe(200);
    expect(await countRows("reports")).toBe(2);
    const crashes = await env.DB.prepare("SELECT package, count FROM crashes ORDER BY package").all<Record<string, unknown>>();
    expect(crashes.results).toEqual([
      { package: PACKAGE, count: 1 },
      { package: OTHER_PACKAGE, count: 1 }
    ]);
  });

  it("rejects invalid reports with 400", async () => {
    const cases: Array<[CollectorEnv, Request]> = [
      [testEnv(), reportRequest({ ...VALID_PAYLOAD, PACKAGE_NAME: "com.example.unknown" })],
      [testEnv({ ALLOWED_PACKAGES: "" }), reportRequest(VALID_PAYLOAD)],
      [testEnv(), reportRequest(null, {}, "{not json")],
      [testEnv(), reportRequest([1, 2, 3])],
      [testEnv(), reportRequest({ ...VALID_PAYLOAD, STACK_TRACE: undefined })]
    ];

    for (const [currentEnv, request] of cases) {
      const response = await handleFetch(request, currentEnv);
      expect(response.status).toBe(400);
    }
    expect(await countRows("reports")).toBe(0);
    expect(await countRows("crashes")).toBe(0);
  });

  it("rejects a streamed body over the limit and cancels the stream", async () => {
    const smallEnv = testEnv({ MAX_BODY_BYTES: "64" });
    const chunk = new TextEncoder().encode("x".repeat(256));
    const totalChunks = 100;
    let pulls = 0;
    let cancelled = false;
    const stream = new ReadableStream<Uint8Array>({
      pull(controller) {
        if (pulls >= totalChunks) {
          controller.close();
          return;
        }
        pulls += 1;
        controller.enqueue(chunk);
      },
      cancel() {
        cancelled = true;
      }
    });
    const request = new Request("https://collector.test/report", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: stream
    });

    expect(request.headers.get("content-length")).toBeNull();
    const response = await handleFetch(request, smallEnv);

    expect(response.status).toBe(413);
    expect(cancelled).toBe(true);
    expect(pulls).toBeLessThan(totalChunks);
    expect(await countRows("reports")).toBe(0);
    expect(await countRows("seen_reports")).toBe(0);
    expect(await countRows("crashes")).toBe(0);
  });

  it("rejects bodies over the limit by Content-Length and by real length", async () => {
    const smallEnv = testEnv({ MAX_BODY_BYTES: "64" });
    const contentType = { "content-type": "application/json" };

    const declared = new Request("https://collector.test/report", {
      method: "POST",
      headers: { ...contentType, "content-length": "100000" },
      body: JSON.stringify({})
    });
    expect((await handleFetch(declared, testEnv())).status).toBe(413);

    const largeBody = JSON.stringify({ ...VALID_PAYLOAD, PADDING: "x".repeat(200) });
    const actual = new Request("https://collector.test/report", {
      method: "POST",
      headers: contentType,
      body: largeBody
    });
    expect(actual.headers.get("content-length")).toBeNull();
    expect((await handleFetch(actual, smallEnv)).status).toBe(413);
    expect(await countRows("reports")).toBe(0);
  });

  it("rejects raw JSON values that are not objects without storing anything", async () => {
    for (const raw of ["null", "1", "\"text\""]) {
      const response = await handleFetch(reportRequest(null, {}, raw), testEnv());
      expect(response.status).toBe(400);
      expect(await countRows("reports")).toBe(0);
      expect(await countRows("seen_reports")).toBe(0);
      expect(await countRows("crashes")).toBe(0);
    }
  });

  it("rejects a whitespace-only stack trace without storing anything", async () => {
    const response = await handleFetch(
      reportRequest({ ...VALID_PAYLOAD, STACK_TRACE: " \n\t " }),
      testEnv()
    );

    expect(response.status).toBe(400);
    expect(await countRows("reports")).toBe(0);
    expect(await countRows("seen_reports")).toBe(0);
    expect(await countRows("crashes")).toBe(0);
  });

  it("rejects a missing package name without storing anything", async () => {
    const payload: Record<string, unknown> = { ...VALID_PAYLOAD };
    delete payload.PACKAGE_NAME;
    const response = await handleFetch(reportRequest(payload), testEnv());

    expect(response.status).toBe(400);
    expect(await countRows("reports")).toBe(0);
    expect(await countRows("seen_reports")).toBe(0);
    expect(await countRows("crashes")).toBe(0);
  });

  it("returns 503 when the rate limiter throws without storing anything", async () => {
    const throwingLimiter = {
      limit() {
        throw new Error("limiter unavailable");
      }
    } as unknown as NonNullable<CollectorEnv["RATE_LIMITER"]>;
    const response = await handleFetch(
      reportRequest(VALID_PAYLOAD),
      testEnv({ RATE_LIMITER: throwingLimiter })
    );

    expect(response.status).toBe(503);
    expect(await countRows("reports")).toBe(0);
    expect(await countRows("seen_reports")).toBe(0);
    expect(await countRows("crashes")).toBe(0);
  });

  it("returns 405 for GET /report and 404 for other paths", async () => {
    const getResponse = await handleFetch(new Request("https://collector.test/report", { method: "GET" }), testEnv());
    const otherResponse = await handleFetch(new Request("https://collector.test/other", { method: "POST", body: "{}" }), testEnv());

    expect(getResponse.status).toBe(405);
    expect(otherResponse.status).toBe(404);
  });

  it("rate limits requests per client IP", async () => {
    const limitedEnv = testEnv({ RATE_LIMITER: env.RATE_LIMITER });
    const headers = { "CF-Connecting-IP": "198.51.100.77" };
    for (let index = 0; index < 10; index += 1) {
      const response = await handleFetch(
        reportRequest({ ...VALID_PAYLOAD, REPORT_ID: `rate-${index}` }, headers),
        limitedEnv
      );
      expect(response.status).toBe(200);
    }
    const blocked = await handleFetch(
      reportRequest({ ...VALID_PAYLOAD, REPORT_ID: "rate-blocked" }, headers),
      limitedEnv
    );
    expect(blocked.status).toBe(429);
    expect(blocked.headers.get("Retry-After")).toBe("60");
  });

  it("uses RATE_LIMIT_PERIOD_SECONDS for Retry-After", async () => {
    expect(parseConfig(testEnv({ RATE_LIMIT_PERIOD_SECONDS: "0" })).rateLimitPeriodSeconds).toBe(60);
    const limitedEnv = testEnv({ RATE_LIMITER: env.RATE_LIMITER, RATE_LIMIT_PERIOD_SECONDS: "120" });
    const headers = { "CF-Connecting-IP": "198.51.100.88" };
    for (let index = 0; index < 10; index += 1) {
      const response = await handleFetch(
        reportRequest({ ...VALID_PAYLOAD, REPORT_ID: `custom-rate-${index}` }, headers),
        limitedEnv
      );
      expect(response.status).toBe(200);
    }
    const blocked = await handleFetch(
      reportRequest({ ...VALID_PAYLOAD, REPORT_ID: "custom-rate-blocked" }, headers),
      limitedEnv
    );
    expect(blocked.status).toBe(429);
    expect(blocked.headers.get("Retry-After")).toBe("120");
  });

  it("returns 503 when D1 fails", async () => {
    const throwingDb = {
      prepare() {
        throw new Error("D1 unavailable");
      }
    } as unknown as D1Database;
    const response = await handleFetch(reportRequest(VALID_PAYLOAD), testEnv({ DB: throwingDb }));
    expect(response.status).toBe(503);

    const failingBatchDb = {
      prepare() {
        return {
          bind() {
            return this;
          },
          async first() {
            return null;
          }
        };
      },
      async batch() {
        throw new Error("D1 batch failed");
      }
    } as unknown as D1Database;
    const batchResponse = await handleFetch(reportRequest(VALID_PAYLOAD), testEnv({ DB: failingBatchDb }));
    expect(batchResponse.status).toBe(503);
  });

  it("checks seen_reports again when the batch fails", async () => {
    await env.DB.prepare("INSERT INTO seen_reports (package, report_id, received_at) VALUES (?, ?, ?)")
      .bind(PACKAGE, "race-report", new Date().toISOString())
      .run();
    let firstSeenCheck = true;
    const db = {
      prepare(sql: string) {
        let params: unknown[] = [];
        const statement = {
          bind(...values: unknown[]) {
            params = values;
            return statement;
          },
          async first() {
            if (sql.includes("FROM seen_reports") && firstSeenCheck) {
              firstSeenCheck = false;
              return null;
            }
            return env.DB.prepare(sql).bind(...params).first();
          },
          async all() {
            return env.DB.prepare(sql).bind(...params).all();
          },
          toReal() {
            return env.DB.prepare(sql).bind(...params);
          }
        };
        return statement as unknown as D1PreparedStatement;
      },
      async batch(statements: D1PreparedStatement[]) {
        return env.DB.batch(
          statements.map((statement) => (statement as D1PreparedStatement & { toReal: () => D1PreparedStatement }).toReal())
        );
      }
    } as unknown as D1Database;
    const response = await handleFetch(
      reportRequest({ ...VALID_PAYLOAD, REPORT_ID: "race-report" }),
      testEnv({ DB: db })
    );

    expect(response.status).toBe(200);
    expect(await countRows("reports")).toBe(0);
    expect(await countRows("crashes")).toBe(0);
  });

  it("caps stored fields and treats an overlong report id as absent", async () => {
    const longException = "a".repeat(350);
    const longRoot = "b".repeat(350);
    const trace = [
      `com.example.${longException}: boom`,
      "\tat com.example.crash.Exploder.explode(Exploder.java:42)",
      `Caused by: com.example.${longRoot}: bad`
    ].join("\n");
    const response = await handleFetch(
      reportRequest({
        ...VALID_PAYLOAD,
        REPORT_ID: "r".repeat(65),
        STACK_TRACE: trace,
        APP_VERSION_NAME: "v".repeat(150),
        ANDROID_VERSION: "a".repeat(150),
        PHONE_MODEL: "p".repeat(150),
        USER_CRASH_DATE: "d".repeat(150)
      }),
      testEnv()
    );

    expect(response.status).toBe(200);
    expect(await countRows("seen_reports")).toBe(0);
    const report = await env.DB.prepare(
      "SELECT report_id, version_name, android_version, phone_model, crash_date FROM reports"
    ).first<Record<string, unknown>>();
    expect(report).toEqual({
      report_id: null,
      version_name: "v".repeat(100),
      android_version: "a".repeat(100),
      phone_model: "p".repeat(100),
      crash_date: "d".repeat(100)
    });
    const crash = await env.DB.prepare("SELECT exception, root_cause FROM crashes").first<Record<string, unknown>>();
    expect(crash?.exception).toBe(`com.example.${longException}`.slice(0, 300));
    expect(crash?.root_cause).toBe(`com.example.${longRoot}`.slice(0, 300));

    const id64 = "i".repeat(64);
    expect((await handleFetch(reportRequest({ ...VALID_PAYLOAD, REPORT_ID: id64 }), testEnv())).status).toBe(200);
    expect((await handleFetch(reportRequest({ ...VALID_PAYLOAD, REPORT_ID: id64 }), testEnv())).status).toBe(200);
    expect(await countRows("seen_reports")).toBe(1);
    expect(await countRows("reports")).toBe(2);
  });

  it("keeps package_stats exact for stored reports and duplicates", async () => {
    expect((await handleFetch(reportRequest(VALID_PAYLOAD), testEnv())).status).toBe(200);
    let stats = await env.DB.prepare("SELECT package, stored_reports, crash_groups FROM package_stats").first();
    expect(stats).toEqual({ package: PACKAGE, stored_reports: 1, crash_groups: 1 });

    expect((await handleFetch(reportRequest(VALID_PAYLOAD), testEnv())).status).toBe(200);
    stats = await env.DB.prepare("SELECT package, stored_reports, crash_groups FROM package_stats").first();
    expect(stats).toEqual({ package: PACKAGE, stored_reports: 1, crash_groups: 1 });
  });

  it("keeps package_stats exact when reports hit the per-crash cap", async () => {
    const cappedEnv = testEnv({ REPORTS_PER_CRASH: "2" });
    for (const id of ["r1", "r2", "r3"]) {
      expect((await handleFetch(reportRequest({ ...VALID_PAYLOAD, REPORT_ID: id }), cappedEnv)).status).toBe(200);
    }
    expect(await countRows("reports")).toBe(2);
    expect(await countRows("crashes")).toBe(1);
    const stats = await env.DB.prepare("SELECT package, stored_reports, crash_groups FROM package_stats").first();
    expect(stats).toEqual({ package: PACKAGE, stored_reports: 2, crash_groups: 1 });
  });

  it("keeps package_stats exact when reports hit the per-package cap", async () => {
    const cappedEnv = testEnv({ REPORTS_PER_PACKAGE: "2" });
    const traces = ["a.A", "b.B", "c.C"].map((name) => `java.lang.IllegalStateException: boom\n\tat ${name}.run(Source.kt:1)`);
    for (const [index, trace] of traces.entries()) {
      expect(
        (await handleFetch(reportRequest({ ...VALID_PAYLOAD, STACK_TRACE: trace, REPORT_ID: `r-${index}` }), cappedEnv)).status
      ).toBe(200);
    }
    expect(await countRows("reports")).toBe(2);
    expect(await countRows("crashes")).toBe(3);
    const stats = await env.DB.prepare("SELECT package, stored_reports, crash_groups FROM package_stats").first();
    expect(stats).toEqual({ package: PACKAGE, stored_reports: 2, crash_groups: 3 });
  });

  it("limits crash groups per package while keeping existing signatures working", async () => {
    const limitedEnv = testEnv({ CRASHES_PER_PACKAGE: "2" });
    const traces = [
      "java.lang.IllegalStateException: one\n\tat a.A.run(Source.kt:1)",
      "java.lang.IllegalArgumentException: two\n\tat b.B.run(Source.kt:1)",
      "java.lang.SecurityException: three\n\tat c.C.run(Source.kt:1)"
    ];
    for (const [index, trace] of traces.slice(0, 2).entries()) {
      expect(
        (await handleFetch(reportRequest({ ...VALID_PAYLOAD, STACK_TRACE: trace, REPORT_ID: `g-${index}` }), limitedEnv)).status
      ).toBe(200);
    }

    const over = await handleFetch(
      reportRequest({ ...VALID_PAYLOAD, STACK_TRACE: traces[2], REPORT_ID: "g-2" }),
      limitedEnv
    );
    expect(over.status).toBe(200);
    expect(await countRows("reports")).toBe(2);
    expect(await countRows("crashes")).toBe(2);
    expect(await countRows("seen_reports")).toBe(3);
    let stats = await env.DB.prepare("SELECT package, stored_reports, crash_groups FROM package_stats").first();
    expect(stats).toEqual({ package: PACKAGE, stored_reports: 2, crash_groups: 2 });
    let daily = await env.DB.prepare(
      "SELECT COALESCE(SUM(accepted), 0) AS accepted FROM daily_intake WHERE package = ?"
    ).bind(PACKAGE).first<{ accepted: number }>();
    expect(daily).toEqual({ accepted: 3 });

    const existing = await handleFetch(
      reportRequest({ ...VALID_PAYLOAD, STACK_TRACE: traces[0], REPORT_ID: "g-3" }),
      limitedEnv
    );
    expect(existing.status).toBe(200);
    expect(await countRows("reports")).toBe(3);
    const crash = await env.DB.prepare("SELECT count FROM crashes WHERE signature = ?")
      .bind(await computeSignature(PACKAGE, traces[0]))
      .first<{ count: number }>();
    expect(crash?.count).toBe(2);
    stats = await env.DB.prepare("SELECT package, stored_reports, crash_groups FROM package_stats").first();
    expect(stats).toEqual({ package: PACKAGE, stored_reports: 3, crash_groups: 2 });
    daily = await env.DB.prepare(
      "SELECT COALESCE(SUM(accepted), 0) AS accepted FROM daily_intake WHERE package = ?"
    ).bind(PACKAGE).first<{ accepted: number }>();
    expect(daily).toEqual({ accepted: 4 });
  });

  it("stops writing seen reports once the daily budget is reached", async () => {
    const budgetEnv = testEnv({ DAILY_REPORTS_PER_PACKAGE: "2", CRASHES_PER_PACKAGE: "1" });
    const traces = [
      "java.lang.IllegalStateException: one\n\tat a.A.run(Source.kt:1)",
      "java.lang.IllegalArgumentException: two\n\tat b.B.run(Source.kt:1)",
      "java.lang.SecurityException: three\n\tat c.C.run(Source.kt:1)"
    ];
    expect(
      (await handleFetch(reportRequest({ ...VALID_PAYLOAD, STACK_TRACE: traces[0], REPORT_ID: "s-0" }), budgetEnv)).status
    ).toBe(200);
    expect(
      (await handleFetch(reportRequest({ ...VALID_PAYLOAD, STACK_TRACE: traces[1], REPORT_ID: "s-1" }), budgetEnv)).status
    ).toBe(200);
    expect(await countRows("reports")).toBe(1);
    expect(await countRows("crashes")).toBe(1);
    expect(await countRows("seen_reports")).toBe(2);

    const blocked = await handleFetch(
      reportRequest({ ...VALID_PAYLOAD, STACK_TRACE: traces[2], REPORT_ID: "s-2" }),
      budgetEnv
    );
    expect(blocked.status).toBe(429);
    expect(await countRows("seen_reports")).toBe(2);
    expect(await countRows("reports")).toBe(1);
    expect(await countRows("crashes")).toBe(1);
    expect(
      await env.DB.prepare("SELECT 1 FROM seen_reports WHERE report_id = ?").bind("s-2").first()
    ).toBeNull();
    const daily = await env.DB.prepare(
      "SELECT COALESCE(SUM(accepted), 0) AS accepted FROM daily_intake WHERE package = ?"
    )
      .bind(PACKAGE)
      .first<{ accepted: number }>();
    expect(daily).toEqual({ accepted: 2 });
  });

  it("rejects a report atomically when the last daily slot is taken before the batch", async () => {
    const budgetEnv = testEnv({ DAILY_REPORTS_PER_PACKAGE: "2" });
    const day = new Date().toISOString().slice(0, 10);
    await env.DB.prepare("INSERT INTO daily_intake (package, day, accepted) VALUES (?, ?, ?)")
      .bind(PACKAGE, day, 1)
      .run();
    const db = staleStatsDb(0, async () => {
      await env.DB.prepare("UPDATE daily_intake SET accepted = ? WHERE package = ? AND day = ?")
        .bind(2, PACKAGE, day)
        .run();
    });

    const before = Date.now();
    const response = await handleFetch(
      reportRequest({ ...VALID_PAYLOAD, REPORT_ID: "boundary" }),
      { ...budgetEnv, DB: db }
    );
    const after = Date.now();

    expect(response.status).toBe(429);
    const retryAfter = response.headers.get("Retry-After");
    expect(retryAfter).toMatch(/^\d+$/);
    const expectedFor = (time: number) =>
      Math.min(3600, Math.ceil((Math.floor(time / DAY_MS + 1) * DAY_MS - time) / 1000));
    const low = Math.min(expectedFor(before), expectedFor(after));
    const high = Math.max(expectedFor(before), expectedFor(after));
    expect(Number(retryAfter)).toBeGreaterThanOrEqual(low);
    expect(Number(retryAfter)).toBeLessThanOrEqual(high);

    expect(await countRows("seen_reports")).toBe(0);
    expect(await countRows("reports")).toBe(0);
    expect(await countRows("crashes")).toBe(0);
    const daily = await env.DB.prepare("SELECT accepted FROM daily_intake WHERE package = ? AND day = ?")
      .bind(PACKAGE, day)
      .first<{ accepted: number }>();
    expect(daily).toEqual({ accepted: 2 });
  });

  it("rejects a crash-group-dropped report atomically at the daily boundary", async () => {
    const budgetEnv = testEnv({ DAILY_REPORTS_PER_PACKAGE: "2", CRASHES_PER_PACKAGE: "1" });
    const day = new Date().toISOString().slice(0, 10);
    const nowIso = new Date().toISOString();
    await env.DB.batch([
      env.DB.prepare(
        "INSERT INTO daily_intake (package, day, accepted) VALUES (?, ?, ?)"
      ).bind(PACKAGE, day, 1),
      env.DB.prepare(
        `INSERT INTO crashes (package, signature, exception, count, first_seen, last_seen)
         VALUES (?, ?, ?, 1, ?, ?)`
      ).bind(PACKAGE, "existing-signature", "ExistingException", nowIso, nowIso)
    ]);
    const db = staleStatsDb(0, async () => {
      await env.DB.prepare("UPDATE daily_intake SET accepted = ? WHERE package = ? AND day = ?")
        .bind(2, PACKAGE, day)
        .run();
    });

    const response = await handleFetch(
      reportRequest({
        ...VALID_PAYLOAD,
        STACK_TRACE: "java.lang.SecurityException: denied\n\tat com.example.crash.Guard.check(Guard.java:7)",
        REPORT_ID: "group-boundary"
      }),
      { ...budgetEnv, DB: db }
    );

    expect(response.status).toBe(429);
    expect(response.headers.get("Retry-After")).toMatch(/^\d+$/);
    expect(await countRows("seen_reports")).toBe(0);
    expect(await countRows("reports")).toBe(0);
    expect(await countRows("crashes")).toBe(1);
    const daily = await env.DB.prepare("SELECT accepted FROM daily_intake WHERE package = ? AND day = ?")
      .bind(PACKAGE, day)
      .first<{ accepted: number }>();
    expect(daily).toEqual({ accepted: 2 });
  });

  it("enforces a daily intake budget and still accepts duplicates", async () => {
    const budgetEnv = testEnv({ DAILY_REPORTS_PER_PACKAGE: "2" });
    const traces = [
      "java.lang.IllegalStateException: one\n\tat a.A.run(Source.kt:1)",
      "java.lang.IllegalArgumentException: two\n\tat b.B.run(Source.kt:1)",
      "java.lang.SecurityException: three\n\tat c.C.run(Source.kt:1)"
    ];
    for (const [index, trace] of traces.slice(0, 2).entries()) {
      expect(
        (await handleFetch(reportRequest({ ...VALID_PAYLOAD, STACK_TRACE: trace, REPORT_ID: `d-${index}` }), budgetEnv)).status
      ).toBe(200);
    }
    expect(await countRows("reports")).toBe(2);
    expect(await countRows("seen_reports")).toBe(2);

    const before = Date.now();
    const blocked = await handleFetch(
      reportRequest({ ...VALID_PAYLOAD, STACK_TRACE: traces[2], REPORT_ID: "d-2" }),
      budgetEnv
    );
    const after = Date.now();
    expect(blocked.status).toBe(429);
    const retryAfter = blocked.headers.get("Retry-After");
    expect(retryAfter).toMatch(/^\d+$/);
    const expectedFor = (time: number) =>
      Math.min(3600, Math.ceil((Math.floor(time / DAY_MS + 1) * DAY_MS - time) / 1000));
    const low = Math.min(expectedFor(before), expectedFor(after));
    const high = Math.max(expectedFor(before), expectedFor(after));
    const retrySeconds = Number(retryAfter);
    expect(retrySeconds).toBeGreaterThanOrEqual(low);
    expect(retrySeconds).toBeLessThanOrEqual(high);

    expect(await countRows("reports")).toBe(2);
    expect(await countRows("crashes")).toBe(2);
    expect(await countRows("seen_reports")).toBe(2);
    expect(
      await env.DB.prepare("SELECT 1 FROM seen_reports WHERE report_id = ?").bind("d-2").first()
    ).toBeNull();
    const dailyTotal = async () =>
      env.DB.prepare("SELECT COALESCE(SUM(accepted), 0) AS accepted FROM daily_intake WHERE package = ?")
        .bind(PACKAGE)
        .first<{ accepted: number }>();
    expect(await dailyTotal()).toEqual({ accepted: 2 });

    const duplicate = await handleFetch(
      reportRequest({ ...VALID_PAYLOAD, STACK_TRACE: traces[0], REPORT_ID: "d-0" }),
      budgetEnv
    );
    expect(duplicate.status).toBe(200);
    expect(await countRows("reports")).toBe(2);
    expect(await countRows("seen_reports")).toBe(2);
    expect(await dailyTotal()).toEqual({ accepted: 2 });
  });
});

describe("scheduled cleanup", () => {
  it("removes old reports and crashes and keeps recent ones", async () => {
    const now = Date.now();
    const oldTime = new Date(now - 400 * DAY_MS).toISOString();
    const recentTime = new Date(now - 10 * DAY_MS).toISOString();

    await env.DB.batch([
      env.DB.prepare(
        `INSERT INTO reports (package, signature, report_id, received_at, stack_trace, body)
         VALUES (?, ?, ?, ?, ?, ?)`
      ).bind(PACKAGE, "old-signature", "old-report", oldTime, "old trace", "{}"),
      env.DB.prepare(
        `INSERT INTO reports (package, signature, report_id, received_at, stack_trace, body)
         VALUES (?, ?, ?, ?, ?, ?)`
      ).bind(PACKAGE, "new-signature", "new-report", recentTime, "new trace", "{}"),
      env.DB.prepare(
        `INSERT INTO crashes (
           package, signature, exception, count, first_seen, last_seen
         ) VALUES (?, ?, ?, 1, ?, ?)`
      ).bind(PACKAGE, "old-signature", "OldException", oldTime, oldTime),
      env.DB.prepare(
        `INSERT INTO crashes (
           package, signature, exception, count, first_seen, last_seen
         ) VALUES (?, ?, ?, 1, ?, ?)`
      ).bind(PACKAGE, "new-signature", "NewException", recentTime, recentTime)
    ]);

    await worker.scheduled(createScheduledController(), testEnv() as unknown as Env, createExecutionContext());

    const reports = await env.DB.prepare("SELECT report_id FROM reports ORDER BY report_id").all<{ report_id: string }>();
    expect(reports.results).toEqual([{ report_id: "new-report" }]);
    const crashes = await env.DB.prepare("SELECT signature FROM crashes ORDER BY signature").all<{ signature: string }>();
    expect(crashes.results).toEqual([{ signature: "new-signature" }]);
  });

  it("removes old rows in multiple bounded batches per run", async () => {
    const now = new Date("2026-06-01T00:00:00.000Z").getTime();
    const oldTime = new Date(now - 400 * DAY_MS).toISOString();
    const recentTime = new Date(now - 10 * DAY_MS).toISOString();

    const inserts: D1PreparedStatement[] = [];
    for (let index = 0; index < 5; index += 1) {
      inserts.push(
        env.DB.prepare(
          `INSERT INTO reports (package, signature, report_id, received_at, stack_trace, body)
           VALUES (?, ?, ?, ?, ?, ?)`
        ).bind(PACKAGE, `old-signature-${index}`, `old-report-${index}`, oldTime, "trace", "{}"),
        env.DB.prepare(
          "INSERT INTO seen_reports (package, report_id, received_at) VALUES (?, ?, ?)"
        ).bind(PACKAGE, `old-report-${index}`, oldTime),
        env.DB.prepare(
          `INSERT INTO crashes (
             package, signature, exception, count, first_seen, last_seen
           ) VALUES (?, ?, ?, 1, ?, ?)`
        ).bind(PACKAGE, `old-signature-${index}`, `OldException${index}`, oldTime, oldTime)
      );
    }
    inserts.push(
      env.DB.prepare(
        `INSERT INTO reports (package, signature, report_id, received_at, stack_trace, body)
         VALUES (?, ?, ?, ?, ?, ?)`
      ).bind(PACKAGE, "recent-signature", "recent-report", recentTime, "trace", "{}"),
      env.DB.prepare(
        "INSERT INTO seen_reports (package, report_id, received_at) VALUES (?, ?, ?)"
      ).bind(PACKAGE, "recent-report", recentTime),
      env.DB.prepare(
        `INSERT INTO crashes (
           package, signature, exception, count, first_seen, last_seen
         ) VALUES (?, ?, ?, 1, ?, ?)`
      ).bind(PACKAGE, "recent-signature", "RecentException", recentTime, recentTime)
    );
    await env.DB.batch(inserts);

    const log: Array<{ sql: string; params: unknown[] }> = [];
    await handleScheduled(testEnv({ DB: recordingDb(log) }), now, 2);

    const reportDeletes = log.filter((entry) => entry.sql.includes("DELETE FROM reports"));
    expect(reportDeletes.length).toBeGreaterThan(2);
    expect(reportDeletes.every((entry) => entry.params.includes(2))).toBe(true);
    expect(await countRows("reports")).toBe(1);
    expect(await countRows("seen_reports")).toBe(1);
    expect(await countRows("crashes")).toBe(1);
  });

  it("stops cleanup after the total delete budget is spent", async () => {
    const now = new Date("2026-06-01T00:00:00.000Z").getTime();
    const oldTime = new Date(now - 400 * DAY_MS).toISOString();

    await env.DB.prepare(
      `WITH RECURSIVE seq(n) AS (SELECT 0 UNION ALL SELECT n + 1 FROM seq WHERE n < 104)
       INSERT INTO reports (package, signature, report_id, received_at, stack_trace, body)
       SELECT ?, 'sig-' || n, 'report-' || n, ?, 'trace', '{}' FROM seq`
    )
      .bind(PACKAGE, oldTime)
      .run();

    const log: Array<{ sql: string; params: unknown[] }> = [];
    await handleScheduled(testEnv({ DB: recordingDb(log) }), now, 2);

    const deletes = log.filter((entry) => entry.sql.startsWith("DELETE FROM "));
    const reportDeletes = log.filter((entry) => entry.sql.includes("DELETE FROM reports"));
    expect(deletes).toHaveLength(40);
    expect(reportDeletes).toHaveLength(37);
    expect(await countRows("reports")).toBe(31);
  });

  it("spends a small cleanup budget round robin across every table", async () => {
    const now = new Date("2026-06-01T00:00:00.000Z").getTime();
    const oldReportTime = new Date(now - 400 * DAY_MS).toISOString();
    const oldSeenTime = new Date(now - 40 * DAY_MS).toISOString();
    const inserts: D1PreparedStatement[] = [];
    for (let index = 0; index < 2; index += 1) {
      inserts.push(
        env.DB.prepare(
          `INSERT INTO reports (package, signature, report_id, received_at, stack_trace, body)
           VALUES (?, ?, ?, ?, ?, ?)`
        ).bind(PACKAGE, `sig-${index}`, `report-${index}`, oldReportTime, "trace", "{}"),
        env.DB.prepare(
          "INSERT INTO seen_reports (package, report_id, received_at) VALUES (?, ?, ?)"
        ).bind(PACKAGE, `report-${index}`, oldSeenTime),
        env.DB.prepare(
          `INSERT INTO crashes (package, signature, exception, count, first_seen, last_seen)
           VALUES (?, ?, ?, 1, ?, ?)`
        ).bind(PACKAGE, `sig-${index}`, "OldException", oldReportTime, oldReportTime),
        env.DB.prepare(
          "INSERT INTO daily_intake (package, day, accepted) VALUES (?, ?, ?)"
        ).bind(PACKAGE, `2026-05-2${index}`, 1)
      );
    }
    await env.DB.batch(inserts);

    const log: Array<{ sql: string; params: unknown[] }> = [];
    await handleScheduled(testEnv({ DB: recordingDb(log) }), now, 1, 4);

    const deletes = log.filter((entry) => entry.sql.startsWith("DELETE FROM "));
    expect(deletes).toHaveLength(4);
    expect(deletes.map((entry) => entry.sql.match(/^DELETE FROM (\w+)/)?.[1]).sort()).toEqual([
      "crashes",
      "daily_intake",
      "reports",
      "seen_reports"
    ]);
    expect(await countRows("reports")).toBe(1);
    expect(await countRows("seen_reports")).toBe(1);
    expect(await countRows("crashes")).toBe(1);
    expect(await countRows("daily_intake")).toBe(1);
  });

  it("deletes daily_intake rows older than 7 days and keeps recent ones", async () => {
    const now = new Date("2026-06-01T00:00:00.000Z").getTime();
    const oldDay = new Date(now - 8 * DAY_MS).toISOString().slice(0, 10);
    const recentDay = new Date(now - 3 * DAY_MS).toISOString().slice(0, 10);
    await env.DB.batch([
      env.DB.prepare("INSERT INTO daily_intake (package, day, accepted) VALUES (?, ?, 5)").bind(PACKAGE, oldDay),
      env.DB.prepare("INSERT INTO daily_intake (package, day, accepted) VALUES (?, ?, 7)").bind(PACKAGE, recentDay)
    ]);

    await handleScheduled(testEnv(), now);

    const rows = await env.DB.prepare("SELECT day FROM daily_intake ORDER BY day").all<{ day: string }>();
    expect(rows.results).toEqual([{ day: recentDay }]);
  });

  it("keeps package_stats exact after cleanup", async () => {
    const now = new Date("2026-06-01T00:00:00.000Z").getTime();
    const oldTime = new Date(now - 400 * DAY_MS).toISOString();
    const recentTime = new Date(now - 10 * DAY_MS).toISOString();
    await env.DB.batch([
      env.DB.prepare(
        `INSERT INTO reports (package, signature, report_id, received_at, stack_trace, body)
         VALUES (?, ?, ?, ?, ?, ?)`
      ).bind(PACKAGE, "old-signature", "old-report", oldTime, "old trace", "{}"),
      env.DB.prepare(
        `INSERT INTO reports (package, signature, report_id, received_at, stack_trace, body)
         VALUES (?, ?, ?, ?, ?, ?)`
      ).bind(PACKAGE, "recent-signature", "recent-report", recentTime, "recent trace", "{}"),
      env.DB.prepare(
        `INSERT INTO crashes (package, signature, exception, count, first_seen, last_seen)
         VALUES (?, ?, ?, 1, ?, ?)`
      ).bind(PACKAGE, "old-signature", "OldException", oldTime, oldTime),
      env.DB.prepare(
        `INSERT INTO crashes (package, signature, exception, count, first_seen, last_seen)
         VALUES (?, ?, ?, 1, ?, ?)`
      ).bind(PACKAGE, "recent-signature", "RecentException", recentTime, recentTime)
    ]);

    const log: Array<{ sql: string; params: unknown[] }> = [];
    await handleScheduled(testEnv({ DB: recordingDb(log) }), now);

    expect(log.some((entry) => entry.sql.includes("package_stats"))).toBe(false);
    const stats = await env.DB.prepare(
      "SELECT package, stored_reports, crash_groups FROM package_stats"
    ).first();
    expect(stats).toEqual({ package: PACKAGE, stored_reports: 1, crash_groups: 1 });
    const reportCount = await env.DB.prepare("SELECT COUNT(*) AS total FROM reports")
      .first<{ total: number }>();
    const crashCount = await env.DB.prepare("SELECT COUNT(*) AS total FROM crashes")
      .first<{ total: number }>();
    expect(stats).toEqual({
      package: PACKAGE,
      stored_reports: reportCount?.total ?? 0,
      crash_groups: crashCount?.total ?? 0
    });
  });

  it("falls back to the default when KEEP_DAYS is above 3650", async () => {
    expect(parseConfig(testEnv({ KEEP_DAYS: "3651" })).keepDays).toBe(365);
    expect(parseConfig(testEnv({ KEEP_DAYS: "999999999999" })).keepDays).toBe(365);
    expect(parseConfig(testEnv({ KEEP_DAYS: "3650" })).keepDays).toBe(3650);

    const now = new Date("2026-06-01T00:00:00.000Z").getTime();
    const oldTime = new Date(now - 400 * DAY_MS).toISOString();
    await env.DB.prepare(
      `INSERT INTO reports (package, signature, report_id, received_at, stack_trace, body)
       VALUES (?, ?, ?, ?, ?, ?)`
    )
      .bind(PACKAGE, "old-signature", "old-report", oldTime, "trace", "{}")
      .run();

    await handleScheduled(testEnv({ KEEP_DAYS: "999999999999" }), now);

    expect(await countRows("reports")).toBe(0);
  });

  it("uses KEEP_DAYS when cleaning up", async () => {
    const now = new Date("2026-06-01T00:00:00.000Z").getTime();
    const oldTime = new Date(now - 31 * DAY_MS).toISOString();
    const recentTime = new Date(now - 29 * DAY_MS).toISOString();

    await env.DB.batch([
      env.DB.prepare(
        `INSERT INTO reports (package, signature, report_id, received_at, stack_trace, body)
         VALUES (?, ?, ?, ?, ?, ?)`
      ).bind(PACKAGE, "middle-signature", "old-report", oldTime, "trace", "{}"),
      env.DB.prepare(
        `INSERT INTO reports (package, signature, report_id, received_at, stack_trace, body)
         VALUES (?, ?, ?, ?, ?, ?)`
      ).bind(PACKAGE, "middle-signature", "recent-report", recentTime, "trace", "{}")
    ]);

    await handleScheduled(testEnv({ KEEP_DAYS: "30" }), now);

    const reports = await env.DB.prepare("SELECT report_id FROM reports ORDER BY report_id").all<{ report_id: string }>();
    expect(reports.results).toEqual([{ report_id: "recent-report" }]);
  });
});
