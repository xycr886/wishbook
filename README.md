<div align="center">

<img src="docs/icon.svg" width="96" alt="心愿簿图标">

# 心愿簿 Wishbook

**轻量的安卓愿望清单 + 每月购物预算**

把想买的东西记下来，排进每个月的预算里；贵的就分几个月攒。<br>
可选登录 ChatGPT，让 AI 按预算帮你把所有心愿排一遍。

[![Android CI](https://github.com/xycr886/wishbook/actions/workflows/android.yml/badge.svg)](https://github.com/xycr886/wishbook/actions/workflows/android.yml)
![minSdk](https://img.shields.io/badge/Android-8.0%2B-7B66C4)
![APK](https://img.shields.io/badge/APK-~1.2%20MB-B7A3E8)
[![License: MIT](https://img.shields.io/badge/License-MIT-C0729E)](LICENSE)

[下载最新版 APK（1.2.1 登录诊断版）](https://github.com/xycr886/wishbook/releases/download/diagnostic-1.2.1/wishbook-1.2.1-diagnostic.apk) · [发布说明](https://github.com/xycr886/wishbook/releases/tag/diagnostic-1.2.1)

</div>

<p align="center">
  <img src="docs/screenshots/home.png" width="23%" alt="本月">
  <img src="docs/screenshots/list.png" width="23%" alt="心愿清单">
  <img src="docs/screenshots/ai.png" width="23%" alt="AI 建议">
  <img src="docs/screenshots/dark.png" width="23%" alt="深色模式">
</p>

## 功能

- **心愿清单**：名称、价格、分类、备注、链接，标记「特别想要」或「普通」
- **每月预算**：设一个默认额度，每个月也能单独改；显示已花、计划中和剩余
- **分期攒钱**：贵的东西分 N 个月，每月点「存好了」，最后一期点「买了」
- **确认才算花钱**：只有点过「存好了」或「买了」的钱才计入「已花」；买的时候可以改实际价格，差额记在购买的那个月
- **结余结转**（可选）：没花完的钱留到下个月，超支也从下个月扣
- **多货币**：日元 / 人民币 / 美元。每件物品用自己的货币标价，按离线汇率换算进记账货币；汇率可以手动改
- **AI 安排**（可选）：用 ChatGPT 账号登录后，AI 会按预算给出每件心愿的安排方案，**你看过预览、点了「全部应用」才会改，还能一键撤销**
- **本地存储 + JSON 备份**：数据只在你手机上，可以导出和导入
- **单手友好**：常用按钮都在屏幕下半部分，左右滑动切换月份；支持深色模式

## 安装

下载 [心愿簿 1.2.1 登录诊断版 APK](https://github.com/xycr886/wishbook/releases/download/diagnostic-1.2.1/wishbook-1.2.1-diagnostic.apk)，在安卓手机上打开安装。诊断版作为独立应用安装，可以与原版并存。

其他版本见 [Releases](https://github.com/xycr886/wishbook/releases)。

需要 Android 8.0 或以上。

## AI 安排是怎么工作的

心愿簿使用 OpenAI 官方的 [Sign in with ChatGPT](https://developers.openai.com/siwc/token-sharing-open-source)（开源 / 本地应用的直连方式）：

1. 在「设置 → AI 助手」点「使用 ChatGPT 登录」，系统浏览器会打开 OpenAI 的登录页
2. 登录后浏览器跳回手机本机的临时地址 `127.0.0.1`，App 用 PKCE 换取令牌。**没有任何中间服务器**
3. 之后的 AI 请求直接发给 `api.openai.com`，消耗的是你 ChatGPT 套餐（Plus / Pro）的额度，不需要 API Key，也不另外收费

几点说明：

- 模型和思考程度可以在设置里选，默认用 Terra 系列，思考程度为「中」
- 发给 AI 的只有心愿清单、每月预算和花费，不包含任何账号信息
- 登录令牌保存在 App 私有存储里，不会出现在导出的备份里，也不参与系统云备份
- 「Sign in with ChatGPT」的套餐额度功能目前还在 OpenAI 的试用阶段，行为可能会有变化
- 不登录也完全可以用，只是没有 AI 安排。除了 AI 之外的所有功能都不联网

## 构建

需要 JDK 17 和 Android SDK（platform 35）。

```bash
git clone https://github.com/xycr886/wishbook.git
cd wishbook
echo "sdk.dir=/path/to/android-sdk" > local.properties

./gradlew testDebugUnitTest   # 单元测试 + 截图测试（Robolectric）
./gradlew assembleRelease     # 输出 app/build/outputs/apk/release/app-release.apk
```

没有 `keystore.properties` 时，release 包会用 debug 密钥签名，自己装着用没问题。要用自己的密钥签名，在根目录放一个 `keystore.properties`：

```properties
storeFile=keystore/wishbook.jks
storePassword=...
keyAlias=wishbook
keyPassword=...
```

## 项目结构

```
app/src/main/java/app/lavender/wishbook/
├── data/
│   ├── Model.kt      数据模型和全部记账逻辑（纯函数）
│   └── Store.kt      单个 JSON 文件的原子读写、备份导入导出
├── ai/
│   ├── Auth.kt       Sign in with ChatGPT：本机回调 + PKCE + 令牌刷新
│   ├── Planner.kt    给 AI 的数据快照、工具定义、解析和应用建议（纯函数）
│   ├── Ai.kt         AI 状态：登录、模型列表、流式请求
│   └── Net.kt        HTTP 工具和错误信息翻译
└── ui/               Jetpack Compose 界面
```

设计上的几个取舍：

- **一个分配表统一「放进某个月」和「分期攒钱」**：放进某个月是一条分配，分 N 期就是 N 条
- **金额一律用最小单位的整数**（日元 = 1 元，人民币 / 美元 = 1 分），不用浮点数
- **不用数据库**：数据量很小，内存里是一个不可变对象，每次修改原子写回一个 JSON 文件，备份格式和存储格式相同
- **依赖尽量少**：只有 Compose、Material 3 和 kotlinx.serialization，网络请求用系统自带的 `HttpURLConnection`

## 备份格式

导出的 JSON 大致是这样（`schemaVersion` 用于以后升级格式）：

```json
{
  "schemaVersion": 2,
  "settings": { "currency": "JPY", "jpyPerCny": 24.1, "jpyPerUsd": 160.8, "defaultBudget": 30000, "carryOver": false },
  "categories": [{ "id": 1, "name": "服饰", "color": 0 }],
  "items": [{ "id": 100, "name": "相机", "price": 128000, "currency": "JPY", "priority": 0, "status": "WANT" }],
  "budgets": [{ "month": 202612, "amount": 50000 }],
  "allocations": [{ "id": 101, "itemId": 100, "month": 202612, "amount": 32000, "done": true }]
}
```

## 许可

[MIT](LICENSE)
