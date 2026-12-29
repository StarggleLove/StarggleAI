# Agent Memory v2 → 角色对话适配设计

> 来源：专用 Agent Memory 系统架构 v2（自洽修正版）图（`app/src/main/assets/preset/mem_V4.png`）
> 状态：设计定稿，待开发
> 日期：2026-12-29

## 0. 范围与原则

- **第一阶段落单聊**：三层记忆（事件时间线 + user_perception + top-k 召回）、Swipe 变体、撤回都已成形，改动集中。
- **群聊/冒险只给对照映射**，等「群聊 Swipe」立项时直接套用。
- 图里的六层不照搬，裁剪为四件事：**有效链、版本戳+晚到丢弃、强状态旧值日志、查询层过滤**。
- `mb()` 对账表、`comp_batch_id` 补偿批次、检查点指针表不做（理由见 §5）。

## 1. 图的六层 → 现有表映射（单聊）

| 图中机制 | 现有对应 | 适配结论 |
|---|---|---|
| ① 主会话/章节表 + 有效链 + 显式前驱 | `user_dialogue_history`（一行=一回合，分支存 `system_dialogue_variants` JSON），无链、无前驱 | 保留「变体同行 JSON」结构；只在事件表补状态位 |
| ② 表级变更对账 `mb(history_id, table)` | 无 | **裁掉**；批次锚点借用已有的 `chat_summary_id` |
| ③ 实时业务表（强状态·单条当前态） | `role_card_scene.user_perception`（单槽覆盖，无旧值） | 保留单槽 + 旧值日志 |
| ④ 日志副表（append-only·旧值可逆） | 无 | **新增 `memory_change_log`** |
| ⑤ 长期记忆表（血缘 + 查询层过滤） | `user_dialogue_events`（已有 `source_history_id`，无状态位，删除时物理级联删） | 加 `status` + `variant_index`，查询只取 ACTIVE |
| ⑥ 检查点指针表 | 无 | **裁掉**；强状态是单值，回滚 = log 里取删除点前最近一条 MOD 的 `old_value` |
| 异步提取批栏（晚到丢弃） | `RoleContentSummaryService.startTask` 独立 CoroutineScope，无版本校验 | **最优先实现** |
| 删除最新章节 N | `ChatDealService.recallMessage` → `deleteFullRecord` | 改为顺序回滚（见 §3.C） |
| 废除任意章节 K 及后续 | 不支持 | 单聊**不做**，留给群聊 Swipe |
| 补偿批次 `comp_batch_id` | 无 | **裁掉**，单机本地库无并发补偿场景 |

## 2. 现状暴露的三个真实问题（读代码确认）

1. **强状态回滚路径错位**：删除最近 5 条内 / 精炼中的消息时，`ChatDealService.kt:249-255` 清空的是 `role_card.user_perception`，而总结写入的是 `role_card_scene.user_perception`（`RoleContentSummaryService.kt:162-166`）。结果是场景认知不清空，反而误清角色卡旧字段。对应图中「日志旧值 + 反演」。
2. **异步总结晚到污染**：`startTask` 跑在独立 CoroutineScope，撤回/切变体不会取消任务；`processMode1/3` 写回前只检查 `refinedFlag`，不校验 source history 是否还在、变体是否已被切走。晚到结果会把废弃分支的事件写进时间线、认知写进场景卡。对应图中「异步提取批栏：晚到结果直接丢弃」。
3. **变体/撤回不使旧记忆失效**：`switchVariant`（`ChatDealService.kt:143-180`）只改文本；只有整条删除才按 `source_history_id` 级联删 events（`:262`）。旧变体总结出的事件仍会注入下次总结 prompt 和召回。对应图中「查询层按有效链过滤」。

## 3. 改造设计（单聊）

### A. 新表 `memory_change_log`（append-only，只增不改不删）

| 列 | 说明 |
|---|---|
| `log_id` TEXT PK | 雪花 ID |
| `role_id` / `user_id` / `scene_id` | 作用域（scene_id 可空） |
| `table_name` | `user_perception` / `user_dialogue_event` |
| `target_id` | scene_id 或 event_id |
| `op` | ADD / MOD / DEL |
| `old_value` / `new_value` | 旧值必备；ADD 时 old 为空 |
| `source_history_id` | 血缘，可空 |
| `batch_id` | = 一次总结的 `chat_summary_id`（批次锚点） |
| `created_at` | |

