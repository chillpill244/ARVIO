package com.arflix.tv.data.repository

import com.arflix.tv.data.model.CatalogConfig
import com.arflix.tv.data.model.CatalogKind
import com.arflix.tv.data.model.CatalogSourceType
import com.arflix.tv.data.model.CollectionGroupKind
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

internal data class CustomCollectionRail(
    val key: String,
    val title: String,
    val packId: String,
    val packName: String,
    val entries: List<CollectionTemplateEntry>
)

/**
 * Stateless collections JSON pack importer.
 * Accepts:
 * - `{ "name": "...", "collections": [ ... ] }`
 * - A JSON array `[ { "title": "...", "folders": [ ... ] }, ... ]`
 * - A single collection object `{ "title": "...", "folders": [ ... ] }`
 *
 * Uses `Gson().fromJson` for older Gson compatibility.
 */
internal object CustomCollections {
    const val PACK_ID_PREFIX = "usercol_"
    private val gson = Gson()

    fun isCustom(config: CatalogConfig): Boolean =
        config.packId?.startsWith(PACK_ID_PREFIX) == true &&
            !config.collectionRailKey.isNullOrBlank() &&
            !config.isPreinstalled

    fun looksLikeCollections(json: String): Boolean =
        runCatching {
            val trimmed = json.trimStart()
            if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return@runCatching false
            val root = gson.fromJson(trimmed, JsonElement::class.java) ?: return@runCatching false
            collectionObjects(root).isNotEmpty()
        }.getOrDefault(false)

    fun parse(json: String, url: String?): Result<List<CustomCollectionRail>> = runCatching {
        require(json.length <= 2_500_000) { "Collections document is too large" }
        val root = gson.fromJson(json, JsonElement::class.java)
            ?: error("Invalid JSON document")
        val collections = collectionObjects(root)
        require(collections.isNotEmpty() && collections.size <= 100) { "Invalid collections count" }
        val packId = PACK_ID_PREFIX + sha256Short(url?.trim() ?: json)
        val packName = (root as? JsonObject)?.str("name")
            ?: collections.singleOrNull()?.str("title")
            ?: url?.let { runCatching { URI(it).host }.getOrNull() }
            ?: "Imported collections"
        val rails = collections.mapIndexedNotNull { idx, col ->
            val rawId = col.str("id") ?: col.str("title") ?: "collection_$idx"
            val title = col.str("title") ?: return@mapIndexedNotNull null
            val railKey = "${packId}_${slugify(rawId)}"
            val folders = (col.get("folders") as? JsonArray)?.mapIndexedNotNull { fIdx, el ->
                val folderObj = el as? JsonObject ?: return@mapIndexedNotNull null
                val folderId = "collection_${railKey}_${slugify(folderObj.str("id") ?: folderObj.str("title") ?: "f$fIdx")}"
                ArvioCollections.parseFolder(folderObj, CollectionGroupKind.NETWORK, railKey)
                    ?.copy(id = folderId, railKey = railKey, packId = packId, packName = packName)
            }.orEmpty()
            if (folders.isEmpty()) null
            else CustomCollectionRail(
                key = railKey,
                title = title,
                packId = packId,
                packName = packName,
                entries = folders
            )
        }
        require(rails.isNotEmpty()) { "No supported folders/sources found" }
        require(rails.sumOf { it.entries.size } <= 600) { "Too many folders in pack" }
        rails
    }

    fun catalogs(rails: List<CustomCollectionRail>): List<CatalogConfig> = rails.flatMap { rail ->
        listOf(
            CatalogConfig(
                id = "collection_rail_${rail.key}",
                title = rail.title,
                sourceType = CatalogSourceType.PREINSTALLED,
                isPreinstalled = false,
                kind = CatalogKind.COLLECTION_RAIL,
                collectionGroup = CollectionGroupKind.NETWORK,
                collectionRailKey = rail.key,
                packId = rail.packId,
                packName = rail.packName
            )
        ) + rail.entries.map { entry ->
            CatalogConfig(
                id = entry.id,
                title = entry.title,
                sourceType = CatalogSourceType.PREINSTALLED,
                isPreinstalled = false,
                kind = CatalogKind.COLLECTION,
                collectionGroup = entry.group,
                collectionRailKey = rail.key,
                packId = rail.packId,
                packName = rail.packName,
                collectionDescription = entry.description,
                collectionCoverImageUrl = entry.coverImageUrl,
                collectionFocusGifUrl = entry.focusGifUrl ?: entry.coverImageUrl,
                collectionHeroImageUrl = entry.heroImageUrl,
                collectionHeroVideoUrl = entry.heroVideoUrl,
                collectionClearLogoUrl = entry.clearLogoUrl,
                collectionTileShape = entry.tileShape,
                collectionHideTitle = entry.hideTitle,
                collectionSources = entry.sources
            )
        }
    }

    fun merge(current: List<CatalogConfig>, imported: List<CatalogConfig>): List<CatalogConfig> {
        val packId = imported.firstOrNull()?.packId ?: return current
        val kept = current.filterNot { it.packId == packId }
        return kept + imported
    }

    private fun collectionObjects(root: JsonElement): List<JsonObject> {
        val candidates = when {
            root.isJsonArray -> root.asJsonArray.mapNotNull { it as? JsonObject }
            root.isJsonObject -> {
                val obj = root.asJsonObject
                val nested = obj.get("collections") as? JsonArray
                if (nested != null) nested.mapNotNull { it as? JsonObject }
                else if (obj.get("folders") is JsonArray) listOf(obj)
                else emptyList()
            }
            else -> emptyList()
        }
        return candidates.filter { it.get("folders") is JsonArray }
    }

    private fun JsonObject.str(key: String): String? {
        val el = get(key) ?: return null
        if (!el.isJsonPrimitive) return null
        return el.asString.trim().takeIf { it.isNotEmpty() }
    }

    private fun slugify(value: String): String =
        value.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "x" }

    private fun sha256Short(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            .take(6).joinToString("") { "%02x".format(it) }
}
