# 「启悱」（QiFei）核心工程契约（SPEC.md）

## 1. 苏格拉底硬状态机（SocraticState）
状态必须严格按枚举流转，禁止在 `LOCKED` 态暴露答案：
`LOCKED` → `ASSESSING_EFFORT` → `HINT_L1` → `HINT_L2` → `HINT_L3` → `FEYNMAN_POLISH` → `COMPLETED`

- 诚意度门槛：敷衍输入（如“不会”“不知道”或字数/逻辑密度不达标）退回当前状态，禁止解锁提示。
- 熔断机制：同一层级失败 ≥ 3 次或 AI 检测到明显焦躁情绪，触发熔断安抚与平滑降级建议。
- 延迟重炼：动用 L3 提示或熔断查看的题目自动标记 `unripeFruit = true`，安排 3 天/7 天变式重炼。
- 火种余温：每连续达标 5 天积累 1 颗 `emberCount`，偶发缺席自动消耗保连胜；累计思考时长与顿悟总数只增不减。

## 2. 规则分账本与阴暗潮湿态兜底（PunishmentPolicy）
- 规则分 `ruleScore` 范围 `[0, 200]`，默认阈值 `punishmentThreshold = 60`。
- 当 `ruleScore < punishmentThreshold` 时：
  - `themeState` 必须强制切换为 `DAMP_DARK`
  - `backgroundPolicy` 默认返回 `FRONT_CAMERA_SNAP`（可切换 `FRONT_CAMERA_LIVE`）
  - `danmakuLevel` 激活 `MOCKERY_LEVEL_1`（分差 ≤ 15）或 `MOCKERY_LEVEL_2`（分差 > 15）
- 两大硬保护阀：
  1. 隐私红线：前置抓拍仅存应用本地加密沙盒，严禁上传云端，规则分恢复安全线即物理销毁。
  2. 清洗进度条：顶部显性展示距驱散霉斑还差 `+X` 分及可执行出口。

## 3. 虚拟宠物「墨灵」规则
- 健康度与规则分强绑定；连续偷懒 3 天留纸条出走（`petRunaway = true`）；连续达标 2 天找回。

## 4. 动态目标校准三段式减压阀
- 并行活跃习惯超过 3 个时自动拦截引导至 `BENCH_POOL`（候补池）。
- 7 天或连续 3 次失败且完成率 < 40% 时触发目标诊断（砍规模 / 挪基线 / 缩数量）。
- 降阶后连续 14 天完成率 > 85% 时建议棘轮爬坡（约 +20%）。
