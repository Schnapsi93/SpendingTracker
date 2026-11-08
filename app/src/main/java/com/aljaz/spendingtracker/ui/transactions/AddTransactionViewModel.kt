package com.aljaz.spendingtracker.ui.transactions

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aljaz.spendingtracker.core.AppResult
import com.aljaz.spendingtracker.core.MoneyParser
import com.aljaz.spendingtracker.domain.model.Transaction
import com.aljaz.spendingtracker.domain.model.TransactionType
import com.aljaz.spendingtracker.domain.sharing.SplitMath
import com.aljaz.spendingtracker.domain.usecase.AddTransactionUseCase
import com.aljaz.spendingtracker.domain.usecase.CreateRuleFromTransactionUseCase
import com.aljaz.spendingtracker.domain.usecase.DeleteTransactionUseCase
import com.aljaz.spendingtracker.domain.usecase.GetTransactionUseCase
import com.aljaz.spendingtracker.domain.usecase.ObserveCategoriesUseCase
import com.aljaz.spendingtracker.domain.usecase.UpdateTransactionUseCase
import com.aljaz.spendingtracker.ui.navigation.TRANSACTION_ID_ARG
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import com.aljaz.spendingtracker.domain.model.RepeatFrequency
import com.aljaz.spendingtracker.domain.repository.RecurringTransactionRepository
import com.aljaz.spendingtracker.domain.usecase.SaveRepeatUseCase


/**
 * Logic behind the add/edit transaction form.
 *
 * If the screen was opened with a transaction id (edit mode), the
 * transaction is loaded and the form is pre-filled. Otherwise the
 * form starts empty (add mode).
 */
