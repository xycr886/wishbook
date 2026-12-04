---
name: android-dev
description: 这个用户的安卓 App 开发约定。做安卓 App、打 APK、更新已安装的 App，或在安卓 App 里接入「用自己的 ChatGPT 账号登录并使用套餐内 AI 额度」（Sign in with ChatGPT）时使用。
---

# 安卓开发约定

## 一、更新已安装的 App

- **用户在真机上验证过的代码，原样移植，不要顺手「加强」**。要加东西就单独出一版，并说明哪些部分没有真机验证过

- **包名不变**：沿用原来的 `applicationId`，不要加 `applicationIdSuffix`（那样会装成另一个 App）
- **签名不变**：用原 APK 的签名密钥（本项目是 `keystore/wishbook.jks`，证书 SHA-256 以 `2faa8961` 开头）。签名一变，手机就拒绝覆盖安装
- **`versionCode` 只增不减**，并且要大于所有已经发出去的版本，诊断版、测试版也算在内
- 交付前用 `aapt2 dump badging` 核对包名和版本号，用 `apksigner verify --print-certs` 核对证书。三项都对上，才能说「可以直接覆盖安装，数据会保留」

## 二、在安卓 App 里用 ChatGPT 账号登录，并使用套餐内的 AI 额度

参考文档：https://developers.openai.com/siwc/token-sharing-open-source/sign-in
参考实现（已在用户手机上真机验证登录）：心愿簿仓库里的 `app/src/main/java/app/lavender/wishbook/ai/Auth.kt` 和 `Ai.kt`，以及诊断版 https://github.com/xycr886/wishbook/releases/tag/diagnostic-1.2.1

### 1. 用哪个流程

- 用 OpenAI 官方的 **Sign in with ChatGPT**，走「开源 / 本机运行应用」的 **ChatGPT plan usage** 流程。不用 API Key，也不经过自建服务器
- 用**系统浏览器**（`Intent.ACTION_VIEW`）或 **Chrome Custom Tabs** 打开授权页，让用户自己登录和授权。不要用 WebView，授权服务器会拒绝嵌入式网页

### 2. 注册和权限

- **首次登录**用 `client_id=dynamic_agent_client` 做动态注册，并带上 `agent_name_hint`（App 名，只在首次带）
- **每个安装**生成一个稳定、不透明的 `ext_agent_host_id`（比如 `urn:uuid:<UUIDv4>`），持久保存，以后每次都用同一个
- 回调 URL 里会带回 OpenAI 签发的 `client_id`，要保存下来，**以后登录复用这个 ID**，不再用 `dynamic_agent_client`。重新授权时可以带 `id_token_hint`
- `scope` 请求 `openid profile email offline_access resource.invoke chatgpt.tokens.use.direct`，`resource=https://api.openai.com/v1`
- **校验实际授予的权限**：令牌响应的 `scope` 里没有 `chatgpt.tokens.use.direct`，就说明账号不能用套餐额度（通常要 Plus 或 Pro），要明确告诉用户

### 3. 本机回调和安全

- **先在手机上启动 `127.0.0.1` 的回调监听，再打开浏览器**。优先用 1455 端口，被占用就用随机端口。地址必须写成 `127.0.0.1`，不能写 `localhost`
- 授权请求和换取令牌必须用**同一个** `redirect_uri`（同一个地址、同一个端口）
- 用 **PKCE S256**，每次都生成新的 `state`、`nonce` 和 `code_verifier`
- 校验 `state`。ID token 里带了 `nonce` 就和本次请求比对
- **教训（心愿簿 1.2.1）**：我在验证过的诊断版上自己加了严格的 ID token 校验（JWKS 签名、`aud`、`iss`、必须有 nonce），没上真机测，结果把已经能用的登录搞坏了。令牌是通过 TLS 直接从令牌端点拿到的，基础校验按诊断版来就够了。以后要加更严格的校验，先在真机上确认 OpenAI 实际返回的 claims，再改，而且失败时要显示具体是哪一项不对
- 令牌只存在应用私有存储（`SharedPreferences`，MODE_PRIVATE）里，并在备份规则里排除，不进系统云备份，也不进导出的数据。**不要把令牌写进日志**，也不要放进 URL
- 刷新令牌要串行，因为刷新令牌每次都会轮换。只有 `invalid_grant` 这类明确失效的错误才清除登录状态，临时网络错误要保留

### 4. 回调监听的坑（心愿簿 1.2 卡住的原因）

浏览器会预先建立几条**空连接**，一个字节都不发。如果监听器读这种连接时不设超时，就会一直卡在上面，真正的授权回调排在后面进不来。表现是：浏览器已经授权，用户甚至收到了 OpenAI 的授权邮件，App 却一直停在「等待浏览器」。

正确做法：
- **每条连接单独设置读取超时**（约 2 秒），并且**把 HTTP 请求头读完**（读到空行为止）再处理
- 空连接、不完整的连接、URL 编码不合法的请求，都直接丢掉，接着 `accept` 下一条
- `state` 不是本次登录的旧回调，回 400，然后继续等
- 整个等待过程有总时限（心愿簿用 5 分钟，因为用户可能要收邮件或做两步验证），超时就给出明确报错
- `GET /` 返回一个「回调监听正常」的页面，排查问题时用得上

### 4.5 后台冻结的坑（心愿簿 1.2.2 时好时坏的原因）

安卓 12+ 默认会冻结退到后台的 App 进程，和省电模式无关。冻结后本机端口还能完成 TCP 握手，但没人处理，浏览器跳回 127.0.0.1 时就**一直转圈**。用户切回 App 一下，进程解冻，登录又突然成功了。表现就是「随机能连上、随机连不上」。

正确做法：**从点登录开始到登录结束，开一个前台服务**（挂一条低优先级通知，类型 `dataSync`，声明 `FOREGROUND_SERVICE` 和 `FOREGROUND_SERVICE_DATA_SYNC` 权限），登录成功、失败或取消时都要停掉。通知点击后回到 App。心愿簿的实现见 `ai/LoginKeepAlive.kt`。

### 5. 界面上的状态

每一步都要让用户看到进行到哪了：
- 「等待浏览器回跳」
- 「已收到回调，正在换取凭证」（以及「正在校验登录信息」）
- 「已登录」
- 失败时显示**具体原因**，文字可以选中复制，方便用户发给开发者

**收到 OpenAI 的授权邮件不代表登录成功**，App 还得完成回调和令牌交换才算登录成功。

### 6. 调用 AI

- `POST https://api.openai.com/v1/responses`，带 `Authorization: Bearer <access_token>`，并且必须设 `store: false` 和 `stream: true`。只有收到 `response.completed` 才算成功
- 模型用 `GET /v1/models` 拿到的列表（只取 `visibility == "list"` 的），不要写死。这个用户默认要 **Terra 系列**，思考程度默认「中」
- 可选参数（比如 `reasoning`、`tool_choice`）如果被拒（`subscription_sharing_unsupported_capability`），去掉那个参数再试一次
- 错误码要翻译成中文提示：`usage_limit_exceeded` 是额度用完，`user_not_eligible` 是账号不能用套餐额度，`invalid_user` 或 401 要重新登录

### 7. 真机验收（两步都要过）

1. 在浏览器里授权后，**App 显示已登录**
2. 用套餐权限**成功发出一次最小的 Responses 请求**（比如让模型回复「OK」），并在界面上显示「AI 连接正常」

两步都在用户手机上通过，才能说功能可用。云端没有手机，只能说明哪些部分已经测过（单元测试、本机回调测试、签名核对），哪些还要用户在真机上确认。
