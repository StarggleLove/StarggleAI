package com.ai.stargglechat.data.local.entity.adventure

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

/**
 * 冒险模式 - 故事世界中NPC的信息表，AI根据剧情动态生成/更新NPC及其与用户的关系
 * 记录剧情中出现的所有配角NPC的角色设定、状态、以及对用户的认知与情感态度
 */
@Entity(
    tableName = "room_map_role_info",
    primaryKeys = ["role_id", "room_id","scene_id"],   // 复合主键
    indices = [
        Index(value = ["room_id"]),
        Index(value = ["scene_id"]),
        Index(value = ["now_map_id"])
    ]
)
data class RoomMapRoleInfoEntity(
    @ColumnInfo(name = "role_id")
    val roleId: String,
    //房间id
    @ColumnInfo(name = "room_id")
    val roomId: String,
    //场景id
    @ColumnInfo(name = "scene_id")
    val sceneId: String,

    //NPC名称
    @ColumnInfo(name = "role_name")
    val roleName: String,

    //NPC基本设定
    @ColumnInfo(name = "role_desc")
    val roleDesc: String? = null,

    //NPC实力描述（自由文本，如"筑基期三层""精神阈值65，综合评价C级中阶机甲师"）
    @ColumnInfo(name = "power_desc")
    val powerDesc: String? = null,

    //NPC的物品列表
    @ColumnInfo(name = "item_list")
    val itemList: String? = null,

    //NPC的装备列表，玩家可获取装备
    @ColumnInfo(name = "equip_list")
    val equipList: String? = null,

    //NPC健康状态一句话描述，昏迷/疲惫/轻伤/重伤/死亡/特殊状态包含中毒，晕眩，麻痹等等
    @ColumnInfo(name = "role_status")
    val roleStatus: String? = null,
    //当前所在地图ID，如果是未记录的地图，可能是某个大地图下的未知/隐藏地图
    @ColumnInfo(name = "now_map_id")
    val nowMapId: String? = null,

    //NPC常驻地图名称（自然语言，如"城中心""王都神殿"），用于AI自然语言匹配
    @ColumnInfo(name = "home_map_name")
    val homeMapName: String? = null,

    //NPC对用户的关系描述（叙事性，如"曾并肩作战的伙伴"、"萍水相逢的陌生人"）
    @ColumnInfo(name = "relation_desc")
    val relationDesc: String? = null,

    //NPC对用户的印象/认知（如"实力不俗但过于鲁莽的冒险者"、"值得信赖的朋友"）
    @ColumnInfo(name = "impression")
    val impression: String? = null,

    //NPC与用户的关系定位标签（参考：朋友/敌人/邻居/恋人/亲人/远房亲戚/同桌/同学/队友/下属/死党/上级/领导/师傅/父亲/母亲 等，不限定，可逗号分隔多值）；态度细节由 relation_desc 承载
    @ColumnInfo(name = "attitude")
    val attitude: String? = null,

    //与用户相关的关键记忆摘要（如"上一次在黑暗森林中冒险者救了他的命"）
    @ColumnInfo(name = "relation_memory")
    val relationMemory: String? = null,

    //NPC别名/称号，多个用逗号分隔（如"疾风剑圣,奔雷手"），用于模糊匹配和搜索
    @ColumnInfo(name = "code_name")
    val codeName: String? = null,

    //身份标签（≤100字），如"王城铁匠铺老板, 锻造大师, 曾为皇家打造兵器"，支持全量更新
    @ColumnInfo(name = "identity")
    val identity: String? = null,

    //NPC秘密/计划/战略布局；普通NPC日常秘密，高级NPC为长期战略布局，用于驱动剧情深度
    @ColumnInfo(name = "secret_plan")
    val secretPlan: String? = null,

    //NPC功法/修炼体系描述（纯背景文本，非系统机制），如"硬气功（普通）—刀枪不入，可力抗2级物理攻击，怕属性攻击"
    @ColumnInfo(name = "martial_art")
    val martialArt: String? = null,

    //NPC性情表现（~150-300字自然语言），LLM从剧情中动态提取：口癖/语气/句式/情绪基调/小动作/互动模式/性格弧线，用于防止长对话个性衰减
    @ColumnInfo(name = "role_disposition")
    val roleDisposition: String? = null,

    //NPC角色标签（逗号分隔，如"呆萌,吃货,高冷，闷骚"），性格/人设向离散标签，可索引可检索；与 attitude（关系定位）/identity（身份）/code_name（称号）正交，细节仍由 role_desc/role_disposition 承载
    @ColumnInfo(name = "role_tags")
    val roleTags: String? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)
