import { describe, expect, it } from "vitest";
import { computeSignature, extractMapId, normalizeStackTrace } from "../src/index";

describe("normalizeStackTrace", () => {
  it("keeps exception classes and frame symbols only", () => {
    const stackTrace = [
      "com.example.crash.IllegalStateException: first message",
      "\tat com.example.crash.Exploder.explode(Exploder.java:42)",
      "\tat com.example.crash.Renderer.draw(Renderer.java:17)",
      "\t... 3 more",
      "",
      "\tmessage continuation",
      "Caused by: java.lang.IllegalArgumentException: bad value",
      "\tat com.example.crash.Parser.parse(Parser.java:9)",
      "Suppressed: java.io.IOException: suppressed failure",
      "\tat com.example.crash.Helper.cleanup(Helper.java:5)",
      "\tat ko.p(r8-map-id-c21c48deadbeef:52)"
    ].join("\r\n");

    expect(normalizeStackTrace(stackTrace)).toEqual([
      "com.example.crash.IllegalStateException",
      "at com.example.crash.Exploder.explode",
      "at com.example.crash.Renderer.draw",
      "Caused by: java.lang.IllegalArgumentException",
      "at com.example.crash.Parser.parse",
      "Suppressed: java.io.IOException",
      "at com.example.crash.Helper.cleanup",
      "at ko.p"
    ]);
  });

  it("ignores messages and line numbers when hashing", async () => {
    const first = [
      "com.example.crash.IllegalStateException: boom",
      "\tat com.example.crash.Exploder.explode(Exploder.java:42)",
      "Caused by: java.lang.IllegalArgumentException: bad value"
    ].join("\n");
    const second = [
      "com.example.crash.IllegalStateException: another message",
      "\tat com.example.crash.Exploder.explode(Exploder.java:99)",
      "Caused by: java.lang.IllegalArgumentException: different"
    ].join("\n");

    const firstSignature = await computeSignature("com.example.app", first);
    const secondSignature = await computeSignature("com.example.app", second);

    expect(firstSignature).toMatch(/^[0-9a-f]{64}$/);
    expect(secondSignature).toBe(firstSignature);
    expect(await computeSignature("com.example.other", first)).not.toBe(firstSignature);
  });

  it("extracts the first R8 map id", () => {
    const stackTrace = [
      "java.lang.RuntimeException: boom",
      "\tat ko.p(r8-map-id-c21c48deadbeef:52)",
      "\tat ko.q(r8-map-id-ffffffffffff:9)"
    ].join("\n");
    expect(extractMapId(stackTrace)).toBe("r8-map-id-c21c48deadbeef");
    expect(extractMapId("java.lang.RuntimeException: no map")).toBeNull();
  });
});
