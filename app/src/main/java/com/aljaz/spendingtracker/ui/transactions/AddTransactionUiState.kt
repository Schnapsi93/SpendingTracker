package com.aljaz.spendingtracker.ui.transactions

import com.aljaz.spendingtracker.core.MoneyParser
import com.aljaz.spendingtracker.domain.model.Category
import com.aljaz.spendingtracker.domain.model.RepeatFrequency
import com.aljaz.spendingtracker.domain.model.TransactionSource
import com.aljaz.spendingtracker.domain.model.TransactionType
import com.aljaz.spendingtracker.domain.sharing.SplitMath

/**
 * The "Apply to all future transactions" dialog.
 *
 * @property keyword the keyword being edited, pre-filled with the merchant
 * @property error why the keyword was rejected, or null
 */
data class RuleDialogState(
    val keyword: String,
    val error: String? = null
)

/**
 * Everything the add/edit form shows at one moment.
 *
 * The screen only draws this state. It never changes it directly, only
 * through ViewModel functions. This keeps behavior predictable.
 *
 * @property isEditing true when an existing transaction is being edited
 * @property source how the edited transaction entered the app (MANUAL for new ones)
 * @property amountText what the user has typed in the amount field
 * @property categories all categories, of both types
 * @property selectedCategoryId the chosen category, or null for none
 * @property errorMessage a validation or save error to show, or null
 * @property isSaving true while a save or delete is running
 * @property showDeleteConfirm true while the "Delete?" dialog is open
 * @property ruleDialog the open "Apply to future" dialog, or null
 * @property repeats true when the "Repeating transaction" box is ticked;
 *           when editing, it starts ticked if the entry belongs to a series
 * @property frequency how often it repeats; only used when [repeats] is true
 * @property isShared true when "Split this between users" is ticked; only
 *           used when [canSplit] is true
 * @property splitChosenByUser true once the user ticked or unticked the box
 *           themselves (or opened an expense that is already shared). From then
 *           on, picking a category that isn't a split category leaves the box alone.
 * @property splitPercentText this user's share as typed, e.g. "50"
 * @property splitByAmount false: the share is entered in percent;
 *           true: the share is entered as an exact amount in euros
 * @property splitAmountText this user's share in euros as typed, e.g. "30.00";
 *           only used when [splitByAmount] is true
 * @property splitAmountTyped true once the user typed their own share amount.
 *           Until then the box follows the percentage when the amount changes.
 * @property splitErrorMessage a validation error for the share, or null
 * @property isFinished becomes true after a successful save or delete,
 *           telling the screen to close itself
 */
data class AddTransactionUiState(
    val isEditing: Boolean = false,
    val source: TransactionSource = TransactionSource.MANUAL,
    val type: TransactionType = TransactionType.EXPENSE,
    val amountText: String = "",
    val title: String = "",
    val note: String = "",
    val timestamp: Long = System.currentTimeMillis(),
    val categories: List<Category> = emptyList(),
    val selectedCategoryId: Long? = null,
    val errorMessage: String? = null,
    val isSaving: Boolean = false,
    val showDeleteConfirm: Boolean = false,
    val ruleDialog: RuleDialogState? = null,
    val repeats: Boolean = false,
    val frequency: RepeatFrequency = RepeatFrequency.DEFAULT,
    val isShared: Boolean = false,
    val splitChosenByUser: Boolean = false,
    val splitPercentText: String = "50",
    val splitByAmount: Boolean = false,
    val splitAmountText: String = "",
    val splitAmountTyped: Boolean = false,
    val splitErrorMessage: String? = null,
    val isFinished: Boolean = false
) {
    /** Only the categories that fit the currently chosen type. */
    val categoriesForType: List<Category>
        get() = categories.filter { it.type == type }

    /** The selected category, or null if none is selected. */
    val selectedCategory: Category?
        get() = categories.find { it.id == selectedCategoryId }

    /** Name of the selected category, or null if none is selected. */
    val selectedCategoryName: String?
        get() = selectedCategory?.name

    /**
     * Any expense can be split, whatever its category (or none).
     * A split category only ticks the box automatically.
     */
    val canSplit: Boolean
        get() = type == TransactionType.EXPENSE

    /** The whole amount in minor units, or null while it can't be read. */
    val amountMinor: Long?
        get() = MoneyParser.parseToMinor(amountText)

    /** The percentage as typed, or null while it isn't a number from 0 to 100. */
    val splitPercent: Int?
        get() = splitPercentText.toIntOrNull()?.takeIf { it in 0..100 }

    /**
     * This user's share in minor units for the chosen way of splitting, or
     * null while it can't be worked out (amount or share unreadable, or the
     * typed share is larger than the whole amount).
     */
    val myShareMinor: Long?
        get() {
            val amount = amountMinor ?: return null
            return if (splitByAmount) {
                parseShareMinor(splitAmountText)?.takeIf { it <= amount }
            } else {
                SplitMath.payerShareMinor(amount, splitPercent ?: return null)
            }
        }

    /**
     * What the partner owes for this expense, in minor units, or null while
     * it can't be worked out yet. Shown as a live preview.
     */
    val partnerShareMinor: Long?
        get() {
            val amount = amountMinor ?: return null
            return amount - (myShareMinor ?: return null)
        }

    /**
     * True while the typed share amount is larger than the whole amount,
     * so the screen can warn before the user taps Save.
     */
    val splitAmountTooLarge: Boolean
        get() {
            if (!splitByAmount) return false
            val amount = amountMinor ?: return false
            val share = parseShareMinor(splitAmountText) ?: return false
            return share > amount
        }

    /** The typed share amount as a rounded percentage, e.g. 33, for the preview. */
    val splitAmountAsPercent: Int?
        get() {
            val amount = amountMinor ?: return null
            return SplitMath.percentOf(amount, myShareMinor ?: return null)
        }

    /**
     * Rules only make sense for automatic transactions (they have a merchant
     * name from the bank) and need a category to point to.
     */
    val canCreateRule: Boolean
        get() = isEditing && source.isAutomatic && selectedCategoryId != null
}

/** Shown when the share typed as an amount is larger than the whole expense. */
const val SHARE_TOO_LARGE_MESSAGE = "Your share can't be more than the whole amount."

/**
 * Reads a share amount such as "12.50" or "12,50" into minor units.
 * Unlike the whole amount, a share of exactly 0 is allowed (the partner pays it all).
 *
 * @return the share in minor units, or null if the text is not a valid amount
 */
fun parseShareMinor(text: String): Long? {
    MoneyParser.parseToMinor(text)?.let { return it }
    val zero = text.trim().replace(',', '.').toBigDecimalOrNull()
    return if (zero != null && zero.signum() == 0 && zero.scale() <= 2) 0L else null
}