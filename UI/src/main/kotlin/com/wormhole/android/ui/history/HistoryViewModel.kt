package com.wormhole.android.ui.history

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wormhole.android.ui.model.HistoryFilter
import com.wormhole.android.ui.model.UiDirection
import com.wormhole.android.ui.model.UiEffect
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiTransfer
import com.wormhole.android.ui.model.UiTransferStatus
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Debounce for name-only search input (plain coroutine delay; no Composable constant). */
private const val SEARCH_DEBOUNCE_MS = 250L
private const val KEY_DIRECTION = "history_direction"
private const val KEY_STATUSES = "history_statuses"
private const val KEY_QUERY = "history_query"
private const val KEY_SORT_NEWEST = "history_sort_newest_first"

/** One emission from the reactive coordinator flow, tagged so stale results can be ignored. */
private data class HistoryEmission(
    val generation: Int,
    val filter: HistoryFilter,
    val records: List<UiTransfer>,
    val errorMessage: String?,
)

/**
 * History ViewModel (UI/STAGE7_CONTRACT.md §5; Team F4).
 *
 * Owns no sockets, Room, DAO, ContentResolver, files, paths or secrets. The only
 * history data source is [HistoryCoordinator.history]; the only mutating action is
 * [HistoryCoordinator.deleteHistory], which removes a history record only.
 *
 * Filter/search/sort and the pending delete confirmation are held here, so they
 * survive configuration change. With an optional [SavedStateHandle] they also
 * survive process recreation; persisted rows themselves are always re-collected
 * from the coordinator and never cached in saved state or a companion object.
 *
 * No fake rows, progress, success, or timestamps are produced anywhere.
 */
