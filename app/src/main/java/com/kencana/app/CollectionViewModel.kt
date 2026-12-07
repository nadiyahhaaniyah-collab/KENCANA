package com.kencana.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import java.util.Locale
import java.util.concurrent.Executors

data class CollectionUiState(
    val allMoments: List<Moment> = emptyList(),
    val filteredMoments: List<Moment> = emptyList(),
    val usedColors: Set<String> = emptySet(),
    val filter: Int = 0, // 0 = All, 1 = Camera Moments, 2 = Color Hunt, 3 = Friends Hunt
    val colorKey: String? = null,
    val searchQuery: String = "",
    val loaded: Boolean = false
)

/**
 * ViewModel (MVVM) untuk tab Collection: memuat data dari MomentStore + MomentCloudBackup
 * serta mengelola filter kategori, filter warna, dan pencarian SearchView.
 */
class CollectionViewModel(application: Application) : AndroidViewModel(application) {

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val _uiState = MutableLiveData(CollectionUiState())
    val uiState: LiveData<CollectionUiState> = _uiState

    fun load() {
        val app = getApplication<Application>()
        ioExecutor.execute {
            val moments = MomentStore.loadAll(app)
            val current = _uiState.value ?: CollectionUiState()
            val next = buildState(
                allMoments = moments,
                filter = current.filter,
                colorKey = current.colorKey,
                searchQuery = current.searchQuery,
                loaded = true
            )
            _uiState.postValue(next)

            if (moments.isEmpty()) {
                MomentCloudBackup.restoreIfEmpty(app) { restored ->
                    if (restored) load()
                }
            }
        }
    }

    fun setFilter(filter: Int) {
        val current = _uiState.value ?: CollectionUiState()
        val nextColor = if (filter == 0 || filter == 1) null else current.colorKey
        _uiState.value = buildState(
            allMoments = current.allMoments,
            filter = filter,
            colorKey = nextColor,
            searchQuery = current.searchQuery,
            loaded = current.loaded
        )
    }

    fun setColorKey(colorKey: String?) {
        val current = _uiState.value ?: CollectionUiState()
        _uiState.value = buildState(
            allMoments = current.allMoments,
            filter = current.filter,
            colorKey = colorKey,
            searchQuery = current.searchQuery,
            loaded = current.loaded
        )
    }

    fun setSearchQuery(query: String) {
        val current = _uiState.value ?: CollectionUiState()
        if (current.searchQuery == query) return
        _uiState.value = buildState(
            allMoments = current.allMoments,
            filter = current.filter,
            colorKey = current.colorKey,
            searchQuery = query,
            loaded = current.loaded
        )
    }

    private fun buildState(
        allMoments: List<Moment>,
        filter: Int,
        colorKey: String?,
        searchQuery: String,
        loaded: Boolean
    ): CollectionUiState {
        val used: Set<String> = if (filter == 3) {
            allMoments.filter { it.source == MomentStore.SOURCE_FRIENDS_HUNT }
                .flatMap { it.cellColors }.toSet()
        } else {
            allMoments.filter { it.source == MomentStore.SOURCE_COLOR_HUNT }
                .map { it.colorKey }.toSet()
        }

        val activeColor = if (loaded && colorKey != null && colorKey !in used) null else colorKey

        val byCategory = when (filter) {
            1 -> allMoments.filter { it.source == MomentStore.SOURCE_CAMERA }
            2 -> allMoments.filter {
                it.source == MomentStore.SOURCE_COLOR_HUNT &&
                    (activeColor == null || it.colorKey == activeColor)
            }
            3 -> allMoments.filter {
                it.source == MomentStore.SOURCE_FRIENDS_HUNT &&
                    (activeColor == null || activeColor in it.cellColors)
            }
            else -> allMoments
        }

        val q = searchQuery.trim().lowercase(Locale.getDefault())
        val filtered = if (q.isEmpty()) {
            byCategory
        } else {
            byCategory.filter { matchesQuery(it, q) }
        }

        return CollectionUiState(
            allMoments = allMoments,
            filteredMoments = filtered,
            usedColors = used,
            filter = filter,
            colorKey = activeColor,
            searchQuery = searchQuery,
            loaded = loaded
        )
    }

    private fun matchesQuery(moment: Moment, query: String): Boolean {
        val app = getApplication<Application>()
        if (moment.caption.lowercase(Locale.getDefault()).contains(query)) return true
        if (moment.roomCode.lowercase(Locale.getDefault()).contains(query)) return true

        val colorName = HuntColors.find(moment.colorKey)?.let {
            app.getString(it.name).lowercase(Locale.getDefault())
        }
        if (colorName != null && colorName.contains(query)) return true

        return moment.cellColors.any { key ->
            HuntColors.find(key)?.let {
                app.getString(it.name).lowercase(Locale.getDefault()).contains(query)
            } == true
        }
    }

    override fun onCleared() {
        ioExecutor.shutdown()
        super.onCleared()
    }
}