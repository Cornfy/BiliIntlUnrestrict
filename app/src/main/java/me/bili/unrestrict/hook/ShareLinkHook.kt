package me.bili.unrestrict.hook

import android.os.Bundle
import io.github.libxposed.api.XposedModule
import me.bili.unrestrict.util.XLog
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * 6.5.0: ShareTargetTask Runnable -> /x/share/click -> share delegate -> BaseShareParam.
 * Discover obfuscated field/implementation names by type, never by their one-letter names.
 * No clipboard/network hooks. Only the two selected channels receive modified parameters.
 */
class ShareLinkHook(private val module: XposedModule) {
    private val textShareTypes = setOf(
        "com.bilibili.socialize.share.core.shareparam.ShareParamText",
        "com.bilibili.socialize.share.core.shareparam.ShareParamVideo",
        "com.bilibili.socialize.share.core.shareparam.ShareParamWebPage",
    )
    private var installed = false
    private var parameterHookInstalled = false
    private val hooked = mutableSetOf<Executable>()
    private val state = ShareLinkState<Bundle>()
    private val videoIds = object : LinkedHashMap<String, String>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 128
    }

    @Synchronized
    fun install(loader: ClassLoader) {
        if (installed) return
        installDynamicShare(loader)
        try {
            val taskClass = loader.loadClass("com.bilibili.app.comm.supermenu.share.v2.ShareTargetTask")
            val bundleField = taskClass.declaredFields.single { it.type == Bundle::class.java }
                .apply { isAccessible = true }
            val channelFields = taskClass.declaredFields.filter { it.type == String::class.java }
                .onEach { it.isAccessible = true }
            check(channelFields.isNotEmpty()) { "缺少分享渠道字段" }
            val runners = taskClass.declaredFields.map { it.type }.distinct().filter {
                Runnable::class.java.isAssignableFrom(it) &&
                    it.declaredFields.count { field -> field.type == taskClass } == 1
            }
            check(runners.isNotEmpty()) { "分享任务结构不匹配" }

            val base = loader.loadClass("com.bilibili.socialize.share.core.shareparam.BaseShareParam")
            val constructor = base.getDeclaredConstructor(
                String::class.java, String::class.java, String::class.java,
            )
            if (!parameterHookInstalled) {
                module.hook(constructor).intercept { chain ->
                    val content = state.current
                    if (content == null || !ConfigManager.cleanShareLinks ||
                        chain.thisObject?.javaClass?.name !in textShareTypes) chain.proceed()
                    else {
                        // Final construction occurs after both server replacement and tracking injection.
                        val result = chain.proceed(arrayOf(content.title, content.text, content.url))
                        XLog.i("🔗 [ShareLinkHook] 已净化分享文本")
                        result
                    }
                }
                parameterHookInstalled = true
            }

            installVideoIdCapture(loader)
            for (runner in runners) {
                val owner = runner.declaredFields.single { it.type == taskClass }
                    .apply { isAccessible = true }
                hookOnce(runner.getDeclaredMethod("run")) { method ->
                    module.hook(method).intercept { chain ->
                        runCatching {
                            val task = owner.get(chain.thisObject)
                            installDelegate(taskClass)
                            val bundle = bundleField.get(task) as? Bundle
                            val channel = channelFields.mapNotNull { it.get(task) as? String }
                                .filter(ShareLinkFormatter::isTargetChannel).singleOrNull()
                            if (bundle != null) {
                                state.capture(bundle, null, null)
                                if (ConfigManager.cleanShareLinks && ShareLinkFormatter.isTargetChannel(channel) &&
                                    bundle.getString("params_type") in setOf("type_video", "type_web", "type_text")) {
                                    val content = ShareLinkFormatter.format(
                                        bundle.getString("params_title"), bundle.getString("params_target_url"),
                                    ) { av -> synchronized(videoIds) { videoIds[av] } }
                                    if (content != null) state.capture(bundle, channel, content)
                                }
                            }
                        }.onFailure { XLog.w("[ShareLinkHook] 分享探测失败: ${it.javaClass.simpleName}") }
                        chain.proceed()
                    }
                }
            }
            installed = true
            XLog.i("✅ [ShareLinkHook] 分享净化监听就绪")
        } catch (t: Throwable) {
            XLog.w("[ShareLinkHook] 当前分享结构未适配: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun installDynamicShare(loader: ClassLoader) {
        val continuation = runCatching {
            loader.loadClass("kotlin.coroutines.jvm.internal.ContinuationImpl")
        }.getOrNull() ?: return
        val string = String::class.java

        runCatching {
            val handler = loader.loadClass("kntr.common.share.common.handler.copy.a")
            val request = loader.loadClass("g9p")
            handler.getDeclaredMethod("d", request, continuation)
            val text = request.getField("g")
            val applyResponse = request.getDeclaredMethod("j", loader.loadClass("bq91"))
            hookOnce(applyResponse) { method ->
                module.hook(method).intercept { chain ->
                    val original = chain.thisObject
                    val current = text.get(original) as? String
                    if (ConfigManager.cleanShareLinks && current != null &&
                        ShareLinkFormatter.isCleanDynamicText(current)) {
                        XLog.i("[ShareLinkHook] 已保留动态复制长链")
                        original
                    } else chain.proceed()
                }
            }
            val constructor = request.getDeclaredConstructor(string)
            val payload = loader.loadClass("ap91")
            val title = payload.getField("a")
            val url = payload.getField("c")
            for (factoryName in listOf("sdx", "g79")) {
                runCatching {
                    val factory = loader.loadClass(factoryName)
                    val source = factory.getDeclaredField("c").apply { isAccessible = true }
                    hookOnce(factory.getDeclaredMethod("invoke")) { method ->
                        module.hook(method).intercept { chain ->
                            val original = chain.proceed()
                            if (!ConfigManager.cleanShareLinks || !request.isInstance(original)) {
                                return@intercept original
                            }
                            runCatching readPayload@{
                                val data = source.get(chain.thisObject)
                                if (!payload.isInstance(data)) return@readPayload original
                                val content = ShareLinkFormatter.formatDynamic(
                                    title.get(data) as? String, url.get(data) as? String,
                                ) ?: return@readPayload original
                                constructor.newInstance(content.text).also {
                                    XLog.i("[ShareLinkHook] 已净化动态复制链接")
                                }
                            }.getOrDefault(original)
                        }
                    }
                }
            }
        }

        runCatching {
            val handler = loader.loadClass("kntr.common.share.common.handler.generic.a")
            val request = loader.loadClass("y330")
            val mode = loader.loadClass("kntr.common.share.core.model.ShareMode")
            handler.getDeclaredMethod("d", request, continuation)
            val constructor = request.getDeclaredConstructor(
                loader.loadClass("ht80"), string, string, string, string, mode,
            )
            hookOnce(constructor) {
                module.hook(it).intercept { chain ->
                    if (!ConfigManager.cleanShareLinks || (chain.args[5] as? Enum<*>)?.name != "Link") {
                        return@intercept chain.proceed()
                    }
                    val content = ShareLinkFormatter.formatDynamic(
                        chain.args[1] as? String, chain.args[3] as? String,
                    ) ?: return@intercept chain.proceed()
                    val args = chain.args.toTypedArray()
                    args[1] = content.title
                    args[2] = content.text
                    args[3] = content.url
                    chain.proceed(args)
                }
            }
            val shareMode = request.getField("g")
            val url = request.getField("j")
            val applyResponse = request.getDeclaredMethod("j", loader.loadClass("bq91"))
            hookOnce(applyResponse) { method ->
                module.hook(method).intercept { chain ->
                    val original = chain.thisObject
                    if (ConfigManager.cleanShareLinks &&
                        (shareMode.get(original) as? Enum<*>)?.name == "Link" &&
                        ShareLinkFormatter.formatDynamic(null, url.get(original) as? String) != null) {
                        original
                    } else chain.proceed()
                }
            }
        }
    }

    /** The helper's static interface field holds the actual implementation selected by the app. */
    private fun installDelegate(taskClass: Class<*>) {
        for (type in taskClass.declaredFields.map { it.type }.distinct()) {
            if (type.isPrimitive || type.name.startsWith("java.") || type.name.startsWith("android.")) continue
            for (field in type.declaredFields) {
                if (!Modifier.isStatic(field.modifiers) || !field.type.isInterface) continue
                if (field.type.methods.none(::isDispatch)) continue
                field.isAccessible = true
                val delegate = field.get(null) ?: continue
                val dispatch = delegate.javaClass.methods.singleOrNull(::isDispatch) ?: continue
                hookOnce(dispatch) { method ->
                    module.hook(method).intercept { chain ->
                        state.within(chain.args[0] as? Bundle, chain.args[1] as? String,
                            ConfigManager.cleanShareLinks) { chain.proceed() }
                    }
                    XLog.i("🔍 [ShareLinkHook] 已定位分享分发器: ${method.declaringClass.name}.${method.name}")
                }
            }
        }
    }

    private fun isDispatch(method: Method) = !Modifier.isStatic(method.modifiers) &&
        method.returnType == Void.TYPE &&
        method.parameterTypes.contentEquals(arrayOf(Bundle::class.java, String::class.java))

    private fun installVideoIdCapture(loader: ClassLoader) {
        runCatching {
            val compat = loader.loadClass("com.bilibili.droid.BVCompat")
            val select = compat.declaredMethods.single {
                Modifier.isStatic(it.modifiers) && it.returnType == String::class.java &&
                    it.parameterTypes.contentEquals(arrayOf(String::class.java, String::class.java))
            }
            hookOnce(select) { method ->
                module.hook(method).intercept { chain ->
                    val av = chain.args[0] as? String
                    val bv = chain.args[1] as? String
                    if (av != null && bv != null && ShareLinkFormatter.isAvid(av) && ShareLinkFormatter.isBvid(bv)) {
                        synchronized(videoIds) { videoIds[av] = bv }
                    }
                    chain.proceed()
                }
            }
        }.onFailure { XLog.w("[ShareLinkHook] BV 对应关系不可用，仅处理原生 BV 长链") }
    }

    @Synchronized
    private fun <T : Executable> hookOnce(method: T, install: (T) -> Unit) {
        if (method in hooked) return
        install(method)
        hooked.add(method)
    }
}
