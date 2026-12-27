# 启悱 QiFei

启悱是一款 Android 独立思考练习应用。把书摘、习题或口述卡点变成问题，先写自己的推演，再按需要申请提示。完成费曼复述后，结晶馆会把最初的卡点、顿悟和最终表述放在同一张卡上，方便日后检验自己能否脱离提示重新推导。

## 从一道题开始

1. 在浏览器或笔记应用里选择文字，点「分享」并选「启悱」。纯 HTTP 或 HTTPS 链接会进入网页模式，夹有说明的链接会保留为正文。分享和「读取剪贴板」只填入输入框，确认后再提交。相册入口会在选图后立即把缩小的图片发给云端模型，请先裁掉敏感内容。
2. 在「摄入」选一条问题进入「闭关」，或在「闭关」直接写题。先写草稿和卡点。常规轨合计至少 15 字，保底轨至少 8 字。通过诚意检查后，按需依次获得反问、类比和带空白的推理骨架。连续三次受阻或出现焦躁时可以暂停并降低目标。评估期间应用意外关闭，重新打开后可点「评估已中断？恢复上次进度」，保留草稿和已经解锁的提示。
3. 用自己的话复述，回应追问后生成结晶。使用第三层提示或熔断降阶的题会标为「未熟之果」。首次间隔 3 天，重炼时再次借助第三层提示或熔断降阶则间隔 7 天。首页「今日巩固雷达」会提醒到期重炼和已解锁的微抽查。
4. 在「结晶」搜索标题、领域、原始卡点、顿悟、最终表述或明日引子。蓄火图按设备本地日期统计今天和过去 13 天新建的卡片。单卡和整馆都能复制或分享 Markdown，整馆导出包含筛选结果之外的卡片。超过 10 万字符时，应用会把 Markdown 写入私有缓存，复制或分享只读文件链接。接收应用需要支持文件粘贴或接收。
5. 在「契约」记录守约、违约和体能还债。规则分在 0 到 200 之间，默认低于 60 分进入阴暗潮湿态，顶部显示恢复所需分数。完成复述或还清一笔体能债可加 5 分，主动退堂扣 3 分。单笔体能债含逾期加量最多 1000 个动作或 1000 秒。墨灵的健康和规则分联动。连续偷懒三天后墨灵会出走，连续达标两天后会回来。按设备本地日期，每天第一笔正式结算决定当天的连胜和墨灵进度。守约、通过复述或抽查、还清体能债、账单核验加分算达标，违约、退堂、抽查失败或超预算扣分算失约。暂定分不参与天数计算，后续练习照常记分。每连续达标五天可积累一颗火种，下次结算时每颗火种可抵一天缺席。

## 设计取舍

| 设计参考 | 启悱的做法 |
| --- | --- |
| Readwise 的素材收集 | 收集时生成问题，原文定位和推理线索按练习进度释放。 |
| Opal 的专注提醒 | 用纸墨色变化、规则分和可执行的恢复任务提醒用户，保留用户对设备的控制。 |
| Anki 的间隔复习 | 记录本人卡住的步骤，用变式推导和 30 秒复述检查理解。 |

## 隐私与数据

- 游客模式把练习记录写入应用私有目录。使用 Google 登录后，应用会自动把有学习进度的游客记录迁移到当前账号。迁移沿用本地编号，已写入的记录不会重复创建。内容完全相同的契约共用编号，同名不同目标会分别保留，超过三个活跃名额的新契约进入候补池。已有云端档案的累计思考时长和顿悟次数分别取两端较大值。应用迁移本机打卡日期后才清理游客文件。首次上传前，应用会在本机记录目标账号。迁移中断后，换账号登录不会继续上传游客记录，请用原账号登录续传。
- 游客模式下的 AI 功能也需要联网。Firebase AI Logic（云端模型服务）处理用户提交的正文、语音、所选图片、账单或复述。网页模式会先访问输入的网址，读取不超过 512 KiB 的文本网页。文字和网页提问最多发送前 3500 字，提交前请检查内容。新生成的问题限制在 200 字内，便于完整带入闭关页面。模型请求失败时显示错误，不生成模拟结果。相册习题沿用文字线索类型，不把图片文件或本地地址写入结晶或线索。
- 系统照片选择器只授权选中的图片。录音、前置相机和早睡核验分别按需请求麦克风、相机和使用情况访问权限。没有无障碍服务、通知监听或整库照片读取权限。
- 前置定格和相册识题使用不同入口。手机通过 Android Keystore（系统密钥库）管理定格照片的加密密钥。游客照片存放在应用私有目录下的 `qifei_private_sandbox/damp_snap.enc`，登录账号分别使用独立子目录和密钥。系统备份和设备迁移均排除抓拍目录。登录时清除游客定格照，恢复安全分数后覆盖并删除当前账号的定格照片，同时删除密钥。
- 复制和系统分享会将选定内容交给剪贴板或接收应用。导出前请检查卡片中的个人信息。

## 工程结构

应用代码在 [app/src/main/java/com/example](app/src/main/java/com/example)。

| 路径 | 职责 |
| --- | --- |
| [MainActivity.kt](app/src/main/java/com/example/MainActivity.kt) | 接收分享、选择登录方式、切换四个页面和横屏侧栏 |
| [domain](app/src/main/java/com/example/domain) | 状态流转、规则分、复习时间、搜索和导出 |
| [viewmodel/QiFeiViewModel.kt](app/src/main/java/com/example/viewmodel/QiFeiViewModel.kt) | 协调页面动作、模型请求、数据读写和抓拍清理 |
| [data](app/src/main/java/com/example/data) | 游客文件、Firestore 读写、模型调用、本地验证和加密存储 |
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
