package com.ai.stargglechat.network

import RecallResponse
import RegeneratePreResponse
import com.ai.stargglechat.data.model.AuthRequest
import com.ai.stargglechat.data.model.AuthResponse
import com.ai.stargglechat.data.model.BaseResponse
import com.ai.stargglechat.data.model.CompanyFullListResponse
import com.ai.stargglechat.data.model.CompanyListResponse
import com.ai.stargglechat.data.model.CompanySaveResponse
import com.ai.stargglechat.data.model.DeleteModelResponse
import com.ai.stargglechat.data.model.ExportHistoryData
import com.ai.stargglechat.data.model.GetAllCharacterData
import com.ai.stargglechat.data.model.GetHistoryResponse
import com.ai.stargglechat.data.model.GetStartResponse
import com.ai.stargglechat.data.model.ImportCharacterCardResponse
import com.ai.stargglechat.data.model.ModelListResponse
import com.ai.stargglechat.data.model.MyRolesAndRoomsData
import com.ai.stargglechat.data.model.RegisterResponse
import com.ai.stargglechat.data.model.RoleBackgroundData
import com.ai.stargglechat.data.model.RoleCardResponse
import com.ai.stargglechat.data.model.RoomCardItem
import com.ai.stargglechat.data.model.RoomHistoryResponse
import com.ai.stargglechat.data.model.RoomMembersResponse
import com.ai.stargglechat.data.model.RoomOpeningLineResponse
import com.ai.stargglechat.data.model.RoomResetResponse
import com.ai.stargglechat.data.model.RoomSendResponse
import com.ai.stargglechat.data.model.RoomStartResponse
import com.ai.stargglechat.data.model.SaveModelResponse
import com.ai.stargglechat.data.model.SaveRoleResponse
import com.ai.stargglechat.data.model.SceneData
import com.ai.stargglechat.data.model.SearchRoleData
import com.ai.stargglechat.data.model.SearchRoomData
import com.ai.stargglechat.data.model.SendMessagePreResponse
import com.ai.stargglechat.data.model.SuggestionResponse
import com.ai.stargglechat.data.model.TTSRequest
import com.ai.stargglechat.data.model.UploadAvatarResponse
import com.ai.stargglechat.data.model.UserInfoResponse
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.http.*

interface ApiService {
    // 获取用户信息
    @POST("/chat/api/v1/user-info/get-user-info")
    suspend fun getUserInfo(@Body body: Map<String, String>): UserInfoResponse

    // 更新用户信息（新增）
    @POST("/chat/api/v1/user-info/update-user-info")
    suspend fun updateUserInfo(@Body body: Map<String, String>): BaseResponse<Any>

    // 上传头像（新增）
    @Multipart
    @POST("/chat/api/v1/avatar/uploadAvatar")
    suspend fun uploadAvatar(
        @Part avatar: MultipartBody.Part,
        @Part("userId") userId: RequestBody
    ): UploadAvatarResponse

    // 导入角色卡（新增）
    @Multipart
    @POST("/chat/api/v1/character-card/importCharacterCard")
    suspend fun importCharacterCard(
        @Part file: MultipartBody.Part,
        @Part("userId") userId: RequestBody
    ): ImportCharacterCardResponse
    // 获取角色卡片
    @POST("/chat/api/v1/role-card/getRoleCard")
    suspend fun getRoleCard(@Body body: Map<String, String>): RoleCardResponse

    // 获取初始聊天记录
    @POST("/chat/api/v1/role-card/init_scene_info")
    suspend fun getStart(@Body body: Map<String, String>): GetStartResponse

    // 加载更多历史记录
    @POST("/chat/api/v1/dialogue/getHistory")
    suspend fun getHistory(@Body body: Map<String, Any>): GetHistoryResponse

    // 发送消息预处理（获取 historyId）
    @POST("/chat/api/v1/ai-stream-controller/send-message-with-stream-pre")
    suspend fun sendMessagePre(@Body body: Map<String, String>): SendMessagePreResponse

    // 注意：SSE 流式接口不能用 Retrofit 的 suspend，需用 OkHttp EventSource 单独处理
    // 编辑消息（用户或AI）
    @POST("/chat/api/v1/ai-data-controller/updateMessage")
    suspend fun updateMessage(@Body body: Map<String, String>): BaseResponse<Any>

