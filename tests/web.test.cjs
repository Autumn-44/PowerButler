const test = require("node:test");
const assert = require("node:assert/strict");
const { simulate } = require("../docs/model.js");

const example = {
  battery: 35, charging: false, network: "mobile", metered: false, signal: -60,
  reconnect: 20, size: 5, deadline: 30, history: "typical"
};
const run = changes => simulate({ ...example, ...changes });
const delays = changes => run(changes).map(r => r.delay);

test("default preview uses the example window and median", () => {
  assert.deepEqual(run().map(r => [r.name, r.finish]), [
    ["Baseline", 5], ["Rules", 14], ["Predictive", 21]
  ]);
});

test("charging permits immediate requests even at low battery", () => {
  assert.deepEqual(delays({ charging: true, battery: 1 }), [0, 0, 0]);
});

test("Wi-Fi needs sufficient battery, signal and an unmetered network", () => {
  const wifi = { network: "wifi", battery: 20, signal: -75 };
  assert.deepEqual(delays(wifi), [0, 0, 0]);
  for (const change of [{ battery: 19 }, { signal: -76 }, { metered: true }]) {
    assert.deepEqual(delays({ ...wifi, ...change }), [0, 9, 16]);
  }
});

test("waiting preserves the upload duration and five-second buffer", () => {
  assert.deepEqual(delays({ deadline: 18 }), [0, 0, 0]);
  assert.deepEqual(delays({ deadline: 19 }), [0, 9, 9]);
  assert.deepEqual(delays({ deadline: 26 }), [0, 9, 16]);
});

test("prediction falls back for missing or late history and averages the middle pair", () => {
  assert.deepEqual(delays({ history: "none" }), [0, 9, 9]);
  assert.deepEqual(delays({ history: "slow" }), [0, 9, 9]);
  assert.deepEqual(delays({ history: "slow", deadline: 120 }), [0, 9, 26]);
  assert.deepEqual(delays({ history: "fast", deadline: 14 }), [0, 0, 4]);
});

test("connectivity and eligibility waits overlap", () => {
  const offline = { network: "offline", reconnect: 11 };
  assert.deepEqual(run(offline).map(r => r.start), [11, 11, 16]);
  assert.deepEqual(run({ ...offline, charging: true }).map(r => r.start), [11, 11, 11]);
});

test("finishing on the deadline is on time, later finishes are late", () => {
  assert.ok(run({ deadline: 5 }).every(r => r.onTime));
  assert.ok(run({ deadline: 5, size: 20 }).every(r => !r.onTime));
  assert.ok(run({ network: "offline", reconnect: 26 }).every(r => !r.onTime));
});
