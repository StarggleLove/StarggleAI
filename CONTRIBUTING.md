# 贡献指南

感谢关注 StarggleChat！欢迎以 issue 和 PR 的形式参与贡献。

## 提交 Issue

请包含：

1. 复现步骤（尽量具体到操作序列）
2. 期望行为 vs 实际行为
3. 环境：设备/模拟器型号、Android 版本、构建方式（debug/release）
4. 相关日志（`adb logcat` 过滤 `StarggleChat`）

## 提交 PR

1. Fork 后从 `main` 拉出功能分支
2. 提交信息遵循 [Conventional Commits](https://www.conventionalcommits.org/zh-hans/)：`feat:` / `fix:` / `refactor:` / `docs:` / `test:` / `chore:`
3. 确保单元测试通过：

   ```bash
   ./gradlew testDebugUnitTest
   ```

4. 新增功能请附带对应单元测试（`app/src/test/`，遵循 AAA 结构，测试名描述行为）

## 代码风格

- Kotlin 官方代码风格（`kotlin.code.style=official`）
- 单文件建议 < 800 行，单函数 < 50 行，嵌套 < 4 层，优先早返回
- 注释使用中文，与现有代码注释密度保持一致
- 资源字符串统一放 `res/values/strings_*.xml`（按域拆分），中英双语同步维护（`values-en/`）
- 网络层禁止散落网关字面量——出站收口统一走 `StarggleGateway`（有全仓守卫测试锁定）

## 注意事项

- 所有注入外部 LLM 的提示词**禁止使用 emoji**（部分上游服务会报错），用纯文字替代
- Room 数据库变更必须走 Migration，实体改动同步更新快照/导出逻辑
- 涉及数据删除、会话恢复点的改动请补充对应回归测试（历史上有过撤回/重回路径的隐性回归）
