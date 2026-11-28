package io.wormhole.android.data.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import io.wormhole.android.core.api.FailureCategory
import io.wormhole.android.core.api.TransferDirection
import io.wormhole.android.core.api.TransferStatus

/**
 * Room type converters for the three persisted enums. Enum names are stored as
 * text (stable, human-readable, no secrets). Unknown values fail closed with
 * [IllegalArgumentException] rather than being mapped to a permissive default.
 *
 * Per task instruction these converters live in this file, not in a separate
 * converter file.
 */
internal object TransferConverters {

    @TypeConverter
    @JvmStatic
    fun directionToString(value: TransferDirection): String = value.name

    @TypeConverter
    @JvmStatic
    fun stringToDirection(value: String): TransferDirection = TransferDirection.valueOf(value)

    @TypeConverter
    @JvmStatic
    fun statusToString(value: TransferStatus): String = value.name

    @TypeConverter
    @JvmStatic
    fun stringToStatus(value: String): TransferStatus = TransferStatus.valueOf(value)

    @TypeConverter
    @JvmStatic
    fun failureCategoryToString(value: FailureCategory): String = value.name

    @TypeConverter
    @JvmStatic
    fun stringToFailureCategory(value: String): FailureCategory = FailureCategory.valueOf(value)
}

/**
 * Single history database `wormhole_history.db` (CONTRACTS.md §7, line 99).
 * One entity, [TransferRecordEntity]; one DAO, [TransferDao].
 *
 * Version 1 initial declaration. Migration-safe by construction: the version is
 * pinned to the top-level `DATABASE_VERSION` owned by `Migrations.kt` (G5), and
 * the builder registers every explicit migration that file declares via
 * [activeMigrations]. There is deliberately no `fallbackToDestructiveMigration()`
 * and no fabricated no-op migration for a version 2 that does not exist:
 * history must never be silently wiped, and no migration ever touches user
 * files. When a real version 2 is designed, declare its expand-phase SQL in
 * `Migrations.kt` and add it to [activeMigrations] in the same commit that bumps
 * `DATABASE_VERSION`.
 */
@Database(
    entities = [TransferRecordEntity::class],
    version = DATABASE_VERSION,
    exportSchema = true,
)
@TypeConverters(TransferConverters::class)
abstract class TransferDatabase : RoomDatabase() {

    abstract fun transferDao(): TransferDao

    companion object {

        /**
         * Explicit migrations currently registered with Room. Empty at version
         * 1 because no upgrade exists yet; [Migrations.kt] owns the policy and
         * the objects. Never substitute a destructive fallback here.
         */
        private val activeMigrations: Array<androidx.room.migration.Migration> = emptyArray()

        @Volatile
        private var INSTANCE: TransferDatabase? = null

        /** Process-wide singleton built with the application context only. */
        fun getInstance(context: Context): TransferDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    TransferDatabase::class.java,
                    DATABASE_NAME,
                )
                    // Room exposes addMigrations(vararg Migration), not a singular
                    // addMigration. Empty at version 1; never a destructive fallback.
                    .apply { if (activeMigrations.isNotEmpty()) addMigrations(*activeMigrations) }
                    .build()
                    .also { INSTANCE = it }
            }
    }
}
