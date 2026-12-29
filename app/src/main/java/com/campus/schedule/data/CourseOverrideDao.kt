package com.campus.schedule.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface CourseOverrideDao {

    /** 全部单周调整（Flow 驱动课表刷新） */
    @Query("SELECT * FROM course_overrides")
    fun observeAll(): Flow<List<CourseOverride>>

    /** 某一周的全部调整（课表渲染 / 小组件用） */
    @Query("SELECT * FROM course_overrides WHERE week = :week")
    suspend fun getByWeek(week: Int): List<CourseOverride>

    /** 某门课的全部调整（提醒调度用） */
    @Query("SELECT * FROM course_overrides WHERE courseId = :courseId")
    suspend fun getForCourse(courseId: Long): List<CourseOverride>

    @Query("SELECT * FROM course_overrides WHERE courseId = :courseId AND week = :week LIMIT 1")
    suspend fun find(courseId: Long, week: Int): CourseOverride?

    /** 某门课在某一周的全部记录（可能多条调课，对应不同目标星期） */
    @Query("SELECT * FROM course_overrides WHERE courseId = :courseId AND week = :week")
    suspend fun getForCourseWeek(courseId: Long, week: Int): List<CourseOverride>

    /** 同一门课同一周同一星期只有一条：(courseId, week, dayOfWeek) 唯一，REPLACE 即"覆盖保存" */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(override: CourseOverride): Long

    /** 撤销某一周的全部调整（含多个目标星期的调课） */
    @Query("DELETE FROM course_overrides WHERE courseId = :courseId AND week = :week")
    suspend fun delete(courseId: Long, week: Int)

    /** 删除课程时顺手清掉它的全部调整 */
    @Query("DELETE FROM course_overrides WHERE courseId = :courseId")
    suspend fun deleteForCourse(courseId: Long)

    /** 清空课表时一起清掉 */
    @Query("DELETE FROM course_overrides")
    suspend fun deleteAll()
}
