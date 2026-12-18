package edu.campus.market

import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException

class RequestErrorTest {
    @Test fun networkFailuresOfferAnAction() {
        assertEquals("暂时无法连接，请检查网络后重试", requestError(SocketTimeoutException()))
        assertEquals("无法建立安全连接，请稍后重试", requestError(SSLHandshakeException("trust anchor")))
    }

    @Test fun keepsRemainingAttemptsButHidesInternalServerDetails() {
        fun error(code: Int, text: String) = requestError(
            runCatching { Api.decode(code, text, false) }.exceptionOrNull()!!
        )
        assertEquals("账号或密码错误，还可尝试 2 次", error(401, """{"error":"账号或密码错误，还可尝试 2 次"}"""))
        assertEquals("服务暂时不可用，请稍后重试", error(503, """{"error":"backend failure"}"""))
        assertEquals("服务暂时不可用，请稍后重试", error(200, "<html>offline</html>"))
    }
}
