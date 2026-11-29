# 海事课表（JMI Timetable）

江苏海事职业技术学院教务系统（`jxpt.jmi.edu.cn`）的第三方安卓课表 App —— 思路和 WakeUp 课程表一致：**登录一次，之后全自动**。

- 纯原生 WebView 壳 + 自研 HTML/JS 前端，无第三方 SDK、无广告、无统计
- 直接从教务系统抓「学期理论课表」，本地解析成结构化课程
- 一次登录后靠 Cookie 长期免登录；会话过期才需要补一次验证码
- 后台每 3 小时自动同步，课程/教室变动会推送通知

## 功能

| 功能 | 说明 |
| --- | --- |
| 周课表 | 七天网格、按周次过滤、上下周切换、左右滑动换周（跟手滑动 + 流水式流入动效）、今日整列高亮、撞课显示 `×N` |
| 作息时间 | 左侧按「两节一块」显示上下课时间，可在「我的 → 上下课时间」里改，同时驱动今日视图与上课前提醒 |
| 每日视图 | 按时间轴列出当天课程，含起止时间、地点、教师 |
| 自动同步 | 前台打开即刷、后台定时同步、课程变动通知 |
| 周次校准 | 教务系统不给「当前第几周」，可手动校准一次，之后自动推进 |
| 外观 | 浅色 / 深色跟随系统，Android 15 下按 targetSdk 34 规范运行 |

## 安装

从 [Releases](../../releases) 或仓库根目录的 `海事课表.apk` 侧载安装（约 225 KB，Android 5.0+）。

## 构建

无 Gradle，直接调 Android SDK 命令行工具链：

```
pwsh -NoProfile -ExecutionPolicy Bypass -File JmiTimetable/build.ps1
```

依赖：JDK 17、`build-tools;34.0.0`、`platforms;android-35`（默认放在 `JmiTimetable/_toolchain/`，该目录已在 `.gitignore` 中）。签名用 `JmiTimetable/build/jmi.keystore`（不入库，自行用 `keytool` 生成后修改 `build.ps1` 里的口令即可）。

## 目录

```
海事课表.apk                 已签名安装包
使用说明.md                  面向使用者的说明 / 排障 Q&A
JmiTimetable/
├── AndroidManifest.xml      minSdk 21 / targetSdk 34
├── build.ps1                aapt2 → javac → d8 → zipalign → apksigner
├── assets/                  index.html / style.css / app.js（课表前端）
├── res/values/styles.xml    主题
├── java/com/jmi/timetable/  MainActivity、LoginActivity、ZfClient、ScheduleParser、SyncEngine…
├── test/                    解析器桌面自测（TestParse + sample.html）
└── docs/                    界面截图
```

## 关键实现说明

- **登录**：教务系统是强智/正方混合模板，登录走 `POST /Logon.do?method=logon`，密码需按 `flag=sess` 返回的字符表做插字符混淆（`encoded`）。App 里用 WebView 完成登录（验证码由人来输），成功后立刻用原生请求真打一次课表页验证会话。
- **登录状态判定**：该校直接 GET 主框架页 `xsMain.jspx` 时，即使会话有效也会返回登录页，所以判定标准是「能否真的拿到课表页」。
- **解析**：按 `title='教师' / '教室' / '周次(节次)'` 等字段名取数 + 几何兜底，兼容同格「精简版 + 详细版」重复、教室前缀重复、`第九十节` 之类的写法。
- **性能**：WebView 开硬件加速、关过度滚动；课表格线与今日列用 CSS 图层实现，整表只在换周 / 切页 / 同步完成时重建。

## 免责

个人学习用途的第三方客户端，与学校官方无关。请勿用于任何自动化刷课、代刷等违规行为。

