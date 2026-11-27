# StarggleChat App 功能清单

> 统计目录: `app/src/main/java/com/ai/stargglechat/`
> 统计日期: 2026-07-06

---

## 一、App 概览

StarggleChat 是一款**多角色 AI 角色扮演聊天应用**，支持 1v1 角色对话、多人房间群聊、多 AI 厂商模型切换、TTS 语音合成、本地向量嵌入、角色卡导入导出等功能。

- **架构**: MVVM (Jetpack Compose + Room + Retrofit)
- **数据库**: Room (v5, 31 张表, 29 个 DAO)
- **网络**: Retrofit + OkHttp (SSE 流式 / REST 非流式)
- **单 Activity 架构**: MainActivity 统一管理所有页面导航

---

## 二、UI 页面总览 (8 个页面)

### 1. AIItemScreen — 首页/探索页
- **角色广场** (RoleExploreScreen): 浏览和搜索公开角色卡
- **房间广场** (RoomExploreScreen): 浏览和搜索公开群聊房间
- **我的消息** (MyChatsScreen): 个人角色/房间聊天历史列表
- **我的资产** (PersonalItemsScreen): 管理个人拥有的角色和房间
- 登录/注册对话框 (AuthDialog)

### 2. ChatScreen — 1v1 角色聊天页
- 消息列表（用户/AI 气泡）
- AI 流式回复实时展示
- 开场白展示（可编辑）
- 输入栏 + 发送按钮
- 建议回复面板
- 长按菜单：编辑、撤回、重新生成、导出角色卡、导出/导入历史
- 背景图片切换
- TTS 语音播放
- JSON 结构化输出（角色行为/对话分离）

### 3. AIListScreen — 角色编辑页
- 角色卡字段编辑（名称、性别、年龄、自定义内容、对话场景、开场白）
- 场景创建/管理/克隆
- TTS 语音测试
- 头像上传
- 场景类型设置（公开/私有）
- 场景级回复长度控制

### 4. AIRoomScreen — 群聊房间页
- 多角色消息列表（头像标识发言人）
- 点击角色头像触发指定角色发言
- 流式房间回复
- 旁白Mark系统（自动/手动触发，半透明样式）
- 场景切换、背景图片
- （普通模式）AI 路由决定谁发言（含旁白角色路由）
- JSON 结构化输出模式
- 冒险模式agent智能体架构
  - **ReAct 循环（2 轮，代码控制 `while (round < 2)`）**
  - **第 1 轮**：流式调用 + tools（search_world/search_role）
    - 模型返回 content → `StreamingAdventureEmitter` 实时清洗 emit，边流式输出边执行 [STATE] 标记 → 直接返回
    - 模型返回 tool_calls → 执行工具 → 结果回填 messages → 进入第 2 轮
  - **第 2 轮**：流式调用，**无 tools（`JSONArray()`）**，强制模型输出正文
    - `StreamingAdventureEmitter` 处理 <think> 剥离、[STATE] 标记执行、角色名前缀剥离、标点清洗
    - 第 1 轮直接出正文时不进入此轮（单轮完成）
  - **Phase 6.5**：后台异步（`serviceScope.launch`，不阻塞主流程）
    - 三路并行 LLM 调用（coroutineScope）：
      - A: `extractSummaryBranches` → 摘要 + 分支方向 + 剧情细纲 + 剧情预告
      - B: `extractCharacterSnapshot` → 所有角色即时状态快照
      - C: `extractMemoryIndex` → 交互NPC + 伏笔 + NPC记忆 + 关键语义片段
    - 并行于 A+B+C：D: `reconcileWorldState` → 7类状态兜底对账
    - 串行：RAG 向量化 → NPC 对账(E) → NPC 记忆持久化(F) → NPC 记忆入 RAG 索引(G)
    - 首轮额外：6.5c `extractWorldFoundation` → 主线任务注册 + 资产对账 + 开场白 NPC
  
### 5. AIRoomItemScreen — 房间创建/编辑页
- 房间卡编辑（名称、内容、开场白、场景类型）
- 头像上传、场景创建/克隆、房间删除

### 6. AIRoomRoleSettingScreen — 房间成员管理
- 可选角色列表
- 已选成员管理
- 角色搜索（防抖）、添加/移除成员

### 7. AIUserScreen — 用户设置页
- 用户信息展示/编辑（头像、名称、基本信息）
- 系统设定（角色扮演指令）
- 强制设定（Compulsory Settings）
- 回复长度限制
- 角色卡导入
- 登出

