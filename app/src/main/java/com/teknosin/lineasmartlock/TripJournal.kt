package com.teknosin.lineasmartlock

import android.content.SharedPreferences
import java.util.Locale

data class VehicleSnapshot(
    val timestamp: Long,
    val speed: Int,
    val rpm: Int,
    val coolant: Int,
    val volt: Double,
    val boost: Double,
    val load: Int,
    val fuel: Int
) {
    fun encode(): String = listOf(timestamp, speed, rpm, coolant, volt, boost, load, fuel).joinToString("\t")

    companion object {
        fun decode(raw: String?): VehicleSnapshot? {
            val v = raw?.split('\t') ?: return null
            if (v.size != 8) return null
            return VehicleSnapshot(
                v[0].toLongOrNull() ?: return null,
                v[1].toIntOrNull() ?: return null,
                v[2].toIntOrNull() ?: return null,
                v[3].toIntOrNull() ?: return null,
                v[4].toDoubleOrNull() ?: return null,
                v[5].toDoubleOrNull() ?: return null,
                v[6].toIntOrNull() ?: return null,
                v[7].toIntOrNull() ?: return null
            )
        }
    }
}

data class TripRecord(
    val startedAt: Long,
    val endedAt: Long,
    val durationSeconds: Long,
    val distanceKm: Double,
    val averageSpeed: Double,
    val maxSpeed: Int,
    val averageCoolant: Double?,
    val maxCoolant: Int?,
    val averageVoltage: Double?,
    val averageBoost: Double?,
    val fuelStartPercent: Int?,
    val fuelEndPercent: Int?
) {
    fun encode(): String = listOf(
        startedAt, endedAt, durationSeconds, distanceKm, averageSpeed, maxSpeed,
        averageCoolant ?: Double.NaN, maxCoolant ?: Int.MIN_VALUE,
        averageVoltage ?: Double.NaN, averageBoost ?: Double.NaN,
        fuelStartPercent ?: Int.MIN_VALUE, fuelEndPercent ?: Int.MIN_VALUE
    ).joinToString("\t")

    companion object {
        fun decode(raw: String): TripRecord? {
            val p = raw.split('\t')
            if (p.size != 12) return null
            val v = p.map { it.toDoubleOrNull() ?: return null }
            return TripRecord(
                v[0].toLong(), v[1].toLong(), v[2].toLong(), v[3], v[4], v[5].toInt(),
                v[6].takeIf { it.isFinite() }, v[7].toInt().takeIf { it != Int.MIN_VALUE },
                v[8].takeIf { it.isFinite() }, v[9].takeIf { it.isFinite() },
                v[10].toInt().takeIf { it != Int.MIN_VALUE }, v[11].toInt().takeIf { it != Int.MIN_VALUE }
            )
        }
    }
}

class TripJournal(private val prefs: SharedPreferences) {
    @Volatile
    var entries: List<TripRecord> = emptyList()
        private set

    private data class ActiveTrip(
        val startedAt: Long,
        var lastSampleAt: Long,
        var seconds: Long = 0,
        var km: Double = 0.0,
        var maxSpeed: Int = 0,
        var tempSum: Double = 0.0,
        var tempCount: Int = 0,
        var maxTemp: Int = Int.MIN_VALUE,
        var voltSum: Double = 0.0,
        var voltCount: Int = 0,
        var boostSum: Double = 0.0,
        var boostCount: Int = 0,
        var fuelStart: Int = Int.MIN_VALUE,
        var fuelEnd: Int = Int.MIN_VALUE
    ) {
        fun encode(): String = listOf(
            startedAt, lastSampleAt, seconds, km, maxSpeed, tempSum, tempCount,
            maxTemp, voltSum, voltCount, boostSum, boostCount, fuelStart, fuelEnd
        ).joinToString("\t")

        companion object {
            fun decode(raw: String?): ActiveTrip? {
                val p = raw?.split('\t') ?: return null
                if (p.size != 14) return null
                val v = p.map { it.toDoubleOrNull() ?: return null }
                return ActiveTrip(
                    v[0].toLong(), v[1].toLong(), v[2].toLong(), v[3], v[4].toInt(),
                    v[5], v[6].toInt(), v[7].toInt(), v[8], v[9].toInt(), v[10],
                    v[11].toInt(), v[12].toInt(), v[13].toInt()
                )
            }
        }
    }

    private var active = ActiveTrip.decode(prefs.getString(KEY_ACTIVE, null))

    init {
        entries = prefs.getString(KEY_ENTRIES, null)?.lineSequence()
            ?.mapNotNull { TripRecord.decode(it) }?.take(50)?.toList() ?: emptyList()
    }

    @Synchronized
    fun sample(data: ObdManager.Data, now: Long = System.currentTimeMillis()) {
        active?.takeIf { now - it.lastSampleAt > 15 * 60 * 1000L }?.let { finish(it.lastSampleAt) }
        if (!data.ecu) {
            finish(now)
            return
        }
        if (active == null) {
            if (data.speed < 3) return
            active = ActiveTrip(now, now)
        }
        val trip = active ?: return
        val elapsed = ((now - trip.lastSampleAt) / 1000).coerceIn(0, 30)
        trip.seconds += elapsed
        if (data.speed >= 0) {
            trip.km += data.speed * elapsed / 3600.0
            trip.maxSpeed = maxOf(trip.maxSpeed, data.speed)
        }
        if (data.coolant in 0..200) {
            trip.tempSum += data.coolant
            trip.tempCount++
            trip.maxTemp = maxOf(trip.maxTemp, data.coolant)
        }
        if (data.volt in 5.0..20.0) {
            trip.voltSum += data.volt
            trip.voltCount++
        }
        if (data.boost.isFinite()) {
            trip.boostSum += data.boost
            trip.boostCount++
        }
        if (data.fuel in 0..100) {
            if (trip.fuelStart == Int.MIN_VALUE) trip.fuelStart = data.fuel
            trip.fuelEnd = data.fuel
        }
        trip.lastSampleAt = now
        prefs.edit().putString(KEY_ACTIVE, trip.encode()).apply()
    }

    @Synchronized
    fun finish(now: Long = System.currentTimeMillis()) {
        val trip = active ?: return
        if (trip.seconds > 0) {
            val record = TripRecord(
                trip.startedAt, now, trip.seconds, trip.km,
                trip.km * 3600.0 / trip.seconds, trip.maxSpeed,
                trip.tempSum.takeIf { trip.tempCount > 0 }?.div(trip.tempCount),
                trip.maxTemp.takeIf { it != Int.MIN_VALUE },
                trip.voltSum.takeIf { trip.voltCount > 0 }?.div(trip.voltCount),
                trip.boostSum.takeIf { trip.boostCount > 0 }?.div(trip.boostCount),
                trip.fuelStart.takeIf { it != Int.MIN_VALUE },
                trip.fuelEnd.takeIf { it != Int.MIN_VALUE }
            )
            entries = (listOf(record) + entries).take(50)
            prefs.edit().putString(KEY_ENTRIES, entries.joinToString("\n") { it.encode() }).apply()
        }
        active = null
        prefs.edit().remove(KEY_ACTIVE).apply()
    }

    companion object {
        private const val KEY_ACTIVE = "trip_active"
        private const val KEY_ENTRIES = "trip_entries"

        fun formatDuration(seconds: Long): String {
            val minutes = seconds / 60
            return if (minutes >= 60) "${minutes / 60} sa ${minutes % 60} dk" else "$minutes dk"
        }

        fun formatDecimal(value: Double, digits: Int = 1): String =
            String.format(Locale.getDefault(), "%.${digits}f", value)
    }
}
