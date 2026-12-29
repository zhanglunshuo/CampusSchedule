package com.campus.schedule.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [CourseEntity::class, CourseOverride::class],
    version = 5,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun courseDao(): CourseDao
    abstract fun courseOverrideDao(): CourseOverrideDao

    companion object {
        @Volatile private var INSTANCE: AppDatabase? = null

        /** v1 → v2：新增多段周次、学分、分班、校区、备注五列，老数据默认空/不变 */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE courses ADD COLUMN weekRanges TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE courses ADD COLUMN credit REAL")
                db.execSQL("ALTER TABLE courses ADD COLUMN groupName TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE courses ADD COLUMN campus TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE courses ADD COLUMN remark TEXT NOT NULL DEFAULT ''")
            }
        }

        /**
         * v2 → v3：新增单周调课/停课表 course_overrides。
         * 只建表建索引，不动老数据（禁止破坏性重建）。
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `course_overrides` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`courseId` INTEGER NOT NULL, " +
                        "`week` INTEGER NOT NULL, " +
                        "`type` INTEGER NOT NULL, " +
                        "`dayOfWeek` INTEGER NOT NULL, " +
                        "`startPeriod` INTEGER NOT NULL, " +
                        "`endPeriod` INTEGER NOT NULL, " +
                        "`location` TEXT NOT NULL)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_course_overrides_courseId_week` " +
                        "ON `course_overrides` (`courseId`, `week`)"
                )
            }
        }

        /**
         * v3 → v4：课程增加"所属课表"列 sheetId，多学期课表切换用。
         * 老课程全部归到默认课表（id=1），不丢任何数据。
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE courses ADD COLUMN sheetId INTEGER NOT NULL DEFAULT 1")
            }
        }

        /**
         * v4 → v5：调课支持同一门课同一周调到多个目标星期，
         * 唯一索引由 (courseId, week) 改为 (courseId, week, dayOfWeek)。
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP INDEX IF EXISTS `index_course_overrides_courseId_week`")
                db.execSQL(
                    "CREATE UNIQUE INDEX `index_course_overrides_courseId_week_dayOfWeek` " +
                        "ON `course_overrides` (`courseId`, `week`, `dayOfWeek`)"
                )
            }
        }

        /** 进程内单例 */
        fun get(context: Context): AppDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "campus_schedule.db"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5).build().also { INSTANCE = it }
            }
    }
}
