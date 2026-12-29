# 校园课表（CampusSchedule）

一个面向大学生日常使用的 Android 课程表 App：支持多学期课表、单双周/多段周次、临时调课与停课、课表截图 OCR 识别、截图/JSON 导入导出、陇东学院教务系统（jwxt）网页导入、上课闹钟提醒、锁屏通知、桌面小组件和启动图标切换。

> 本仓库为**私有仓库**，仅供本人及授权同学学习使用。源码、说明文档与可安装 APK 都在这里。
>
> **直接下载安装**：[Releases 最新版 APK](https://github.com/zhanglunshuo/CampusSchedule/releases/latest)（文件名 `CampusSchedule-v1.0.0-release.apk`）

---

## 一、下载与安装

1. 打开 [Releases](https://github.com/zhanglunshuo/CampusSchedule/releases) 页面，下载最新 APK（约 87 MB，已包含离线中文 OCR 模型，体积较大属正常）。
2. 手机允许「安装未知来源应用」后安装；最低 **Android 10（API 29）**，目标 API 34。
3. 首次打开建议按顺序完成：
   - 允许**通知权限**（Android 13+ 会弹窗）；
   - 允许**闹钟与提醒 / 精确闹钟**（Android 14+ 在「设置 → 应用 → 校园课表 → 闹钟和提醒」里确认打开）；
   - 在「我的 → 提醒」点一次**测试通知**，确认系统和渠道都没被静音；
   - 在系统设置里为校园课表关闭电池优化、允许自启动/后台运行（尤其小米/华为/OPPO/vivo/荣耀等国产手机，详见下文兼容性说明）。

### 安装包签名说明

当前 Release 包使用 Android 调试签名（未配置正式 keystore），仅适合自用、同学之间侧载安装，**不能上架应用商店**。如果以后换正式签名重装，需要先卸载旧版，本地数据会清空，请先在「我的 → 导出备份」保存 JSON。

---

## 二、功能清单

### 1. 课表

- 周视图网格，按当前周展示课程；左右滑动或顶部切换周次；点击课程进入编辑。
- 课程字段：课程名、老师、地点、学分、分班/合班、校区、备注、星期、开始/结束节次、起始/结束周、周次类型（全部周 / 单周 / 双周）、多段周次（如 `1-8,10-16`）。
- 首页底部显示「下一节」卡片（时间、课程、地点），当天课程变化自动刷新。
- 支持搜索课程（按课程名/老师/地点）。

### 2. 多课表 / 多学期

- 最多 **8 张课表**，课程数据完全隔离；只有当前课表会排上课提醒。
- 内置两张默认课表：2026-2027 第一学期（开学 2026-08-31，18 周）、第二学期（2027-03-01，18 周）。
- 可重命名、删除、切换当前课表；新建课表时如果默认学期名已存在，会自动切换到另一学期，避免重名。

### 3. 调课 / 停课

- 「调课」页按周查看课程，支持单周或多周**停课**、**调课到其他星期/节次/教室**；同一门课同一周允许调到多个目标星期。
- 调停课会同步影响：周视图、下一节卡片、桌面小组件、上课提醒。

### 4. 导入与导出

- **手动添加**：表单录入课程。
- **教务系统导入**：内置 WebView 打开陇东学院教务系统（`jwxt.ldxy.edu.cn`），在页面里登录后由注入脚本尝试提取课表，先预览再导入；不保存账号密码。
- **识别截图**：从相册选择课表截图，使用本地 ML Kit 中文 OCR 识别，进入「识别结果校对」页逐条修改后导入。
- **JSON 导入 / 导出**：在「我的」页导出备份（含课表、课程、作息、提醒设置）或从备份恢复；JSON 导入时如果文件带有课表归属，统一归到当前课表，避免导入后看不见。
- **课表图片导出**：把当前周课表导出为长图，方便打印或分享。

### 5. 作息时间

- 默认 **11 节**（按陇东学院实际作息），可在 8~14 节之间自定义，每一节有独立开始/结束时间。
- 修改作息后，课表网格、课程表单、提醒、桌面小组件一起使用新节次表。

### 6. 上课提醒

- 基于 `AlarmManager` 的精确闹钟：`setAlarmClock`（失败时退回 `setAndAllowWhileIdle`）按每节课开始时间提前提醒；默认提前时长可在「我的 → 提醒」统一修改，单门课可选独立提前时长（支持 0 分钟准点提醒）。
- 通知渠道版本 `v6`（渠道 id 如 `course_reminder_v6_default`，自定义提醒音按音频 hash 生成独立渠道）。
- **锁屏通知**开关：开启后锁屏显示课程名/教室/时间，关闭则隐藏内容。
- 提醒音：系统默认提示音，或导入本地音频（复制到「铃声/CampusSchedule」，并出现在系统通知音列表；导入后自动建新渠道）。
- **开机恢复**：`BootReceiver` 监听开机和应用更新，自动重排闹钟；`SelfCheckReceiver` 每 12 小时自检一次，补排漏掉的提醒。
- **运行日志**：设置页内置「提醒运行日志」，可查看最近调度/触发/跳过记录，排查“为什么没响”。
- 「测试通知」「系统通知设置」快捷入口，直接看渠道是否被系统关闭、静音或处于勿扰。

### 7. 桌面小组件

- Glance 实现「今日课表」小组件：展示当天剩余课程与时间地点，`updatePeriodMillis = 30 分钟`，数据变化时也会主动刷新。
- 小组件与调停课、作息、当前课表保持一致。

### 8. 启动图标切换

- 提供 4 套图标（activity-alias 切换），在设置里切换后下一次回桌面生效（部分桌面会缓存图标，见兼容性说明）。

---

## 三、权限说明

| 权限 | 用途 |
| --- | --- |
| `POST_NOTIFICATIONS` | Android 13+ 发送上课提醒通知 |
| `USE_EXACT_ALARM`（Android 13+）/ `SCHEDULE_EXACT_ALARM`（Android 12） | 精确闹钟，到点准时提醒 |
| `RECEIVE_BOOT_COMPLETED` | 开机后恢复提醒、刷新小组件 |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | 引导加入电池优化白名单，减少后台被杀 |
| `INTERNET` | 教务系统网页导入、WebView 加载 |
| `WRITE_CALENDAR` | 已在代码中预留（见「已知边界」），当前版本未启用 |

App 不申请存储读写权限：文件导入导出走系统文件选择器（SAF），图片选择走系统相册选择器；提醒音写入使用 MediaStore；本地数据保存在应用私有目录（Room 数据库 + DataStore）。

---

## 四、提醒为什么有时候不响？（机制与排查）

1. App 把每个课程提醒注册为系统精确闹钟，广播由 `CourseAlarmReceiver` 接收；接收时会先用 `WeekPlanner` 判断**这一周、这一天这门课是否真的生效**（停课/调课/不在学期/不在周次都会跳过并记日志），再发通知并预约下一次。
2. 提醒不依赖 App 常驻后台，但**系统「强行停止」会清空该应用的全部闹钟**；国产 ROM 的“省电/纯净模式/自启动管理”可能在后台限制闹钟。
3. 排查顺序：
   - 「设置 → 我的 → 提醒」点「测试通知」，看渠道状态文案是否正常；
   - 「系统通知设置」确认「上课提醒」渠道未被关闭、未静音、未关闭锁屏显示；
   - 检查系统「闹钟和提醒」权限、电池优化白名单、自启动/后台运行；
   - 看 App 内「提醒运行日志」里最近一次调度时间和跳过原因。

---

## 五、技术栈与目录结构

- 语言：Kotlin 2.0.20；UI：Jetpack Compose（Material 3）；架构：单 Activity + ViewModel + Room + DataStore。
- 数据库：Room **v5**，导出 schema 在 `app/schemas/`，含 v1→v5 全部迁移（不破坏旧数据）：
  - v2 增加多段周次/学分/分班/校区/备注；
  - v3 新增调停课表 `course_overrides`；
  - v4 课程增加 `sheetId` 支持多课表；
  - v5 调课唯一索引改为 `(courseId, week, dayOfWeek)`，支持同一周调到多天。
- 构建：Gradle Wrapper 8.10.2、Android Gradle Plugin 8.5.2、JDK 17+（实测 JDK 23 可构建；Android Studio 自带 JBR 25 与 Gradle 8.10.2 不兼容，请改用 JDK 17~23）、compileSdk/targetSdk 34、minSdk 29。
- OCR：本地 ML Kit 中文识别模型（离线，无网络也能用）。
- 小组件：Jetpack Glance。

```
app/src/main/java/com/campus/schedule/
├─ App.kt / MainActivity.kt
├─ data/        AppDatabase、CourseEntity/Dao、CourseOverride/Dao、PeriodSchedule、
│               PeriodTimes、SettingsStore、TimetableSheet、WeekPlanner
├─ ocr/         ScheduleJsonImporter、ScheduleOcrParser、ScheduleRecognitionPrompt
├─ reminder/    ReminderScheduler、CourseAlarmReceiver、BootReceiver、SelfCheckReceiver、
│               NotificationHelper、ReminderSound、ReminderLogger、CalendarSync
├─ ui/          ScheduleViewModel、AppIcons、ScheduleImageExporter、TimetableImage
│   ├─ screens/ ScheduleScreen、CourseEditScreen、SearchScreen、QuickMoveDialog、
│   │           PeriodSettingsScreen、JwxtImportScreen、OcrImportScreen、OcrReviewScreen、
│   │           SettingsScreen
│   └─ theme/
└─ widget/      TodayScheduleWidget
```

其他文档：
- [docs/增量改造说明_作息_小组件_调停课.md](docs/增量改造说明_作息_小组件_调停课.md)：历史设计与增量改造记录；
- [docs/机型兼容与测试报告.md](docs/机型兼容与测试报告.md)：本轮测试范围、修复清单、不同品牌手机兼容性详细说明。

---

## 六、从源码构建

环境要求：JDK 17 及以上、Android SDK（platform 34、build-tools 34.0.0）。不要用系统默认的 Java 8。

```powershell
# 在仓库根目录
$env:JAVA_HOME = "C:\Users\<你>\.jdks\openjdk-23.0.1"   # 或任意 JDK 17~23
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat :app:assembleRelease
# 产物：app\build\outputs\apk\release\app-release.apk
```

也可以直接点 Android Studio 的 Run；如需 GitHub Actions 自动构建，可把 `docs/build-apk.yml.example` 复制为 `.github/workflows/build-apk.yml`（已改为使用仓库 Gradle Wrapper 构建 debug APK 并上传 artifact）。

---

## 七、本轮测试与修复摘要（2026-12-29）

测试环境：Android 模拟器 `Medium_Phone_API_35`（Android 15，`emulator-5554`）；本机 Windows + JDK 23 + Gradle 8.10.2。安装本次重新编译的 release APK 后启动 `com.campus.schedule/.MainActivity`，并通过 adb 做冒烟测试。

**验证通过项**
- 冷启动正常，无 FATAL/AndroidRuntime 崩溃；
- 首页周视图、下一节卡片渲染正常；
- 底部四栏（课表/调课/导入/我的）切换正常；
- 「我的」页顶部学期、课表、作息（当前 11 节）展示正常；
- 「调课」页课程列表正常；
- 「导入」页手动添加/教务系统/识别截图三个入口正常；
- 点击课程进入编辑页，表单字段与内容回显正常（C 语言程序设计示例）。

**本轮发现并修复的 Bug（6 项，已重新编译）**
1. **调停课记录冲突**：同一门课同一周先“调课”后“停课”，旧调课记录不清除，导致课表显示调课但提醒按停课跳过。已改为写记录前先删除该周旧记录。
2. **桌面小组件调停课显示错**：同周多条调课被 `associateBy` 覆盖只剩一条，且跨周调课提前被过滤。已改用 `WeekPlanner.build()` 统一计算当天课程。
3. **JSON 备份导入归属错**：备份里旧 `sheetId` 被原样保留，导入后当前课表看不到。已统一归入当前课表。
4. **备份导入丢提醒设置**：`reminderEnabled` 缺省 `false` 被误当作关闭；`reminderMinutes` 下界卡在 1 导致 0 分钟准点提醒失效。已改为默认开启、允许 0~180。
5. **JSON 导入节次被截到 12**：自定义作息支持 14 节，导入第 13/14 节会被压成 12 节。已放宽到 1~14。
6. **提醒广播不校验当天是否有课**：停课/不在学期/调课后旧的提醒仍会弹出。已在 `CourseAlarmReceiver` 中用 `WeekPlanner` 校验，当天无课则记日志跳过并预约下一次。
7. **新建课表默认学期撞名**：默认学期名与已有课表重复时，已自动切换到另一学期/下一学年。

**尚未覆盖的测试**
- OCR 实图识别准确率、教务系统真实登录导入（依赖学校页面 DOM，未在模拟器实登验证）；
- 闹钟到点真实响铃、锁屏显示、勿扰模式、重启后恢复（需真机/长时间测试）；
- 桌面小组件在真机桌面上的实际添加与刷新；
- 4 套 activity-alias 图标在不同品牌的 Launcher 上的切换效果；
- 多品牌真机（小米/华为/OPPO/vivo/荣耀/三星等）实测。

---

## 八、已知边界与未实现项

- **日历同步未实现**：`CalendarSync.kt` 目前只读取设置并检查权限、写日志占位，Manifest 未声明 `READ_CALENDAR/WRITE_CALENDAR`，设置页也没有开关入口，属预留死代码/后续版本功能。
- **开学日期语义**：设置页写的是「开学第一周周一」，但选择器允许任意日期；如果选了非周一，按 `(week-1)*7 + day-1` 计算周次会错位，建议始终选周一。该问题暂未加限制，后续版本可补。
- **提醒调度的边界**：广播触发后预约下一次时未显式传“当前时间之后”的偏移，系统时钟跳变或极端提前触发时存在小概率重复/漏排；有 12 小时自检兜底。
- **JSON 备份不恢复多课表清单**：备份导入会把所有课程归并到当前课表。
- **OCR 只能识别截图里清晰可见的文字**：被遮挡、斜拍、低分辨率或特殊排版的课表可能漏识别/误识别，需要在校对页人工修正。
- **教务系统导入依赖学校页面结构**：学校教务系统升级、验证码改动或 WebView 被裁剪都可能导致提取失败；失败时仍可手动复制页面/截图走 OCR。
- **Release 使用调试签名**，只适合侧载；大体积来自离线中文 OCR 模型。
- **提醒音渠道一旦创建**，音量和提示音由系统通知设置接管；更换自定义铃声会创建新渠道，但部分 ROM 会保留旧渠道设置。

---

## 九、不同品牌手机可能失效的功能（速览）

详细原因与各品牌设置路径见 [docs/机型兼容与测试报告.md](docs/机型兼容与测试报告.md)，这里先给结论：

| 品牌 / ROM | 最容易失效的功能 | 原因与建议 |
| --- | --- | --- |
| 小米 / Redmi（MIUI / HyperOS） | 到点不响、后台闹钟被清、锁屏不显示、小组件不刷新、自定义图标不生效 | 省电策略默认「智能限制后台」；需在「应用信息 → 省电策略 → 无限制」、开启自启动、关闭「电池优化」；通知渠道里单独把「上课提醒」设为「重要/允许锁屏通知/允许悬浮」；「强行停止」会清空闹钟 |
| 华为 / 荣耀（EMUI / HarmonyOS / MagicOS） | 精确闹钟被拦、杀后台后提醒丢失、WebView 教务系统页面加载异常、自定义铃声失效 | 「应用启动管理」改为手动管理（允许自启动/关联启动/后台活动），关闭电池优化；「勿扰/免打扰」和「通知管理」单独放行；部分系统限制非系统铃声或媒体库扫描延迟 |
| OPPO / 一加 / realme（ColorOS） | 后台闹钟不触发、锁屏不展示通知内容、小组件刷新慢 | 应用信息 → 耗电管理 → 允许后台运行/自启动；通知管理里打开「锁屏通知」；「深度省电/睡眠待机」会把 App 冻结 |
| vivo / iQOO（OriginOS） | 提醒被延迟、通知渠道被折叠/静音、图标切换不更新 | 电池 → 后台耗电管理 → 允许高耗电；自启动白名单；通知分类里把「上课提醒」设为重要并允许锁屏；桌面图标缓存可重启 Launcher 或重装/更换主题刷新 |
| 三星（One UI） | 睡眠模式下提醒不响、后台限制、小组件耗电优化 | 电池 → 后台使用限制 → 从不睡眠的应用加入；关闭「自适应电池」对该应用的优化；通知渠道单独设为「提醒」而非静音 |
| 魅族（Flyme）/ 原生 Android / Pixel | 相对最稳；主要风险是勿扰模式、通知渠道被手动静音、自定义图标缓存 | 关闭勿扰中对该通知渠道的屏蔽；重新点「测试通知」 |
| 其他类原生 / 海外 ROM | 电池优化更激进时同 MIUI；WorkManager 不再被使用，但系统仍可能限制精确闹钟 | 按上面通用路径把精确闹钟、自启动、电池白名单都放开 |

**通用结论**：功能“失效”大多不是代码逻辑坏了，而是 **国产 ROM 对精确闹钟 / 自启动 / 后台 / 通知渠道 / 锁屏显示 / 小组件刷新 / 自定义铃声 的额外限制**。遇到不响时先点「测试通知」确认渠道正常，再检查上述系统开关，最后查看 App 内提醒日志定位。

---

## 十、反馈与维护

- 仓库：`zhanglunshuo/CampusSchedule`（私有）
- 如果改了课程表相关 UI 或数据库字段，记得同步提升 Room `version` 并补 `MIGRATION_x_y`，否则老用户升级会崩。
- 提交前不要提交 `local.properties`、`key.properties`、keystore、以及根目录调试截图和大 APK；APK 走 GitHub Releases。
