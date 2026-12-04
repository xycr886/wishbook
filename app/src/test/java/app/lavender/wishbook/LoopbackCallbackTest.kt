package app.lavender.wishbook

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.lavender.wishbook.ai.AiError
import app.lavender.wishbook.ai.Auth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import kotlin.concurrent.thread

/**
 * 复现 1.2 的问题：浏览器先建立一条不发数据的空连接（预连接），
 * 真正的授权回调必须仍然能被收到，而不是被空连接卡住。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class LoopbackCallbackTest {
    // Robolectric 的主线程就是测试线程，被 runBlocking 占着；这里让 Main 直接在当前线程执行
    @Before fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun query(url: String) = URI(url).rawQuery.split('&').associate {
        URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
    }

    private fun get(port: Int, path: String): String = Socket("127.0.0.1", port).use { s ->
        s.getOutputStream().write("GET $path HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nUser-Agent: test\r\n\r\n".toByteArray())
        s.getInputStream().bufferedReader().readText()
    }

    @Test fun idleConnectionDoesNotBlockCallback() = runBlocking {
        val sp = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("ai-test", Context.MODE_PRIVATE)
        val auth = Auth(sp)
        val stages = mutableListOf<String>()
        var health = ""; var wrongState = ""
        val started = System.currentTimeMillis()
        val error = runCatching {
            auth.login(openBrowser = { url ->
                val q = query(url)
                val port = URI(q.getValue("redirect_uri")).port
                assertEquals("S256", q["code_challenge_method"])
                assertEquals("dynamic_agent_client", q["client_id"])
                assertTrue(q.getValue("ext_agent_host_id").startsWith("urn:uuid:"))
                assertTrue("chatgpt.tokens.use.direct" in q.getValue("scope"))
                thread {
                    val idle = Socket("127.0.0.1", port)                     // 空的预连接，不发任何数据
                    health = get(port, "/")                                   // 健康检查
                    wrongState = get(port, "/auth/callback?code=x&state=old") // 旧的回调应该被拒绝并继续等
                    get(port, "/auth/callback?state=${q["state"]}&error=access_denied")
                    idle.close()
                }
            }) { stages += it }
        }.exceptionOrNull()
        assertTrue("应以授权被拒结束，实际：$error", error is AiError && "access_denied" in error.message!!)
        assertTrue("空连接不应拖住回调", System.currentTimeMillis() - started < 15_000)
        assertTrue(health.startsWith("HTTP/1.1 200"))
        assertTrue(wrongState.startsWith("HTTP/1.1 400"))
        assertTrue(stages.first().startsWith("等待浏览器回跳"))
    }
}
