package com.example.energyscheduler.demo

import android.graphics.Color
import android.app.AlertDialog
import android.view.View
import android.widget.AdapterView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import com.example.energyscheduler.Baseline
import com.example.energyscheduler.Rules
import com.example.energyscheduler.Predictive
import com.example.energyscheduler.SchedulerHistory
import com.example.energyscheduler.RunEvent
import com.example.energyscheduler.ForecastSummary
import com.example.energyscheduler.TrialResult
import com.example.energyscheduler.compareTrials
import com.example.energyscheduler.writeComparisonCsv
import com.example.energyscheduler.trialResults
import com.example.energyscheduler.writeHistoryCsv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.energyscheduler.TaskScheduler
import com.example.energyscheduler.WorkManagerScheduler
import com.example.energyscheduler.model.DeadlineStatus
import com.example.energyscheduler.model.TaskSnapshot
import com.example.energyscheduler.model.TaskStatus
import com.example.energyscheduler.model.UploadTask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

class MainActivity : ComponentActivity() {
    private val comparison by viewModels<ComparisonRun>()
    private val history by lazy { SchedulerHistory(applicationContext) }
    private val export = csvLauncher(summaryOnly = false)
    private val exportSummary = csvLauncher(summaryOnly = true)

    private fun csvLauncher(summaryOnly: Boolean) =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
            if (uri != null) perform {
                withContext(Dispatchers.IO) {
                    val rows = history.all()
                    checkNotNull(contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use {
                        if (summaryOnly) writeComparisonCsv(compareTrials(trialResults(rows)), it)
                        else writeHistoryCsv(rows, it)
                    }
                }
                notice(if (summaryOnly) "Comparison exported" else "History exported")
            }
        }

