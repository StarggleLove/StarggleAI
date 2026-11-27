// data/util/GoldenFingerPromptBuilder.kt
package com.ai.stargglechat.data.util

import com.ai.stargglechat.data.local.entity.adventure.AdventureGoldenFingerEntity

/**
 * 金手指导演注入构建器：SEED 补全指令 / ACTIVE 排期注入 / A-GOLD 安全表设定三个出口。
 *
 * 注入分层防泄底（dungeonSection 同款纪律）：
 * - 本 builder 产物仅注入导演 A/B（剧情规划层），主 LLM 永不注入完整设定；
 * - 主 LLM 可见的部分只有两处：A-GOLD 伏笔的 [buildSafeFullText]（安全表设定，不含任何
 *   layer.content 隐藏真相）与伏笔回收渲染里的已解锁功能一句话；
 * - 隐藏来历层（layers[].content）只存在于本 builder 的导演节——泄底即穿透到正文。
 * 注入外部的提示词禁止 emoji（外部系统对 emoji 报错），用纯文字标记替代。
 */
object GoldenFingerPromptBuilder {

    /**
     * 导演 A/B 注入节：金手指设定。
     *
     * @param entity 金手指行（SEED 或 ACTIVE 态；调用方保证非空行才调用）
     */
    fun buildDirectorSection(entity: AdventureGoldenFingerEntity): String = buildString {
        if (entity.status == "SEED") {
            // SEED 态：只注种子 + 补全指令（B 本轮输出 golden_finger_complete，由代码侧落库转 ACTIVE）
            append("## 金手指设定（种子待补全）\n")
            append("主角金手指种子：「${entity.name}」\n")
            if (entity.form.isNotBlank()) append("形态：${entity.form}\n")
            if (entity.functionBrief.isNotBlank()) append("功能简述：${entity.functionBrief}\n")
            if (entity.sourceQuote.isNotBlank()) append("来源线索：${entity.sourceQuote}\n")
            append("本章报告须输出一次 golden_finger_complete（字段定义与三检验见「金手指层」），把种子补全为完整设定：\n")
            append("1.反套路：默认禁系统面板/签到/老爷爷套路（来源线索显示用户自设此类则按用户设定豁免）；\n")
            append("2.世界唯一：常态下同类造物世界仅此一件，uniqueness 写明不可替代原因；\n")
            append("3.硬核可结算：mechanism 写具体效果、limits 写代价与触发限制，禁模糊全能；\n")
            append("4.保底生存：mechanism 与 growth_path 须共同保证主角同境界不轻易被弄死、且有一条可成长的翻盘路径（保底发育而非开局无敌——禁无碾压同辈的全域压制力，张力保留给境界差与势力博弈）。\n")
            append("layers 为 AI 完全编造的隐藏来历（2-4层，锚定世界设定自洽），每层必配一项 unlock；hook 为表层勾子，不含任何层 content。\n")
            append("补全后代码侧落库，此后不再输出 golden_finger_complete。\n\n")
        } else {
            // ACTIVE 态：完整设定 + 揭露进度 + 排期约束（隐藏层禁止本轮直接倒出，按回收节奏逐层揭露）
            val layers = entity.layerList()
            val totalLayers = layers.size
            val revealed = entity.revealedLayers
            append("## 金手指设定（导演专属）\n")
            append("主角金手指：「${entity.name}」\n")
            if (entity.form.isNotBlank()) append("形态：${entity.form}\n")
            entity.mechanism?.takeIf { it.isNotBlank() }?.let { append("硬功能机制：$it\n") }
            entity.uniqueness?.takeIf { it.isNotBlank() }?.let { append("不可替代性：$it\n") }
            entity.limits?.takeIf { it.isNotBlank() }?.let { append("限制与代价：$it\n") }
            entity.growthPath?.takeIf { it.isNotBlank() }?.let { append("成长路径（揭示与解锁按此排期）：$it\n") }

            if (totalLayers > 0) {
                append("来历分层（已揭露 $revealed/$totalLayers 层）：\n")
                layers.forEach { l ->
                    if (l.layer <= revealed) {
                        val unlock = l.unlock.takeIf { it.isNotBlank() }?.let { "；已解锁：$it" } ?: ""
                        append("第${l.layer}层（已揭露）：${l.title}${unlock}\n")
                    } else {
                        // 未揭露层对导演可见（排期用），标注禁止本轮直接倒出
                        append("第${l.layer}层（未揭露，禁止本轮正文或指导直接倒出）：${l.title}；揭露时解锁：${l.unlock}\n")
                    }
                }
                append("来历揭露节奏：把未揭露层的揭露时机排进弧线方向（配合回收通道，每次回收揭露一层并解锁对应功能），禁止一轮倒出多层；来历真相禁止在正文直接明示。\n")
            }
            entity.hook?.takeIf { it.isNotBlank() }?.let { append("表层勾子（主LLM可见面）：$it\n") }
            append("\n")
        }
    }

    /**
     * A-GOLD 伏笔 full_text 安全表设定：主 LLM 可见面（旁白 system prompt 注入伏笔 full_text）。
     *
     * **泄底防线**：只含表层设定（名称/形态/已知功能/表层悬念），严禁包含任何 layer.content
     * 隐藏真相与未揭露层 unlock——测试对此做负向断言（GoldenFingerPromptBuilderTest）。
     */
    fun buildSafeFullText(entity: AdventureGoldenFingerEntity): String = buildString {
        append("金手指「${entity.name}」")
        if (entity.form.isNotBlank()) append("（${entity.form}）")
        append("：")
        // 安全功能面：优先用种子级功能简述（不含来历）；ACTIVE 态用 mechanism 的表层概述仍可能过细，
        // 统一保守口径——只写已知功能与悬念，不展开机制细节与来历
        if (entity.functionBrief.isNotBlank()) {
            append(entity.functionBrief)
        } else {
            entity.mechanism?.takeIf { it.isNotBlank() }?.let { append("已知功能：$it") }
        }
        entity.hook?.takeIf { it.isNotBlank() }?.let { append("。$it") }
        append("。其来历成谜，尚有未揭开的秘密。")
    }
}
