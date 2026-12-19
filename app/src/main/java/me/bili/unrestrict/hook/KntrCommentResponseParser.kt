package me.bili.unrestrict.hook

import java.lang.reflect.Field
import java.util.concurrent.ConcurrentHashMap

/** Host-side getters are resolved once; no dependency on the host protobuf runtime. */
internal class KntrCommentResponseParser(private val replyInfoClass: Class<*>) {
    private val id = replyInfoClass.getMethod("getId")
    private val oid = replyInfoClass.getMethod("getOid")
    private val type = replyInfoClass.getMethod("getType")
    private val root = replyInfoClass.getMethod("getRoot")
    private val parent = replyInfoClass.getMethod("getParent")
    private val mid = replyInfoClass.getMethod("getMid")
    private val ctime = replyInfoClass.getMethod("getCtime")
    private val content = replyInfoClass.getMethod("getContent")
    private val message = content.returnType.getMethod("getMessage")

    private class CachedField(val field: Field?)

    private val replyFields = ConcurrentHashMap<Class<*>, CachedField>()

    fun parse(result: Any?, now: Long): PublishedComment? {
        // Ignores COROUTINE_SUSPENDED and Result.Failure, accepting both immediate
        // completion and the re-entry from requestAddReply's continuation.
        val reply = extractReply(result) ?: return null
        val rpid = (id.invoke(reply) as Number).toLong()
        val objectId = (oid.invoke(reply) as Number).toLong()
        val subjectType = (type.invoke(reply) as Number).toLong()
        val rootId = (root.invoke(reply) as Number).toLong()
        val parentId = (parent.invoke(reply) as Number).toLong()
        if (rpid <= 0 || objectId <= 0 || subjectType !in 1..Int.MAX_VALUE.toLong() ||
            rootId < 0 || parentId < 0) return null
        val seconds = (ctime.invoke(reply) as Number).toLong()
        val text = content.invoke(reply)?.let { message.invoke(it) as? String }.orEmpty()
        return PublishedComment(rpid, objectId, subjectType.toInt(), rootId, parentId,
            (mid.invoke(reply) as Number).toLong(), text,
            if (seconds in 1..Long.MAX_VALUE / 1000) seconds * 1000 else now)
    }

    private fun extractReply(result: Any?): Any? {
        if (result == null) return null
        if (replyInfoClass.isInstance(result)) return result
        val resultClass = result.javaClass
        val name = resultClass.name
        if (name == "kotlin.coroutines.intrinsics.CoroutineSingletons" ||
            name == "kotlin.Result\$Failure") return null
        val field = replyFields.getOrPut(resultClass) {
            CachedField(
                resultClass.fields.firstOrNull { it.type == replyInfoClass }
                    ?: resultClass.declaredFields.firstOrNull { it.type == replyInfoClass }
                        ?.apply { isAccessible = true }
            )
        }.field ?: return null
        return field.get(result)
    }
}
