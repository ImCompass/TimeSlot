# 时隙规划（TimeSlotPlannerAndroid）开发交接文档（Handover）

## 1. 项目概况
- **应用名称**：时隙规划（纯中文，桌面图标与标题均不含英文）
- **目标设备**：vivo X300（Android / OriginOS，API 26–34）
- **核心架构**：**原生 Android `WebView` + Kotlin `@JavascriptInterface`（`AndroidBridge`）+ 本地 SQLite 关系型数据库**
  - 用户明确偏好：**不要单独用 Jetpack Compose 重写两套 UI**，始终将单文件前端 `app/src/main/assets/timeslot_planner.html` 嵌入原生 `WebView`，通过 `AndroidBridge` 桥接系统日历、SQLite 持久化、系统通知与状态栏深浅色切换，以保证界面与交互 100% 一致。

---

## 2. 工程目录结构（`TimeSlotPlannerAndroid/`）
```text
TimeSlotPlannerAndroid/
├── README_BUILD.md
├── build.gradle.kts / settings.gradle.kts
└── app/
    ├── build.gradle.kts                      # AppCompat 1.7.0, Core-KTX 1.13.1, minSdk 26, targetSdk 34
    └── src/main/
        ├── AndroidManifest.xml               # READ_CALENDAR, WRITE_CALENDAR, POST_NOTIFICATIONS, INTERNET
        ├── assets/
        │   └── timeslot_planner.html         # 完整前端（HTML + Tailwind CDN + Lucide CDN + 原生 JS）
        ├── java/com/timeslot/planner/
        │   ├── MainActivity.kt               # Edge-to-Edge 透明状态栏、安全边距注入、WebView 与 AndroidBridge
        │   ├── calendar/SystemCalendarSync.kt# CalendarContract 系统日历读写（含提醒）
        │   └── db/TimeSlotDbHelper.kt        # SQLiteOpenHelper（timeslot_planner.db，含外键与版本迁移）
        └── res/
            ├── values/colors.xml             # ic_launcher_background (#4F46E5)
            ├── mipmap-anydpi-v26/            # ic_launcher.xml / ic_launcher_round.xml
            └── drawable/
                ├── ic_launcher_foreground.xml# 缩放至 64% 的日历自适应前景图标
                └── ic_stat_notify.xml        # 纯白单色系统通知小图标
```

---

## 3. 已实现的核心功能与交互规范
1. **底部 5 栏导航（手机端）**：`时间轴` / `待办箱` / `+`（居中大按钮）/ `专注` / `设置`；手机端已隐藏顶部标题栏，状态栏采用 `Edge-to-Edge` 透明沉浸式融合（通过 `--safe-top` / `--safe-bottom` CSS 变量避让）。
2. **类 Google Calendar 比例时间轴（07:00–23:00）**：
   - 自动读取手机系统日历日程，计算空余时段。
   - **当前时间红线** + **点击标尺虚线**：点击空白时段会在点击位置新增一条蓝色虚线时间标尺（不改变红线），选中该空闲时段，并将自习默认开始时间设为该 15 分钟刻度。
   - **自定义休息时段**：默认 `12:30 - 14:30` 午休不可安排，可在设置页修改或新增休息时段。
   - **闹钟式滚轮选时**：点击自习/日程的「开始时间 / 结束时间 / 持续时间」卡片，弹出上下滚动滚轮选择器（15 分钟步进，带双向联动与弹窗开关过渡动画）。
   - **场地预约联动**：自习支持多选待办与场地选择（`宿舍` / `协同创新中心` / `空教室`），选 `协同创新中心` 会自动在前一天 `19:00` 写入一条预约提醒到系统日历。
3. **分类待办与智能识别**：
   - 分类顺序：`全部` | `📚 作业` | `📦 琐事` | `🛒 购物`（支持在设置页自定义增删改分类名称与 Emoji）。
   - 作业支持区分「近期截止 / 整学期任务」及逐题展开勾选明细。
   - 新建与日程合并为统一弹窗；任务名称框右侧为纯星星图标（✨），点击可粘贴 QQ/微信群通知或短信自动剥离 `@全体成员`、问候语、PPT 通知并提取题目/取件码。
4. **独立专注计时页**：
   - 使用与全应用一致的靛蓝主题色（非红色）。
   - 自动关联当前时间前后 **±1 小时内**的当日自习安排；点击「开始专注」后隐藏内容设置区；结束时可选择「完成（时间轴标绿）」或「未完成（时间轴标红）」。
5. **独立设置页与提醒引擎**：
   - 外观主题支持 `跟随系统` / `浅色模式` / `深色模式`（联动切换状态栏图标黑白）。
   - 支持临期/逾期提醒开关、提前分钟数/天数配置、提示音、原生通知推送及 `.ics` 导入导出。

---

## 4. 数据库与 Bridge 接口约定
- **SQLite 数据库（`timeslot_planner.db`, `DB_VERSION = 1`）**：
  - `tasks`：存储待办主表（含 `sched_date`, `sched_start_min`, `sched_end_min`, `study_status` 等）
  - `sub_items`：存储题目/购物子项（`FOREIGN KEY(task_id) REFERENCES tasks(id) ON DELETE CASCADE`）
  - `calendar_events`：存储日程事件
  - `app_settings`：存储提醒与设置 JSON
- **JS ↔ Kotlin `AndroidBridge`**：
  - `hasDbData()` / `loadDbState()` / `saveDbState(jsonStr)`
  - `queryCalendarEvents(dateStr)` / `insertCalendarEvent(dateStr, startMin, endMin, title, desc, loc)`
  - `showNotification(title, body)`
  - `setStatusBarDark(isDark)`

---

## 5. 接手 Agent 建议优先处理项
1. **离线资源本地化**：当前 `timeslot_planner.html` 仍通过 CDN 加载 `tailwindcss` 和 `lucide`，若需完全离线可用，建议将编译后的 CSS 与 Lucide JS 离线打包进 `app/src/main/assets/`。
2. **Android 返回键拦截**：在 `MainActivity.kt` 中补充 `OnBackPressedCallback`，按返回键时优先关闭 WebView 中打开的弹窗或返回「时间轴」页，而不是直接退出 App。
3. **多日历账户支持**：目前 `SystemCalendarSync.getPrimaryCalendarId` 仅写入主日历，如需兼容 vivo 日历多账户，可在设置中增加目标日历选择。
4. **后台定时提醒**：目前临期检测在 WebView 前台每 30 秒轮询，如需锁屏/杀后台后准时提醒，建议在 Kotlin 侧接入 `WorkManager` 或 `AlarmManager` 读取 `timeslot_planner.db` 触发通知。
