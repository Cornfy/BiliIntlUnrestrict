package me.bili.unrestrict.hook

import io.github.libxposed.api.XposedModule
import me.bili.unrestrict.util.XLog
import java.lang.reflect.Method

internal class KntrCommentCaptureHook(
    private val module: XposedModule,
    private val readCookie: () -> String,
    private val onPublished: (PublishedComment, String, String) -> Unit
) {
    private val installed = HashSet<Method>()

    @Synchronized
    fun install(loader: ClassLoader) {
        try {
            val request = loader.loadClass("com.bapis.bilibili.main.community.reply.v1.KAddReplyReq")
            val continuation = loader.loadClass("kotlin.coroutines.jvm.internal.ContinuationImpl")
            val replyInfo = loader.loadClass("com.bapis.bilibili.main.community.reply.v1.KReplyInfo")
            val method = findRequestAddReplyMethod(loader, request, continuation)
                ?: throw NoSuchMethodException("kntr requestAddReply not found")
            if (method in installed) return
            val parser = KntrCommentResponseParser(replyInfo)
            module.hook(method).intercept { chain ->
                // Preserve host exceptions. A resumed invocation has a null request;
                // all record metadata comes from the completed reply instead.
                val result = chain.proceed()
                try {
                    parser.parse(result, System.currentTimeMillis())?.let {
                        onPublished(it, readCookie(), "kntr.requestAddReply")
                    }
                } catch (t: Throwable) {
                    XLog.w("[CommentCapture] Kntr 返回解析失败: ${t.javaClass.simpleName}")
                }
                result
            }
            installed.add(method)
            XLog.i("[CommentCapture] Kntr requestAddReply 挂载成功")
        } catch (t: Throwable) {
            XLog.w("[CommentCapture] Kntr 挂载失败: ${t.message}")
        }
    }

    private fun findRequestAddReplyMethod(
        loader: ClassLoader,
        request: Class<*>,
        continuation: Class<*>
    ): Method? {
        val candidates = sequence {
            yield("kntr.common.comment.publish.api.b")
            yield("kntr.common.comment.publish.api.a")
            yield("kntr.common.comment.publish.api.CommentPostApiKt")
            for (ch in 'c'..'z') {
                yield("kntr.common.comment.publish.api.$ch")
            }
        }
        for (className in candidates) {
            val clazz = try {
                loader.loadClass(className)
            } catch (_: ClassNotFoundException) {
                continue
            }
            val match = clazz.declaredMethods.firstOrNull { method ->
                val params = method.parameterTypes
                params.size == 2 && params[0] == request && params[1] == continuation
            }
            if (match != null) return match
        }
        return null
    }
}
