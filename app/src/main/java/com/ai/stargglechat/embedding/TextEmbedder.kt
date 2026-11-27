package com.ai.stargglechat.embedding

/**
 * 文本向量生成接口。
 *
 * 抽象接口的目的：EmbeddingBackfill 等组件只依赖本接口，
 * JVM 单测可注入假实现，不依赖真实的 LiteRT-LM 引擎。
 */
interface TextEmbedder {

    /** 生成"查询"向量（自动拼接查询任务前缀）*/
    fun embedQuery(text: String): FloatArray

    /** 生成"文档"向量（自动拼接文档任务前缀）*/
    fun embedDocument(text: String): FloatArray
}

/**
 * 向量引擎不可用（未就绪 / 初始化失败）时抛出。
 *
 * 与"推理失败返回零向量"的契约相区分：本异常表示引擎层面无法服务，
 * 调用方（recallDeepMemory / retrieveSimilarDialogues 等已有 try/catch）
 * 捕获后自然降级为无 RAG，不影响对话主流程。
 */
class EmbeddingUnavailableException(
    message: String,
    cause: Throwable? = null
) : IllegalStateException(message, cause)