    @POST("/chat/api/v1/ai-data-controller/getCancel")
    suspend fun recallMessage(@Body body: Map<String, String>): RecallResponse

    @POST("/chat/api/v1/ai-stream-controller/regenerate-stream-pre")
    suspend fun regeneratePre(@Body body: Map<String, String>): RegeneratePreResponse

    // 获取建议列表
    @POST("/chat/api/v1/possible/get-user-possible-dialogue")
    suspend fun getUserPossibleDialogue(@Body body: Map<String, String>): SuggestionResponse

    // 刷新建议列表
    @POST("/chat/api/v1/possible/re-get-user-possible-dialogue")
    suspend fun reGetUserPossibleDialogue(@Body body: Map<String, String>): SuggestionResponse

    // 导出角色卡片（返回PNG二进制流）
    @POST("/chat/api/v1/character-card/generatePNG")
    @Streaming
    suspend fun generateCharacterCard(@Body body: Map<String, String>): ResponseBody

    // 导出聊天记录（返回JSON数据）
    @POST("/chat/api/v1/character-history/exportDialogueHistory")
    suspend fun exportDialogueHistory(@Body body: Map<String, String>): BaseResponse<ExportHistoryData>

    // 导入聊天记录（上传JSON文件）
    @Multipart
    @POST("/chat/api/v1/character-history/importDialogueHistory")
    suspend fun importDialogueHistory(
        @Part file: MultipartBody.Part,
        @Part("roleId") roleId: RequestBody,
        @Part("userId") userId: RequestBody,
        @Part("sceneId") sceneId: RequestBody
    ): BaseResponse<Any>

    // 获取角色背景图
    @POST("/chat/api/v1/role_background_img/getRoleBackGroundImg")
    suspend fun getRoleBackgroundImg(@Body body: Map<String, String>): BaseResponse<RoleBackgroundData>

    // 上传背景图
    @Multipart
    @POST("/chat/api/v1/role_background_img/uploadRoleBackgroundImg")
    suspend fun uploadBackgroundImage(
        @Part file: MultipartBody.Part,
        @Part("roleId") roleId: RequestBody,
        @Part("userId") userId: RequestBody
    ): BaseResponse<Any>

    // ApiService.kt 新增
    @POST("/chat/api/v1/role-card/getReset")
    suspend fun resetMemory(@Body body: Map<String, String>): BaseResponse<Any>

    @POST("/chat/api/v1/tts/synthesize")
    @Streaming
    suspend fun synthesizeSpeech(@Body body: TTSRequest): ResponseBody

    // 获取所有角色（探索）
    @POST("/chat/api/v1/role-card/getAllCharacter")
    suspend fun getAllCharacter(@Body body: Map<String, @JvmSuppressWildcards Any>): BaseResponse<GetAllCharacterData>

    // 获取所有聊天室
    @POST("/chat/api/v1/room/getRoomInfo")
    suspend fun getRoomInfo(@Body body: Map<String, String>): BaseResponse<List<RoomCardItem>>

    // 搜索角色
    @POST("/chat/api/v1/role-card/searchRoleCardList")
    suspend fun searchRoleCardList(@Body body: Map<String, @JvmSuppressWildcards Any>): BaseResponse<SearchRoleData>

    // 搜索聊天室
    @POST("/chat/api/v1/room/searchRoomCardList")
    suspend fun searchRoomCardList(@Body body: Map<String, String>): BaseResponse<SearchRoomData>

    // 获取我的角色/聊天室/聊天记录
    @POST("/chat/api/v1/role-card/getMyRolesAndRooms")
    suspend fun getMyRolesAndRooms(@Body body: Map<String, String>): BaseResponse<MyRolesAndRoomsData>

    // 登录验证
    @POST("/chat/api/v1/auth/verifyPassword")
    suspend fun verifyPassword(@Body body: AuthRequest): AuthResponse

    // 注册
    @POST("/chat/api/v1/auth/register")
    suspend fun register(@Body body: AuthRequest): RegisterResponse

    // 运营商列表
    @POST("/chat/api/v1/company-info/list")
    suspend fun getCompanyList(@Body body: Map<String, String>): CompanyListResponse

    // 模型列表
    @POST("/chat/api/v1/model-info/list")
    suspend fun getModelList(@Body body: Map<String, String>): ModelListResponse

