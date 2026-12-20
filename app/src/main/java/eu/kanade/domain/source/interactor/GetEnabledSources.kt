package eu.kanade.domain.source.interactor

import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.mienna.MiennaPreferences
import eu.kanade.tachiyomi.source.mienna.isMienna
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import tachiyomi.domain.source.model.Pin
import tachiyomi.domain.source.model.Pins
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.repository.SourceRepository
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class GetEnabledSources(
    private val repository: SourceRepository,
    private val preferences: SourcePreferences,
    private val miennaPreferences: MiennaPreferences = Injekt.get(),
) {

    fun subscribe(): Flow<List<Source>> {
        val miennaConfiguredFlow = combine(
            miennaPreferences.baseUrl.changes(),
            miennaPreferences.bearerToken.changes(),
        ) { url, token -> url.isNotBlank() && token.isNotBlank() }

        return combine(
            preferences.pinnedSources.changes(),
            preferences.enabledLanguages.changes(),
            preferences.disabledSources.changes(),
            preferences.lastUsedSource.changes(),
            repository.getSources(),
            miennaConfiguredFlow,
        ) { args ->
            @Suppress("UNCHECKED_CAST")
            val pinnedSourceIds = args[0] as Set<String>

            @Suppress("UNCHECKED_CAST")
            val enabledLanguages = args[1] as Set<String>

            @Suppress("UNCHECKED_CAST")
            val disabledSources = args[2] as Set<String>
            val lastUsedSource = args[3] as Long

            @Suppress("UNCHECKED_CAST")
            val sources = args[4] as List<Source>
            val miennaConfigured = args[5] as Boolean

            sources
                .filter { source ->
                    when {
                        source.isMienna() -> miennaConfigured
                        source.isLocal() -> true
                        else -> source.lang in enabledLanguages
                    }
                }
                .filterNot { it.id.toString() in disabledSources }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
                .flatMap {
                    val flag = if ("${it.id}" in pinnedSourceIds) Pins.pinned else Pins.unpinned
                    val source = it.copy(pin = flag)
                    val toFlatten = mutableListOf(source)
                    if (source.id == lastUsedSource) {
                        toFlatten.add(source.copy(isUsedLast = true, pin = source.pin - Pin.Actual))
                    }
                    toFlatten
                }
        }
            .distinctUntilChanged()
    }
}
