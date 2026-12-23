package com.example.data.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.data.dao.DubDao
import com.example.data.entity.DubProjectEntity
import com.example.data.entity.DubSegmentEntity
import com.example.data.entity.VideoClipEntity
import com.example.data.entity.VideoTrackEntity
import com.example.data.entity.VoiceTrackEntity

@Database(
    entities = [
        DubProjectEntity::class,
        VoiceTrackEntity::class,
        DubSegmentEntity::class,
        VideoTrackEntity::class,
        VideoClipEntity::class
    ],
    version = 7,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dubDao(): DubDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE projects ADD COLUMN isOriginalMuted INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE segments ADD COLUMN isMuted INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE segments ADD COLUMN gain REAL NOT NULL DEFAULT 1.0")
                db.execSQL("ALTER TABLE segments ADD COLUMN waveform TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS voice_tracks (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        projectId INTEGER NOT NULL,
                        name TEXT NOT NULL,
                        presetType TEXT NOT NULL,
                        isMuted INTEGER NOT NULL,
                        gain REAL NOT NULL,
                        colorHex TEXT NOT NULL,
                        sortOrder INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("ALTER TABLE segments ADD COLUMN trackId INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE segments ADD COLUMN trimStartMs INTEGER NOT NULL DEFAULT 0")

                val cursor = db.query("SELECT id FROM projects")
                while (cursor.moveToNext()) {
                    val projectId = cursor.getLong(0)
                    db.execSQL(
                        "INSERT INTO voice_tracks (projectId, name, presetType, isMuted, gain, colorHex, sortOrder) VALUES (?, 'Голос 1', 'Normal', 0, 1.0, '#FF3B30', 0)",
                        arrayOf<Any>(projectId)
                    )
                    val trackCursor = db.query(
                        "SELECT id FROM voice_tracks WHERE projectId = ? ORDER BY id ASC LIMIT 1",
                        arrayOf(projectId.toString())
                    )
                    if (trackCursor.moveToFirst()) {
                        val trackId = trackCursor.getLong(0)
                        db.execSQL(
                            "UPDATE segments SET trackId = ? WHERE projectId = ? AND trackId = 0",
                            arrayOf<Any>(trackId, projectId)
                        )
                    }
                    trackCursor.close()
                }
                cursor.close()
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE segments ADD COLUMN rawStartMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE segments ADD COLUMN rawDurationMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE segments ADD COLUMN trimStartOffsetMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE segments ADD COLUMN trimEndOffsetMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    UPDATE segments SET
                        rawStartMs = MAX(0, startTimeMs - trimStartMs),
                        rawDurationMs = MAX(200, (endTimeMs - startTimeMs) + trimStartMs),
                        trimStartOffsetMs = trimStartMs,
                        trimEndOffsetMs = 0
                    """.trimIndent()
                )
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE voice_tracks ADD COLUMN trackType TEXT NOT NULL DEFAULT 'voice'")
                db.execSQL("ALTER TABLE voice_tracks ADD COLUMN duckOnSpeech INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE segments ADD COLUMN fadeInMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE segments ADD COLUMN fadeOutMs INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS video_tracks (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        projectId INTEGER NOT NULL,
                        name TEXT NOT NULL,
                        isMain INTEGER NOT NULL,
                        isHidden INTEGER NOT NULL,
                        isMuted INTEGER NOT NULL,
                        sortOrder INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS video_clips (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        projectId INTEGER NOT NULL,
                        trackId INTEGER NOT NULL,
                        sourceUri TEXT NOT NULL,
                        rawDurationMs INTEGER NOT NULL,
                        startMs INTEGER NOT NULL,
                        trimStartOffsetMs INTEGER NOT NULL,
                        trimEndOffsetMs INTEGER NOT NULL,
                        isMuted INTEGER NOT NULL,
                        volume REAL NOT NULL,
                        opacity REAL NOT NULL,
                        scale REAL NOT NULL,
                        positionX REAL NOT NULL,
                        positionY REAL NOT NULL,
                        waveform TEXT NOT NULL
                    )
                    """.trimIndent()
                )

                val cursor = db.query("SELECT id, videoUri, durationMs, isOriginalMuted, originalVolume FROM projects")
                while (cursor.moveToNext()) {
                    val projectId = cursor.getLong(0)
                    val videoUri = cursor.getString(1) ?: ""
                    val durationMs = cursor.getLong(2).coerceAtLeast(200L)
                    val isMuted = cursor.getInt(3)
                    val volume = cursor.getFloat(4)

                    db.execSQL(
                        "INSERT INTO video_tracks (projectId, name, isMain, isHidden, isMuted, sortOrder) VALUES (?, 'Видео 1', 1, 0, ?, 0)",
                        arrayOf<Any>(projectId, isMuted)
                    )
                    val trackCursor = db.query(
                        "SELECT id FROM video_tracks WHERE projectId = ? ORDER BY id ASC LIMIT 1",
                        arrayOf(projectId.toString())
                    )
                    if (trackCursor.moveToFirst()) {
                        val trackId = trackCursor.getLong(0)
                        if (videoUri.isNotBlank()) {
                            db.execSQL(
                                """
                                INSERT INTO video_clips (
                                    projectId, trackId, sourceUri, rawDurationMs, startMs,
                                    trimStartOffsetMs, trimEndOffsetMs, isMuted, volume,
                                    opacity, scale, positionX, positionY, waveform
                                ) VALUES (?, ?, ?, ?, 0, 0, 0, ?, ?, 1.0, 1.0, 0.5, 0.5, '')
                                """.trimIndent(),
                                arrayOf<Any>(projectId, trackId, videoUri, durationMs, isMuted, volume)
                            )
                        }
                    }
                    trackCursor.close()
                }
                cursor.close()
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE segments ADD COLUMN originalAudioFilePath TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE segments ADD COLUMN originalWaveform TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE segments ADD COLUMN processedAudioFilePath TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE segments ADD COLUMN processedWaveform TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE segments ADD COLUMN denoiseEnabled INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE segments ADD COLUMN voicePreset TEXT NOT NULL DEFAULT 'original'")
                db.execSQL("ALTER TABLE segments ADD COLUMN presetIntensity REAL NOT NULL DEFAULT 0.75")
                db.execSQL("ALTER TABLE segments ADD COLUMN isProcessedActive INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE segments ADD COLUMN processingEngine TEXT NOT NULL DEFAULT ''")
                db.execSQL("UPDATE segments SET originalAudioFilePath = audioFilePath, originalWaveform = waveform")
            }
        }

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "dubmix_database"
                )
                    .addMigrations(
                        MIGRATION_1_2,
                        MIGRATION_2_3,
                        MIGRATION_3_4,
                        MIGRATION_4_5,
                        MIGRATION_5_6,
                        MIGRATION_6_7
                    )
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