    // 保存或更新模型
    @POST("/chat/api/v1/model-info/save-or-update")
    suspend fun saveOrUpdateModel(@Body body: Map<String, @JvmSuppressWildcards Any>): SaveModelResponse

    // 删除模型
    @POST("/chat/api/v1/model-info/delete")
    suspend fun deleteModel(@Body body: Map<String, String>): DeleteModelResponse

    // 获取完整运营商列表
    @POST("chat/api/v1/company-info/list")
    suspend fun getCompanyFullList(@Body body: Map<String, String>): CompanyFullListResponse

    // 保存或更新运营商
    @POST("chat/api/v1/company-info/save-or-update")
    suspend fun saveOrUpdateCompany(@Body body: Map<String, String>): CompanySaveResponse

    // 删除运营商
    @POST("chat/api/v1/company-info/delete")
    suspend fun deleteCompany(@Body body: Map<String, String>): BaseResponse<Any>

    // 保存角色卡片（新建/更新）
    @POST("/chat/api/v1/role-card/saveData")
    suspend fun saveRoleCard(@Body body: Map<String, String>): SaveRoleResponse

    // 删除角色
    @POST("/chat/api/v1/role-card/deleteRoleCard")
    suspend fun deleteRoleCard(@Body body: Map<String, String>): BaseResponse<Any>

    // 上传角色头像（携带 roleId）
    @Multipart
    @POST("/chat/api/v1/avatar/uploadAvatar")
    suspend fun uploadRoleAvatar(
        @Part avatar: MultipartBody.Part,
        @Part("userId") userId: RequestBody,
        @Part("roleId") roleId: RequestBody
    ): UploadAvatarResponse

    // 获取角色独立场景副本
    @POST("/chat/api/v1/role-card-scene/getScene")
    suspend fun getRoleCardScene(@Body body: Map<String, String>): BaseResponse<SceneData>

    // 保存角色独立场景副本
    @POST("/chat/api/v1/role-card-scene/saveScene")
    suspend fun saveRoleCardScene(@Body body: Map<String, String>): BaseResponse<Any>

    // ApiService.kt 添加
    @POST("/chat/api/v1/role-card-scene/deleteScene")
    suspend fun deleteScene(@Body body: Map<String, String>): BaseResponse<Any>

    // 获取房间成员列表
    @POST("/chat/api/v1/room/getRoomMembers")
    suspend fun getRoomMembers(@Body body: Map<String, String>): RoomMembersResponse

    // 获取历史记录（含开场白逻辑，建议合并调用）
    @POST("/chat/api/v1/room/getRoomStart")
    suspend fun getRoomStart(@Body body: Map<String, String>): RoomStartResponse

    // 获取开场白
    @POST("/chat/api/v1/room/getRoomOpeningLine")
    suspend fun getRoomOpeningLine(@Body body: Map<String, String>): RoomOpeningLineResponse

    // 非流式发送
    @POST("/chat/api/v1/room/sendToRoom")
    suspend fun sendToRoom(@Body body: Map<String, String>): RoomSendResponse

    // 触发角色回复（成员头像点击）
    @POST("/chat/api/v1/room/sendByRole")
    suspend fun sendByRole(@Body body: Map<String, String>): RoomSendResponse

    // 编辑消息（用户或AI）
    @POST("/chat/api/v1/room/updateRoomMessage")
    suspend fun updateRoomMessage(@Body body: Map<String, String>): BaseResponse<Any>

    // 撤回用户消息
    @POST("/chat/api/v1/room/revokeUserMessage")
    suspend fun revokeUserMessage(@Body body: Map<String, String>): BaseResponse<Any>

    // 撤回AI消息
    @POST("/chat/api/v1/room/revokeAiMessage")
    suspend fun revokeAiMessage(@Body body: Map<String, String>): BaseResponse<Any>

    // 重置对话
    @POST("/chat/api/v1/room/getRoomReset")
    suspend fun resetRoom(@Body body: Map<String, String>): RoomResetResponse

    // 获取更多历史（分页）
    @POST("/chat/api/v1/room/getRoomHistory")
    suspend fun getRoomHistory(@Body body: Map<String, Any>): RoomHistoryResponse

    // ==================== 冒险模式 ====================

    // 获取所有房间的冒险数据（全量同步）
    @POST("/chat/api/v1/adventure/getAllRoomInfo")
    suspend fun getAllRoomInfo(@Body body: Map<String, String>): BaseResponse<Any>
}

