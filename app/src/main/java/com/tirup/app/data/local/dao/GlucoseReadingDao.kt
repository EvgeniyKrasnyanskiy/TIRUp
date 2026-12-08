package com.tirup.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.tirup.app.data.local.entity.GlucoseReadingEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface GlucoseReadingDao {

    @Query("SELECT * FROM glucose_readings ORDER BY timestamp DESC LIMIT 1")
    fun getLatestReading(): Flow<GlucoseReadingEntity?>

    @Query("SELECT * FROM glucose_readings ORDER BY timestamp DESC LIMIT :limit")
    fun getRecentReadings(limit: Int): Flow<List<GlucoseReadingEntity>>

    @Query("SELECT * FROM glucose_readings ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecentReadingsSync(limit: Int): List<GlucoseReadingEntity>

    @Query("SELECT * FROM glucose_readings WHERE timestamp BETWEEN :startTime AND :endTime ORDER BY timestamp ASC")
    fun getReadingsBetween(startTime: Long, endTime: Long): Flow<List<GlucoseReadingEntity>>

    @Query("SELECT * FROM glucose_readings WHERE timestamp BETWEEN :startTime AND :endTime ORDER BY timestamp ASC")
    suspend fun getReadingsBetweenSync(startTime: Long, endTime: Long): List<GlucoseReadingEntity>

    @Query("SELECT COUNT(*) FROM glucose_readings")
    suspend fun getTotalCount(): Long

    @Query("SELECT MIN(timestamp) FROM glucose_readings")
    suspend fun getEarliestTimestamp(): Long?

    @Query("SELECT MAX(timestamp) FROM glucose_readings")
    suspend fun getLatestTimestamp(): Long?

    @Query("SELECT COUNT(*) FROM glucose_readings WHERE timestamp BETWEEN :startTime AND :endTime")
    suspend fun getCountBetween(startTime: Long, endTime: Long): Long

    @Query("SELECT AVG(value_mmol) FROM glucose_readings WHERE timestamp BETWEEN :startTime AND :endTime")
    suspend fun getAverageBetween(startTime: Long, endTime: Long): Double?

    @Query("SELECT COUNT(*) FROM glucose_readings WHERE timestamp BETWEEN :startTime AND :endTime AND value_mmol >= :low AND value_mmol <= :high")
    suspend fun getCountInRange(startTime: Long, endTime: Long, low: Double = 3.9, high: Double = 10.0): Long

    @Query("SELECT * FROM glucose_readings ORDER BY timestamp ASC LIMIT :limit OFFSET :offset")
    suspend fun getReadingsPaginated(limit: Int, offset: Int): List<GlucoseReadingEntity>

    @Query("SELECT * FROM glucose_readings WHERE timestamp BETWEEN :startTime AND :endTime ORDER BY timestamp ASC LIMIT :limit OFFSET :offset")
    suspend fun getReadingsBetweenPaginated(startTime: Long, endTime: Long, limit: Int, offset: Int): List<GlucoseReadingEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(reading: GlucoseReadingEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBatch(readings: List<GlucoseReadingEntity>)

    @Query("DELETE FROM glucose_readings WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM glucose_readings WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Query("UPDATE glucose_readings SET iob = :iob, cob = :cob WHERE id = :id")
    suspend fun updateIobCob(id: Long, iob: Double?, cob: Double?)

    @Query("DELETE FROM glucose_readings")
    suspend fun clearAll()
}