### 8. AIModelManageScreen + AICompanyScreen — 模型/厂商管理
- 厂商（Provider）列表管理
- 文本模型管理 (ai_model_type=0)
- TTS/语音模型管理 (ai_model_type=2)
- 模型激活/停用
- 厂商增删改查（URL、API Key，支持掩码显示）

---

## 三、核心功能模块

### 1. AI 聊天 — 流式 & 非流式

| 服务 | 文件 | 说明 |
|------|------|------|
| CallModelStreamService | `network/service/CallModelStreamService.kt` | 多厂商流式 SSE 调用 |
| DeepSeekService | `network/service/DeepSeekService.kt` | 非流式 REST 调用（用于摘要和建议） |
| ChatStreamService | `data/service/ChatStreamService.kt` | 聊天流式核心编排 |
| RoomAdventureCallService | `network/service/RoomAdventureCallService.kt` | 冒险模式 API 调用（流式+非流式、tool_calls 解析、messages 操作、三路异步提取） |
| ChatCompletionUrlBuilder | `network/service/ChatCompletionUrlBuilder.kt` | 多厂商 URL 构建器 |

支持的 AI 厂商（9 家）：
- **Claude** (Anthropic) — 支持 thinking mode
- **GPT** (OpenAI) — 支持 JSON 结构化输出
- **DeepSeek** — 支持 thinking mode / 关闭思考模式
- **Grok** (xAI) — 支持 JSON 结构化输出
- **Gemini** (Google) — 原生 + OpenAI 兼容层两种模式
- **Qwen** (通义千问 / Aliyun) — 支持关闭思考模式
- **Ollama** (本地部署)
- **StarggleAPI** — 自建 API，支持 JSON 结构化输出
- **OpenRouter** — 支持 JSON 结构化输出

### 2. 多角色房间群聊

| 服务 | 说明 |
|------|------|
| RoomAIService | 多角色对话编排，AI 路由决定下一位发言者，支持旁白路由 |
| AIRoomViewModel | 房间会话管理、场景切换、消息加载 |
| RoomMemberRepository | 房间成员管理 |

聊天模式：
- **Mode 0**: 常规文本模式
- **Mode 2**: JSON 结构化输出模式（角色行为/对话分离，支持旁白自动化）

### 3. 旁白Mark系统 (Narrator System)

- 旁白Mark角色 (roleId=999)：作为特殊房间成员，自动描述场景氛围、角色心理活动
- 自动触发：剧情陷入僵滞或高潮时自动插入旁白Mark
- 半透明气泡样式与透明度区分展示
- 旁白Mark专属提示词优化
- 实现在 `RoomAIService`、`PromptBuilder`

### 4. JSON 结构化输出

- 角色回复分为 `action`（行为描述）、`dialogue`（对话内容）、`think`（内心想法）字段
- 支持厂商：GPT、Grok、DeepSeek、StarggleAPI、OpenRouter
- JSON 格式校验与修复 (`DealJsonSchema`)
- 单人模式和房间模式均支持
- 特殊标签解析（`<tag>` 格式兼容）

### 5. 对话记忆 & 精炼 (Memory Refinement)

| 服务 | 说明 |
|------|------|
| RoleContentSummaryService | 异步对话精炼，三种模式：Mode 1 - 基于历史更新用户感知，Mode 2 - 感知转第一人称，Mode 3 - 重试失败摘要 |
| ChatSummaryInfoEntity | 精炼状态追踪 (0=待处理, 1=已完成, 2=进行中) |

### 6. TTS 语音合成 (Text-to-Speech)

| 服务 | 文件 | 说明 |
|------|------|------|
| TTSManager | `network/service/tts/TTSManager.kt` | TTS 总调度，文件缓存（MD5 hash） |
| BaseTTSService | `.../tts/BaseTTSService.kt` | TTS 服务抽象基类 |
| AliyunTTSService | `.../tts/AliyunTTSService.kt` | 阿里云 CosyVoice 多模态 TTS |
| EdgeTTSService | `.../tts/EdgeTTSService.kt` | 微软 Edge TTS（免费代理，中文神经语音） |
| MiMoTTSService | `.../tts/MiMoTTSService.kt` | 小米 MIMO TTS v2 |

### 7. 角色卡导入/导出

- 导出：生成 PNG 格式角色卡（兼容 SillyTavern/Chub 格式）
- 导入：解析 PNG 角色卡元数据
- 实现在 `CharacterCardService`

### 8. 聊天记录导入/导出

