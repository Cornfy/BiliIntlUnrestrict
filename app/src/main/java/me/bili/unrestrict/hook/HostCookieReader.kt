package me.bili.unrestrict.hook

import android.webkit.CookieManager

/**
 * Reads host session cookies from BiliAccounts CookieInfo first, falling back to
 * WebView CookieManager when native account cookies are unavailable.
 */
internal object HostCookieReader {
    fun read(loader: ClassLoader?): String {
        val accountCookies = loader?.let(::readAccountCookies).orEmpty()
        val webCookies = readWebViewCookies()
        return mergeCookies(accountCookies, webCookies)
    }

    internal fun readAccountCookies(loader: ClassLoader): Map<String, String> {
        return try {
            val cookieInfoClass = loader.loadClass("com.bilibili.lib.accounts.model.CookieInfo")
            val method = findCookieInfoMethod(loader, cookieInfoClass) ?: return emptyMap()
            val cookieInfo = method.invoke(null) ?: return emptyMap()
            extractCookieMap(cookieInfo, cookieInfoClass)
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    internal fun extractCookieMap(cookieInfo: Any, cookieInfoClass: Class<*> = cookieInfo.javaClass): Map<String, String> {
        val listField = cookieInfoClass.fields.firstOrNull { List::class.java.isAssignableFrom(it.type) }
            ?: cookieInfoClass.declaredFields.firstOrNull { List::class.java.isAssignableFrom(it.type) }
                ?.apply { isAccessible = true }
            ?: return emptyMap()
        val items = listField.get(cookieInfo) as? List<*> ?: return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (item in items) {
            if (item == null) continue
            val beanClass = item.javaClass
            val name = readStringField(item, beanClass, "name", "a") ?: continue
            val value = readStringField(item, beanClass, "value", "b") ?: continue
            if (name.isNotBlank() && value.isNotBlank()) {
                result[name] = value
            }
        }
        return result
    }

    internal fun mergeCookies(primary: Map<String, String>, fallbackHeader: String): String {
        val merged = LinkedHashMap<String, String>()
        for (part in fallbackHeader.split(';')) {
            val idx = part.indexOf('=')
            if (idx <= 0) continue
            val key = part.substring(0, idx).trim()
            val value = part.substring(idx + 1).trim()
            if (key.isNotEmpty() && value.isNotEmpty()) {
                merged[key] = value
            }
        }
        merged.putAll(primary)
        return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun findCookieInfoMethod(loader: ClassLoader, cookieInfoClass: Class<*>): java.lang.reflect.Method? {
        val candidates = linkedSetOf<Class<*>>()
        runCatching { loader.loadClass("com.bilibili.lib.accounts.BiliAccounts") }.getOrNull()?.let(candidates::add)
        runCatching { loader.loadClass("com.bilibili.lib.accounts.BiliAccountsKt") }.getOrNull()?.let { ktClass ->
            for (method in ktClass.declaredMethods) {
                for (param in method.parameterTypes) {
                    if (!param.isPrimitive && param != String::class.java && !param.name.startsWith("kotlin.")) {
                        candidates.add(param)
                    }
                }
            }
        }
        for (candidate in candidates) {
            val match = candidate.declaredMethods.firstOrNull {
                java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                    it.parameterCount == 0 &&
                    it.returnType == cookieInfoClass
            }
            if (match != null) {
                match.isAccessible = true
                return match
            }
        }
        return null
    }

    private fun readStringField(instance: Any, clazz: Class<*>, serializedName: String, fallbackName: String): String? {
        val byAnnotation = clazz.declaredFields.firstOrNull { field ->
            field.type == String::class.java && field.annotations.any { ann ->
                ann.annotationClass.java.name == "com.google.gson.annotations.SerializedName" &&
                    runCatching { ann.javaClass.getMethod("value").invoke(ann) as? String }.getOrNull() == serializedName
            }
        }
        val field = byAnnotation
            ?: runCatching { clazz.getField(fallbackName) }.getOrNull()
            ?: runCatching { clazz.getDeclaredField(fallbackName) }.getOrNull()
            ?: return null
        field.isAccessible = true
        return field.get(instance) as? String
    }

    private fun readWebViewCookies(): String {
        val manager = try {
            CookieManager.getInstance()
        } catch (_: Throwable) {
            return ""
        }
        val urls = listOf("https://bilibili.com", "https://www.bilibili.com", "https://api.bilibili.com")
        val merged = LinkedHashMap<String, String>()
        for (url in urls) {
            val raw = try {
                manager.getCookie(url).orEmpty()
            } catch (_: Throwable) {
                ""
            }
            for (part in raw.split(';')) {
                val idx = part.indexOf('=')
                if (idx <= 0) continue
                val key = part.substring(0, idx).trim()
                val value = part.substring(idx + 1).trim()
                if (key.isNotEmpty() && value.isNotEmpty()) {
                    merged.putIfAbsent(key, value)
                }
            }
        }
        return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }
}
