# 「启悱」（QiFei）负面清单（NON_GOALS.md）

1. **禁止在闭关状态（`LOCKED`）暴露“直接看答案”按钮或接口**，严禁多模态摄入直接输出全文总结摘要。
2. **禁止将前置抓拍照片上传至任何云端服务**（包括 Firestore 或外部存储），抓拍仅保留于本地私有沙盒，达标即刻物理销毁。
3. **禁止使用 Google Play 创作者计划禁止的高危权限**：严禁声明 `BIND_ACCESSIBILITY_SERVICE`、`BIND_NOTIFICATION_LISTENER_SERVICE`、`READ_EXTERNAL_STORAGE` 或 `READ_MEDIA_IMAGES`。
4. **禁止匿名登录或降级模拟 AI**：认证仅使用 Google Sign-In（Jetpack Credential Manager），AI 推理统一经由 Firebase AI Logic 执行，禁止以硬编码假响应替代真实推理。
5. **禁止私自放宽 Firestore 安全规则或绕过验收测试**：所有用户数据严格按 `/users/{userId}` 隔离，BDD 核心状态机与规则分验收断言保持只读语义。
