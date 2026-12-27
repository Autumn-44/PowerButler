package com.example.energyscheduler

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.Build
import android.os.Process
import androidx.lifecycle.LiveData
import androidx.room.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Null means unsupported or unavailable. A genuine zero is a valid measurement.
data class Conditions(
    val time: Long,
    val batteryPercent: Int? = null,
    val charging: Boolean? = null,
    val network: String = "UNKNOWN",
    val metered: Boolean? = null,
    val signal: Int? = null,
    val txBytes: Long? = null,
    val rxBytes: Long? = null,
    val energyNWh: Long? = null,
    // Keep the native charge counter separate. It cannot be treated as energy.
    val chargeCounter: Int? = null
)

@Entity(tableName = "events", indices = [Index("time")])
data class RunEvent(
    @Embedded val sample: Conditions,
    val phase: String,
    val taskId: String = "",
    val strategy: String = "",
    val sizeMiB: Int = 0,
    val created: Long = 0,
    val deadline: Long = 0,
    val plannedStart: Long = 0,
    val reason: String = "",
    val trial: String = "",
    val attempt: Int = 0,
    @PrimaryKey(autoGenerate = true) val eventId: Long = 0
)

@Dao
internal interface EventDao {
    @Insert suspend fun insert(events: List<RunEvent>)
    @Query("SELECT * FROM events ORDER BY eventId DESC LIMIT 100")
    fun recent(): LiveData<List<RunEvent>>
    @Query("SELECT * FROM events ORDER BY eventId")
    suspend fun all(): List<RunEvent>
    // A worker may have started late because of our own delay. Learning from
    // that timestamp would teach the predictor to repeat its previous guess.
    @Query("""
        SELECT DISTINCT time, batteryPercent, charging, network, metered, signal,
                        txBytes, rxBytes, energyNWh, chargeCounter
        FROM events WHERE phase IN ('SAMPLE', 'QUEUED') AND time >= :since AND time < :until
        ORDER BY time DESC LIMIT 500
    """)
    suspend fun training(since: Long, until: Long): List<Conditions>
    @Query("DELETE FROM events")
    suspend fun clear()
}

@Database(
    entities = [RunEvent::class], version = 2,
    autoMigrations = [AutoMigration(from = 1, to = 2)]
)
internal abstract class HistoryDatabase : RoomDatabase() {
    abstract fun events(): EventDao
    companion object {
        @Volatile private var instance: HistoryDatabase? = null
        fun get(context: Context): HistoryDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext, HistoryDatabase::class.java, "energy-history.db"
            ).build().also { instance = it }
        }
    }
}

// The current battery status can change before BatteryManager.isCharging catches up.
internal fun chargingState(status: Int?, fallback: Boolean?): Boolean? = when (status) {
    BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_STATUS_FULL -> true
    BatteryManager.BATTERY_STATUS_DISCHARGING, BatteryManager.BATTERY_STATUS_NOT_CHARGING -> false
    else -> fallback
}

class SchedulerHistory(context: Context) {
    private val app = context.applicationContext
    internal val dao = HistoryDatabase.get(app).events()
    fun recent() = dao.recent()
    suspend fun all() = dao.all()
    suspend fun clear() = dao.clear()

    internal suspend fun observations(now: Long) = dao.training(now - FORECAST_WINDOW_MS, now)

    suspend fun forecasts(): List<ForecastSummary> = withContext(Dispatchers.Default) {
        val now = System.currentTimeMillis()
        forecastSummaries(observations(now), now)
    }

    suspend fun recordSample() = dao.insert(listOf(RunEvent(read(), "SAMPLE")))

    internal suspend fun read(): Conditions = withContext(Dispatchers.IO) {
        val battery = app.getSystemService(BatteryManager::class.java)
        // A null receiver reads the latest status without leaving a listener running.
        val status = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        val active = connectivity?.activeNetwork
        val caps = connectivity?.getNetworkCapabilities(active)
        val network = when {
            connectivity == null -> "UNKNOWN"
            active == null -> "OFFLINE"
            caps == null -> "UNKNOWN"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
            else -> "OTHER"
        }
        val uid = Process.myUid()
        Conditions(
            time = System.currentTimeMillis(),
            batteryPercent = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                ?.takeIf { it in 0..100 },
            charging = chargingState(status, battery?.isCharging),
            network = network,
            metered = caps?.let { !it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) },
            // Android may hide the signal. Its units depend on the transport.
            signal = if (Build.VERSION.SDK_INT >= 29) caps?.signalStrength
                ?.takeUnless { it == Int.MIN_VALUE } else null,
            txBytes = TrafficStats.getUidTxBytes(uid).takeIf { it >= 0 },
            rxBytes = TrafficStats.getUidRxBytes(uid).takeIf { it >= 0 },
            energyNWh = battery?.getLongProperty(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER)
                ?.takeIf { it > 0 },
            chargeCounter = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
                ?.takeIf { it > 0 }
        )
    }
}
