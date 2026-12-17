// /_barebone/v1/test.js: the assert helpers apps.test runs, and the runner's results.
import { expect, test as bunTest } from "bun:test";
import { readFileSync, statSync } from "node:fs";
import { join } from "node:path";

const dir = join(import.meta.dir, "../../android/app/src/main/assets/barebone-runtime/v1");
const { test, tests, assert } = await import(join(dir, "test.js"));

const message = (fn) => {
  try { fn(); } catch (e) { return e.message; }
  return null;
};

bunTest("assert.equal compares deeply, typed arrays included", () => {
  expect(message(() => assert.equal({ a: [1, new Uint8Array([2])] }, { a: [1, new Uint8Array([2])] }))).toBeNull();
  expect(message(() => assert.equal([1, 2], [1, 3]))).toContain("expected [1,3], got [1,2]");
  expect(message(() => assert.equal(new Uint8Array([1]), [1]))).not.toBeNull();
  expect(message(() => assert.notEqual(1, 1, "same"))).toContain("same:");
});

bunTest("assert.bytes names the first differing offset with hex from both sides", () => {
  expect(message(() => assert.bytes(new Uint8Array([1, 10, 255]), "01 0a ff"))).toBeNull();
  expect(message(() => assert.bytes([1, 10, 255], "0x01,0x0a,0xff"))).toBeNull();
  const m = message(() => assert.bytes(new Uint8Array([1, 2, 3, 4, 5, 6]), "010203ff0506"));
  expect(m).toContain("offset 3");
  expect(m).toContain("got [01 02 03 04 05 06]");
  expect(m).toContain("expected [01 02 03 ff 05 06]");
  expect(message(() => assert.bytes([1, 2], [1, 2, 3]))).toContain("offset 2 (length 2, expected 3)");
  expect(message(() => assert.bytes([1], "abc"))).toContain("odd number");
});

bunTest("throws and rejects", async () => {
  expect(message(() => assert.throws(() => { throw new Error("x"); }))).toBeNull();
  expect(message(() => assert.throws(() => {}))).toContain("expected the function to throw");
  await assert.rejects(Promise.reject(new Error("x")));
  let failed = false;
  try { await assert.rejects(async () => 1); } catch { failed = true; }
  expect(failed).toBe(true);
});

bunTest("test() registers with the file the runner is importing", () => {
  globalThis.__bareboneTestFile = "a.test.js";
  test("one", () => {});
  expect(tests.at(-1)).toMatchObject({ name: "one", file: "a.test.js" });
  expect(() => test("bad")).toThrow();
});

bunTest("test.js and test-runner.js stay small", () => {
  expect(statSync(join(dir, "test.js")).size).toBeLessThanOrEqual(5 * 1024);
  const runner = readFileSync(join(dir, "test-runner.js"), "utf8");
  expect(statSync(join(dir, "test-runner.js")).size).toBeLessThanOrEqual(3 * 1024);
  expect(runner).toContain("__bareboneTestRun");
  expect(runner).toContain("__bareboneTestState");
});