写入点只有两处，且都在事务内：

- `updateUserPerception` 包成「读旧值 → 写新值 → 插 MOD log」；
- `persistExtractedEvents` 每条事件插 ADD log。

### B. `user_dialogue_events` 增列

- `status TEXT DEFAULT 'ACTIVE'`（ACTIVE / SUPERSEDED）
- `variant_index INTEGER NULL`（产生它时的活跃变体下标；旧数据 NULL 视为 ACTIVE）
- 删整条 history 时不再物理级联删 events，改为 `UPDATE status='SUPERSEDED'`，保持 append-only。

### C. 撤回/删除流程（对应「删除最新章节 N」）

事务内：

1. `source_history_id = historyId` 的 events 置 SUPERSEDED，写 DEL log（部分撤回同样执行）；
2. perception 回滚：`memory_change_log` 里取本 scene 中 `created_at <= 该条消息时间` 的最近一条 `user_perception` 变更（排除 DEL 行），写回其 `old_value`（首写 ADD 的 old 为 null → 清空场景认知；**无日志记录的存量数据保持现状不清空**——宁可不回滚也不丢记忆），同时补一条 DEL log；
3. 保留现有 `updateRecentFiveRefinedToNot` + 删 summary 行；
4. 修掉 `ChatDealService.kt:250-253` 误清 `role_card.user_perception` 的旧路径（清场景卡，交给第 2 步统一管）。

### D. 变体切换与查询过滤

- `switchVariant` 时把该 history 下 `variant_index != 新下标` 的 events 置 SUPERSEDED、匹配新下标的恢复 ACTIVE；
- `getEventsForSummary` 与召回候选 SQL 加 `status='ACTIVE'`；
- perception 不即时重建（v1），下一次总结以事件时间线为最高事实源自然修正（现有 prompt 已这样约定）。

### E. 异步批栏（版本戳 + 晚到丢弃）

- `processMode1` 创建 `chat_summary_info` 时记下快照 `historyId` 的 `system_dialogue` 哈希（或 variant index）；
- `processMode1/3` 写回前重读 history：**行不存在 / system_dialogue 为空 / 哈希不符** → 丢弃本次结果（summary 行标 stale，新增 `refinedFlag = "3"`），不写 events/perception；
- 撤回流程顺手把关联 in-flight summary 置失效。

## 4. 群聊/冒险对照（后续）

- `room_dialogue_history` 每行已带全套快照（`player_snapshot` / `character_snapshot` / `foreshadowing` / `plot_preview_state` / `player_plan`）——快照式检查点，比单聊先进，图中 ⑥ 可省。
- `room_map_role_memory`、`entity_event_memory`、`room_dialogue_events` 都有 `room_history_id` 血缘 → 补「有效链过滤 + 晚到版本戳」即可。
- `room_dialogue_history.room_history_id` 是 Int 自增、无前驱指针 → 群聊 Swipe 立项时加 `parent_room_history_id` + `status`，即「有效章节链 + 显式前驱」。
- `room_dialogue_events` 现在 20 条 FIFO 硬删（`RoomAIService.kt:904`）→ 可换成「物理保留 + 查询层过滤」。

## 5. 明确裁掉

`mb()` 对账层、`comp_batch_id` 补偿批次、双删除流程、检查点指针表、独立异步队列——都不做。保留图中不变量：

- 日志只增不改且旧值必备；
- `history_id` 只作批次锚点不充当局序；
- 长期记忆只靠查询层过滤失效；
- 强状态不走向量召回。

## 6. 落地顺序

1. **异步批栏版本戳校验**——最小补丁，不动表结构，先堵脏写
2. `memory_change_log` + perception 旧值 + 撤回回滚（顺带修误清字段）
3. events `status`/`variant_index` + 切变体联动 + 查询过滤
4. 群聊：Swipe 有效链 + parent 指针 + 晚到校验
