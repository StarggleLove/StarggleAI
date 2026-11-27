// RecallResponse.kt
data class RecallResponse(
    val code: Int,
    val msg: String?,
    val data: RecallData?
)

data class RecallData(
    val action: String  // "partial" 或 "delete"
)

// RegeneratePreResponse.kt
data class RegeneratePreResponse(
    val code: Int,
    val msg: String?,
    val data: RegeneratePreData?
)

data class RegeneratePreData(
    val historyId: String
)