class HistoryViewModel(
    private val coordinator: HistoryCoordinator,
    private val savedStateHandle: SavedStateHandle? = null,
) : ViewModel() {

    private val _state = MutableStateFlow<HistoryUiState>(HistoryUiState.Loading)
    val state: StateFlow<HistoryUiState> = _state.asStateFlow()

    private val _effects = MutableSharedFlow<UiEffect>(
        replay = 0,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val effects: SharedFlow<UiEffect> = _effects.asSharedFlow()

    private val _filter = MutableStateFlow(restoreFilter())
    val filter: StateFlow<HistoryFilter> = _filter.asStateFlow()

    private val _detailState = MutableStateFlow<HistoryDetailUiState>(HistoryDetailUiState.Loading)
    /** Read-only persisted-record detail state for the F3 `HistoryDetailScreen`. */
    val detailState: StateFlow<HistoryDetailUiState> = _detailState.asStateFlow()

    /** Last unfiltered coordinator emission; used to distinguish Empty from NoResults. */
    private var sourceRecords: List<UiTransfer> = emptyList()
    private var hasEmission = false
    private var generation = 0

    /** Forces a fresh collection of the current query without changing the filter. */
    private val retrySignal = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    init {
        observeHistory()
    }

    private fun observeHistory() {
        viewModelScope.launch {
            val filterChanges = _filter
                .debounce(SEARCH_DEBOUNCE_MS)
                .distinctUntilChanged()
                .map { it to false }
            val retries = retrySignal.map { _filter.value to true }
            merge(filterChanges, retries)
                .flatMapLatest { (activeFilter, _) ->
                    val current = ++generation
                    coordinator.history(activeFilter)
                        .map { records -> HistoryEmission(current, activeFilter, records, null) }
                        .catch { throwable ->
                            val message = throwable.message?.takeIf { it.isNotBlank() }
                                ?: "Couldn't load history."
                            emit(HistoryEmission(current, activeFilter, emptyList(), message))
                        }
                }
                .collect { emission -> apply(emission) }
        }
    }

    private fun apply(emission: HistoryEmission) {
        if (emission.generation != generation) return // stale flow result; never show old rows
        hasEmission = true
        sourceRecords = emission.records
        if (emission.errorMessage != null) {
            _state.value = HistoryUiState.Error(emission.errorMessage, emission.filter)
            return
        }

        val rows = HistoryTransforms.applyFilter(emission.records, emission.filter)
        if (rows.isEmpty()) {
            _state.value = if (emission.records.isEmpty()) {
                HistoryUiState.Empty(emission.filter)
            } else {
                HistoryUiState.NoResults(emission.filter)
            }
            return
        }

        val groups = HistoryTransforms.groupByDate(
            records = rows,
            sortNewestFirst = emission.filter.sortNewestFirst,
            nowMillis = System.currentTimeMillis(),
        )
        val pending = (_state.value as? HistoryUiState.Content)?.pendingDelete
        _state.value = HistoryUiState.Content(
            records = rows,
            groups = groups,
            groupKeys = groups.map { it.key },
            filter = emission.filter,
            pendingDelete = pending,
        )
    }

    // --- filter / search / sort ---------------------------------------------

    /** Seeds filters from validated route arguments (unknown/blank → no filter). */
    fun setInitialFilters(direction: UiDirection?, status: UiTransferStatus?) {
        updateFilter { current ->
            current.copy(
                direction = direction ?: current.direction,
                statuses = if (status != null) setOf(status) else current.statuses,
            )
        }
    }

    fun setDirection(direction: UiDirection?) = updateFilter { it.copy(direction = direction) }

    fun setStatuses(statuses: Set<UiTransferStatus>) = updateFilter { it.copy(statuses = statuses) }

    /** Name-only, case-insensitive; debounced before re-collecting. */
    fun setSearch(query: String) = updateFilter { it.copy(query = query) }

    fun setSortNewestFirst(newestFirst: Boolean) = updateFilter { it.copy(sortNewestFirst = newestFirst) }

    fun clearFilters() = updateFilter { HistoryFilter() }

    /** Re-issues the current query after an error, even when the filter did not change. */
    fun retry() {
        _state.value = HistoryUiState.Loading
        retrySignal.tryEmit(Unit)
    }

    private fun updateFilter(transform: (HistoryFilter) -> HistoryFilter) {
        val previous = _filter.value
        val next = transform(previous)
        if (next == previous) return
        _filter.value = next
        persist(next)
        // Show loading on a new query only once a real emission is pending; the
        // debounced collector will replace this with Empty/NoResults/Content/Error.
        if (hasEmission) _state.value = HistoryUiState.Loading
    }

    // --- read-only detail (F3 screen) ----------------------------------------

    /**
     * Loads one persisted record through `coordinator.history(...)` only.
     * A missing or deleted id produces [HistoryDetailUiState.NotFound]; active
     * transfer snapshots are never substituted for a persisted record.
     */
    fun loadDetail(id: String) {
        _detailState.value = HistoryDetailUiState.Loading
        viewModelScope.launch {
            val records = try {
                coordinator.history(HistoryFilter()).first()
            } catch (@Suppress("TooGenericExceptionCaught") throwable: RuntimeException) {
                val message = throwable.message?.takeIf { it.isNotBlank() }
                    ?: "Couldn't load this history record."
                _detailState.value = HistoryDetailUiState.Error(UiFailure.INTERNAL, message)
                return@launch
            }
            val record = records.firstOrNull { it.id == id }
            _detailState.value = if (record != null) {
                HistoryDetailUiState.Content(record)
            } else {
                HistoryDetailUiState.NotFound
            }
        }
    }

    /** Copies the opaque id through a one-shot effect; no clipboard I/O in the ViewModel. */
    fun onCopyId() {
        val id = (_detailState.value as? HistoryDetailUiState.Content)?.transfer?.id
        if (id != null) _effects.tryEmit(UiEffect.Copied) else emitMessage("No record id to copy.")
    }

    // --- delete (history record only, never user files) ----------------------

    /**
     * Ask for confirmation. The confirmation is BOTH one-shot (an honest effect
     * carrying the file-safety copy) and durable ([HistoryUiState.Content.pendingDelete])
     * so it survives rotation. No coordinator deletion happens here.
     */
    fun requestDelete(id: String) {
        val record = sourceRecords.firstOrNull { it.id == id }
            ?: (_state.value as? HistoryUiState.Content)?.records?.firstOrNull { it.id == id }
        if (record == null) {
            emitMessage("That history record is no longer available.")
            return
        }
        val pending = PendingHistoryDelete(id = record.id, displayName = record.displayName)
        val content = _state.value as? HistoryUiState.Content
        if (content != null) {
            _state.value = content.copy(pendingDelete = pending)
        }
        _effects.tryEmit(
            UiEffect.Message(
                "Delete history record? This removes the entry from History only. " +
                    "It does not delete any files from your device.",
                actionLabel = "Delete record",
            ),
        )
    }

    /** Performs the deletion after explicit user confirmation. No optimistic row removal. */
    fun confirmDelete() {
        val pending = (_state.value as? HistoryUiState.Content)?.pendingDelete
        if (pending == null) {
            emitMessage("There is no history record to delete.")
            return
        }
        clearPending()
        val accepted = try {
            coordinator.deleteHistory(pending.id)
        } catch (@Suppress("TooGenericExceptionCaught") throwable: RuntimeException) {
            false
        }
        if (accepted) {
            emitMessage("History record removed (files not affected)")
        } else {
            emitMessage("Couldn't remove the record. Try again.")
        }
        // The reactive history() flow removes the row; we never mutate it locally.
    }

    /** Deletes the record currently shown in the detail view (F3 already confirmed with the user). */
    fun onDeleteConfirmed() {
        val id = (_detailState.value as? HistoryDetailUiState.Content)?.transfer?.id
        if (id == null) {
            emitMessage("That history record is no longer available.")
            return
        }
        val accepted = try {
            coordinator.deleteHistory(id)
        } catch (@Suppress("TooGenericExceptionCaught") throwable: RuntimeException) {
            false
        }
        if (accepted) {
            // Re-read persisted state; NotFound must come from the coordinator, not a local guess.
            loadDetail(id)
            emitMessage("History record removed (files not affected)")
        } else {
            emitMessage("Couldn't remove the record. Try again.")
        }
    }

    /** Cancels a pending confirmation; no coordinator call is made. */
    fun cancelDelete() = clearPending()

    private fun clearPending() {
        val content = _state.value as? HistoryUiState.Content ?: return
        if (content.pendingDelete != null) _state.value = content.copy(pendingDelete = null)
    }

    private fun emitMessage(text: String) {
        _effects.tryEmit(UiEffect.Message(text))
    }

    // --- saved state (filters only; never persisted rows) --------------------

    private fun restoreFilter(): HistoryFilter {
        val handle = savedStateHandle ?: return HistoryFilter()
        val direction = runCatching {
            handle.get<String>(KEY_DIRECTION)?.let { UiDirection.valueOf(it) }
        }.getOrNull()
        val statuses = runCatching {
            handle.get<Array<String>>(KEY_STATUSES)
                ?.mapNotNull { name -> runCatching { UiTransferStatus.valueOf(name) }.getOrNull() }
                ?.toSet()
        }.getOrNull().orEmpty()
        val query = handle.get<String>(KEY_QUERY).orEmpty()
        val newest = handle.get<Boolean>(KEY_SORT_NEWEST) ?: true
        return HistoryFilter(
            direction = direction,
            statuses = statuses,
            query = query,
            sortNewestFirst = newest,
        )
    }

    private fun persist(filter: HistoryFilter) {
        val handle = savedStateHandle ?: return
        handle[KEY_DIRECTION] = filter.direction?.name
        handle[KEY_STATUSES] = filter.statuses.map { it.name }.toTypedArray()
        handle[KEY_QUERY] = filter.query
        handle[KEY_SORT_NEWEST] = filter.sortNewestFirst
    }
}
