package com.devstdio.plist.keys

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.intellij.openapi.diagnostic.logger
import com.intellij.psi.PsiFile

enum class KeySource(val resource: String, val docBase: String) {
    INFO_PLIST("/keys/info-plist.json", "https://developer.apple.com/documentation/bundleresources/information-property-list/"),
    ENTITLEMENTS("/keys/entitlements.json", "https://developer.apple.com/documentation/bundleresources/entitlements/"),
    PRIVACY("/keys/privacy-manifest.json", "https://developer.apple.com/documentation/bundleresources/privacy-manifest-files"),
}

data class AppleKey(
    val key: String,
    /** string | number | boolean | array | dict | date | data */
    val type: String,
    val description: String,
    val platforms: List<String>,
    val values: List<String>,
    val source: KeySource,
) {
    val docUrl: String
        get() = if (source == KeySource.PRIVACY) source.docBase else source.docBase + key.lowercase()
}

object AppleKeyCatalog {
    private class Raw(
        val key: String? = null,
        val type: String? = null,
        val description: String? = null,
        val platforms: List<String>? = null,
        val values: List<String>? = null,
    )

    private val byKey: Map<String, List<AppleKey>> by lazy {
        val result = LinkedHashMap<String, MutableList<AppleKey>>()
        for (source in KeySource.entries) {
            for (k in load(source)) result.getOrPut(k.key) { mutableListOf() }.add(k)
        }
        result
    }

    private fun load(source: KeySource): List<AppleKey> = try {
        val stream = AppleKeyCatalog::class.java.getResourceAsStream(source.resource) ?: return emptyList()
        val raws: List<Raw> = stream.bufferedReader(Charsets.UTF_8).use {
            Gson().fromJson(it, object : TypeToken<List<Raw>>() {}.type)
        }
        raws.mapNotNull { r ->
            val key = r.key ?: return@mapNotNull null
            AppleKey(key, r.type ?: "string", r.description.orEmpty(), r.platforms.orEmpty(), r.values.orEmpty(), source)
        }
    } catch (e: Exception) {
        logger<AppleKeyCatalog>().warn("Cannot load ${source.resource}", e)
        emptyList()
    }

    /** Catalogs relevant for a file, derived from its name. */
    fun sourcesFor(fileName: String): Set<KeySource> {
        val lower = fileName.lowercase()
        return when {
            lower.endsWith(".entitlements") -> setOf(KeySource.ENTITLEMENTS)
            lower.endsWith(".xcprivacy") -> setOf(KeySource.PRIVACY)
            lower.startsWith("info") -> setOf(KeySource.INFO_PLIST)
            else -> KeySource.entries.toSet()
        }
    }

    fun sourcesFor(file: PsiFile?): Set<KeySource> = sourcesFor(file?.originalFile?.name ?: file?.name ?: "")

    fun keysFor(sources: Set<KeySource>): List<AppleKey> =
        byKey.values.flatten().filter { it.source in sources }

    fun lookup(key: String, sources: Set<KeySource> = KeySource.entries.toSet()): AppleKey? =
        byKey[key]?.firstOrNull { it.source in sources }
}