- 格式：JSON
- 支持对话历史 + 角色感知记忆
- 实现在 `CharacterHistoryService`

### 9. 建议回复 (Suggested Replies)

- AI 自动生成用户可选回复
- 支持重新生成
- 实现: `UserPossibleDialogueService`, `UserPossibleDialogueEntity`

### 10. 消息操作

- **编辑**: 修改已发送消息（开场白或历史消息）
- **撤回**: 撤销用户/AI 消息（room 中支持撤回整个 chat_no 批次）
- **重新生成**: 重新获取 AI 回复
- 实现: `ChatDealService`

### 11. 用户认证

- 本地账号注册/登录（login_id + 密码）
- 支持手机号、邮箱注册
- 新用户自动创建 9 个默认 AI 厂商（OpenAI, Claude, Gemini, Grok, DeepSeek, OpenRouter, Aliyun, SiliconFlow, MIMO）
- 实现: `AuthService`

### 12. 本地向量嵌入 (Embedding)

- **EmbeddingService**: 使用 TensorFlow Lite 加载 Gemma-300M 模型（256 token / 768 维）
- **SentencePieceTokenizer**: 纯 Kotlin 实现的 SentencePiece Unigram 分词器
- **EmotionVectorData**: 15 种情绪类型，约 450 条情绪描述模板
- **EmotionVectorInitializer**: 初始化情绪向量库（批量生成 450+ 条向量）
- **向量相似度**: 余弦相似度计算，用于深度记忆检索
- 状态：当前代码中被注释/禁用

### 13. 提示词工程 (Prompt Engineering)

- 实现在 `PromptBuilder`: 系统提示词构建（含角色扮演、小说创作两种风格），角色行为一致性提示词（独立人格、拒绝与引导），DeepSeek 专属规则，对话上下文构建，精炼触发逻辑，旁白提示词，说书人模式 (`setDarkCatData`)
- 实现在 `AiUtils`: 历史构建，Token 估算，文本截断
- 实现在 `DealJsonSchema`: JSON Schema 生成与校验修复

### 14. 其他功能

- **场景克隆**: 复制现有场景创建新场景
- **标签系统**: 角色/房间标签列表 (tagList)
- **回复长度控制**: 场景级别和全局级别的回复长度限制
- **错误上报**: 异常信息自动上传服务器
- **角色路由容错**: 路由决策失败时的回退机制

---

## 四、数据库表 (31 张)

### 核心表 (19 张)

| # | 表名 | 说明 |
|---|------|------|
| 1 | `ai_model_info` | AI 模型配置（模型名、类型、思考模式、流式等） |
| 2 | `ai_switch` | 功能开关 (key/value) |
| 3 | `chat_summary_info` | 聊天摘要精炼追踪 |
| 4 | `company_info` | AI 厂商信息（名称、URL、API Key） |
| 5 | `embedding_vector` | 存储的嵌入向量 (计划/遗留) |
| 6 | `emotion_vector_info` | 预计算情绪向量 (768维, 15类) |
| 7 | `role_card` | 角色卡定义 |
| 8 | `role_card_scene` | 角色场景变体（每个角色可有多个场景，含回复长度控制） |
| 9 | `role_tts_voice` | 角色 TTS 语音分配 |
| 10 | `room_card` | 房间卡定义 |
| 11 | `room_card_scene` | 房间场景变体 |
| 12 | `room_dialogue_history` | 房间聊天消息记录（含 chat_no、playerSnapshot、summaryContent、foreshadowing 等字段） |
| 13 | `room_dialogue_history_summary` | 房间对话摘要 |
| 14 | `room_members` | 房间成员关联 |
| 15 | `tts_task` | TTS 合成任务缓存 |
| 16 | `user_dialogue_history` | 1v1 聊天消息记录（含向量嵌入字段） |
| 17 | `user_dialogue_history_summary` | 1v1 对话摘要 |
| 18 | `user_info` | 用户账号信息 |
| 19 | `user_possible_dialogue` | 建议回复 |

### 冒险模式表 (12 张)

