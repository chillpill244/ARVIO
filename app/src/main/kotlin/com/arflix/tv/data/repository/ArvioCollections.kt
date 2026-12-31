package com.arflix.tv.data.repository

import com.arflix.tv.data.model.CatalogConfig
import com.arflix.tv.data.model.CatalogKind
import com.arflix.tv.data.model.CatalogSourceType
import com.arflix.tv.data.model.CollectionGroupKind
import com.arflix.tv.data.model.CollectionSourceConfig
import com.arflix.tv.data.model.CollectionSourceKind
import com.arflix.tv.data.model.CollectionTileShape
import com.arflix.tv.data.model.cleanCatalogTitle
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.time.LocalDate
import java.util.Locale

/** One built-in Home row of designed collection folders. */
internal data class BuiltInCollectionRail(
    val catalogId: String,
    val title: String,
    val group: CollectionGroupKind,
    /** Null for core rails that keep the original group IDs (Streaming Services, Genres). */
    val railKey: String?,
    val packCollectionId: String,
    val entries: List<CollectionTemplateEntry>
)

/**
 * Built-in designed collections loaded from `/default-collections.json` (sourced from upstream main):
 * - Streaming Services (`collection_rail_service`)
 * - Genres (`collection_rail_genre`)
 * - Moods & Vibes (`collection_rail_kaptain_moods_and_vibes`)
 * - Awards (`collection_rail_kaptain_awards`)
 *
 * Only the rail entries are persisted with a profile. Folder tiles are stripped before storage/sync
 * ([withoutTiles]) and re-attached on every read ([withTiles]).
 */
internal object ArvioCollections {
    const val PACK_NAME = "Kaptain"
    private const val RESOURCE = "/default-collections.json"
    private const val EXTRA_RAIL_PREFIX = "collection_rail_kaptain_"
    private val TILE_ID = Regex("^collection_(featured|service|genre|franchise|decade|network|kaptain)_.+")
    private val gson = Gson()

    val rails: List<BuiltInCollectionRail> by lazy(::load)
    val entries: List<CollectionTemplateEntry> by lazy { rails.flatMap { it.entries } }

    val railCatalogs: List<CatalogConfig> by lazy {
        rails.map { rail ->
            CatalogConfig(
                id = rail.catalogId,
                title = rail.title,
                sourceType = CatalogSourceType.PREINSTALLED,
                isPreinstalled = true,
                kind = CatalogKind.COLLECTION_RAIL,
                collectionGroup = rail.group,
                collectionRailKey = rail.railKey,
                packName = rail.railKey?.let { PACK_NAME }
            )
        }
    }

    private val tilesByRail: Map<String, List<CatalogConfig>> by lazy {
        rails.associate { rail ->
            rail.catalogId to rail.entries.map { entry ->
                CatalogConfig(
                    id = entry.id,
                    title = entry.title,
                    sourceType = CatalogSourceType.PREINSTALLED,
                    isPreinstalled = true,
                    kind = CatalogKind.COLLECTION,
                    collectionGroup = entry.group,
                    collectionRailKey = entry.railKey,
                    packName = entry.packName,
                    collectionDescription = entry.description,
                    collectionCoverImageUrl = entry.coverImageUrl,
                    collectionFocusGifUrl = entry.coverImageUrl,
                    collectionHeroImageUrl = entry.heroImageUrl,
                    collectionHeroVideoUrl = entry.heroVideoUrl,
                    collectionClearLogoUrl = entry.clearLogoUrl,
                    collectionTileShape = entry.tileShape,
                    collectionHideTitle = entry.hideTitle,
                    collectionSources = entry.sources
                )
            }
        }
    }

    val tileCatalogs: List<CatalogConfig> by lazy { tilesByRail.values.flatten() }
    val railIds: Set<String> by lazy { rails.mapTo(linkedSetOf()) { it.catalogId } }

    fun isExtraRail(catalogId: String): Boolean = catalogId.startsWith(EXTRA_RAIL_PREFIX)

    private fun isTile(catalog: CatalogConfig): Boolean =
        catalog.kind == CatalogKind.COLLECTION && (catalog.isPreinstalled || TILE_ID.matches(catalog.id))

    /** [catalogs] as persisted and synced (tiles omitted). */
    fun withoutTiles(catalogs: List<CatalogConfig>): List<CatalogConfig> = catalogs.filterNot(::isTile)

