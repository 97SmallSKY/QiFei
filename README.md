# 启悱 QiFei

启悱是一款 Android 独立思考练习应用。把书摘、习题或口述卡点变成问题，先写自己的推演，再按需要申请提示。完成复述后，「笔记」会保存最初的卡点、顿悟和最终表述，方便日后检验自己能否独立推导。

## 从一道题开始

1. 在浏览器或笔记应用里选择文字，点「分享」并选「启悱」。也可以打开「思考 → 素材 → 导入素材 → 从剪贴板粘贴」。单独的网页链接会进入网页模式，夹有说明的链接会保留为正文。文字和链接确认后才会提交。选图后应用会立即把缩小的图片发给云端模型，请先裁掉敏感内容。
2. 从「素材」选一个问题，或在「思考 → 练习」直接写题。先写草稿和卡点，常规模式合计至少 15 字，快速模式至少 8 字。通过检查后，可以依次获得反问、类比和带空白的推理骨架。连续三次受阻或出现焦躁时可以暂停并降低目标。评估中断后可点「评估已中断？恢复上次进度」，保留草稿和已经解锁的提示。
3. 用自己的话复述，回应追问后生成笔记。使用第三步提示或受阻后降低目标的题会标为「待重练」。首次间隔 3 天，重练时再次借助第三步提示或降低目标则间隔 7 天。「今日」会提醒重练和已解锁的抽查。
4. 在「笔记」搜索标题、领域、卡点、顿悟、最终表述或延伸问题。活动图按本地日期统计今天和过去 13 天新增的笔记。单篇和全部笔记都能复制或分享 Markdown，全部导出包含筛选结果之外的笔记。超过 10 万字符时，应用会把内容写入私有缓存，复制或分享只读文件链接。接收应用需要支持文件粘贴或接收。
5. 在「习惯」打卡、记录未达标或运动补打卡。自律分范围为 0 到 200 分。默认低于 60 分时，页面变暗，顶部会显示还差多少分。完成复述或完成一项运动补打卡可加 5 分，放弃本题扣 3 分。单项运动含逾期加量最多 1000 个动作或 1000 秒。墨灵的健康随自律分变化。连续三天未达标后墨灵会出走，连续达标两天后会回来。

每天第一笔正式结算决定当天的连胜和墨灵进度。打卡、通过复述或抽查、完成运动补打卡、账单核验加分算达标。未完成习惯、放弃本题、抽查失败或超预算扣分算未达标。暂定分不参与天数计算，后续练习照常记分。每连续达标五天可获得一次连胜保护，下次结算时每次保护可抵一天缺席。

## 设计取舍

| 设计参考 | 启悱的做法 |
| --- | --- |
| Readwise 的素材收集 | 收集时生成问题，原文定位和推理线索按练习进度释放。 |
| Opal 的专注提醒 | 用纸墨色变化、自律分和可执行的恢复任务提醒用户，保留用户对设备的控制。 |
| Anki 的间隔复习 | 记录本人卡住的步骤，用变式推导和 30 秒复述检查理解。 |

## 隐私与数据

- 游客模式把练习记录写入应用私有目录。使用 Google 登录后，应用会自动把有学习进度的游客记录迁移到当前账号。迁移沿用本地编号，已写入的记录不会重复创建。内容完全相同的习惯共用编号，同名不同目标会分别保留，超过三个活跃名额的新习惯进入备选列表。已有云端档案的累计思考时长和顿悟次数分别取两端较大值。应用迁移本机打卡日期后才清理游客文件。首次上传前，应用会在本机记录目标账号。迁移中断后，换账号登录不会继续上传游客记录，请用原账号登录续传。
- 游客模式下的 AI 功能也需要联网。Firebase AI Logic（云端模型服务）处理用户提交的正文、语音、所选图片、账单或复述。网页模式会先访问输入的网址，读取不超过 512 KiB 的文本网页。文字和网页提问最多发送前 3500 字，提交前请检查内容。新生成的问题限制在 200 字内，便于完整带入练习页面。模型请求失败时显示错误，不生成模拟结果。相册习题沿用文字线索类型，不把图片文件或本地地址写入笔记或线索。
- 系统照片选择器只授权选中的图片。录音、前置相机和早睡核验分别按需请求麦克风、相机和使用情况访问权限。没有无障碍服务、通知监听或整库照片读取权限。
- 前置定格和相册识题使用不同入口。手机通过 Android Keystore（系统密钥库）管理定格照片的加密密钥。游客照片存放在应用私有目录下的 `qifei_private_sandbox/damp_snap.enc`，登录账号分别使用独立子目录和密钥。系统备份和设备迁移均排除抓拍目录。登录时清除游客定格照，恢复安全分数后覆盖并删除当前账号的定格照片，同时删除密钥。
- 复制和系统分享会将选定内容交给剪贴板或接收应用。导出前请检查卡片中的个人信息。

## 登录与排错日志

登录页会先检查本机已授权的 Google 账号。主动选择「Google 账号登录」后，如果系统找不到凭据或提示配置错误，应用会尝试一次浏览器登录。明确取消后会停在当前页面。也可以直接选择「通过浏览器登录 Google」。登录失败时可先进入游客模式查看日志。

在「笔记 → 设置 → 排错日志与远程上报」查看本地条数、上次成功时间和最近一次上报结果。新日志排在最上方，可筛选「仅错误」「登录」或「AI」。复制和分享导出全部本地排错日志，超过 10 万字符会使用只读文件链接。清空会删除本地日志，包括未发送的记录，服务器已有的数据不受影响。

### 配置日志接收地址