| # | 表名 | 说明 |
|---|------|------|
| 20 | `room_map` | 世界地图定义（地图名、等级、描述、父子关系） |
| 21 | `room_map_power` | 力量体系（技能/等级体系，含描述、获取方式） |
| 22 | `room_map_monster` | 怪物模板（名称、类型、等级、掉落、状态） |
| 23 | `room_map_item` | 世界道具定义（名称、描述、获取方式） |
| 24 | `room_map_equip` | 世界装备定义（名称、描述、获取方式） |
| 25 | `room_map_role_info` | NPC 档案（名称、设定、态度、印象、关系、代号、记忆等） |
| 26 | `room_map_role_memory` | NPC 交互记忆（按 historyId 索引，滑动窗口展示） |
| 27 | `room_rag_index` | 多粒度 RAG 索引（类型、实体标签、向量、时间衰减） |
| 28 | `room_role_task` | 冒险任务（主线/支线，发布者、状态、完成条件） |
| 29 | `room_member_scene_data` | 房间成员场景数据（AI 配角道具/装备/能力配置） |
| 30 | `room_adventure_snapshot` | 冒险回合快照（资产/状态完整备份，支持撤回） |
| 31 | `room_monster_scene_state` | 怪物场景状态（scene 级覆盖模板状态，CoW 模式） |

---

## 五、数据层架构

### Repository (30 个)

| Repository | 对应实体 |
|------------|----------|
| AiModelInfoRepository | AiModelInfoEntity |
| AiSwitchRepository | AiSwitchEntity |
| ChatSummaryInfoRepository | ChatSummaryInfoEntity |
| CompanyInfoRepository | CompanyInfoEntity |
| EmotionVectorInfoRepository | EmotionVectorInfoEntity |
| RoleCardRepository | RoleCardEntity |
| RoleCardSceneRepository | RoleCardSceneEntity |
| RoleTTSVoiceRepository | RoleTTSVoiceEntity |
| RoomCardRepository | RoomCardEntity |
| RoomCardSceneRepository | RoomCardSceneEntity |
| RoomDialogueHistoryRepository | RoomDialogueHistoryEntity |
| RoomDialogueHistorySummaryRepository | RoomDialogueHistorySummaryEntity |
| RoomMemberRepository | RoomMemberEntity |
| TTSTaskRepository | TTSTaskEntity |
| UserDialogueHistoryRepository | UserDialogueHistoryEntity |
| UserDialogueHistorySummaryRepository | UserDialogueHistorySummaryEntity |
| UserInfoRepository | UserInfoEntity |
| UserPossibleDialogueRepository | UserPossibleDialogueEntity |
| RoomAdventureSnapshotRepository | RoomAdventureSnapshotEntity |
| RoomMapRepository | RoomMapEntity |
| RoomMapPowerRepository | RoomMapPowerEntity |
| RoomMapMonsterRepository | RoomMapMonsterEntity |
| RoomMapItemRepository | RoomMapItemEntity |
| RoomMapEquipRepository | RoomMapEquipEntity |
| RoomMapRoleInfoRepository | RoomMapRoleInfoEntity |
| RoomMapRoleMemoryRepository | RoomMapRoleMemoryEntity |
| RoomRagIndexRepository | RoomRagIndexEntity |
| RoomRoleTaskRepository | RoomRoleTaskEntity |
| RoomMemberSceneDataRepository | RoomMemberSceneDataEntity |
| RoomMonsterSceneStateRepository | RoomMonsterSceneStateEntity |

### Service (21 个)

| Service | 职责 |
|---------|------|
| AiModelInfoService | 模型 CRUD + 激活管理 |
| AuthService | 登录注册认证 |
| AvatarService | 头像上传缓存 |
| CharacterCardService | 角色卡 PNG 导入导出 |
| CharacterHistoryService | 聊天记录导入导出 |
| ChatDealService | 消息编辑/撤回 |
| ChatStreamService | 聊天流式核心编排（含 JSON 模式） |
| ChatTTSService | TTS 合成编排 |
| CompanyManageService | 厂商管理 |
| RoleBackgroundImgService | 角色背景图管理 |
| RoleCardSceneService | 角色场景管理（含克隆） |
| RoleCardService | 角色 CRUD |
| RoomCardSceneService | 房间场景管理（含克隆） |
| RoomCardService | 房间 CRUD |
| RoomRoleSettingsService | 房间成员角色配置 |
| UserDialogueHistoryService | 对话历史管理 |
| UserInfoService | 用户信息管理 |
| UserPossibleDialogueService | 建议回复生成 |
| **AdventureAgentService** | 冒险模式 ReAct Agent 核心编排（2轮API循环 + Phase 6.5异步） |
| **RoomAdventureService** | 冒险世界状态管理（NPC/地图/怪物/道具/装备/任务 CRUD + STATE 标记执行） |
| **AdventureSyncService** | 冒险数据同步 |

---

## 六、网络 API (50+ 端点)