@HiltViewModel
class AddTransactionViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val getTransaction: GetTransactionUseCase,
    private val addTransaction: AddTransactionUseCase,
    private val updateTransaction: UpdateTransactionUseCase,
    private val deleteTransaction: DeleteTransactionUseCase,
    private val observeCategories: ObserveCategoriesUseCase,
    private val createRuleFromTransaction: CreateRuleFromTransactionUseCase,
    private val saveRepeat: SaveRepeatUseCase,
    private val recurringRepository: RecurringTransactionRepository
) : ViewModel() {

    /** Id from the navigation route, or null in add mode. */
    private val transactionId: Long? = savedStateHandle.get<Long>(TRANSACTION_ID_ARG)

    /**
     * The transaction as it was loaded, kept so that fields the form
     * doesn't show (source, raw text...) survive an edit.
     */
    private var original: Transaction? = null

    // Private and editable here; exposed to the screen as read-only.
    private val _uiState = MutableStateFlow(
        AddTransactionUiState(isEditing = transactionId != null)
    )
    val uiState: StateFlow<AddTransactionUiState> = _uiState.asStateFlow()

    init {
        // Keep the category list up to date for the chips.
        viewModelScope.launch {
            observeCategories().collect { list ->
                _uiState.update { it.copy(categories = list) }
            }
        }
        transactionId?.let { loadTransaction(it) }
    }

    /** Loads an existing transaction and fills the form with it. */
    private fun loadTransaction(id: Long) {
        viewModelScope.launch {
            val transaction = getTransaction(id)
            if (transaction == null) {
                _uiState.update { it.copy(errorMessage = "Transaction not found.") }
                return@launch
            }

            // The series this entry belongs to, if it still exists.
            val series = transaction.recurringId?.let { recurringRepository.getById(it) }

            original = transaction
            _uiState.update {
                it.copy(
                    source = transaction.source,
                    type = transaction.type,
                    amountText = MoneyParser.formatForInput(transaction.amountMinor),
                    title = transaction.title,
                    note = transaction.note.orEmpty(),
                    timestamp = transaction.timestamp,
                    selectedCategoryId = transaction.categoryId,
                    repeats = series != null,
                    frequency = series?.frequency ?: RepeatFrequency.DEFAULT,
                    isShared = transaction.isShared,
                    // An expense that is already shared keeps its box ticked
                    // even if its category is changed to one that isn't split.
                    splitChosenByUser = transaction.isShared,
                    splitPercentText = (transaction.payerSharePercent
                        ?: it.categories.find { c -> c.id == transaction.categoryId }
                            ?.defaultSplitPercent
                        ?: DEFAULT_SPLIT_PERCENT).toString(),
                    // An expense split by amount opens with its exact share.
                    splitByAmount = transaction.payerShareMinor != null,
                    splitAmountText = transaction.payerShareMinor
                        ?.let { share -> MoneyParser.formatForInput(share) }
                        .orEmpty(),
                    splitAmountTyped = transaction.payerShareMinor != null
                )
            }
        }
    }

    /**
     * Switches between income and expense.
     * A category only fits one type, so the selection is dropped if it
     * no longer matches.
     */
    fun onTypeChange(type: TransactionType) = _uiState.update { state ->
        // Tapping the chip that is already selected changes nothing.
        if (state.type == type) return@update state

        val selectionStillFits = state.categories.any {
            it.id == state.selectedCategoryId && it.type == type
        }
        val changed = state.copy(
            type = type,
            selectedCategoryId = if (selectionStillFits) state.selectedCategoryId else null
        )
        changed.withSplitDefaults()
    }

    /**
     * Selects a category, or deselects it if it was already selected.
     * The split box follows the rules in [withSplitDefaults]: a split category
     * ticks it with its default share; any other category leaves the user's
     * own choice alone.
     */
    fun onCategoryClick(categoryId: Long) = _uiState.update {
        it.copy(
            selectedCategoryId = if (it.selectedCategoryId == categoryId) null else categoryId
        ).withSplitDefaults()
    }

    /**
     * Ticks or unticks "Split this between users". Works for any expense;
     * if the share box is empty (e.g. a category that isn't split), it
     * starts at the default 50 %.
     */
    fun onSplitChange(isShared: Boolean) = _uiState.update {
        it.copy(
            isShared = isShared,
            splitChosenByUser = true,
            splitPercentText = if (isShared && it.splitPercent == null) {
                DEFAULT_SPLIT_PERCENT.toString()
            } else {
                it.splitPercentText
            },
            splitErrorMessage = null
        )
    }

    /** Accepts digits only, at most 3 (so "100" fits). */
    fun onSplitPercentChange(text: String) {
        val digits = text.filter { it.isDigit() }.take(3)
        _uiState.update { it.copy(splitPercentText = digits, splitErrorMessage = null) }
    }

    /**
     * Switches between entering the share in percent and as an amount.
     *
     * - To amount: the box is pre-filled with the share the percentage gives,
     *   e.g. 50 % of 12.35 → "6.17", so nothing changes until the user types.
     * - Back to percent: the typed amount is turned into the closest whole
     *   percentage, e.g. 30.00 of 90.00 → "33".
     */
    fun onSplitModeChange(byAmount: Boolean) = _uiState.update { state ->
        if (state.splitByAmount == byAmount) return@update state

        if (byAmount) {
            state.copy(
                splitByAmount = true,
                splitAmountText = state.shareTextFromPercent(),
                splitAmountTyped = false,
                splitErrorMessage = null
            )
        } else {
            state.copy(
                splitByAmount = false,
                splitPercentText = state.splitAmountAsPercent?.toString() ?: state.splitPercentText,
                splitErrorMessage = null
            )
        }
    }

    /**
     * Stores the typed share amount: digits and one decimal separator
     * ("." or ","), at most two decimals. From now on the box keeps this
     * value even when the whole amount changes.
     */
    fun onSplitAmountChange(text: String) {
        val cleaned = cleanAmountInput(text)
        _uiState.update {
            it.copy(splitAmountText = cleaned, splitAmountTyped = true, splitErrorMessage = null)
        }
    }

    /** The share the current percentage gives, as input text, or "" if unknown. */
    private fun AddTransactionUiState.shareTextFromPercent(): String {
        val amount = amountMinor ?: return ""
        val percent = splitPercent ?: return ""
        return MoneyParser.formatForInput(SplitMath.payerShareMinor(amount, percent))
    }

    /**
     * Updates the split box after the type or category changed:
     *
     * - income: never split
     * - a split category: ticked, with the category's default percentage
     * - any other category: unticked, unless the user ticked it themselves,
     *   in which case their choice stays
     */
    private fun AddTransactionUiState.withSplitDefaults(): AddTransactionUiState {
        val category = selectedCategory
        return when {
            !canSplit -> copy(isShared = false, splitErrorMessage = null)

            category?.isSplit == true -> copy(
                isShared = true,
                // A split category always starts from its default percentage.
                splitPercentText = category.defaultSplitPercent.toString(),
                splitByAmount = false,
                splitAmountText = "",
                splitAmountTyped = false,
                splitErrorMessage = null
            )

            splitChosenByUser -> this

            else -> copy(isShared = false, splitErrorMessage = null)
        }
    }

    /**
     * Stores the amount text and clears any old error. While the share box
     * (by amount) still shows the value from the percentage, it follows the
     * new amount; once the user typed their own share, it is left alone.
     */
    fun onAmountChange(text: String) = _uiState.update { state ->
        val changed = state.copy(amountText = text, errorMessage = null)
        if (changed.splitByAmount && !changed.splitAmountTyped) {
            changed.copy(splitAmountText = changed.shareTextFromPercent())
        } else {
            changed
        }
    }

    /** Stores the title text. */
    fun onTitleChange(text: String) =
        _uiState.update { it.copy(title = text) }

    /** Stores the note text. */
    fun onNoteChange(text: String) =
        _uiState.update { it.copy(note = text) }


    /** Ticks or unticks "Repeating transaction". */
    fun onRepeatChange(repeats: Boolean) =
        _uiState.update { it.copy(repeats = repeats) }

    /** Chooses how often the transaction repeats. */
    fun onFrequencyChange(frequency: RepeatFrequency) =
        _uiState.update { it.copy(frequency = frequency) }


    /** Changes the date and keeps the time of day. */
    fun onDateSelected(date: LocalDate) = _uiState.update { state ->
        val zone = ZoneId.systemDefault()
        val time = Instant.ofEpochMilli(state.timestamp).atZone(zone).toLocalTime()
        state.copy(timestamp = date.atTime(time).atZone(zone).toInstant().toEpochMilli())
    }

    /** Changes the time of day and keeps the date. */
    fun onTimeSelected(time: LocalTime) = _uiState.update { state ->
        val zone = ZoneId.systemDefault()
        val date = Instant.ofEpochMilli(state.timestamp).atZone(zone).toLocalDate()
        state.copy(timestamp = date.atTime(time).atZone(zone).toInstant().toEpochMilli())
    }

    /**
     * Validates the form, saves the transaction (new or edited), then
     * starts, changes or stops its repeat. On success,
     * [AddTransactionUiState.isFinished] becomes true.
     */
    fun onSaveClick() {
        val state = _uiState.value
        if (state.isSaving) return // ignore double taps

        val amountMinor = MoneyParser.parseToMinor(state.amountText)
        if (amountMinor == null) {
            _uiState.update {
                it.copy(errorMessage = "Enter a valid amount, e.g. 12.50")
            }
            return
        }

        // The share only counts when the expense is actually split.
        val isShared = state.canSplit && state.isShared
        val share: SplitInput? = if (isShared) {
            readSplit(state, amountMinor) ?: return // the error is already shown
        } else {
            null
        }
        val payerSharePercent = share?.percent
        val payerShareMinor = share?.amountMinor

        _uiState.update { it.copy(isSaving = true, errorMessage = null) }

        viewModelScope.launch {
            val existing = original

            // 1) Save the transaction itself and get its id.
            val savedId: Long? = if (existing == null) {
                val result = addTransaction(
                    Transaction(
                        type = state.type,
                        amountMinor = amountMinor,
                        currency = DEFAULT_CURRENCY,
                        categoryId = state.selectedCategoryId,
                        title = state.title,
                        note = state.note,
                        timestamp = state.timestamp,
                        isShared = isShared,
                        payerSharePercent = payerSharePercent,
                        payerShareMinor = payerShareMinor
                    )
                )
                when (result) {
                    is AppResult.Success -> result.data
                    is AppResult.Error -> { showSaveError(result.message); null }
                }
            } else {
                val result = updateTransaction(
                    existing.copy(
                        type = state.type,
                        amountMinor = amountMinor,
                        categoryId = state.selectedCategoryId,
                        title = state.title,
                        note = state.note,
                        timestamp = state.timestamp,
                        isShared = isShared,
                        payerSharePercent = payerSharePercent,
                        payerShareMinor = payerShareMinor,
                        // Saving an edit counts as the user confirming it.
                        reviewed = true
                    )
                )
                when (result) {
                    is AppResult.Success -> existing.id
                    is AppResult.Error -> { showSaveError(result.message); null }
                }
            }
            if (savedId == null) return@launch

            // 2) Apply the tick box, using the saved (cleaned) values.
            getTransaction(savedId)?.let { saved ->
                saveRepeat(saved, state.repeats, state.frequency)
            }

            _uiState.update { it.copy(isSaving = false, isFinished = true) }
        }
    }

    /**
     * This user's share as it will be saved.
     *
     * @property percent always set; when split by amount, the rounded equivalent
     * @property amountMinor the exact share in cents when split by amount, else null
     */
    private data class SplitInput(val percent: Int, val amountMinor: Long?)

    /**
     * Reads the share from the form, or shows what is wrong and returns null.
     *
     * By amount, the typed share replaces the percentage: the exact amount is
     * saved and used for the settlement; the percentage only describes it.
     */
    private fun readSplit(state: AddTransactionUiState, amountMinor: Long): SplitInput? {
        if (!state.splitByAmount) {
            val percent = state.splitPercent
            if (percent == null) {
                _uiState.update { it.copy(splitErrorMessage = "Enter a number from 0 to 100.") }
                return null
            }
            return SplitInput(percent = percent, amountMinor = null)
        }

        val shareMinor = parseShareMinor(state.splitAmountText)
        if (shareMinor == null || shareMinor > amountMinor) {
            val message = if (shareMinor == null) {
                "Enter your share, e.g. 12.50"
            } else {
                SHARE_TOO_LARGE_MESSAGE
            }
            _uiState.update { it.copy(splitErrorMessage = message) }
            return null
        }
        return SplitInput(
            percent = SplitMath.percentOf(amountMinor, shareMinor),
            amountMinor = shareMinor
        )
    }

    /** Shows why saving failed and lets the user try again. */
    private fun showSaveError(message: String) =
        _uiState.update { it.copy(isSaving = false, errorMessage = message) }



    /** Opens the rule dialog, pre-filled with the merchant name. */
    fun onApplyToFutureClick() = _uiState.update {
        it.copy(ruleDialog = RuleDialogState(keyword = original?.title ?: it.title))
    }

    /** Stores the edited keyword and clears any old error. */
    fun onRuleKeywordChange(value: String) = _uiState.update { state ->
        state.copy(ruleDialog = state.ruleDialog?.copy(keyword = value, error = null))
    }

    /** Closes the rule dialog without creating a rule. */
    fun onRuleDialogDismiss() =
        _uiState.update { it.copy(ruleDialog = null) }

    /**
     * Creates the rule, then saves the transaction (which also closes the form).
     * The rule is checked against the merchant as the bank sent it, even if
     * the user changed the title.
     */
    fun onRuleConfirm() {
        val state = _uiState.value
        val dialog = state.ruleDialog ?: return
        val categoryId = state.selectedCategoryId ?: return

        // Check the amount first, so a rule is never created for a form that can't be saved.
        if (MoneyParser.parseToMinor(state.amountText) == null) {
            _uiState.update {
                it.copy(ruleDialog = null, errorMessage = "Enter a valid amount, e.g. 12.50")
            }
            return
        }

        val merchant = original?.title ?: state.title

        viewModelScope.launch {
            when (val result = createRuleFromTransaction(dialog.keyword, merchant, categoryId)) {
                is AppResult.Error -> _uiState.update {
                    it.copy(ruleDialog = it.ruleDialog?.copy(error = result.message))
                }
                is AppResult.Success -> {
                    _uiState.update { it.copy(ruleDialog = null) }
                    onSaveClick()
                }
            }
        }
    }

    // ---------- Delete ----------

    /** Opens the "Delete?" confirmation dialog. */
    fun onDeleteClick() =
        _uiState.update { it.copy(showDeleteConfirm = true) }

    /** Closes the confirmation dialog without deleting. */
    fun onDeleteDismiss() =
        _uiState.update { it.copy(showDeleteConfirm = false) }

    /** Deletes the transaction after the user confirmed. */
    fun onDeleteConfirm() {
        val existing = original ?: return
        _uiState.update { it.copy(showDeleteConfirm = false, isSaving = true) }

        viewModelScope.launch {
            deleteTransaction(existing)
            _uiState.update { it.copy(isSaving = false, isFinished = true) }
        }
    }

    /**
     * Keeps only what can be part of an amount: digits and the first "." or ",",
     * with at most two digits after it. "12,345" becomes "12,34".
     */
    private fun cleanAmountInput(text: String): String {
        val result = StringBuilder()
        var separatorSeen = false
        var decimals = 0
        for (char in text) {
            when {
                char.isDigit() && !separatorSeen -> result.append(char)
                char.isDigit() && decimals < 2 -> { result.append(char); decimals++ }
                (char == '.' || char == ',') && !separatorSeen -> {
                    result.append(char); separatorSeen = true
                }
            }
        }
        return result.toString()
    }

    private companion object {
        /** Temporary fixed currency. Becomes a user setting later. */
        const val DEFAULT_CURRENCY = "EUR"

        /** Used when neither the transaction nor its category has a share yet. */
        const val DEFAULT_SPLIT_PERCENT = 50
    }
}