在项目根目录的本地 `.env` 中填写以下两个字段。仓库只保留 [.env.example](.env.example) 中的空占位符。Secrets Gradle Plugin（构建时读取本地配置的插件）在重新构建时生成应用默认值。

```properties
QIFEI_LOG_ENDPOINT=
QIFEI_LOG_TOKEN=
```

- 地址必须使用 HTTPS，令牌用于鉴权。没有配置有效地址和令牌时不会发出请求。构建地址非空时自动上报默认开启，用户可随时关闭或手动上报。
- 「自定义服务器与 Token」可分别覆盖两个字段。点击「保存服务器设置」生效。清空字段后保存会恢复构建默认值。**只填写可信地址。自定义地址并留空 Token 时，应用会把构建时配置的令牌发送给自定义地址。**
- 不要提交本地配置或在截图中展示令牌。应用安装包中的默认令牌可以被提取，请使用仅能写入日志且可撤销的专用令牌。自定义设置通过 DataStore（应用私有的本机设置文件）保存，系统备份和设备迁移均排除设置与日志。
- 主界面所在的 Android 活动存活期间，自动上报默认每 5 分钟执行一次，可选 1、5、15 或 30 分钟。开启自动上报后，连续错误会在最后一条出现 15 秒后合并上报。进程退出后不再定时运行。崩溃记录先在本机保存，应用重启后可上报。
- 应用发送 HTTPS POST 请求，使用 `Authorization: Bearer <token>`。请求体包含随机安装编号 `installId`、版本 `appVersion`、设备系统版本和型号 `device`、日志数组 `entries`。服务器返回 HTTP 2xx 后，应用才保存本批最大序号 `lastUploadedSeq`。手动和自动上报共享进度。网络中断导致确认丢失时，接收端可按安装编号和日志序号去重。
- 本地文件为 `context.filesDir/qifei_logs/diagnostics.jsonl`，每行一条记录。文件超过 512 KiB 后保留最新一半。日志仅含序号、毫秒时间戳、级别、模块、固定事件、耗时或计数、错误类型及已知原因。应用不记录草稿、笔记内容、邮箱、凭据、照片路径或照片数据，不保存原始异常文本。

## 工程结构

应用代码在 [app/src/main/java/com/example](app/src/main/java/com/example)。

| 路径 | 职责 |
| --- | --- |
| [MainActivity.kt](app/src/main/java/com/example/MainActivity.kt) | 接收分享、选择登录方式、切换四个页面、启动排错日志和定时上报 |
| [domain](app/src/main/java/com/example/domain) | 状态流转、自律分、复习时间、搜索和导出 |
| [viewmodel/QiFeiViewModel.kt](app/src/main/java/com/example/viewmodel/QiFeiViewModel.kt) | 协调页面动作、模型请求、数据读写和抓拍清理 |
| [data](app/src/main/java/com/example/data) | 游客文件、Firestore 读写、模型调用、本地验证和加密存储 |
| [data/DiagnosticLogger.kt](app/src/main/java/com/example/data/DiagnosticLogger.kt) | 写入、滚动、读取和清空日志，记录崩溃 |
| [data/DiagnosticLogUploader.kt](app/src/main/java/com/example/data/DiagnosticLogUploader.kt) | 保存上报设置、合并错误和增量发送 |
| [ui/screens/DiagnosticLogDialog.kt](app/src/main/java/com/example/ui/screens/DiagnosticLogDialog.kt) | 查看、筛选、导出和上报日志 |
| [ui](app/src/main/java/com/example/ui) | Jetpack Compose 页面、主题、权限说明和相机预览 |

产品约束见 [SPEC.md](SPEC.md) 和 [NON_GOALS.md](NON_GOALS.md)。云端只使用 [firestore.rules](firestore.rules) 已允许的字段。修改数据模型时先核对读写规则和创建字段，再运行回归测试。

## 本地构建与验证

使用 JDK 21、Android SDK 37.0 和仓库内的 Gradle Wrapper。首次构建需要下载依赖及 Robolectric 的 Android 36 测试镜像。确认本机具备项目对应的 Firebase 配置。实际登录和模型调用还需要已登记的应用签名、Google 登录配置、App Check 验证和网络连接。

从仓库根目录运行以下命令。先把 `JAVA_HOME` 指向 JDK 21，把 `ANDROID_HOME` 指向本机 Android SDK。调试构建会读取项目根目录的 `debug.keystore`。如果已有 Android 调试密钥，可以在 macOS 或 Linux 上链接本机文件。请勿提交密钥、账号凭据或 App Check 调试令牌。

```bash
if [ ! -e debug.keystore ] && [ -f "$HOME/.android/debug.keystore" ]; then
  ln -s "$HOME/.android/debug.keystore" debug.keystore
fi
./gradlew testDebugUnitTest assembleDebug --no-daemon
```

- 单元测试和 Compose 交互测试在 [app/src/test/java/com/example](app/src/test/java/com/example)。Gradle 测试报告位于 `app/build/reports/tests/testDebugUnitTest/index.html`。
- 调试包位于 `app/build/outputs/apk/debug/app-debug.apk`。将 Android SDK Build Tools 目录加入 `PATH` 后，运行 `apksigner verify --verbose app/build/outputs/apk/debug/app-debug.apk` 检查签名，运行 `aapt2 dump permissions app/build/outputs/apk/debug/app-debug.apk` 核对权限。
- 真机验收时，分别从应用关闭和已打开状态分享链接，编辑后旋转屏幕，再核对输入和当前页面。测试相册取消、拒绝麦克风、前置抓拍、恢复分数、导出接收，以及登录后中断再恢复游客迁移。自动化测试不代表云端服务和硬件已通过真机验收。
