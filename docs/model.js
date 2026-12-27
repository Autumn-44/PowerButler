"use strict";

// Example gaps between observations for the selected network, in seconds.
// They stand in for the recent history the Android library reads from Room.
const examples = { typical: [12, 16, 24], fast: [2, 4, 8], slow: [14, 22, 30, 36], none: [] };

function simulate(device) {
  const { network, charging, battery, metered, signal, reconnect, deadline, size } = device;
  const ready = charging || (network === "wifi" && !metered && signal >= -75 && battery >= 20);
  // As in Planning.kt, reserve five seconds in addition to the upload itself.
  const slack = deadline - size - 5;
  const nextWindow = 9; // Queue this example six seconds into a 15-second interval.
  const rules = !ready && slack >= nextWindow ? nextWindow : 0;
  const ruleReason = ready ? (charging ? "Charging allows an immediate request." : "Wi-Fi and battery meet the thresholds.")
    : rules ? "Wait 9 s for the next shared window." : "Too little time to wait for the shared window.";

  let forecast = rules;
  let forecastReason = ruleReason;
  if (!ready && slack > 0) {
    const waits = examples[device.history].slice().sort((a, b) => a - b);
    if (waits.length < 3) {
      forecastReason = "Fewer than three observations. Use Rules.";
    } else {
      const middle = Math.floor(waits.length / 2);
      const median = waits.length % 2 ? waits[middle] : (waits[middle - 1] + waits[middle]) / 2;
      if (median <= slack) {
        forecast = median;
        forecastReason = "Wait " + median + " s, the median time to better conditions in this example.";
      } else {
        forecastReason = "The " + median + " s forecast leaves too little time. Use Rules.";
      }
    }
  }

  // WorkManager requires connectivity even if the scheduling delay has elapsed.
  const onlineAt = network === "offline" ? reconnect : 0;
  function result(name, delay, reason) {
    const start = Math.max(delay, onlineAt);
    const finish = start + size;
    if (start > delay) reason += " Offline until " + start + " s.";
    return { name, delay, start, finish, onTime: finish <= deadline, reason };
  }
  return [
    result("Baseline", 0, "Request an upload immediately."),
    result("Rules", rules, ruleReason),
    result("Predictive", forecast, forecastReason)
  ];
}

if (typeof module !== "undefined") module.exports = { simulate };
