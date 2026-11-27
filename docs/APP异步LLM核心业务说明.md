# APP 异步 LLM 核心业务说明

> 统计基准：2026-09-09（全书大纲系统落地后，共 15 路）。
> 路由常量唯一权威源：`ServerConfig.AsyncPurpose`（app/src/main/java/com/ai/stargglechat/config/ServerConfig.kt:64-78）。

## 一、总览

主 LLM 正文生成为流式调用，不属于本表。以下 15 路均为**非流式后台异步调用**，通过请求头 `X-Starggle-Purpose` 向服务端声明分路；同时携带 `X-Starggle-User-Id` 供服务端按用户落库 token 明细（`user_token_info`）。

| 路由 | 常量 | 职责 | 调用方法 | 输出格式 | max_tokens / temp |
|------|------|------|----------|----------|-------------------|
| async1 | SUMMARIZE_REPLY | 冒险正文摘要（6.5 合并提取失败时的兜底，正常路径摘要由 async4 产出） | `RoomAdventureCallService.summarizeReply` | JSON | 1024 / 0.5 |
| async2 | CONVERSATION_MEMORY | 老旧记忆总结 | `summarizeConversationMemory` | 自由文本（无 json 头） | 参数传入 / 参数传入 |
| async3 | WORLD_FOUNDATION | 世界基础构建（首轮） | `extractWorldFoundation` | JSON | 1024 / 0.3 |
| async4 | MEMORY_SUMMARY | 本轮剧情摘要（300-500字）+ 提取新建条件型任务（承诺/委托/条件目标，ACTIVE/DORMANT） | `extractMemorySummary` | JSON | 1200 / 0.5 |
| async5 | DIRECTOR_OUTLINE | 导演A：弧线方向总监层（plot_direction） | `extractDirectorOutline` | JSON | 2400 / 0.5 |
| async6 | DIRECTOR_PREVIEW | 导演B：本章剧情指导（分镜报告 JSON，含 dungeon_progress） | `extractDirectorPreview` | JSON | 4500 / 0.5 |
| async7 | DIRECTOR_REVIEW | 导演C：复盘 | `extractDirectorReview` | JSON | 1200 / 0.3 |
| async8 | ACTOR_SCHEMES | 导演D：角色谋划（actor_schemes 状态层） | `extractActorSchemes` | JSON | 1200 / 0.3 |
| async9 | CHARACTER_SNAPSHOT | 角色即时状态快照 | `extractCharacterSnapshot` | 自由文本（无 json 头） | 768 / 0.3 |
| async10 | MEMORY_INDEX | 记忆索引（NPC/伏笔/NPC记忆/语义片段） | `extractMemoryIndex` | JSON | 3072 / 0.5 |
| async11 | WORLD_RECONCILE | 世界状态对账（6.5d 审计） | `reconcileWorldState` | JSON | 1536 / 0.2 |
| async12 | NPC_RECONCILE | NPC 对账（角色档案 reconcile） | `reconcileNpcInfo` | JSON | 3072 / 0.2 |
| async13 | GENERIC_CHAT | 通用后台对话（DeepSeekService：普通聊天/群聊/建议等） | `DeepSeekService` | 流式对话 | 服务端接管 |
| async14 | DUNGEON_DESIGN | 完整副本设计（一次生成一个完整副本总纲，非每轮） | `extractDungeonBrief` | JSON | 3500 / 0.6 |
| async15 | WORLD_OUTLINE_DESIGN | 全书大纲设计（一次生成整局世界书：地区链/势力网/跨区主线/全局终点，非每轮）；滚动延伸同路复用（`extendWorldOutlineBrief` 骨架续写追加下一段地区链） | `extractWorldOutlineBrief` / `extendWorldOutlineBrief` | JSON | 4000 / 0.6 |

## 二、路由机制

1. **客户端声明**：`executeNonStreaming(requestBody, purpose = AsyncPurpose.XXX, userId = ...)` 统一注入 `X-Starggle-Purpose` 头；async13 在 `DeepSeekService` 手工加头（:319）。
2. **服务端总控**：StarggleAPI 按 purpose 查 `async_manage_info` 总控表，**接管 model / 思考开关 / temperature / max_tokens**；未配置的路由回落 `is_base=1` 模型轮询。
3. **客户端 applyProviderParams 只是回落默认值**——服务端配置优先生效。表中 max_tokens/temp 为客户端回落值。
4. **forceJsonFormat=false 的两路**（async2/async9）不加 JSON 强制头，输出自由文本，客户端自行解析。

## 三、冒险模式一轮的调用时序

