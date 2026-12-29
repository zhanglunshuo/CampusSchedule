package com.campus.schedule.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface CourseDao {
    /** 观察全部课程，按星期与节次排序（Flow 自动驱动 UI 刷新） */
    @Query("SELECT * FROM courses ORDER BY dayOfWeek, startPeriod")
    fun observeAll(): Flow<List<CourseEntity>>

    @Query("SELECT * FROM courses WHERE id = :id")
    suspend fun getById(id: Long): CourseEntity?

    @Insert
    suspend fun insert(course: CourseEntity): Long

    @Update
    suspend fun update(course: CourseEntity)

    @Delete
    suspend fun delete(course: CourseEntity)

    @Insert
    suspend fun insertAll(courses: List<CourseEntity>)

    /** 小组件用：一次性拿全部课程（不需要 Flow 的实时刷新） */
    @Query("SELECT * FROM courses ORDER BY dayOfWeek, startPeriod")
    suspend fun getAllOnce(): List<CourseEntity>

    /** 一键清空课表 */
    @Query("DELETE FROM courses")
    suspend fun deleteAll()

    /** 只清空某一张课表（多学期切换后，"清空全部课表"只清当前这张） */
    @Query("DELETE FROM courses WHERE sheetId = :sheetId")
    suspend fun deleteBySheet(sheetId: Int)

    /** 一次性取某张课表的全部课程（切换课表后重排提醒用） */
    @Query("SELECT * FROM courses WHERE sheetId = :sheetId ORDER BY dayOfWeek, startPeriod")
    suspend fun getBySheetOnce(sheetId: Int): List<CourseEntity>
}
