<div align="center">

# StarggleAI

开源的**机器人对话训练**工程：以 agent 智能体架构与多路异步 LLM「导演链」为核心，为具名角色的对话机器人提供长线会话规划、剧情指导与状态对账能力，支持单角色会话与多角色会话室两种形态。

[English](README_EN.md) · 简体中文

![License](https://img.shields.io/badge/License-AGPL--3.0-blue)
![Platform](https://img.shields.io/badge/Platform-Android-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Language-Kotlin-7F52FF?logo=kotlin&logoColor=white)
![UI](https://img.shields.io/badge/UI-Jetpack%20Compose-4285F4?logo=jetpackcompose&logoColor=white)
![minSdk](https://img.shields.io/badge/minSdk-24-green)

</div>

## 界面速览

| 角色广场 | 会话列表 | 沉浸式对话 | 会话面板 | 个人中心 |
|:---:|:---:|:---:|:---:|:---:|
| <img src="docs/img/StarggleAndroid01.png" width="160"/> | <img src="docs/img/StarggleAndroid02.png" width="160"/> | <img src="docs/img/StarggleAndroid03.png" width="160"/> | <img src="docs/img/StarggleAndroid04.png" width="160"/> | <img src="docs/img/StarggleAndroid05.png" width="160"/> |

> 从左到右：**角色广场**（分类检索与推荐）→ **会话列表**（多会话一览）→ **沉浸式对话**（旁白/动作文本、流式回复、TTS 播放）→ **会话面板**（深度思考开关、角色编辑、聊天记录导入导出、回复长度建议）→ **个人中心**（本地模式与隐私说明、AI 模型管理、数据备份、语言切换）。

## 技术概览

- **架构**：MVVM（Jetpack Compose + Room + Retrofit），单 Activity 导航
- **数据库**：Room（31 张表 / 29 个 DAO）
- **网络**：Retrofit + OkHttp（SSE 流式 / REST 非流式）
- **本地能力**：向量嵌入记忆（embedding）、角色卡导入导出、TTS 语音合成

## 功能特性

### 对话形态

- **单角色会话**：流式回复、开场白编辑、建议回复、背景图、TTS、JSON 结构化输出、历史导入导出
- **多角色会话室**：多角色发言路由、旁白 Mark 系统（自动/手动）、场景切换、点击角色触发指定发言
- **冒险模式**：ReAct 循环 + 工具调用（search_world / search_role）、`[STATE]` 状态标记、后台多路异步链（摘要 / 角色快照 / 记忆索引 / 世界状态对账 / 导演弧线与剧情指导）

### 接入与内容

- **多厂商模型接入**：OpenAI 兼容端点自由配置，支持本地 Ollama；按用途分路的异步 LLM 路由（async1..15）
- **角色卡**：创建/编辑/克隆/导入导出，场景级人设与回复长度控制
- **国际化**：中文 / 英文，遵循系统语言设置

## 运行模式

| 模式 | 说明 | 默认 |
|---|---|---|
| 单机模式 | 模型端点由用户自行配置（云端 OpenAI 兼容 API 或本地 Ollama） | ✅ 默认 |
| 在线模式 | 连接 Starggle 云网关，模型由网关按用途路由 | 默认关闭，可在设置中开启 |

单机模式下提示词占位符在客户端展开；在线模式下原始占位符上送、由服务端展开（见 `StarggleGateway`）。

## 构建要求

- Android Studio（AGP 8.13+）
- JDK 17
- compileSdk 36 / minSdk 24 / targetSdk 36

```bash
./gradlew assembleDebug        # 或直接用 Android Studio 打开运行
./gradlew testDebugUnitTest    # 单元测试
```

首次构建会编译 `app/src/main/cpp/` 下的 NDK 模块，需安装 NDK（Android Studio 提示安装即可）。

## 项目结构

```
app/src/main/java/com/ai/stargglechat/
├── config/      # 通用配置（日志、服务端地址、开关）
├── data/        # dao / entity / appDatabase / migration / repository / service / util
├── embedding/   # 向量模型配置
├── native/      # NDK 模块的 Kotlin 封装
├── network/     # 网络层（Retrofit 客户端、LLM 适配、网关）
├── ui/          # *Screen.kt 与 *ViewModel.kt
├── MainActivity.kt
└── StarggleChatApp.kt   # Application：数据库初始化、依赖装配
```

## 文档导航

- [功能清单](starggle.md) — 全量功能盘点
- [APP 异步 LLM 核心业务说明](docs/APP异步LLM核心业务说明.md) — 15 路异步链路与路由设计
- [端侧语义向量模型说明](docs/EMBEDDING_MODEL.md) — EmbeddingGemma 模型卡

## Native 层说明

`app/src/main/cpp/` 含历史安全加固设施（反调试、运行环境检测、完整性校验、提示词加密）。开源发布需知：

- **反调试监控仅在 release 构建（非 debuggable）下启动**；检测到调试器 attach 时进程会自杀。debug 构建完全不受影响，Java/Kotlin 层可正常断点调试，但 native 层调试会因 ptrace 自占无法 attach。
- **运行环境检测**（模拟器/Root/Xposed）仅返回位掩码并打日志，不拦截、不降级。
- **完整性校验**的期望值为哨兵（全零），默认跳过校验，自构建不会误报。
- **提示词加密**（`prompt_blobs.h` + native 解密）定位为防篡改混淆：密钥与解密逻辑均随源码公开，**不构成保密措施**，仅为保持与维护者构建产物行为一致而保留。
- 若你 fork 本项目，可以按需移除整个 native 安全模块（同步删除 `CMakeLists.txt` 对应源文件与 `StarggleChatApp` 中的启动调用即可，Kotlin 层对该模块的引用集中在 `com.ai.stargglechat.native` 包）。

## 贡献

欢迎 issue 与 PR，见 [CONTRIBUTING.md](CONTRIBUTING.md)。

## 许可证

本项目以 [GNU Affero General Public License v3.0](LICENSE)（AGPL-3.0）发布。

**商标条款**：AGPL-3.0 第 7 条不授予商标权——"Starggle" 名称及相关服务标识归本项目维护者所有。基于本项目的衍生作品分发时须使用可区分的名称与品牌。