    /** Saved [catalogs] with built-in folder tiles re-attached for every present built-in rail. */
    fun withTiles(catalogs: List<CatalogConfig>, hidden: Set<String>): List<CatalogConfig> {
        val saved = withoutTiles(catalogs)
        return saved + saved.flatMap { tilesByRail[it.id].orEmpty() }.filterNot { it.id in hidden }
    }

    private fun load(): List<BuiltInCollectionRail> {
        val stream = requireNotNull(ArvioCollections::class.java.getResourceAsStream(RESOURCE)) {
            "$RESOURCE is missing"
        }
        val text = stream.bufferedReader().use { it.readText() }
            .replace("{yearAgo}", LocalDate.now().minusYears(1).toString())
        val root = gson.fromJson(text, JsonObject::class.java)
        val collections = root?.getAsJsonArray("collections") ?: return emptyList()
        return collections.mapNotNull { element ->
            val json = element as? JsonObject ?: return@mapNotNull null
            val id = json.str("id") ?: return@mapNotNull null
            val title = json.str("title") ?: return@mapNotNull null
            val groupRaw = json.str("group")?.uppercase(Locale.US) ?: return@mapNotNull null
            val group = runCatching { CollectionGroupKind.valueOf(groupRaw) }.getOrNull() ?: return@mapNotNull null
            val railKey = json.str("railKey")
            val packCollectionId = json.str("packCollectionId") ?: id
            val folders = json.arr("folders").orEmptyList().mapNotNull { el ->
                val folderObj = el as? JsonObject ?: return@mapNotNull null
                parseFolder(folderObj, group, railKey)
            }
            BuiltInCollectionRail(
                catalogId = id,
                title = title,
                group = group,
                railKey = railKey,
                packCollectionId = packCollectionId,
                entries = folders
            )
        }
    }

    internal fun parseFolder(
        folder: JsonObject,
        group: CollectionGroupKind,
        railKey: String?
    ): CollectionTemplateEntry? {
        val id = folder.str("id") ?: return null
        val title = folder.str("title") ?: return null
        val sources = folder.arr("sources").orEmptyList().flatMap { el ->
            val sourceObj = el as? JsonObject ?: return@flatMap emptyList()
            parseSource(sourceObj)
        }
        if (sources.isEmpty()) return null
        val shape = when (folder.str("tileShape")?.uppercase(Locale.US)) {
            "POSTER" -> CollectionTileShape.POSTER
            else -> CollectionTileShape.LANDSCAPE
        }
        return CollectionTemplateEntry(
            id = id,
            title = title,
            group = group,
            coverImageUrl = folder.str("coverImageUrl").orEmpty(),
            tileShape = shape,
            hideTitle = folder.get("hideTitle")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: true,
            heroVideoUrl = folder.str("heroVideoUrl"),
            sources = sources,
            listMetadata = emptyList(),
            railKey = railKey,
            description = folder.str("description"),
            heroImageUrl = folder.str("heroBackdropUrl") ?: folder.str("heroImageUrl"),
            focusGifUrl = folder.str("focusGifUrl"),
            clearLogoUrl = folder.str("titleLogoUrl") ?: folder.str("clearLogoUrl"),
            packId = null,
            packName = PACK_NAME
        )
    }

    private fun parseSource(source: JsonObject): List<CollectionSourceConfig> {
        val label = cleanCatalogTitle(source.str("title"))
        val provider = source.str("provider")?.lowercase(Locale.US)
        val parsed = when {
            provider == "trakt" || source.str("traktListId") != null -> {
                val listId = source.str("traktListId") ?: return emptyList()
                listOf(
                    CollectionSourceConfig(
                        kind = CollectionSourceKind.TRAKT_LIST,
                        traktListId = listId
                    )
                )
            }
            provider == "mdblist" || source.str("mdblistSlug") != null -> {
                val slug = source.str("mdblistSlug") ?: return emptyList()
                listOf(
                    CollectionSourceConfig(
                        kind = CollectionSourceKind.MDBLIST_PUBLIC,
                        mdblistSlug = slug
                    )
                )
            }
            provider == "tmdb" || source.str("tmdbSourceType") != null -> parseTmdbSource(source)
            else -> emptyList()
        }
        return if (label != null) parsed.map { it.copy(title = label) } else parsed
    }

