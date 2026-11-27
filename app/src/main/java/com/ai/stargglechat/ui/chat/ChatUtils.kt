// ChatUtils.kt 或直接在 ChatScreen.kt 中添加

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.graphics.Color

/**
 * 格式化AI消息文本：括号内容添加斜体、灰色样式
 * 对应 Web 端 formatResponseText
 */
fun formatAIResponseText(text: String, isDarkMode: Boolean = true): AnnotatedString {
    val builder = AnnotatedString.Builder()
    val regex = Regex("([（(])([^）)]+)([）)])")
    var lastIndex = 0

    regex.findAll(text).forEach { match ->
        val start = match.range.first
        val end = match.range.last + 1

        // 添加括号前的普通文本
        if (start > lastIndex) {
            builder.append(text.substring(lastIndex, start))
        }

        // 添加带样式的括号内容
        val sceneColor = if (isDarkMode) Color(0xFFCCCCCC) else Color(0xFF666666)
        builder.pushStyle(
            SpanStyle(
                color = sceneColor,
                fontStyle = FontStyle.Italic
            )
        )
        builder.append(text.substring(start, end))
        builder.pop()

        lastIndex = end
    }

    // 添加剩余部分
    if (lastIndex < text.length) {
        builder.append(text.substring(lastIndex))
    }

    return builder.toAnnotatedString()
}