# PowerButler

[Try the live simulator](https://autumn-44.github.io/PowerButler/) in a phone or desktop browser. Select **Mobile**, run the simulation, then switch on **Charging** and compare the start times. No installation is needed.

PowerButler is a Kotlin library and demo for Android. It compares three ways to schedule simulated uploads. The app shows controls and results. The scheduler library handles timing, Android background work, local measurements and CSV generation.

| Strategy | How it chooses a start time |
| --- | --- |
| Baseline | As soon as WorkManager allows a connected upload |
| Rules | Groups nearby requests when conditions are poor and the deadline allows it |
| Predictive | Uses previous observations to estimate a wait and falls back to Rules when needed |

The uploads are simulations. No files are transmitted, and the demo alone cannot establish battery savings.

The [website](docs/) illustrates the Android strategies using example observations and a request placed nine seconds before the next shared window. It runs locally in your browser. It cannot read your phone's history or reproduce Android's background scheduling delays. Its CSV contains simulated timings only.

GitHub Pages serves `docs/` from `main`. To check the browser model with Node.js 20 or newer, run `node --test tests/web.test.cjs` from the project root.

The [app](app/) depends on the [scheduler library](scheduler/). The repository includes [unit tests](scheduler/src/test/), [Room schema history](scheduler/schemas/) and the Gradle wrapper.

Version 1.2 adds a guided comparison and charts. An update over 1.0 or 1.1 signed with the same key keeps existing history. Room automatically adds an optional charge counter field to 1.0 databases. Old readings stay blank. No extra permissions are required.

## Start here

Clone the repository and open its root folder in Android Studio.

```sh
git clone https://github.com/Autumn-44/PowerButler.git
cd PowerButler
```

Use JDK 17 or 21 for Gradle and install Android SDK Platform 35 in SDK Manager. Both modules target Java 17. Let Android Studio sync Gradle. It creates a local SDK configuration for your machine. For a terminal-only build, set `ANDROID_HOME` to the Android SDK directory.

Set `JAVA_HOME` to your JDK if the terminal uses a different Java version. Run the full build, including lint and both debug and release unit tests, from the project folder. On macOS or Linux, use `./gradlew` in place of `.\gradlew.bat`.

    .\gradlew.bat build

For a quicker check while editing, run

    .\gradlew.bat :scheduler:testDebugUnitTest :app:assembleDebug

Open `scheduler/build/reports/tests/testDebugUnitTest/index.html` for individual test results. The debug APK is in `app/build/outputs/apk/debug/`. The reusable Android library is in `scheduler/build/outputs/aar/`.

### Test without connecting a phone

Run `.\gradlew.bat :scheduler:testDebugUnitTest --rerun` to run the automated checks again. They use fixed timestamps and test data, so no network changes or battery drain experiments are necessary. Look at `ForecastTest.kt` for prediction examples and `ReportTest.kt` for calculations. These tests never add rows to your app's database.

On Android 6 or newer, enable Developer options by tapping Build number seven times. Enable USB debugging, connect a USB data cable and accept the computer prompt. Select the phone and app in Android Studio and click Run.

## 1. Test the baseline on a phone

Select **Baseline**, choose the size and deadline, tap **Queue upload** and scroll down to Tasks.

- Online, queue 1 MiB with 30 seconds. Expect progress and typically an on-time finish.
- Queue 20 MiB with 5 seconds. Expect overdue, then completed after deadline.
- Disable mobile data and Wi-Fi. Queue a task, wait beyond its deadline and reconnect. Expect queued, overdue and eventually late completion.
- Queue multiple tasks, press Home and reopen the app. Check separate IDs and recent statuses. Avoid force-stop during this test.

WorkManager can delay or interrupt jobs. Simulation restarts from zero on a fresh attempt. Deadlines use the phone clock. WorkManager can prune old results.

Each worker requires a connected network but sends no bytes. It waits about one second per MiB. The library requests network state access. The demo declares INTERNET because the Android 17 emulator hid its connected default network without that permission. WorkManager contributes its own permissions through manifest merging. There is no location, phone state or general storage permission.

## 2. Inspect local measurements

Tap **Record sample**, change Wi-Fi or charging state, wait for Android to update, then sample again. Open **History & CSV** and check both readings. Queue an upload and look for QUEUED, STARTED and FINISHED under the same ID. Reopen the app to check persistence.

Room stores events in a private database. Sampling happens at task events and on demand, so there is no continuously running monitor. In **History & CSV**, use the dropdown to select **Trial results**, **Compare strategies**, **Forecast check** or **Recent events**. Recent events shows the last 30 records. Full CSV includes the entire log. Clear log deletes the Room history and training data. Wait for all work to finish first. WorkManager keeps its own task list. Clearing the log leaves exported files alone.

- Signal is Android's raw network reading on Android 10 or later when available. Wi-Fi uses RSSI. Avoid comparing raw values across network types.
- TX and RX count bytes for the app's Android UID since boot. Subtract readings from the same boot to estimate traffic. They do not count the simulated MiB.
- Energy is the whole device's remaining battery energy in nanowatt-hours (nWh). Many phones do not expose it. Missing values appear as n/a, a dash or a question mark and export as empty cells.
- The raw charge counter is a separate Android battery reading. Its scale and resolution may differ between devices. Compare raw changes only on the same device. Never interpret them as nWh or app energy consumption.
- An interrupted worker may restart. Attempt numbers distinguish runs. A process kill can leave an incomplete event sequence. QUEUED records a submission request, and a rejected submission is logged separately.

## 3. Test rule-based scheduling

Unplug the charger and switch off Wi-Fi. Mobile data is optional. Choose **Rules**, 1 MiB and 2 minutes. Queue two uploads quickly. In **Recent events**, compare their planned eligible times. Requests within the same 15-second interval can share the next boundary. Restore Wi-Fi if offline. Android chooses when each worker actually runs. A shared boundary keeps independent deadlines and does not guarantee simultaneous starts.

Try again while charging or on unmetered Wi-Fi with at least 20% battery and a signal of at least −75 dBm. The rules allow immediate execution. Missing Wi-Fi signal or battery percentage alone does not force a delay. Try 20 MiB with 5 seconds on mobile data. The scheduler skips waiting when there is too little time for the simulated duration plus five seconds of margin. An offline phone still has to reconnect.

## 4. Test prediction

Choose **History & CSV → Forecast check** to inspect the data already collected. The app looks at the latest 500 distinct manual or queue-time observations in seven days. It ignores worker starts and finishes because scheduling delays could bias them. This changes which older readings qualify without deleting them.

An example starts on battery under unfavorable conditions. The next sample must show a known connection and either charging or suitable Wi-Fi 1–300 seconds later. Three such changes from the same starting network enable a prediction. The estimate is the median gap, averaging the two middle gaps for an even count. With four or more examples, the app replays the history. Each check predicts the next gap using only previous examples and reports the average absolute difference in seconds. Only observed improvements are checked. Sampling can miss changes, so this is not a test of how often connectivity returns or of actual energy saved.

For an optional Wi-Fi-only test, unplug the phone and record one sample offline and another after reconnecting to unmetered Wi-Fi. Repeat as needed. Select **Predictive** while offline on battery and queue 1 MiB with a 2-minute deadline. Reconnect. Look at the QUEUED reason in **Recent events**. If history is limited or the delay would leave too little time, Predictive uses Rules. A forecast sets the earliest eligible time once. WorkManager can run later and does not bring the eligible time forward when Wi-Fi returns early.

## 5. Compare identical workloads

### Run three strategies with one tap

Connect to Wi-Fi and tap **Run all three**. Mobile data is optional. Keep the app open, use the same connection and leave the charger either connected or disconnected throughout. Expect roughly one minute or longer. The demo waits for all three workers in each trial to finish before assigning fresh deadlines for the next strategy. You can rotate the phone while it runs. **Stop after this trial** prevents the next trial from starting and leaves submitted work alone. Failed or cancelled workers stop the sequence. Closing the activity or losing the process can end the sequence, but Android still owns the work already submitted.

Open **History & CSV → Compare strategies** for charts across all saved trials. Tap **Export comparison CSV** under the charts to save one row per strategy and condition group. Use **Full CSV** for individual events. The app also includes older trials in the comparison, so check the individual results if you changed app versions or settings.

### Read the charts

- Each group shares the same network type, charging state and metering status at every logged trial event. Mixed, unknown and unfinished trials stay in the individual results. Changes between readings can go undetected.
- On-time bars use a 0–100% scale. Each completed trial contributes three requests. Failures count against the rate.
- Average wait is the mean delay before the first start. Total time includes queueing and completion of the last worker. Both averages use successful trials with valid readings. Shorter bars mean less time. Each metric uses a common scale within its group.
- Energy bars use the mean device-wide drop in nWh from eligible unplugged trials. Missing readings stay blank. Raw charge is never substituted for energy. Counts beside each bar tell you how many trials contributed.
- One run per strategy is a functional check. The automatic order is fixed, and a different Wi-Fi signal or background workload can affect the outcome. Use multiple rounds in different orders before drawing conclusions.

### Run trials individually

1. Let existing tasks finish. Keep screen brightness, network, battery state and background apps as consistent as possible. Unplug the phone. Avoid other work during a trial.
2. Select **Baseline** and tap **Run Baseline trial**. The button name follows your strategy. A trial ignores the individual upload controls and queues 1, 5 and 20 MiB together with respective deadlines of 15, 30 and 60 seconds.
3. Wait for completion. Repeat with **Rules** and **Predictive**. Repeat the comparison in different orders. Training history persists across runs, so record how it was collected.
4. Open **History & CSV → Trial results**. The last 20 trials show counts of on-time, late, failed and unfinished requests. Finishing exactly at the deadline counts as on time. The on-time percentage uses all three requests and appears when all are resolved. Average wait measures submission to first start, counting each task once. Total duration includes the wait. For initially unfavorable conditions, **Better conditions at start** counts tasks that started with a connection and favorable power or Wi-Fi. Missing or already favorable starting conditions leave this score blank.
5. Tap **Full CSV** and select a destination in the system file picker. Open the file in a spreadsheet. Event timestamps are Unix milliseconds. Waits and elapsed times are durations in milliseconds. Group by trial_id and task_id. Only the last row of a trial contains totals. Blank trial IDs identify individual uploads or manual samples.

Device energy drop is the initial reading minus the last finish reading across a successful trial. Overlapping tasks share a measurement. Charging, unknown charging state, inconsistent timestamps and incomplete trials prevent a drop estimate. An increasing or missing counter suppresses its own estimate. A zero may reflect coarse sensor resolution. Background apps and the screen affect the result. **This simulation cannot establish real radio energy savings.** That requires controlled real transfers and independent energy measurements.

The CSV keeps the original columns and adds `charge_counter_raw`, `trial_charge_drop_raw`, `trial_energy_note`, `trial_mean_queue_ms`, `trial_on_time_percent` and `trial_improved_starts`. Blank values mean unavailable or inapplicable. A trial's total duration starts when the three requests are created, including time spent planning.

## Reuse the library

Add `implementation(project(":scheduler"))` to another Android module in this project. From a coroutine, enqueue a request with

```kotlin
val scheduler: TaskScheduler = WorkManagerScheduler(applicationContext, Rules)
val id = scheduler.enqueue(UploadTask.withDeadline(sizeMiB = 5, deadlineSeconds = 30))
```

Use `scheduler.observeTasks()` for WorkManager state and `SchedulerHistory(context).recent()` for local events. The default policy is Baseline. Implement `SchedulingStrategy.plan` to try a different timing rule without changing the worker. See `Planning.kt` for policies, `History.kt` for the Room schema and readings, and `Benchmark.kt` for the workload and calculations.