    private fun parseTmdbSource(source: JsonObject): List<CollectionSourceConfig> {
        val sourceType = source.str("tmdbSourceType")?.uppercase(Locale.US) ?: return emptyList()
        val tmdbId = source.get("tmdbId")?.takeUnless { it.isJsonNull }?.let {
            if (!it.isJsonPrimitive) return@let null
            it.asString.toIntOrNull()?.takeIf { id -> id > 0 }
        }
        val isTv = sourceType == "NETWORK" ||
            source.str("mediaType")?.uppercase(Locale.US) in setOf("TV", "SERIES", "SHOW")
        val media = if (isTv) "tv" else "movie"
        val sortBy = source.str("sortBy")?.takeUnless { it == "original" }
        return when (sourceType) {
            "PERSON", "DIRECTOR" -> tmdbId?.let {
                listOf(
                    CollectionSourceConfig(
                        kind = CollectionSourceKind.TMDB_PERSON,
                        tmdbPersonId = it,
                        tmdbCreditRole = if (sourceType == "DIRECTOR") "Director" else "Cast",
                        mediaType = media,
                        sortBy = sortBy
                    )
                )
            }.orEmpty()
            "COLLECTION" -> tmdbId?.let {
                listOf(
                    CollectionSourceConfig(
                        kind = CollectionSourceKind.TMDB_COLLECTION,
                        tmdbCollectionId = it
                    )
                )
            }.orEmpty()
            "LIST" -> tmdbId?.let {
                listOf(
                    CollectionSourceConfig(
                        kind = CollectionSourceKind.TMDB_LIST,
                        tmdbListId = it
                    )
                )
            }.orEmpty()
            else -> {
                val params = LinkedHashMap<String, String>()
                when (sourceType) {
                    "COMPANY" -> params["with_companies"] = tmdbId?.toString() ?: return emptyList()
                    "NETWORK" -> params["with_networks"] = tmdbId?.toString() ?: return emptyList()
                    "DISCOVER" -> Unit
                    else -> return emptyList()
                }
                (source.get("filters") as? JsonObject)?.let { putDiscoverFilters(it, isTv, params) }
                listOf(
                    CollectionSourceConfig(
                        kind = CollectionSourceKind.TMDB_DISCOVER,
                        mediaType = media,
                        sortBy = sortBy,
                        discoverParams = params
                    )
                )
            }
        }
    }

    private fun putDiscoverFilters(filters: JsonObject, isTv: Boolean, params: MutableMap<String, String>) {
        fun put(key: String, value: String?) {
            if (!value.isNullOrBlank()) params[key] = value
        }
        put("with_genres", filters.str("withGenres"))
        put("without_genres", filters.str("withoutGenres"))
        put(if (isTv) "first_air_date.gte" else "primary_release_date.gte", filters.str("releaseDateGte"))
        put(if (isTv) "first_air_date.lte" else "primary_release_date.lte", filters.str("releaseDateLte"))
        put("vote_average.gte", filters.str("voteAverageGte"))
        put("vote_average.lte", filters.str("voteAverageLte"))
        put("vote_count.gte", filters.str("voteCountGte"))
        put("with_original_language", filters.str("withOriginalLanguage"))
        put("with_origin_country", filters.str("withOriginCountry"))
        put("with_keywords", filters.str("withKeywords"))
        put("without_keywords", filters.str("withoutKeywords"))
        put("with_companies", filters.str("withCompanies"))
        put("without_companies", filters.str("withoutCompanies"))
        if (isTv) put("with_networks", filters.str("withNetworks"))
        put(if (isTv) "first_air_date_year" else "primary_release_year", filters.str("year"))
        put("watch_region", filters.str("watchRegion"))
        put("with_watch_providers", filters.str("withWatchProviders"))
        put("without_watch_providers", filters.str("withoutWatchProviders"))
    }

    private fun JsonObject.arr(key: String): JsonArray? = get(key) as? JsonArray
    private fun JsonArray?.orEmptyList() = this?.toList().orEmpty()

    private fun JsonObject.str(key: String): String? {
        val el = get(key) ?: return null
        if (!el.isJsonPrimitive) return null
        return el.asString.trim().takeIf { it.isNotEmpty() }
    }
}
