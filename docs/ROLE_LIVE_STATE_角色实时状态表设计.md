# 角色实时状态表（role_live_state）设计

> 来源：`docs/MEMORY_V2_角色对话适配设计.md` 的后续——补齐架构图 ③ 实时业务表（强状态·单条当前态）在单聊的空白
> 状态：设计定稿，待开发
> 日期：2026-12-29

## 0. 定位与原则

- 单聊目前只有 `role_card`（静态设定）和 `role_card_scene.user_perception`（叙事性长期认知），没有结构化的「角色当前状态」。本表补齐这层。
- **粒度**：`role_id + user_id + scene_id` 单行当前态（强状态），历史版本全部落在 `memory_change_log`（append-only 日志副表，复用已有表）。
- **字段范围（已确认）：除角色名为锚点外全部可变**——核心资料、身份标签、性情风格都可能随剧情变化（身份揭晓、失忆、黑化等）。
- **更新方式**：每轮回复落库后启动独立异步 LLM 任务，输出 **JSON patch（只含本轮有证据变化的字段）**；未配置模型/离线/解析失败静默跳过（表空则不注入 prompt，守住开箱即用）。
- **一致性**：复用 `MemorySourceHash` 版本戳做晚到丢弃；撤回走 `memory_change_log` 旧值回滚。

## 1. 表结构（迁移 9→10）

`RoleLiveStateEntity`，表 `role_live_state`：

| 列 | 说明 |
|---|---|
| `state_id` TEXT PK | 雪花 ID |
| `role_id` / `user_id` / `scene_id` | 作用域（索引 `(role_id, user_id, scene_id)`） |
| `fields_json` TEXT NOT NULL | 状态 JSON：键见 §2（`roleName` 为只读锚点，其余可 patch） |
| `batch_id` TEXT? | 最近一次更新的批次锚点（= 更新任务 ID） |
| `source_history_id` TEXT? | 最近一次更新的源消息 history_id |
| `created_at` / `updated_at` | 时间戳 |

不单独做任务状态表：每轮任务 best-effort，晚到丢弃靠版本戳校验（见 §4）。

## 2. 字段清单（fields_json）

角色名为只读锚点，不在 patch 允许范围内；其余全部允许 LLM 依据本轮对话证据更新：

| 字段键 | 含义 | 限制 |
|---|---|---|
| `roleName` | 角色名（只读锚点，不参与 patch；展示/校验用） | — |
| `currentName` | 现用名 / 别名 / 伪装身份（可选，剧情改名写这里） | ≤30 字 |
| `coreProfile` | 核心资料描述（来历、身份背景、当前设定） | ≤120 字 |
| `identityTags` | 身份标签 | 短文本 ≤60 字 |
| `temperament` | 性情风格（当前表现） | ≤60 字 |
| `physicalState` | 身心状态（情绪/伤势/疲惫等） | ≤60 字 |
| `inventory` | 持有物品 | ≤80 字 |
| `locationAction` | 所在位置与动作 | ≤60 字 |
| `impressionOfUser` | 对用户印象 | ≤80 字 |
| `relationship` | 与用户关系 | ≤60 字 |
| `worriesPlans` | 心事及计划 | ≤80 字 |
| `arcSummary` | 主线记忆摘要（当前剧情/事务状态；与 `user_perception` 分工：后者是角色第一人称长期认知） | ≤100 字 |

**防漂移规则**（写进更新 prompt）：
- 只输出本轮对话有明确证据的变化字段；无变化输出 `{}`。
- 未出现在 patch 的字段保持原值，不重写、不润色。
- 不得凭空编造；字段超长截断；未知键忽略。
- 静态设定（角色卡 `customContent`/`personality` 等）作为首轮初值，之后只在有剧情证据时被 patch 改写。

## 3. 更新任务（独立异步 LLM）

新增 `RoleStateUpdateService`（模式对齐 `RoleContentSummaryService.startTask`）：

- **触发点**：`ChatStreamService.handleReply` 回复落库后（普通发送 + 重回成功）；与总结任务互不依赖。
- **任务输入**：
  1. 当前状态 JSON（无记录时由角色卡静态字段生成的初始 JSON：`roleName`、`coreProfile=customContent`、`temperament=personality`，其余空）；
  2. 角色卡背景（`roleName`/`roleSex`/`roleAge`/`dialogueScene`）；
  3. 本轮对话原文：`userDialogue` + 当前活跃 `systemDialogue`（含变体下标）。
