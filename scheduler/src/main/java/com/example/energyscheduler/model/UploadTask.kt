package com.example.energyscheduler.model

/** The logical request. No real file or personal data is involved. */
data class UploadTask(
    val sizeMiB: Int,
    val createdAtMillis: Long,
    val deadlineAtMillis: Long
) {
    init {
        require(sizeMiB in 1..100) { "Size must be between 1 and 100 MiB." }
        require(createdAtMillis > 0) { "Creation time must be positive." }
        require(deadlineAtMillis > createdAtMillis) { "Deadline must follow creation time." }
    }

    companion object {
        fun withDeadline(sizeMiB: Int, deadlineSeconds: Int, nowMillis: Long = System.currentTimeMillis()): UploadTask {
            require(deadlineSeconds > 0) { "Deadline must be positive." }
            val durationMillis = deadlineSeconds * 1000L
            require(nowMillis <= Long.MAX_VALUE - durationMillis) { "Deadline overflow." }
            return UploadTask(sizeMiB, nowMillis, nowMillis + durationMillis)
        }
    }
}
