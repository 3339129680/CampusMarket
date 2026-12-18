package edu.campus.market

import java.io.IOException
import javax.net.ssl.SSLException

internal fun requestError(error: Throwable): String = when (error) {
    is SSLException -> "无法建立安全连接，请稍后重试"
    is IOException -> "暂时无法连接，请检查网络后重试"
    else -> error.localizedMessage?.takeIf { message ->
        message.isNotBlank() && message.length <= 40 && message.none { it == '{' || it == '[' }
    } ?: "服务暂时不可用，请稍后重试"
}
