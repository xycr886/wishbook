---
name: publish-public-repo
description: 用户要把项目推到公开（或准备公开）的 GitHub 仓库时使用。把项目整理成一个完整、像样的开源项目：README、LICENSE、CHANGELOG、CI、Release，并确认没有密钥和个人信息。触发词：推到公开仓库、开源、发到 GitHub、给别人用、让人点星。
---

# 发布到公开仓库

用户说「推到公开仓库」时，目标不是只 `git push`，而是让陌生人点进来就能看懂、能装、能构建。按下面的清单做完再推。

## 1. 先排查不能公开的东西（最重要）

- 密钥、签名文件、令牌、`.env`、`local.properties`、`keystore.properties`、`*.jks`：加进 `.gitignore`，并用 `git ls-files` 确认没有被跟踪
- 用户的真实邮箱、姓名、住址等：不要出现在代码、文档、测试数据里
- 提交作者用 GitHub 的 noreply 邮箱：`<id>+<login>@users.noreply.github.com`（id 用 `gh api user --jq .id` 查）
- 测试数据和截图里只用虚构内容
- 签名密钥要单独交给用户保存（或放进仓库的 Actions Secrets），并提醒：丢了就没法覆盖升级

## 2. 必备文件

| 文件 | 内容 |
|---|---|
| `README.md` | 图标或标题、一句话介绍、徽章（CI / 平台 / 许可）、截图、功能列表、安装方法、构建方法、项目结构、关键设计取舍、隐私或联网说明、许可 |
| `LICENSE` | 没特别要求就用 MIT，版权人写 GitHub 用户名 |
| `CHANGELOG.md` | 按版本列出改动，最新的在上面 |
| `.gitignore` | 构建产物、IDE 文件、本地配置、密钥 |
| CI 工作流 | push / PR 时跑测试和构建；打 `v*` tag 时自动发 Release 并附上安装包 |
| `CLAUDE.md` | 给以后的开发会话看的：常用命令、代码约定 |

README 用用户的语言写（这个用户用简体中文）。截图缩到 540px 左右宽，放 `docs/screenshots/`。

## 3. 版本和 Release

- 版本号前后一致：构建配置、CHANGELOG、tag（`v1.2.0`）
- 能本地构建的话，先在本地跑一遍测试和打包，再推
- 第一次推送后打 tag，让 CI 发 Release；CI 跑不了时，用 `gh release create` 手动上传安装包

## 4. 推送

- **仓库由 Claude 自己创建，不要让用户先去建。** 用 `gh api user --jq .login` 确认当前连接的账号（这个用户用的是 `xycr886`），再用 `gh api user/repos -f name=<名字> -F private=true` 创建，然后用 add_repo（access: push）挂到会话上，在本地项目里 `git remote add origin` 后推送
- 如果建仓库失败，先重试一次、检查连接的是哪个账号，再把具体报错告诉用户；不要一上来就让用户去新建
- 默认分支用 `main`，提交信息写清楚
- 云端会话通常只能建私有仓库、不能发 Release、不能改可见性。遇到这些限制就把其余工作做完，最后一次性告诉用户剩下要点的地方（Settings → Danger Zone → Change visibility；Releases → Draft a new release）
- 推完把仓库链接、Release 链接和还需要用户自己做的事（改公开、配置 Secrets）一起告诉用户

## 5. 保持克制

用户偏好轻量的项目。整理成完整项目指的是文档和工程配套齐全，不是加功能。不要顺手加没被要求的特性、依赖或花哨的配置。
