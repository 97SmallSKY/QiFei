# 启悱 QiFei

启悱是一款 Android 独立思考练习应用。把书摘、习题或口述卡点变成问题，先写自己的推演，再按需要申请提示。完成费曼复述后，结晶馆会把最初的卡点、顿悟和最终表述放在同一张卡上，方便日后检验自己能否脱离提示重新推导。

## 从一道题开始

1. 在浏览器或笔记应用里选择文字，点「分享」并选「启悱」。纯 HTTP 或 HTTPS 链接会进入网页模式，夹有说明的链接会保留为正文。分享和「读取剪贴板」只填入输入框，确认后再提交。相册入口会在选图后立即把缩小的图片发给云端模型，请先裁掉敏感内容。
2. 在「摄入」选一条问题进入「闭关」，或在「闭关」直接写题。先写草稿和卡点。通过诚意检查后，依次获得反问、类比和带空白的推理骨架。连续三次受阻或出现焦躁时可以暂停并降低目标。
3. 用自己的话复述，回应追问后生成结晶。使用第三层提示或熔断降阶的题会标为「未熟之果」。首次间隔 3 天，重炼时再次借助第三层提示或熔断降阶则间隔 7 天。首页「今日巩固雷达」会提醒到期重炼和已解锁的微抽查。
4. 在「结晶」搜索标题、领域、原始卡点、顿悟、最终表述或明日引子。蓄火图按设备本地日期统计今天和过去 13 天新建的卡片。单卡和整馆都能复制或分享 Markdown，整馆导出包含筛选结果之外的卡片。超过 10 万字符时，应用会把 Markdown 写入私有缓存，复制或分享只读文件链接。接收应用需要支持文件粘贴或接收。
5. 在「契约」记录守约、违约和体能还债。规则分在 0 到 200 之间，默认低于 60 分进入阴暗潮湿态，顶部显示恢复所需分数。完成闭关或还清一笔体能债可加 5 分。墨灵的健康和规则分联动，连续达标五天可积累一颗保连胜的火种。

## 设计取舍

| 设计参考 | 启悱的做法 |
| --- | --- |
| Readwise 的素材收集 | 收集时生成问题，原文定位和推理线索按练习进度释放。 |
| Opal 的专注提醒 | 用纸墨色变化、规则分和可执行的恢复任务提醒用户，保留用户对设备的控制。 |
| Anki 的间隔复习 | 记录本人卡住的步骤，用变式推导和 30 秒复述检查理解。 |

## 隐私与数据

- 游客模式把练习记录写入应用私有目录。使用 Google 登录后，应用会自动将有学习进度的游客记录迁移到当前账号。迁移沿用本地记录编号，写入前检查云端是否已有记录。迁移完成后才清理本机游客文件。
- 游客模式下的 AI 功能也需要联网。Firebase AI Logic 负责处理用户提交的正文、语音、所选图片、账单或复述。网页模式会先访问输入的网址。模型请求失败时显示错误，不生成模拟结果。相册习题沿用文字线索类型，不把图片文件或本地地址写入结晶或线索。
- 系统照片选择器只授权选中的图片。录音、前置相机和早睡核验分别按需请求麦克风、相机和使用情况访问权限。没有无障碍服务、通知监听或整库照片读取权限。
- 前置定格和相册识题使用不同入口。定格照片用 Android Keystore 管理的密钥加密，文件位于应用私有目录下的 `qifei_private_sandbox/damp_snap.enc`。备份和设备迁移均排除抓拍目录。恢复安全分数后，应用覆盖并删除抓拍文件，同时删除密钥。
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

调试构建会读取项目根目录的 `debug.keystore`。新工作树可在根目录缺少调试签名文件时链接本机已有的 Android 调试密钥。请勿把密钥提交到 Git。

```bash
test -e debug.keystore || ln -s "$HOME/.android/debug.keystore" debug.keystore
JAVA_HOME=/Users/xiaotian/.sdkman/candidates/java/21.0.7-amzn ANDROID_HOME=$HOME/Library/Android/sdk ./gradlew testDebugUnitTest assembleDebug --no-daemon
```

- 单元测试和 Compose 交互测试在 [app/src/test/java/com/example](app/src/test/java/com/example)。Gradle 测试报告位于 `app/build/reports/tests/testDebugUnitTest/index.html`。
- 调试包位于 `app/build/outputs/apk/debug/app-debug.apk`。可用 Android SDK Build Tools 的 `apksigner verify --verbose` 和 `aapt2 dump permissions` 检查签名与权限。
- 真机验收时，分别从应用关闭和已打开状态分享链接，编辑后旋转屏幕，再核对输入和当前页面。测试相册取消、拒绝麦克风、前置抓拍、恢复分数、导出接收，以及登录后中断再恢复游客迁移。自动化测试不代表云端服务和硬件已通过真机验收。
