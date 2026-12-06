package com.aljaz.spendingtracker.ui.sharing

import com.aljaz.spendingtracker.domain.sharing.SharedAccount
import com.aljaz.spendingtracker.domain.sharing.SyncStatus

/**
 * Everything the Shared account screen shows at one moment.
 *
 * @property account the logged-in account, or null when the login form is shown
 * @property serverUrl, email, password the login form fields. The server address starts
 *   empty on purpose: it is typed once on each phone, so it never has to be in the code.
 * @property isWorking true while logging in; the button is disabled meanwhile
 * @property errorMessage why the last login failed, or null
 * @property showLogOutConfirm true while the "Log out?" dialog is open
 * @property syncStatus progress and result of syncing
 */
data class SharedAccountUiState(
    val account: SharedAccount? = null,
    val serverUrl: String = "",
    val email: String = "",
    val password: String = "",
    val isWorking: Boolean = false,
    val errorMessage: String? = null,
    val showLogOutConfirm: Boolean = false,
    val syncStatus: SyncStatus = SyncStatus()
)