```
用户发言
 └─ Phase 0.5  等待上一轮后台任务（有界 5s 超时，防慢导演轮死锁）
 └─ Phase 1-5  加载上下文 → 构建 prompt → 拍回合快照
 └─ Phase 6    主 LLM 流式生成正文（非 async 路）→ 落库
 └─ launchBackgroundTasks（房间级 backgroundLocks 互斥）
     ├─ 6.5 前置：async3 世界基础构建（仅首轮）
     ├─ 第一波·五路并行（extractNarrativeInfo 内，互不依赖零关键路径延迟）：
     │   async5(导演A) + async4(摘要+条件任务) + async9(角色快照)
     │   + async10(记忆索引，含导演伏笔授权源) + async8(导演D 角色谋划)
     │   （A 发起时若副本 PENDING 则激活为 ACTIVE，并把 dungeonSection
     │     轮级原子注入 A/B；未就绪则 A/B 同轮空窗）
     │   ├─ A 完成即落库 A-only 中间态（防主LLM点继续时无弧线锚点）
     │   └─ await A 之后：async6(导演B) ‖ async7(导演C 复盘) 并行（依赖 A 的弧线首节点）
     ├─ 并行分支：async11(世界状态对账 6.5d) + async12(NPC 对账 6.5e)
     ├─ 整体提取失败 → async1 兜底纯摘要（唯一常规触发点）
     ├─ 6.5 落库后：dungeon_progress 代码推进（stage_cleared 指针+1；
     │    final_cleared 且 roundsUsed>=3 → COMPLETED，激活<3轮视为误报忽略）
     ├─ Phase 6.9 全书大纲补生成/滚动延伸（幂等：无行 → 生成；有行 → 延伸闸（指针距末段 ≤1）→
     │    骨架续写追加下一段 3-6 地区（append-only）；置于 Phase 7 前保证冷启动首副本受大纲约束）
     │    └─ async15 → ACTIVE 大纲落库（单行制，下一轮起导演 A 注入当前地区段）
     └─ Phase 7  完整副本补生成（幂等：getUnfinishedByRoom 为空才生成）
          ├─ 携大纲投影 buildDungeonContext（当前地区段）→ async14
          └─ PENDING 副本落库（下一轮由 A 激活）；region_action=advance 时先推进大纲地区指针
 └─ 独立 serviceScope（不占 backgroundLocks）：async2 老旧记忆总结
```

补充：

- 首轮前置链（Phase 3.5，首轮主 LLM 回复前）：async3 前置提取 → 落库（开场白记录 playerSnapshot）→ **async5+async6 前置 A/B**，B 产物落库开场白记录 plot_preview_state。**复用闸**：撤回/重回首条回复时按档位复用（快照+B 均在 → 整段跳过零 LLM 调用），世界地基不重骰，仅重置对话清除后全量重跑。
- async4（记忆摘要与条件任务）在记忆总结链路内，随 async2 之后的记忆维护流程触发。
- async14 幂等三合一：冷启动 / 空窗兜底 / 上一副本 COMPLETED 触发，共用同一检查点；生成失败下一轮重试，不阻塞主流程。
- async15 幂等：房间内单行制（UNIQUE(room_id)），无行即生成；大纲生成即 ACTIVE（无 PENDING→ACTIVE 激活仪式），下一轮导演 A 可见。初次生成输入含**既有势力/NPC预设**（room_map 组织地图 + room_map_role_info 场景NPC档案，与导演 A/B 注入同源复用零新增查询）——「世界内生：禁止另起炉灶」原则自首轮即有数据支撑。缺大纲 fail-open：副本退回自由生成、弧线无大纲约束。
- async15 滚动延伸：指针距地区链末段 ≤1 个地区时触发（`needsExtension`），骨架续写模式追加下一段 3-6 地区——append-only（全局终点/既有地区/既有势力/既有配角一律不动，主线旧优先合并去重总量 ≤3）；新段落库后指针与新末端距离自然拉开，闸自动关闭（无行外延伸状态）；失败不落库下一轮重试。旧段在注入层自动退化（导演 A 只看当前地区细节），存储层保留完整账本供跨区主线兑现与快照回滚。
- 副本 region_action 联动：async14 输出 `region_action`（stay/advance，按「地区结束条件 vs 最近剧情」判定）；advance 时 Phase 7 在副本落库前推进大纲 currentRegionIndex（越界钳制）。

## 四、15 路 vs 主 LLM 的注入边界

| 内容 | 导演A/B | 主 LLM |
|------|---------|--------|
| 全书大纲 worldOutlineSection | **仅导演A**（当前地区段投影；B 不直连——势力身份走 A 选角通路） | **零注入**（防泄底，幕后计划/终局禁入正文） |
| 完整副本 dungeonSection | 注入（同一份，轮级原子） | **零注入**（防正文提前泄底终局） |
| 伏笔子副本 | 全量（含 full_text） | 只展示部分（partial 机制） |
| B 报告 dungeon_progress | B 输出 | 不注入 |

## 五、新增一路的检查清单（三处互指 + 一测试）

1. `ServerConfig.AsyncPurpose` 加常量与注释（客户端唯一权威源）。
2. 调用处 `executeNonStreaming(..., purpose = AsyncPurpose.XXX)`。
3. 服务端 StarggleAPI：`async_manage_info` 总控表加行；**`call_manage_controller._ASYNC_PURPOSE_RE` 正则须覆盖新编号**（当前须放宽到 `1[0-5]`，漏配会静默回落基础模型轮询——不报错，只能从模型不对劲反推）。
4. `AsyncPurposeMappingTest` 更新（路由全集 + PURPOSE_SEED_ORDER + 自由文本 JSON 计数）。

## 六、当前遗留（服务端 StarggleAPI，需部署前处理）

- `async_manage_info` 总控表尚未配置 async14/async15 行——不配则副本/大纲生成回落基础模型轮询（静默降级，不报错）。
- `call_manage_controller._ASYNC_PURPOSE_RE` 正则须放宽到覆盖 `1[0-5]`（否则 async14/async15 被 404/拒绝后回落）。
