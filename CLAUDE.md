# 心愿簿 Wishbook — 开发说明

安卓 App，Kotlin + Jetpack Compose，单模块 `app/`。

## 常用命令

- 单元测试 + 截图测试：`./gradlew testDebugUnitTest`（截图输出到 `app/build/shots/`）
- 打包：`./gradlew assembleRelease`

## 约定

- 金额一律用最小单位的 `Long`（日元 1、人民币/美元 0.01），不要用浮点数存钱
- 记账逻辑都放在 `data/Model.kt` 的纯函数里，并在 `LogicTest` / `CurrencyTest` 里补测试
- AI 相关的请求构造和解析放在 `ai/Planner.kt`（安排）和 `ai/Chat.kt`（对话），都是纯函数，在 `PlannerTest` / `ChatTest` 里测试
- 对话记录存在 `chats.json`（`data/Chat.kt` 的 `ChatStore`），不进导出、不进系统备份
- 尽量不加新依赖；这个项目刻意保持轻量，加功能前先想想能不能不加
- 改了数据格式要升 `AppData.SCHEMA_VERSION`，并保证旧备份能导入
- `keystore/`、`keystore.properties`、`local.properties` 不能提交
- 发新版：包名不变、用原签名、`versionCode` 递增（诊断版用过 4，1.2.1 是 5，1.2.2 是 6，1.2.3 是 7，1.3.0 是 8，1.4.0 是 9，1.4.1 是 10，1.5.0 是 11），详见 `.claude/skills/android-dev`