    private fun notice(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun perform(action: suspend () -> Unit) {
        lifecycleScope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                notice(error.localizedMessage ?: "Operation failed")
            }
        }
    }

    private fun describe(row: RunEvent) = with(row.sample) {
        val charge = when (charging) { true -> "charging"; false -> "on battery"; null -> "unknown" }
        val plan = if (row.phase == "QUEUED") "\n${row.reason} · eligible ${time(row.plannedStart)}" else ""
        "${time(time)} · ${row.phase} ${row.taskId.take(8)} ${row.strategy}\n" +
            "${batteryPercent ?: "?"}% · $charge · $network · signal ${signal ?: "n/a"}\n" +
            "App TX/RX (bytes) ${txBytes ?: "?"} / ${rxBytes ?: "?"}\n" +
            "Device energy (nWh) ${energyNWh ?: "n/a"}\n" +
            "Charge counter (raw) ${chargeCounter ?: "n/a"}$plan"
    }

    private fun showReport() = perform {
        val rows = history.all()
        val (results, report) = withContext(Dispatchers.Default) {
            val trials = trialResults(rows)
            trials to compareTrials(trials)
        }
        val forecasts = history.forecasts()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
        }
        val selector = spinner(listOf("Trial results", "Compare strategies", "Forecast check", "Recent events"))
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(list) }
        panel.addView(selector)
        panel.addView(scroll, LinearLayout.LayoutParams(-1, (resources.displayMetrics.heightPixels * 0.50).toInt()))
        selector.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>) = Unit
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                list.removeAllViews()
                when (position) {
                    0 -> showTrials(list, results)
                    1 -> {
                        list.addView(ComparisonPanel(this@MainActivity, report))
                        if (report.groups.isNotEmpty()) list.addView(Button(this@MainActivity).apply {
                            setText(R.string.export_comparison)
                            isAllCaps = false
                            setOnClickListener { exportSummary.launch("powerbutler-comparison.csv") }
                        }, spaced())
                    }
                    2 -> showForecasts(list, forecasts)
                    else -> {
                        list.addView(label("Latest 30 events • export for the full log", 14, muted))
                        rows.takeLast(30).asReversed().forEach { row ->
                            list.addView(label(describe(row), 14, ink), spaced())
                        }
                    }
                }
                scroll.scrollTo(0, 0)
            }
        }
        val dialog = AlertDialog.Builder(this).setTitle("History & CSV")
            .setView(panel)
            .setPositiveButton("Close", null)
            .setNeutralButton("Full CSV") { _, _ -> export.launch("powerbutler-history.csv") }
            .setNegativeButton("Clear log") { _, _ ->
                if (!trial.isEnabled) {
                    notice("Wait for all tasks to finish before clearing history.")
                    return@setNegativeButton
                }
                AlertDialog.Builder(this).setMessage("Delete local events, predictions' training data and results? WorkManager tasks remain.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Delete") { _, _ -> perform { history.clear() } }.show()
            }.show()
        dialog.window?.setLayout(-1, -2)
    }

    private fun seconds(ms: Number?) = ms?.let { "%.2f s".format(it.toDouble() / 1000) } ?: "—"

    private fun showTrials(list: LinearLayout, trials: List<TrialResult>) {
        if (trials.isEmpty()) {
            list.addView(label("Run a strategy trial to see deadlines and waiting times here.", 15, muted))
            return
        }
        list.addView(label("Latest 20 trials • compare runs under similar conditions. Battery readings include other apps.", 14, muted))
        trials.take(20).forEach { result ->
            val item = card()
            val rate = result.onTimePercent?.let { "%.0f%% on time".format(it) } ?: "In progress or incomplete"
            item.addView(label("${result.strategy} · ${result.id.take(8)}", 16, ink, true))
            val power = when (result.initialCharging) {
                true -> "charging"
                false -> "on battery"
                null -> "power unknown"
            }
            item.addView(label("Queued on ${result.initialNetwork} · $power", 14, muted))
            item.addView(label(rate, 16, teal, true))
            item.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = result.total
                progress = result.onTime
                contentDescription = "${result.onTime} of ${result.total} on time"
            })
            item.addView(label("${result.onTime} on time · ${result.late} late · ${result.failed} failed · ${result.unfinished} unfinished", 14, ink))
            item.addView(label("Total ${seconds(result.elapsedMs)}\nAverage wait ${seconds(result.meanQueueMs)}", 14, ink))
            result.improvedStarts?.let {
                item.addView(label("Better conditions at start · $it of ${result.total}", 14, ink))
            }
            val energy = result.energyDropNWh?.let { "$it nWh" } ?: "—"
            item.addView(label("Device drop $energy", 14, muted))
            result.energyNote?.let { item.addView(label(it, 14, muted)) }
            result.chargeCounterDrop?.let { item.addView(label("Charge drop (raw) $it", 14, muted)) }
            list.addView(item, spaced())
        }
    }

    private fun showForecasts(list: LinearLayout, forecasts: List<ForecastSummary>) {
        list.addView(label("Three improvements from the same starting network enable a forecast. A fourth lets us check it against the next example.", 15, ink))
        if (forecasts.isEmpty()) {
            list.addView(label("No qualifying changes yet. On battery, record a sample offline and another once Wi-Fi connects.", 14, muted), spaced())
        }
        forecasts.forEach { forecast ->
            val item = card()
            item.addView(label("From ${forecast.network}", 17, ink, true))
            item.addView(label("${forecast.observations} observed changes", 14, muted))
            val estimate = forecast.predictedWaitMs?.let { "Typical wait ${seconds(it)}" }
                ?: "Learning • ${3 - forecast.observations} more needed"
            item.addView(label(estimate, 16, teal, true))
            if (forecast.replayCount > 0) {
                item.addView(label("Average error ${seconds(forecast.meanAbsoluteErrorMs)} · Checks ${forecast.replayCount}", 14, ink))
            }
            list.addView(item, spaced())
        }
        list.addView(label("Each check uses only earlier observations. Gaps between samples can exceed the actual time to reconnect.", 14, muted), spaced())
    }
    private lateinit var taskList: LinearLayout
    private lateinit var summary: TextView
    private lateinit var strategy: Spinner
    private lateinit var sizeSpinner: Spinner
    private lateinit var deadlineSpinner: Spinner
    private lateinit var queue: Button
    private lateinit var trial: Button
    private lateinit var runAll: Button
    private var submitting = false
    private var loaded = false

    private fun refreshButtons() {
        val active = tasks.filter { it.status == TaskStatus.QUEUED ||
            it.status == TaskStatus.RUNNING || it.status == TaskStatus.BLOCKED }
        val running = comparison.state.value.running
        val ready = loaded && !submitting && !running
        queue.isEnabled = ready && active.none { it.isTrial }
        trial.isEnabled = ready && active.isEmpty()
        runAll.isEnabled = running || trial.isEnabled
        strategy.isEnabled = !running && !submitting
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("strategy", strategy.selectedItemPosition)
        outState.putInt("size", sizeSpinner.selectedItemPosition)
        outState.putInt("deadline", deadlineSpinner.selectedItemPosition)
        super.onSaveInstanceState(outState)
    }
    private var tasks = emptyList<TaskSnapshot>()
    private var showingCountdown = false
    private val deadlineSeconds = listOf(5, 30, 120, 300)
    private val sizes = listOf(1, 5, 20)
    private val ink = Color.rgb(20, 44, 39)
    private val muted = Color.rgb(84, 105, 99)
    private val teal = Color.rgb(23, 89, 68)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val strategies = listOf(Baseline, Rules, Predictive)
        strategy = spinner(strategies.map { it.name })
        strategy.setSelection(savedInstanceState?.getInt("strategy") ?: 0)
        fun scheduler(): TaskScheduler = WorkManagerScheduler(applicationContext, strategies[strategy.selectedItemPosition])

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(250, 247, 237))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(24))
        }
        root.addView(scroll)
        scroll.addView(content)
        setContentView(root)
        ViewCompat.requestApplyInsets(root)

        content.addView(label(getString(R.string.app_name), 30, ink, true).apply {
            typeface = Typeface.create("serif", Typeface.BOLD)
        })
        content.addView(label("WorkManager • simulated uploads", 15, muted))
        val form = card()
        content.addView(form, spaced())
        form.addView(label("New upload", 19, ink, true))
        form.addView(label("Strategy for uploads and trials", 14, muted))
        form.addView(strategy)
        form.addView(label("Upload size", 14, muted))
        sizeSpinner = spinner(sizes.map { "$it MiB" })
        sizeSpinner.setSelection(savedInstanceState?.getInt("size", 1) ?: 1)
        form.addView(sizeSpinner)
        form.addView(label("Deadline from now", 14, muted))
        deadlineSpinner = spinner(listOf("5 seconds", "30 seconds", "2 minutes", "5 minutes"))
        deadlineSpinner.setSelection(savedInstanceState?.getInt("deadline", 1) ?: 1)
        form.addView(deadlineSpinner)
        queue = Button(this).apply {
            isEnabled = false
            text = "Queue upload"
            isAllCaps = false
        }
        form.addView(queue)
        val feedback = label("Requires a connection; no data is actually sent.", 13, muted)
        form.addView(feedback)
        queue.setOnClickListener {
            submitting = true
            refreshButtons()
            lifecycleScope.launch {
                try {
                    val request = UploadTask.withDeadline(
                        sizes[sizeSpinner.selectedItemPosition],
                        deadlineSeconds[deadlineSpinner.selectedItemPosition]
                    )
                    val id = scheduler().enqueue(request)
                    feedback.text = "Queued: ${id.toString().take(8)}"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    feedback.text = "Could not queue: ${e.localizedMessage ?: "Unknown error"}"
                } finally {
                    submitting = false
                    refreshButtons()
                }
            }
        }

        val lab = card()
        content.addView(lab, spaced())
        lab.addView(label("Compare strategies", 19, ink, true))
        lab.addView(label("A trial queues 1, 5 and 20 MiB with 15, 30 and 60 second deadlines. Run one trial at a time.", 14, muted))
        trial = Button(this).apply {
            text = getString(R.string.run_trial, strategies[strategy.selectedItemPosition].name)
            isAllCaps = false
            isEnabled = false
            setOnClickListener {
                submitting = true
                refreshButtons()
                perform {
                    try {
                        val selected = strategies[strategy.selectedItemPosition].name
                        val id = scheduler().benchmark()
                        feedback.text = getString(R.string.trial_submitted, selected, id.take(8))
                        notice(feedback.text.toString())
                    } finally {
                        submitting = false
                        refreshButtons()
                    }
                }
            }
        }
        lab.addView(trial)
        runAll = Button(this).apply {
            setText(R.string.run_all)
            isAllCaps = false
            isEnabled = false
            setOnClickListener {
                if (comparison.state.value.running) comparison.stop()
                else comparison.start()
                refreshButtons()
            }
        }
        lab.addView(runAll)
        val runStatus = label(getString(R.string.comparison_help), 14, muted)
        lab.addView(runStatus)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                comparison.state.collect { state ->
                    runAll.setText(if (state.running) R.string.stop_sequence else R.string.run_all)
                    runStatus.text = state.message.ifEmpty { getString(R.string.comparison_help) }
                    refreshButtons()
                }
            }
        }
        strategy.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>) = Unit
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                trial.text = getString(R.string.run_trial, strategies[position].name)
            }
        }
        val latest = label("No samples yet", 14, muted)
        lab.addView(latest)
        history.recent().observe(this) { rows ->
            latest.text = rows.firstOrNull()?.let(::describe) ?: "No samples yet"
        }
        lab.addView(Button(this).apply {
            text = "Record sample"
            setOnClickListener { perform { history.recordSample() } }
        })
        lab.addView(Button(this).apply {
            text = "History & CSV"
            setOnClickListener { showReport() }
        })
        summary = label("Loading tasks…", 19, ink, true)
        content.addView(summary, spaced())
        taskList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(taskList)
        scheduler().observeTasks().observe(this) {
            tasks = it
            loaded = true
            refreshButtons()
            renderTasks()
        }
        // Refresh deadline labels even if WorkManager has not emitted a new status.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    // Only pending deadlines have a countdown that can change on its own.
                    if (showingCountdown) renderTasks()
                    delay(1000)
                }
            }
        }
    }

    private fun renderTasks() {
        val now = System.currentTimeMillis()
        showingCountdown = false
        val finished = tasks.count { it.status == TaskStatus.SUCCEEDED }
        summary.text = "Tasks (${tasks.size}) • $finished completed"
        taskList.removeAllViews()
        if (tasks.isEmpty()) {
            taskList.addView(label("No uploads queued yet.", 15, muted))
            return
        }
        tasks.forEach { snapshot ->
            val panel = card()
            val status = snapshot.deadlineStatus(now)
            if (status == DeadlineStatus.PENDING) showingCountdown = true
            panel.addView(label("${snapshot.task.sizeMiB} MiB upload · ${snapshot.id.toString().take(8)}", 17, ink, true))
            panel.addView(label("${snapshot.strategy} • ${snapshot.status.name} • ${snapshot.progressPercent}%", 15, ink))
            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = snapshot.progressPercent
                progressTintList = android.content.res.ColorStateList.valueOf(teal)
                contentDescription = "Upload progress ${snapshot.progressPercent} percent"
            }
            panel.addView(bar)
            panel.addView(label("Queued: ${time(snapshot.task.createdAtMillis)}", 13, muted))
            panel.addView(label("Deadline: ${time(snapshot.task.deadlineAtMillis)}", 13, muted))
            snapshot.startedAtMillis?.let { panel.addView(label("Started: ${time(it)}", 13, muted)) }
            snapshot.finishedAtMillis?.let { panel.addView(label("Finished: ${time(it)}", 13, muted)) }
            val statusText = when (status) {
                DeadlineStatus.PENDING -> "Deadline in ${((snapshot.task.deadlineAtMillis - now + 999) / 1000).coerceAtLeast(0)}s"
                DeadlineStatus.OVERDUE -> "Overdue — work will still run"
                DeadlineStatus.ON_TIME -> "Completed on time"
                DeadlineStatus.LATE -> "Completed after deadline"
                DeadlineStatus.NOT_COMPLETED -> "Not completed"
                DeadlineStatus.UNKNOWN -> "Completion time unavailable"
            }
            val color = when (status) {
                DeadlineStatus.OVERDUE, DeadlineStatus.LATE, DeadlineStatus.NOT_COMPLETED -> Color.rgb(166, 55, 39)
                DeadlineStatus.ON_TIME -> teal
                else -> muted
            }
            panel.addView(label(statusText, 14, color, true))
            taskList.addView(panel, spaced())
        }
    }

    private fun time(millis: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(millis))
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
    private fun spaced() = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1), Color.rgb(220, 231, 226))
        }
    }
    private fun label(value: String, size: Int, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        setPadding(0, dp(3), 0, dp(3))
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }
    private fun spinner(options: List<String>) = Spinner(this).apply {
        adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, options).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        minimumHeight = dp(48)
    }
}
