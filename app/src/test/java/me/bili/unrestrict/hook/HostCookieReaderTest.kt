package me.bili.unrestrict.hook

import org.junit.Assert.assertEquals
import org.junit.Test

class HostCookieReaderTest {
    class FakeCookieBean(
        @JvmField val a: String,
        @JvmField val b: String
    )

    class FakeCookieInfo(
        @JvmField val a: List<FakeCookieBean>
    )

    @Test
    fun extractsAndMergesAccountCookiesOverFallback() {
        val info = FakeCookieInfo(
            listOf(
                FakeCookieBean("SESSDATA", "fresh_sess"),
                FakeCookieBean("bili_jct", "fresh_csrf"),
                FakeCookieBean("DedeUserID", "12345"),
                FakeCookieBean("", "ignored")
            )
        )
        val extracted = HostCookieReader.extractCookieMap(info)
        val merged = HostCookieReader.mergeCookies(extracted, "SESSDATA=old_sess; buvid3=abc")
        assertEquals("SESSDATA=fresh_sess; buvid3=abc; bili_jct=fresh_csrf; DedeUserID=12345", merged)
    }
}
