"use strict";

const $ = selector => document.querySelector(selector);
const controls = $("#controls");
const timeline = $("#timeline");
const run = $("#run");
const statusLabel = $("#status");
const reducedMotion = matchMedia("(prefers-reduced-motion: reduce)");
let device, results, scale, lastFinish, rows;
let frame, elapsed = 0, state = "preview";

function settings() {
  const values = new FormData(controls);
  return {
    battery: +values.get("battery"), charging: values.has("charging"),
    network: values.get("network"), signal: +values.get("signal"),
    metered: values.has("metered"), reconnect: +values.get("reconnect"),
    size: +values.get("size"), deadline: +values.get("deadline"),
    history: values.get("history")
  };
}

function percent(seconds) {
  return seconds / scale * 100 + "%";
}

function element(parent, tag, className, text = "") {
  const child = document.createElement(tag);
  child.className = className;
  child.textContent = text;
  parent.append(child);
  return child;
}

function makeRow(result) {
  const id = result.name.toLowerCase();
  const row = element(timeline, "div", "row " + id);
  const line = element(row, "div", "line");
  element(line, "strong", "", result.name);
  const label = element(line, "span", "");
  const track = element(row, "div", "track");
  element(track, "i", "wait").style.width = percent(result.start);
  const bar = element(track, "i", "running");
  bar.style.left = percent(result.start);
  bar.style.width = percent(device.size);
  element(track, "i", "deadline").style.left = percent(device.deadline);
  const cursor = element(track, "i", "cursor");

  const reason = element($("#reasons"), "p", "reason " + id);
  element(reason, "b", "", result.name);
  reason.append(" " + result.reason);
  return { result, label, cursor, bar };
}

function preview() {
  cancelAnimationFrame(frame);
  elapsed = 0;
  device = settings();
  $("#level").value = device.battery + "%";
  $("#strength").value = device.signal + " dBm";
  $("#reconnectTime").value = device.reconnect + " s";
  $("#wifiFields").hidden = device.network !== "wifi";
  $("#offlineFields").hidden = device.network !== "offline";
  controls.querySelectorAll("[type=range]").forEach(input => {
    const ratio = (input.value - input.min) / (input.max - input.min);
    input.style.setProperty("--fill", ratio * 100 + "%");
  });

  results = simulate(device);
  lastFinish = Math.max(...results.map(result => result.finish));
  // Leave room for both the deadline marker and late uploads.
  scale = Math.ceil(Math.max(device.deadline * 1.07, lastFinish * 1.05) / 5) * 5;
  timeline.replaceChildren();
  $("#reasons").replaceChildren();
  rows = results.map(makeRow);
  const axis = element(timeline, "div", "axis");
  for (let i = 0; i <= 5; i++) element(axis, "span", "", scale * i / 5 + " s");
  showState("preview");
  draw(lastFinish);
}

function draw(seconds) {
  for (const { result, label, cursor, bar } of rows) {
    const done = seconds >= result.finish;
    const progress = Math.min(1, Math.max(0, (seconds - result.start) / device.size));
    cursor.style.left = percent(seconds);
    bar.style.setProperty("--progress", progress * 100 + "%");
    label.classList.toggle("late", done && !result.onTime);
    label.textContent = done ? result.finish + " s · " + (result.onTime ? "On time" : "Late")
      : seconds < result.start ? "Waiting" : "Running";
  }
}

function showState(next) {
  state = next;
  timeline.classList.toggle("playing", next === "playing" || next === "paused");
  statusLabel.textContent = { preview: "Preview", playing: "Running", paused: "Paused", finished: "Finished" }[next];
  statusLabel.classList.toggle("live", next === "playing");
  run.querySelector("span").textContent = {
    preview: "Run simulation", playing: "Pause", paused: "Resume", finished: "Replay"
  }[next];
  run.querySelector("use").setAttribute("href", next === "playing" ? "#pause" : "#play");
}

run.addEventListener("click", () => {
  if (state === "playing") {
    cancelAnimationFrame(frame);
    showState("paused");
    return;
  }
  if (state !== "paused") elapsed = 0;
  if ($(".chart").getBoundingClientRect().top > innerHeight * 0.45) {
    $(".chart").scrollIntoView({ block: "start", behavior: "instant" });
  }
  showState("playing");
  const start = performance.now() - elapsed;
  function tick(now) {
    elapsed = Math.max(0, now - start);
    const fraction = reducedMotion.matches ? 1 : Math.min(1, elapsed / 4000);
    draw(fraction * lastFinish);
    if (fraction === 1) showState("finished");
    else frame = requestAnimationFrame(tick);
  }
  frame = requestAnimationFrame(tick);
});

controls.addEventListener("input", preview);
controls.addEventListener("reset", () => setTimeout(preview, 0));
controls.addEventListener("submit", event => event.preventDefault());
preview();

$("#export").addEventListener("click", () => {
  const wifi = device.network === "wifi";
  const lines = ["source,strategy,battery_percent,charging,network,signal_dbm,metered,reconnect_s,size_mib,deadline_s,example_history,eligible_s,start_s,finish_s,on_time"];
  for (const r of results) {
    lines.push(["browser_simulation", r.name, device.battery, device.charging, device.network,
      wifi ? device.signal : "", wifi ? device.metered : "", device.network === "offline" ? device.reconnect : "",
      device.size, device.deadline, device.history, r.delay, r.start, r.finish, r.onTime].join(","));
  }
  const link = document.createElement("a");
  link.href = URL.createObjectURL(new Blob([lines.join("\r\n")], { type: "text/csv;charset=utf-8" }));
  link.download = "powerbutler-simulation.csv";
  link.click();
  setTimeout(() => URL.revokeObjectURL(link.href), 1000);
});

const menu = $(".menu");
const navigation = $("#navigation");
function toggleMenu(open) {
  navigation.classList.toggle("open", open);
  menu.setAttribute("aria-expanded", String(open));
}
menu.addEventListener("click", () => toggleMenu(!navigation.classList.contains("open")));
document.addEventListener("click", e => {
  if (!menu.contains(e.target)) toggleMenu(false);
});
document.addEventListener("keydown", e => {
  if (e.key === "Escape" && navigation.classList.contains("open")) {
    toggleMenu(false);
    menu.focus();
  }
});

const links = [...navigation.querySelectorAll("a")];
function highlightSection() {
  const atEnd = scrollY + innerHeight >= document.documentElement.scrollHeight - 2;
  const current = atEnd ? links.at(-1) : links.filter(link => $(link.hash).getBoundingClientRect().top <= 100).pop();
  for (const link of links) {
    if (link === current) link.setAttribute("aria-current", "location");
    else link.removeAttribute("aria-current");
  }
}
window.addEventListener("scroll", highlightSection, { passive: true });
window.addEventListener("resize", highlightSection);
highlightSection();
