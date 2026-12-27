package com.example.energyscheduler

import androidx.lifecycle.LiveData
import com.example.energyscheduler.model.TaskSnapshot
import com.example.energyscheduler.model.UploadTask
import java.util.UUID

/** The demo depends on this contract, not the scheduling implementation. */
interface TaskScheduler {
    suspend fun enqueue(task: UploadTask): UUID
    /** Queue the same fixed workload for each comparison run. */
    suspend fun benchmark(): String
    fun observeTasks(): LiveData<List<TaskSnapshot>>
}