`ApiService.kt` 定义了 50+ 个 Retrofit 接口，按域分组：

| 域 | 端点示例 | 说明 |
|----|----------|------|
| 用户 | getUserInfo, updateUserInfo | 用户信息 CRUD |
| 认证 | verifyPassword, register | 登录注册 |
| 角色卡 | getRoleCard, saveData, deleteRoleCard, getAllCharacter, searchRoleCardList | 角色卡管理 |
| 角色场景 | getScene, saveScene, deleteScene | 场景管理 |
| 房间 | getRoomInfo, searchRoomCardList, getRoomMembers, getRoomStart, sendToRoom, getRoomHistory | 房间群聊 |
| 对话 | getHistory, sendMessagePre, updateMessage, getCancel, regeneratePre | 聊天消息 |
| 角色卡文件 | generatePNG, importCharacterCard | PNG 导入导出 |
| 聊天记录 | exportDialogueHistory, importDialogueHistory | 历史导入导出 |
| 背景图 | getRoleBackgroundImg, uploadBackgroundImage | 背景图片 |
| 头像 | uploadAvatar, uploadRoleAvatar | 头像上传 |
| TTS | synthesizeSpeech | 语音合成 |
| 模型管理 | getCompanyList, getModelList, saveOrUpdateModel, deleteModel | 模型/厂商管理 |
| 建议 | getUserPossibleDialogue, reGetUserPossibleDialogue | 建议回复 |
| 错误上报 | uploadErrorLog | 异常日志上传 |

---

## 七、工具类

| 文件 | 说明 |
|------|------|
| `AppLogger.kt` | 日志工具（自动分段超长日志） |
| `AiUtils.kt` | 对话历史构建、Token 估算、文本截断 |
| `DataTool.kt` | 字符串工具、模板替换 `{{user}}`/`{{char}}`、蛇形转驼峰、特殊标签解析 |
| `DealJsonSchema.kt` | JSON Schema 生成、JSON 格式校验与修复 |
| `DatabaseUtils.kt` | SQLite 正则/LIKE 构建、关键词清理 |
| `PromptBuilder.kt` | 提示词工程（系统提示词、角色行为一致性、旁白、说书人模式） |
| `AgentPromptBuilder.kt` | 冒险模式提示词工程（ReAct system prompt、tools、STATE 标记模式、turn context） |
| `GenrePromptConfig.kt` | 冒险模式流派配置（剧情细纲模板、爽点类型、实力体系） |
| `SnowflakeIDGenerator.kt` | 分布式雪花 ID 生成器 |
| `ImagePathResolver.kt` | 本地图片路径解析 |
| `SentencePieceTokenizer.kt` | 纯 Kotlin SentencePiece 分词器 |
| `EmotionVectorData.kt` | 15 类情绪词库 (450+ 条目) |
| `StreamingAdventureEmitter.kt` | SSE 流式文本处理（<think> 剥离、[STATE] 执行、前缀剥离、OOM 保护） |
| `PlayerStateCache.kt` | 玩家状态内存缓存（从 playerSnapshot 序列化/反序列化） |

---

## 八、ViewModel 总览 (9 个)

| ViewModel | 页面 | 核心职责 |
|-----------|------|----------|
| AIItemViewModel | 首页/探索 | 标签页状态、角色/房间列表、登录流程、角色卡导入 |
| ChatViewModel | 1v1 聊天 | 聊天会话全生命周期、流式接收、消息操作、TTS、记忆精炼、JSON 解析 |
| AIListViewModel | 角色编辑 | 角色卡数据、场景管理/克隆、头像上传、TTS 测试、导出 |
| AIRoomViewModel | 房间群聊 | 房间数据、消息发送、AI 路由、旁白控制、场景管理、分页加载 |
| AIRoomItemViewModel | 房间编辑 | 房间卡字段、头像、场景、删除 |
| AIRoomRoleSettingViewModel | 成员管理 | 角色列表、搜索、成员添加/移除 |
| AIUserViewModel | 用户设置 | 用户信息、系统设定、强制设定、头像、登出 |
| AIModelManageViewModel | 模型管理 | 厂商/模型列表、激活切换、模型 CRUD、TTS 测试 |
| AICompanyViewModel | 厂商管理 | 厂商增删改查、API Key 掩码 |

---

## 九、目录文件统计

