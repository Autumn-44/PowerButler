package com.example.energyscheduler.demo

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.example.energyscheduler.Baseline
import com.example.energyscheduler.Rules
import com.example.energyscheduler.StrategySummary
import com.example.energyscheduler.TrialComparison
import kotlin.math.roundToInt

/** All bars in a metric use one scale. A missing reading never gets a zero bar. */
internal class ComparisonPanel(context: Context, report: TrialComparison) : LinearLayout(context) {
    private val ink = Color.rgb(20, 44, 39)
    private val muted = Color.rgb(79, 103, 98)

    init {
        orientation = VERTICAL
        if (report.groups.isEmpty()) {
            line("No comparable trials yet. Keep the same connection and power source, then tap Run all three.")
        } else {
            line("Grouped by connection and power. Each bar shows a result and the number of trials used.")
        }
        val skipped = report.unfinished + report.changed + report.unknown
        if (skipped > 0) {
            line("Excluded · ${report.unfinished} unfinished, ${report.changed} with changes, " +
                "${report.unknown} with unknown conditions. See Trial results for details.")
        }
        for ((group, summaries) in report.groups) {
            val connection = if (group.metered) "metered" else "unmetered"
            val power = if (group.charging) "charging" else "on battery"
            line("${group.network} · $connection · $power", 17, true)
            if (summaries.size == 1) line("Only ${summaries.first().strategy} has matching trials.")
            chart("On time", summaries, { it.onTimePercent }, { it.trials }, 100.0) {
                "%.1f%%".format(it)
            }
            chart("Average wait", summaries, { it.meanWaitMs }, { it.waits })
            chart("Average total time", summaries, { it.meanDurationMs }, { it.durations })
            if (summaries.any { it.meanEnergyDropNWh != null }) {
                chart("Mean device energy drop", summaries, { it.meanEnergyDropNWh }, { it.energyReadings }) {
                    "%.1f nWh".format(it)
                }
                line("Device readings include other apps. A zero may reflect sensor resolution.")
            } else {
                line(if (group.charging) "Energy excluded while charging." else "No usable device energy readings.")
            }
        }
    }

    private fun chart(
        title: String,
        rows: List<StrategySummary>,
        value: (StrategySummary) -> Double?,
        count: (StrategySummary) -> Int,
        scale: Double? = null,
        format: (Double) -> String = { "%.2f s".format(it / 1000.0) }
    ) {
        line(title, 15, true)
        val maxValue = scale ?: rows.mapNotNull(value).maxOrNull() ?: 0.0
        for (row in rows) {
            val reading = value(row)
            if (reading == null) {
                line("${row.strategy} · unavailable")
                continue
            }
            val n = count(row)
            val caption = "${row.strategy} · ${format(reading)} · $n " + if (n == 1) "trial" else "trials"
            line(caption, 14)
            val color = when (row.strategy) {
                Baseline.name -> Color.rgb(54, 91, 151)
                Rules.name -> Color.rgb(152, 86, 20)
                else -> Color.rgb(8, 127, 107)
            }
            addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progress = if (maxValue > 0) (reading / maxValue * max).roundToInt() else 0
                progressTintList = ColorStateList.valueOf(color)
                // The caption provides the measured value instead of a relative percentage.
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LayoutParams(-1, dp(9)))
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private fun line(value: String, size: Int = 14, bold: Boolean = false) {
        addView(TextView(context).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(if (bold) ink else muted)
            setPadding(0, dp(if (bold) 14 else 6), 0, dp(2))
            if (bold) setTypeface(typeface, Typeface.BOLD)
        })
    }
}
