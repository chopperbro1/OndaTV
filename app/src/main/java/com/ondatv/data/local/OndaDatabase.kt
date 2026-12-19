package com.ondatv.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.sqlite.db.SupportSQLiteDatabase
import com.ondatv.data.model.ContentKind
import com.ondatv.data.model.PlaylistKind

class EnumConverters {
    @TypeConverter fun toPlaylistKind(value: String): PlaylistKind = PlaylistKind.valueOf(value)
    @TypeConverter fun fromPlaylistKind(value: PlaylistKind): String = value.name
    @TypeConverter fun toContentKind(value: String): ContentKind = ContentKind.valueOf(value)
    @TypeConverter fun fromContentKind(value: ContentKind): String = value.name
}

@Database(
    entities = [
        PlaylistEntity::class,
        CategoryEntity::class,
        LiveStreamEntity::class,
        MovieEntity::class,
        SeriesEntity::class,
        EpisodeEntity::class,
        EpgListingEntity::class,
        WatchProgressEntity::class,
        FavoriteEntity::class,
        MetadataEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
@TypeConverters(EnumConverters::class)
abstract class OndaDatabase : RoomDatabase() {
    abstract fun playlists(): PlaylistDao
    abstract fun categories(): CategoryDao
    abstract fun liveStreams(): LiveStreamDao
    abstract fun movies(): MovieDao
    abstract fun series(): SeriesDao
    abstract fun episodes(): EpisodeDao
    abstract fun epg(): EpgDao
    abstract fun watchProgress(): WatchProgressDao
    abstract fun favorites(): FavoriteDao
    abstract fun metadata(): MetadataDao

    companion object {
        /**
         * Adds the metadata cache.
         *
         * Written out rather than left to the destructive fallback below: that
         * fallback is fine for catalogue tables, which re-sync in seconds, but
         * it also drops `playlists`, and making the viewer re-enter their
         * provider's address and credentials to gain a description field is
         * not a trade worth making.
         *
         * The statement is copied verbatim from `createSql` in
         * `app/schemas/com.ondatv.data.local.OndaDatabase/2.json`, with
         * `${'$'}{TABLE_NAME}` resolved. Room compares the resulting schema
         * against its own on open and refuses to start if they differ, so this
         * has to match the generated DDL exactly, column order included.
         */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `metadata` (" +
                        "`mediaKey` TEXT NOT NULL, " +
                        "`source` TEXT NOT NULL, " +
                        "`remoteId` TEXT, " +
                        "`overview` TEXT, " +
                        "`posterUrl` TEXT, " +
                        "`backdropUrl` TEXT, " +
                        "`rating` REAL, " +
                        "`year` TEXT, " +
                        "`genres` TEXT, " +
                        "`fetchedAt` INTEGER NOT NULL, " +
                        "`notFound` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`mediaKey`))"
                )
            }
        }

        /**
         * Tags every catalogue row with the language its provider declared.
         *
         * Additive columns, so a plain `ALTER TABLE` per table is enough and
         * nothing is dropped: the destructive fallback would take `playlists`
         * with it, and the viewer should not re-enter credentials to gain a
         * language filter. Existing rows land as null — untagged — and are
         * filled in by the next sync, which rewrites the whole catalogue
         * anyway.
         */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `live_streams` ADD COLUMN `language` TEXT")
                db.execSQL("ALTER TABLE `movies` ADD COLUMN `language` TEXT")
                db.execSQL("ALTER TABLE `series` ADD COLUMN `language` TEXT")
            }
        }

        /**
         * Adds the backup-address list to `playlists`.
         *
         * Additive and written out, for the same reason as the migrations
         * above: the destructive fallback would drop `playlists`, and with it
         * the viewer's credentials. Existing playlists land with no backups,
         * which is exactly today's behaviour.
         */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `playlists` ADD COLUMN `backupUrls` TEXT NOT NULL DEFAULT ''")
            }
        }

        fun build(context: Context): OndaDatabase =
            Room.databaseBuilder(context, OndaDatabase::class.java, "onda.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                // Foreign keys are off by default in SQLite; without this the
                // cascading deletes that clean up a removed playlist never run.
                .addCallback(object : Callback() {
                    override fun onOpen(db: SupportSQLiteDatabase) {
                        db.execSQL("PRAGMA foreign_keys=ON")
                    }
                })
                // A catalogue is a cache of the provider's data, so throwing it
                // away and re-syncing is always cheaper and safer than shipping
                // migrations for it.
                .fallbackToDestructiveMigration()
                .build()
    }
}