| 目录 | 说明 |
|------|------|
| `config/` | 日志工具 (1 文件) |
| `data/local/entity/` | 数据库实体 (19 文件) |
| `data/local/dao/` | 数据访问对象 (17 文件) |
| `data/local/` | AppDatabase + Migrations |
| `data/model/` | 数据模型 (12 文件) |
| `data/repository/` | 仓库层 (18 文件 + 1 基类) |
| `data/service/` | 业务服务层 (18 文件) |
| `data/util/` | 工具类 (6 文件) |
| `network/` | RetrofitClient + ApiService (2 文件) |
| `network/service/` | 网络服务 (8 文件) |
| `network/service/tts/` | TTS 服务 (5 文件) |
| `embedding/` | 向量嵌入 (4 文件) |
| `ui/theme/` | Material3 主题 (3 文件) |
| `ui/common/` | 通用组件 (1 文件) |
| `ui/util/` | 图片路径工具 (1 文件) |
| `ui/webview/` | WebView Fragment (1 文件) |
| `ui/aiitem/` | 首页及其子页面 (7 文件) |
| `ui/chat/` | 1v1 聊天 (4 文件) |
| `ui/ailist/` | 角色编辑 (2 文件) |
| `ui/airoom/` | 房间群聊 (6 文件) |
| `ui/aiuser/` | 用户设置 (2 文件) |
| `ui/modelmanage/` | 模型管理 (2 文件) |
| `ui/company/` | 厂商管理 (2 文件) |
| 根目录 | MainActivity + Application |

---

## 十、冒险模式架构要点

### ReAct 循环（2 轮，非 3 轮）

```
第 1 轮 API（带 tools）
  ├─ 模型出 content → StreamingAdventureEmitter 实时 emit → 结束（单轮完成）
  └─ 模型出 tool_calls → 执行工具 → 进入第 2 轮
第 2 轮 API（tools=空 JSONArray，强制正文）
  └─ StreamingAdventureEmitter 流式处理 → 结束

Phase 6.5（后台异步，serviceScope.launch）
  ├─ coroutineScope { A: 摘要+分支+细纲 || B: 角色快照 || C: 记忆索引 }
  ├─ D: 统一状态对账（并行于 A+B+C）
  └─ RAG向量化 → NPC对账 → NPC记忆持久化 → NPC记忆入RAG
```

### [STATE] 标记机制

- 格式：`[STATE:action|target|valueJSON]`
- 流式边输出边执行（`StreamingAdventureEmitter.processBuffer` 状态机）
- 支持 action：move, add_item, remove_item, equip, complete_task, update_health, add_currency, use_skill, update_power_level, create_monster, create_item, create_equip
- 标记从用户可见文本中剥离，仅用于系统状态变更

### 状态管理

- **PlayerStateCache**：玩家状态内存缓存（位置/生命/等级/货币/资产），从 `playerSnapshot` 反序列化，每轮结束时序列化写入 `room_dialogue_history.playerSnapshot`
- **WARNING**：`RoomAdventureService.playerCache` 是请求级共享字段，`applyWorldUpdate` 通过 `cache` 参数显式传入局部缓存避免跨用户串扰（v2026-07-06 修复）
- **mainFlowLocks**：按 `userId:roomId` 串行化主流程，防止 [STATE] 写冲突
- **backgroundLocks**：按 `userId:roomId` 串行化后台摘要/RAG 任务

### 异步后台 LLM 调用

| 调用 | 方法 | max_tokens | 说明 |
|------|------|------------|------|
| A | extractSummaryBranches | 800 | 摘要(~150字) + 分支方向 + 剧情细纲(~180字) + 剧情预告 |
| B | extractCharacterSnapshot | 768 | 角色快照（6维度增量更新） |
| C | extractMemoryIndex | 2048 | 交互NPC + 伏笔 + NPC记忆 + 关键语义片段 |
| D | reconcileWorldState | 1024 | 8类状态兜底对账 |
| 首轮 | extractWorldFoundation | 1024 | 主线任务 + 资产 + NPC（仅首轮） |
| NPC | reconcileNpcInfo | 2048 | NPC 创建/更新/跳过决策 |

### 上下文预加载（Phase 1-3，主流程开始前）

Phase 1: 用户/房间/成员基础信息 → Phase 2: PlayerStateCache 初始化 → Phase 2.3: 房间成员摘要 → Phase 2.5: 场景记忆合并 → Phase 2.6: 已阵亡NPC → Phase 2.7: 被动RAG检索 → Phase 2.8: 场景NPC摘要 + L3主动RAG锚定 + 未登场NPC推荐 → Phase 3: 最近对话历史
