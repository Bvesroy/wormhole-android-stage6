@file:Suppress("unused")

package io.wormhole.android.data.database

/**
 * Stage 6 swarm, agent G5 — exclusive ownership.
 *
 * CONTRACTS §7: single Room database `wormhole_history.db` with one entity
 * `TransferRecord` (columns: id, direction, displayName, itemCount, bytesTotal,
 * startedAt, completedAt, status, failureCategory, transport, destinationLabel,
 * verification) and indexes on status, startedAt, direction. No secrets, keys,
 * plaintext, or file contents are stored. Deleting a history row never touches
 * user files.
 *
 * MIGRATION POLICY (expand/contract):
 *  - Schema changes are introduced in two phases. In the EXPAND phase, additive
 *    changes (new nullable columns, new tables, new indexes) are applied with a
 *    migration that leaves the old schema readable; old code keeps working.
 *    Only once every deployed client understands the expanded schema does the
 *    CONTRACT phase begin: remove obsolete columns/tables and tighten nullability
 *    in a later version, with its own explicit migration. Never combine both
 *    phases in a single version bump.
 *  - Every version bump ships an explicit Migration object registered in the
 *    Room database builder. No destructive fallback (fallbackToDestructiveMigration)
 *    is permitted: history is user data and must survive upgrades.
 *  - A migration is pure schema SQL. It never reads file contents, resolves URIs,
 *    touches user files, or logs record values. Migration logs, if any, emit only
 *    version numbers — never row data.
 *
 * CURRENT STATE: DATABASE_VERSION = 1 is the initial schema. There is NO active
 * migration: MIGRATION_1_2 below is only a documented scaffold showing where the
 * first explicit expand-phase migration would live. It is intentionally NOT
 * declared as a `val` and is NOT registered anywhere, because no version 2
 * exists and fabricating a migration would be dishonest. When a real v2 is
 * designed, replace this comment with a concrete `val MIGRATION_1_2 = object :
 * Migration(1, 2) { ... }` containing additive SQL only, and register it in the
 * database builder in the same commit that bumps DATABASE_VERSION to 2.
 */

/** Initial schema version. No upgrades exist yet, so no migrations are registered. */
const val DATABASE_VERSION: Int = 1

/** Database file name (CONTRACTS §7). */
const val DATABASE_NAME: String = "wormhole_history.db"

/*
 * SCAFFOLD ONLY — not compiled, not registered. See policy above.
 *
 * val MIGRATION_1_2: androidx.room.migration.Migration =
 *     object : androidx.room.migration.Migration(1, 2) {
 *         override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
 *             // EXPAND PHASE EXAMPLE (additive only; no drops, no renames):
 *             // db.execSQL("ALTER TABLE transfer_records ADD COLUMN newLabel TEXT")
 *             // db.execSQL("CREATE INDEX IF NOT EXISTS idx_transfer_records_newLabel ON transfer_records(newLabel)")
 *             // No data values, user files, URIs, or secrets are read or logged here.
 *         }
 *     }
 */
