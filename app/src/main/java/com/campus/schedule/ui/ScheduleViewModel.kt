package com.campus.schedule.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.campus.schedule.data.*
import com.campus.schedule.ocr.ScheduleJsonImporter
import com.campus.schedule.reminder.NotificationHelper
import com.campus.schedule.reminder.ReminderScheduler
import com.campus.schedule.reminder.ReminderSound
import com.campus.schedule.widget.TodayScheduleWidget
import androidx.glance.appwidget.updateAll
import com.google.gson.Gson
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** 调课改动范围：仅本周 / 指定周范围 / 永久改整门课 */
enum class MoveScope { THIS_WEEK, WEEK_RANGE, PERMANENT }

/**
 * 全局 ViewModel（Activity 级共享）：
 * 课程数据、设置、单周调停课、OCR 草稿、当前周数都在这里，各页面通过它读写。
 */
class ScheduleViewModel(app: Application) : AndroidViewModel(app) {

    private val db = AppDatabase.get(app)
    private val dao = db.courseDao()
    private val overrideDao = db.courseOverrideDao()
    private val settingsStore = SettingsStore(app)
    private val scheduler = ReminderScheduler(app)
    private val gson = Gson()

    /** 设置流 */
    val settings: StateFlow<AppSettings> = settingsStore.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings())

    /** 全部课程（含其他课表），内部调度用 */
    private val allCourses: StateFlow<List<CourseEntity>> = dao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /**
     * 当前课表（学期）的课程（Room Flow 自动更新）。
     * 多课表切换后，界面、导出、批量提醒、清空都只看当前这张表。
     */
    val courses: StateFlow<List<CourseEntity>> =
        combine(dao.observeAll(), settings) { list, s ->
            list.filter { it.sheetId == s.activeSheetId }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** 全部单周调整（停课/调课） */
    val overrides: StateFlow<List<CourseOverride>> = overrideDao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** OCR 识别出的待校对草稿 */
    private val _drafts = MutableStateFlow<List<CourseEntity>>(emptyList())
    val drafts: StateFlow<List<CourseEntity>> = _drafts.asStateFlow()

    /** 识别过程中的提示（如：有几格被黑色遮挡、几条记录被跳过） */
    private val _ocrWarnings = MutableStateFlow<List<String>>(emptyList())
    val ocrWarnings: StateFlow<List<String>> = _ocrWarnings.asStateFlow()

    /** 课表页当前显示的周数 */
    val currentWeek = MutableStateFlow(1)

    /** 一次性提示消息（导入结果等） */
    val messages = MutableSharedFlow<String>()

    /** 最近一次"一键清空"删掉的课程，用于撤销 */
    private val _lastCleared = MutableStateFlow<List<CourseEntity>>(emptyList())
    val lastCleared: StateFlow<List<CourseEntity>> = _lastCleared.asStateFlow()

    /**
     * 数据库是否已经读完第一遍。
     * 用来避免启动瞬间 courses 还是初始空值，界面上闪一下"还没有课程"。
     */
    private val _dbReady = MutableStateFlow(false)
    val dbReady: StateFlow<Boolean> = _dbReady.asStateFlow()

    init {
        // 作息设置变化时刷新全局节次时间表（课表/编辑页/提醒/小组件都读它），
        // 并顺手刷新一次桌面小组件（节次时间变了，小组件显示的时间也要变）
        viewModelScope.launch {
            var lastSlots: List<PeriodSlot>? = null
            var lastStart: LocalDate? = null
            var lastSheet: Int? = null
            settingsStore.settings.collect { s ->
                PeriodTimes.configure(s.periodSlots)
                if (lastSlots != null && (
                        lastSlots != s.periodSlots ||
                            lastStart != s.semesterStart ||
                            lastSheet != s.activeSheetId
                        )
                ) {
                    refreshWidget()
                }
                lastSlots = s.periodSlots
                lastStart = s.semesterStart
                lastSheet = s.activeSheetId
            }
        }
        // 启动时根据开学日期定位"本周"
        viewModelScope.launch {
            val s = settingsStore.settings.first()
            currentWeek.value = weekOfToday(s)
        }
        // 启动自愈：被「强行停止」或系统重启后闹钟会丢，每次打开 App 都补排一遍
        viewModelScope.launch { scheduler.rescheduleAll() }
        // 课程 / 调停课数据变化后同步刷新桌面小组件
        viewModelScope.launch {
            dao.observeAll().collect {
            _dbReady.value = true
            refreshWidget()
        }
        }
        viewModelScope.launch {
            overrideDao.observeAll().collect { refreshWidget() }
        }
    }

    /** 刷新桌面小组件（失败不影响主流程，例如系统没放置小组件） */
    private suspend fun refreshWidget() {
        runCatching { TodayScheduleWidget().updateAll(getApplication()) }
    }

    fun weekOfToday(s: AppSettings): Int {
        val days = ChronoUnit.DAYS.between(s.semesterStart, LocalDate.now())
        return ((days / 7) + 1).toInt().coerceIn(1, s.totalWeeks)
    }

    /** 入库前把"未指定课表"的课程挂到当前课表上 */
    private fun withSheet(course: CourseEntity, activeId: Int): CourseEntity =
        if (course.sheetId <= 0) course.copy(sheetId = activeId) else course

    // ---------- 课程增删改（同步维护提醒任务） ----------

    fun saveCourse(course: CourseEntity) {
        viewModelScope.launch {
            val s = settingsStore.settings.first()
            val fixed = withSheet(course, s.activeSheetId)
            val id = if (fixed.id == 0L) dao.insert(fixed) else { dao.update(fixed); fixed.id }
            scheduler.sync(fixed.copy(id = id), s)
        }
    }

    /**
     * 批量新增课程（"一次建多时段"用）：一天一条、各自独立入库、各自排提醒。
     * 与 saveCourse 的区别：这里全部按新记录插入（忽略传入的 id）。
     */
    fun saveCourses(list: List<CourseEntity>) = viewModelScope.launch {
        if (list.isEmpty()) return@launch
        val s = settingsStore.settings.first()
        list.forEach { c ->
            val one = withSheet(c, s.activeSheetId)
            val id = dao.insert(one.copy(id = 0))
            scheduler.sync(one.copy(id = id), s)
        }
        refreshWidget()
        if (list.size > 1) messages.emit("已添加 ${list.size} 个上课时段")
    }

    /**
     * 复制一门课到若干星期：内容/周次/单双周/提醒设置全部沿用原课程，
     * 只换星期、节次、教室，生成全新的课程记录（原课程不动）。
     */
    fun copyCourse(
        source: CourseEntity,
        days: List<Int>,
        startPeriod: Int,
        endPeriod: Int,
        location: String
    ) = viewModelScope.launch {
        val targets = days.filter { it in 1..7 }.distinct().sorted()
        if (targets.isEmpty()) {
            messages.emit("请至少选择一个星期")
            return@launch
        }
        val sp = startPeriod.coerceIn(1, PeriodTimes.PERIOD_COUNT)
        val ep = endPeriod.coerceIn(sp, PeriodTimes.PERIOD_COUNT)
        val s = settingsStore.settings.first()
        targets.forEach { d ->
            val copy = source.copy(
                id = 0,
                dayOfWeek = d,
                startPeriod = sp,
                endPeriod = ep,
                location = location.trim(),
                sheetId = s.activeSheetId
            )
            val id = dao.insert(copy)
            scheduler.sync(copy.copy(id = id), s)
        }
        refreshWidget()
        messages.emit("已复制到 ${targets.size} 个时段")
    }

    fun deleteCourse(course: CourseEntity) {
        viewModelScope.launch {
            dao.delete(course)
            overrideDao.deleteForCourse(course.id) // 课程没了，它的调停课记录也一并清掉
            scheduler.cancel(course.id)
        }
    }

    /**
     * 一次建多时段：同一门课在多个星期各生成一条独立课程
     * （如「高等数学 周一/周三/周五 1-2 节」→ 3 条记录，各自能单独停课/调课）。
     *
     * @param days 目标星期列表（1=周一 … 7=周日），重复值会被去掉
     */
    fun saveCoursesForDays(course: CourseEntity, days: List<Int>) {
        val targets = days.filter { it in 1..7 }.distinct().sorted()
        if (targets.isEmpty()) return
        viewModelScope.launch {
            val s = settingsStore.settings.first()
            targets.forEach { d ->
                val one = course.copy(id = 0, dayOfWeek = d, sheetId = s.activeSheetId)
                val id = dao.insert(one)
                scheduler.sync(one.copy(id = id), s)
            }
            refreshWidget()
            if (targets.size > 1) {
                messages.emit("已在 ${targets.size} 个星期添加「${course.name}」")
            }
        }
    }

    /**
     * 课程复制：把现有课程复制到其他星期（原课程保留），用于"同课不同天"。
     * 节次、周次、颜色、提醒设置全部照抄。
     */
    fun copyCourseToDays(course: CourseEntity, days: List<Int>) {
        val targets = days.filter { it in 1..7 && it != course.dayOfWeek }.distinct().sorted()
        if (targets.isEmpty()) return
        viewModelScope.launch {
            val s = settingsStore.settings.first()
            targets.forEach { d ->
                val copy = course.copy(id = 0, dayOfWeek = d, sheetId = s.activeSheetId)
                val id = dao.insert(copy)
                scheduler.sync(copy.copy(id = id), s)
            }
            refreshWidget()
            val names = targets.joinToString("、") { "周${"一二三四五六日"[it - 1]}" }
            messages.emit("「${course.name}」已复制到 $names")
        }
    }

    /** 一键清空"当前课表"：取消这些课的提醒任务 + 清掉它们的调停课记录（其他课表不动） */
    fun clearAllCourses() = viewModelScope.launch {
        val s = settingsStore.settings.first()
        val list = dao.getBySheetOnce(s.activeSheetId)
        if (list.isEmpty()) {
            messages.emit("课表已经是空的")
            return@launch
        }
        list.forEach {
            scheduler.cancel(it.id)
            overrideDao.deleteForCourse(it.id)
        }
        dao.deleteBySheet(s.activeSheetId)
        _lastCleared.value = list
        // 这里不再额外弹提示：清空入口所在的页面会自己弹一条带「撤销」的提示条
    }

    /** 撤销"一键清空" */
    fun restoreLastCleared() = viewModelScope.launch {
        val list = _lastCleared.value
        if (list.isEmpty()) return@launch
        _lastCleared.value = emptyList()
        insertCourses(list)
        messages.emit("已恢复 ${list.size} 门课程")
    }

    /** 恢复被删掉的课程（撤销删除 / 撤销清空共用） */
    fun restoreCourses(list: List<CourseEntity>) = viewModelScope.launch {
        if (list.isEmpty()) return@launch
        insertCourses(list)
        messages.emit("已恢复 ${list.size} 门课程")
    }

    /** 重新插库并重排提醒（撤销时用：新 id、原字段全部保留，课表归属不变） */
    private suspend fun insertCourses(list: List<CourseEntity>) {
        val s = settingsStore.settings.first()
        list.forEach { c ->
            val one = withSheet(c, s.activeSheetId)
            val id = dao.insert(one.copy(id = 0))
            scheduler.sync(one.copy(id = id), s)
        }
        refreshWidget()
    }

    /**
     * 批量开关课程提醒。
     * @param enabled 目标开关状态
     * @param period 仅作用于该节次（startPeriod 匹配）；null 表示全部节次
     * @param week 仅作用于该周课程（activeInWeek 匹配）；null 表示全部周次
     */
    fun setRemindersFiltered(enabled: Boolean, period: Int? = null, week: Int? = null) =
        viewModelScope.launch {
            val s = settingsStore.settings.first()
            var count = 0
            courses.value.forEach { c ->
                if (period != null && c.startPeriod != period) return@forEach
                if (week != null && !c.activeInWeek(week)) return@forEach
                val updated = c.copy(reminderEnabled = enabled)
                dao.update(updated)
                scheduler.sync(updated, s)
                count++
            }
            val scope = when {
                period != null && week != null -> "第${week}周 第${period}节"
                period != null -> "第${period}节"
                week != null -> "第${week}周"
                else -> "全部课程"
            }
            messages.emit(
                if (enabled) "已开启 $scope 共 $count 门课程提醒"
                else "已关闭 $scope 共 $count 门课程提醒"
            )
        }

    // ---------- 单周停课 / 调课 ----------

    /** 第 week 周停课（同一门课同一周只留停课记录，旧的调课记录一并清掉） */
    fun cancelWeek(course: CourseEntity, week: Int) = viewModelScope.launch {
        // 先清掉这一周已有的调课记录：否则 WeekPlanner 看到 MOVE 会优先按调课渲染，
        // 而提醒调度又先判 CANCEL 而跳过，出现「课表显示调课、提醒却当停课」的不一致。
        overrideDao.delete(course.id, week)
        overrideDao.upsert(
            CourseOverride(courseId = course.id, week = week, type = CourseOverride.TYPE_CANCEL)
        )
        scheduler.sync(course, settingsStore.settings.first()) // 跳过该周重排提醒
        messages.emit("第${week}周「${course.name}」已停课")
    }

    /**
     * 第 week 周调课：改到 day 的第 startPeriod~endPeriod 节。
     * @param location 非空时覆盖原教室；空字符串表示沿用原教室
     */
    fun moveWeek(
        course: CourseEntity,
        week: Int,
        day: Int,
        startPeriod: Int,
        endPeriod: Int,
        location: String
    ) = moveWeekRange(course, week..week, day, startPeriod, endPeriod, location)

    /**
     * 把课程在 [weeks] 范围内的每一周，都调到 day 的第 startPeriod~endPeriod 节。
     * 超出 1..totalWeeks 的周次自动跳过。
     */
    fun moveWeekRange(
        course: CourseEntity,
        weeks: IntRange,
        day: Int,
        startPeriod: Int,
        endPeriod: Int,
        location: String
    ) = viewModelScope.launch {
        val total = settings.value.totalWeeks
        val sp = startPeriod.coerceIn(1, PeriodTimes.PERIOD_COUNT)
        val ep = endPeriod.coerceIn(sp, PeriodTimes.PERIOD_COUNT)
        val d = day.coerceIn(1, 7)
        weeks.forEach { w ->
            if (w !in 1..total) return@forEach
            // 先清掉该周旧的停课/调课记录，避免同一周既留着停课记录又新增调课记录
            overrideDao.delete(course.id, w)
            overrideDao.upsert(
                CourseOverride(
                    courseId = course.id,
                    week = w,
                    type = CourseOverride.TYPE_MOVE,
                    dayOfWeek = d,
                    startPeriod = sp,
                    endPeriod = ep,
                    location = location.trim()
                )
            )
        }
        scheduler.sync(course, settingsStore.settings.first())
        messages.emit("已把「${course.name}」调到周${"一二三四五六日"[d - 1]} 第${sp}-${ep}节（第${weeks.first}-${weeks.last}周）")
    }

    /**
     * 统一调课入口：按 [scope] 选择改动范围，目标星期可多选。
     *
     * @param scope 调这一次课（可跨周）/ 连续几周都改 / 永久改整门课
     * @param weeks THIS_WEEK 时 first 为目标周；WEEK_RANGE 时为要改的周范围
     * @param days  目标星期列表（1=周一 … 7=周日），去重排序
     * @param location 空字符串表示沿用原教室
     * @param sourceWeek 被调的那节课所在周；不传默认当前教学周
     */
    fun applyMove(
        course: CourseEntity,
        scope: MoveScope,
        weeks: IntRange,
        days: List<Int>,
        startPeriod: Int,
        endPeriod: Int,
        location: String,
        sourceWeek: Int? = null
    ) = viewModelScope.launch {
        val s = settingsStore.settings.first()
        val total = s.totalWeeks
        val sp = startPeriod.coerceIn(1, PeriodTimes.PERIOD_COUNT)
        val ep = endPeriod.coerceIn(sp, PeriodTimes.PERIOD_COUNT)
        val targets = days.filter { it in 1..7 }.distinct().sorted()
        if (targets.isEmpty()) return@launch
        val loc = location.trim()

        if (scope == MoveScope.PERMANENT) {
            // 永久改：清掉这门课的临时调整，直接改原始排课
            overrideDao.deleteForCourse(course.id)
            val finalLoc = loc.ifBlank { course.location }
            if (targets.size == 1) {
                val updated = course.copy(
                    dayOfWeek = targets[0],
                    startPeriod = sp,
                    endPeriod = ep,
                    location = finalLoc
                )
                scheduler.cancel(course.id)
                dao.update(updated)
                scheduler.sync(updated, s)
            } else {
                scheduler.cancel(course.id)
                dao.delete(course)
                targets.forEach { d ->
                    val copy = course.copy(
                        id = 0,
                        dayOfWeek = d,
                        startPeriod = sp,
                        endPeriod = ep,
                        location = finalLoc,
                        sheetId = s.activeSheetId
                    )
                    val id = dao.insert(copy)
                    scheduler.sync(copy.copy(id = id), s)
                }
            }
            refreshWidget()
            messages.emit("已永久修改「${course.name}」的上课时间")
            return@launch
        }

        // ---- 调这一次课：源周的课停掉，目标周按新星期/节次上 ----
        if (scope == MoveScope.THIS_WEEK) {
            val srcWeek = (sourceWeek ?: currentWeek.value).coerceIn(1, total)
            val dstWeek = weeks.first.coerceIn(1, total)
            overrideDao.delete(course.id, srcWeek)
            if (dstWeek != srcWeek) overrideDao.delete(course.id, dstWeek)

            if (dstWeek != srcWeek) {
                // 源周那节课不上了
                overrideDao.upsert(
                    CourseOverride(
                        courseId = course.id, week = srcWeek,
                        type = CourseOverride.TYPE_CANCEL, dayOfWeek = 0
                    )
                )
                // 目标周本来就有这门课的话，保留它原本的那节（星期不同才能并存）
                if (course.activeInWeek(dstWeek) && course.dayOfWeek !in targets) {
                    overrideDao.upsert(
                        CourseOverride(
                            courseId = course.id, week = dstWeek,
                            type = CourseOverride.TYPE_MOVE,
                            dayOfWeek = course.dayOfWeek,
                            startPeriod = course.startPeriod,
                            endPeriod = course.endPeriod,
                            location = course.location
                        )
                    )
                }
            }
            targets.forEach { d ->
                overrideDao.upsert(
                    CourseOverride(
                        courseId = course.id, week = dstWeek,
                        type = CourseOverride.TYPE_MOVE,
                        dayOfWeek = d, startPeriod = sp, endPeriod = ep, location = loc
                    )
                )
            }
            scheduler.sync(course, s)
            refreshWidget()
            val dayNames = targets.joinToString("、") { "周${"一二三四五六日"[it - 1]}" }
            messages.emit(
                if (dstWeek == srcWeek)
                    "已把第${srcWeek}周「${course.name}」调到 $dayNames 第${sp}-${ep}节"
                else
                    "已把第${srcWeek}周的「${course.name}」调到第${dstWeek}周 $dayNames 第${sp}-${ep}节"
            )
            return@launch
        }

        // ---- 连续几周都改：每周在周内换星期/节次 ----
        val weeksToApply = if (scope == MoveScope.WEEK_RANGE) weeks.filter { it in 1..total } else emptyList()
        if (weeksToApply.isEmpty()) return@launch
        // 清掉这些周的旧调停课记录，避免残留
        weeksToApply.forEach { w -> overrideDao.delete(course.id, w) }
        weeksToApply.forEach { w ->
            targets.forEach { d ->
                overrideDao.upsert(
                    CourseOverride(
                        courseId = course.id,
                        week = w,
                        type = CourseOverride.TYPE_MOVE,
                        dayOfWeek = d,
                        startPeriod = sp,
                        endPeriod = ep,
                        location = loc
                    )
                )
            }
        }
        scheduler.sync(course, s)
        refreshWidget()
        val dayNames = targets.joinToString("、") { "周${"一二三四五六日"[it - 1]}" }
        val weekDesc = "第${weeksToApply.first()}-${weeksToApply.last()}周"
        messages.emit("已把「${course.name}」调到 $dayNames 第${sp}-${ep}节（$weekDesc）")
    }

    /** 撤销某一周的调整（恢复按原始课表上课/提醒） */
    fun clearOverride(course: CourseEntity, week: Int) = viewModelScope.launch {
        overrideDao.delete(course.id, week)
        scheduler.sync(course, settingsStore.settings.first())
        messages.emit("已撤销第${week}周「${course.name}」的调整")
    }

    /** 一键撤销当前课表的所有调停课（其他课表不动） */
    fun clearAllOverrides() = viewModelScope.launch {
        if (overrides.value.isEmpty()) {
            messages.emit("当前没有调课/停课记录")
            return@launch
        }
        val s = settingsStore.settings.first()
        val list = dao.getBySheetOnce(s.activeSheetId)
        list.forEach { overrideDao.deleteForCourse(it.id) }
        list.forEach { scheduler.sync(it, s) }
        messages.emit("已撤销全部调课/停课记录")
    }

    // ---------- OCR 草稿 ----------

    fun setDrafts(list: List<CourseEntity>, warnings: List<String> = emptyList()) {
        _drafts.value = list
        _ocrWarnings.value = warnings
    }

    fun updateDraft(index: Int, course: CourseEntity) {
        _drafts.value = _drafts.value.toMutableList().also {
            if (index in it.indices) it[index] = course else it.add(course)
        }
    }

    fun removeDraft(index: Int) {
        _drafts.value = _drafts.value.toMutableList().also { if (index in it.indices) it.removeAt(index) }
    }

    /** 校对完成：草稿全部入库并排提醒 */
    fun saveDrafts() {
        val list = _drafts.value
        _drafts.value = emptyList()
        list.forEach { saveCourse(it.copy(id = 0)) }
    }

    // ---------- JSON 备份 ----------

    fun exportJson(): String {
        val s = settings.value
        return gson.toJson(BackupData(
            semesterStart = s.semesterStart.toString(),
            totalWeeks = s.totalWeeks,
            courses = courses.value
        ))
    }

    /**
     * 导入 JSON：自动区分两种格式
     * - 大模型识别结果（courses 里是 courseName/weekday/weeksRanges 字段）→ 追加课程
     * - 设置页导出的备份（courses 里是 name/dayOfWeek 字段）→ 追加课程并应用学期信息
     * 两种情况都会逐门重排提醒。
     */
    fun importJson(json: String) {
        viewModelScope.launch {
            try {
                val s = settingsStore.settings.first()
                if (ScheduleJsonImporter.looksLikeRecognition(json)) {
                    val res = ScheduleJsonImporter.parse(json)
                    require(res.courses.isNotEmpty()) { "没有解析出课程" }
                    for (c in res.courses) {
                        val one = withSheet(c, s.activeSheetId)
                        val id = dao.insert(one.copy(id = 0))
                        scheduler.sync(one.copy(id = id), s)
                    }
                    val extra = if (res.obscuredCount > 0) "（另有 ${res.obscuredCount} 个遮挡格需手动补录）" else ""
                    messages.emit("已导入 ${res.courses.size} 门课程$extra")
                } else {
                    val backup = ScheduleJsonImporter.parseBackup(json)
                    require(backup.courses.isNotEmpty()) { "备份文件中没有有效课程" }
                    for (c in backup.courses) {
                        // 备份里的 sheetId 是导出时那张课表；导入到当前课表时要重新归属，
                        // 否则导入的课程会挂到别的课表下，当前页面完全看不到。
                        val one = c.copy(sheetId = s.activeSheetId)
                        val id = dao.insert(one.copy(id = 0))
                        scheduler.sync(one.copy(id = id), s)
                    }
                    runCatching { LocalDate.parse(backup.semesterStart) }
                        .getOrNull()?.let { settingsStore.setSemesterStart(it) }
                    settingsStore.setTotalWeeks(backup.totalWeeks)
                    currentWeek.value = weekOfToday(settingsStore.settings.first())
                    messages.emit("已导入 ${backup.courses.size} 门课程")
                }
                refreshWidget()
            } catch (e: Exception) {
                messages.emit("导入失败：${e.message}")
            }
        }
    }

    /** 设置变化（开学日期/总周数/作息）后重排全部提醒 */
    fun rescheduleAll() {
        viewModelScope.launch { scheduler.rescheduleAll() }
    }

    // ---------- 设置 ----------

    fun setSemesterStart(date: LocalDate) = viewModelScope.launch {
        settingsStore.setSemesterStart(date)
        currentWeek.value = weekOfToday(settingsStore.settings.first())
        rescheduleAll()
        refreshWidget()
    }

    fun setTotalWeeks(weeks: Int) = viewModelScope.launch {
        settingsStore.setTotalWeeks(weeks); rescheduleAll()
    }

    fun setDefaultReminderMinutes(minutes: Int) = viewModelScope.launch {
        settingsStore.setDefaultReminderMinutes(minutes)
    }

    fun setDarkMode(mode: Int) = viewModelScope.launch { settingsStore.setDarkMode(mode) }

    /** 锁屏通知开关：只影响之后发出的提醒，不需要重排任务 */
    fun setLockScreenNotification(enabled: Boolean) = viewModelScope.launch {
        settingsStore.setLockScreenNotification(enabled)
    }

    /** 切换桌面吉祥物图标：持久化选择 + 启用对应启动别名 */
    fun setAppIcon(id: Int) = viewModelScope.launch {
        settingsStore.setAppIcon(id)
        AppIcons.apply(getApplication(), id)
    }

    // ---------- 多课表（多学期） ----------

    /**
     * 切换课表：先把所有课表下的提醒任务停掉（不同学期的课不能一起提醒），
     * 再只给目标课表的课程重排提醒，并把"当前周"按新学期的开学日期重算。
     */
    fun switchSheet(id: Int) = viewModelScope.launch {
        val before = settingsStore.settings.first()
        if (before.activeSheetId == id) return@launch
        val target = before.sheets.firstOrNull { it.id == id } ?: return@launch
        val all = dao.getAllOnce()
        all.forEach { scheduler.cancel(it.id) }
        settingsStore.setActiveSheet(id)
        val s = settingsStore.settings.first()
        all.filter { it.sheetId == id }.forEach { scheduler.sync(it, s) }
        currentWeek.value = weekOfToday(s)
        refreshWidget()
        messages.emit("已切换到「${target.name}」")
    }

    /** 新建课表并切过去（开学日期/周数由学期选择决定） */
    fun createSheet(name: String, start: LocalDate, weeks: Int) = viewModelScope.launch {
        val all = dao.getAllOnce()
        all.forEach { scheduler.cancel(it.id) }
        val id = settingsStore.createSheet(name, start, weeks)
        if (id == 0) {
            messages.emit("课表数量已达上限（${TimetableSheet.MAX_SHEETS} 张）")
            // 没建成也要把当前课表的提醒恢复回来
            val s = settingsStore.settings.first()
            all.filter { it.sheetId == s.activeSheetId }.forEach { scheduler.sync(it, s) }
            return@launch
        }
        val s = settingsStore.settings.first()
        all.filter { it.sheetId == s.activeSheetId }.forEach { scheduler.sync(it, s) }
        currentWeek.value = weekOfToday(s)
        refreshWidget()
        messages.emit("已新建课表「${s.sheets.firstOrNull { it.id == id }?.name ?: name}」，现在在这张表里录课吧")
    }

    /** 重命名课表 */
    fun renameSheet(id: Int, name: String) = viewModelScope.launch {
        val clean = name.trim()
        if (clean.isEmpty()) {
            messages.emit("课表名不能为空")
            return@launch
        }
        settingsStore.renameSheet(id, clean)
        refreshWidget()
        messages.emit("课表已改名为「$clean」")
    }

    /** 删除课表：连它的课程与调停课记录一起删（至少保留一张） */
    fun deleteSheet(id: Int) = viewModelScope.launch {
        val s0 = settingsStore.settings.first()
        val target = s0.sheets.firstOrNull { it.id == id } ?: return@launch
        if (s0.sheets.size <= 1) {
            messages.emit("至少保留一张课表")
            return@launch
        }
        val victims = dao.getBySheetOnce(id)
        victims.forEach {
            scheduler.cancel(it.id)
            overrideDao.deleteForCourse(it.id)
        }
        dao.deleteBySheet(id)
        settingsStore.deleteSheet(id)
        val s = settingsStore.settings.first()
        dao.getBySheetOnce(s.activeSheetId).forEach { scheduler.sync(it, s) }
        currentWeek.value = weekOfToday(s)
        refreshWidget()
        messages.emit("已删除课表「${target.name}」（${victims.size} 门课程）")
    }

    /** 重命名当前课表 */
    fun renameActiveSheet(name: String) = renameSheet(settings.value.activeSheetId, name)

    // ---------- 提醒音 ----------

    /**
     * 切换提醒音：写入设置 + 按新音重建通知渠道。
     * 旧的自定义音频文件（若不在用）顺手删掉，避免铃声目录堆积。
     */
    fun setReminderSound(sound: ReminderSound) = viewModelScope.launch {
        val old = settingsStore.settings.first().reminderSoundId
        settingsStore.setReminderSound(sound.id, sound.label)
        NotificationHelper.ensureChannel(getApplication<Application>(), sound.id, sound.label)
        if (old != sound.id) ReminderSound.deleteCustom(getApplication<Application>(), old)
        messages.emit("提醒音已切换为「${sound.label}」")
    }

    /** 导入本地音频作为提醒音（复制进系统铃声目录后再应用） */
    fun importReminderSound(uri: Uri) = viewModelScope.launch {
        try {
            val old = settingsStore.settings.first().reminderSoundId
            val sound = ReminderSound.import(getApplication<Application>(), uri)
            settingsStore.setReminderSound(sound.id, sound.label)
            NotificationHelper.ensureChannel(getApplication<Application>(), sound.id, sound.label)
            ReminderSound.deleteCustom(getApplication<Application>(), old)
            messages.emit("已应用提醒音「${sound.label}」")
        } catch (e: Exception) {
            messages.emit("导入失败：${e.message ?: "无法读取该音频"}")
        }
    }

    // ---------- 自定义作息 ----------

    /** 保存整张作息表（8~14 节，每节独立起止时间），并重排全部提醒 + 刷新小组件 */
    fun setPeriodSlots(list: List<PeriodSlot>) = viewModelScope.launch {
        val clean = list.take(PeriodSchedule.MAX_COUNT)
        if (clean.size < PeriodSchedule.MIN_COUNT) {
            messages.emit("节数至少要 ${PeriodSchedule.MIN_COUNT} 节")
            return@launch
        }
        settingsStore.setPeriodSlots(clean)
        PeriodTimes.configure(clean)
        rescheduleAll()
        refreshWidget()
    }

    /** 调整节数：多了按默认间隔续排，少了截断尾部 */
    fun resizePeriods(count: Int) = viewModelScope.launch {
        val old = settingsStore.settings.first().periodSlots
        val target = count.coerceIn(PeriodSchedule.MIN_COUNT, PeriodSchedule.MAX_COUNT)
        if (target == old.size) return@launch
        setPeriodSlots(PeriodSchedule.resize(old, target))
    }

    /** 恢复默认作息（11 节） */
    fun resetPeriodTimes() = viewModelScope.launch {
        settingsStore.setPeriodSlots(PeriodSchedule.DEFAULT)
        PeriodTimes.reset()
        rescheduleAll()
        refreshWidget()
        messages.emit("已恢复默认作息")
    }
}
