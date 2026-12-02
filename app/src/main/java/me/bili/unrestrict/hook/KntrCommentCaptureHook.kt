package me.bili.unrestrict.hook

import io.github.libxposed.api.XposedModule
import me.bili.unrestrict.util.XLog

internal class KntrCommentCaptureHook(
    private val module: XposedModule,
    private val readCookie: () -> String,
    private val onPublished: (PublishedComment, String, String) -> Unit
) {
    private val installed = HashSet<java.lang.reflect.Method>()

    @Synchronized
    fun install(loader: ClassLoader) {
        try {
            val request = loader.loadClass("com.bapis.bilibili.main.community.reply.v1.KAddReplyReq")
            val continuation = loader.loadClass("kotlin.coroutines.jvm.internal.ContinuationImpl")
            val (method, parser) = try {
                val legacy = loader.loadClass("kntr.common.comment.publish.api.b")
                    .getDeclaredMethod("b", request, continuation)
                legacy to KntrCommentResponseParser(
                    loader.loadClass("kntr.common.comment.publish.api.a"))
            } catch (_: ReflectiveOperationException) {
                val current = loader.loadClass("kntr.common.comment.publish.api.a")
                    .getDeclaredMethod("b", request, continuation)
                current to KntrCommentResponseParser(loader.loadClass("p11"))
            }
            if (method in installed) return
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
}
