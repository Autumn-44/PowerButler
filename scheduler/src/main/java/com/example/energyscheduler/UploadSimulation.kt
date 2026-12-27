package com.example.energyscheduler

/** Time model only: one MiB takes one second. No socket or disk I/O. */
internal object UploadSimulation {
    const val TICK_MILLIS = 250L
    private const val TICKS_PER_MIB = 4

    fun totalTicks(sizeMiB: Int): Int {
        require(sizeMiB in 1..100)
        return sizeMiB * TICKS_PER_MIB
    }

    fun progress(completedTicks: Int, totalTicks: Int): Int {
        require(totalTicks > 0)
        require(completedTicks in 0..totalTicks)
        return (completedTicks.toLong() * 100 / totalTicks).toInt()
    }
}