- **任务输出**：JSON patch，如 `{"patch":{"locationAction":"在崖边持剑而立","physicalState":"左肩轻伤"}}`；解析器做宽松 JSON 提取 + 白名单 + 长度截断。
- **LLM 调用**：走 `LlmConfigResolver.resolveText`，短输入短输出（`length` 压低，如 500）；空响应/失败/异常一律静默返回。
- **写回**（事务内）：
  - 无状态行 → 由初值 + patch 合并生成 `fields_json`，插入 + 写 ADD log（`old_value=null`, `new_value=fields_json`）；
  - 有状态行 → `old_json` 与合并后的 `new_json`；若 patch 为空或无实际变化 → 不写、不记日志；否则更新行 + 写 MOD log（`old_value=old_json`, `new_value=new_json`, `table_name='role_live_state'`, `target_id=state_id`, `batch_id=任务ID`, `source_history_id=anchor`）。

## 4. 晚到丢弃（版本戳）

- 任务启动时对锚点消息算 `MemorySourceHash.of(anchor)`（含 userDialogue / systemDialogue / 活跃变体下标），任务内保存。
- 写回前（事务内）重读 anchor：行不存在或哈希不符 → 丢弃本次结果，不写状态、不记日志。
- 覆盖的竞态：总结/状态任务在跑时用户撤回、编辑、重回或切换变体。

## 5. 撤回回滚与变体

- **整条删除**（`ChatDealService.deleteFullRecord`，命中 `needClearRefs` 即删除的是最近 5 条已精炼内或存在精炼中记录，与 `user_perception` 回滚同口径）：查 `memory_change_log` 中 `table_name='role_live_state'`、本 scene、`created_at <= 该条消息 dialogueTime` 的最近一条 ADD/MOD（排除 DEL）：
  - 无记录（存量或首轮前）→ 保持现状；
  - `old_value` 非空 → 写回该旧 JSON + 追加 DEL log；
  - `old_value` 为空（回滚到首次写入前）→ 删除状态行 + 追加 DEL log。
- **部分撤回**：不立即回滚（下一次更新会以新原文修正），仅在日志上留痕；与 `user_perception` 的回滚口径一致。
- **切换变体**：不即时重建；下一次状态更新输入的「本轮原文」取自新活跃变体，LLM 按证据修正。
- **重回成功**：触发一次新的状态更新任务（新回复即新活跃变体）。

## 6. Prompt 注入

- `ChatStreamService.buildSendMap` 读取 `role_live_state` 行，渲染独立段 `<character_state>`（仅非空字段，中文标签，总长 ≤ ~400 字），通过 `PromptBuilder` 新增字段注入。
- 与现有 `<role_memory>`（`user_perception` + 往事回忆命中）**分区展示，互不重复**：state 是客观快照字段，role_memory 是长期认知叙事。
- 无状态行/全空 → 省略整段（不产生任何 token 增量）。

## 7. 日志与清理

- `memory_change_log` 的 `table_name` 新增取值 `role_live_state`；DAO 增加按 `table_name` 查询的 `getLatestStateBefore(roleId, userId, sceneId, tableName, cutoff)`（现有 `getLatestPerceptionStateBefore` 保持或改为委托）。
- `role_live_state` 属于数据表不是日志：场景/角色删除、清空记忆路径要级联删除（对齐 `user_dialogue_events` 的 `deleteByRoleUserScene`/`deleteByRoleAndUser`）；`CleanupService` 增加孤儿行清理（`scene_id` 不存在于 `role_card_scene`）。

## 8. 实施拆解（草案）

1. **Schema**：`RoleLiveStateEntity` / Dao / Repository；迁移 `MIGRATION_9_10_ROLE_LIVE_STATE`；`AppDatabase` v10。
2. **纯逻辑**：`RoleStatePatch`（JSON patch 解析/白名单/截断/合并 + 初值构造），纯 Kotlin，可单测。
3. **服务**：`RoleStateUpdateService`（异步任务 + 版本戳 + 事务写回 + 日志），`ChatViewModel` / `ChatStreamService` 接线。
4. **回滚与清理**：`ChatDealService.recallMessage` 接入状态回滚；场景/角色删除与 `CleanupService` 接入级联清理；`memory_change_log` 泛化按表查询。
5. **注入**：`PromptBuilder` 加 `<character_state>`，`buildSendMap` 读表渲染。
6. **测试**：patch 解析/合并/截断、迁移 SQL、晚到丢弃、写回日志、撤回回滚、注入渲染。
