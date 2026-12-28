package com.pdrive.shared.storage

/**
 * Represents the TDLib authorization lifecycle, including 2FA cloud password.
 */
sealed interface AuthState {
    data object Disconnected : AuthState
    data object WaitingTdlibParameters : AuthState
    data object WaitingPhoneNumber : AuthState
    data class WaitingCode(val codeLength: Int? = null) : AuthState
    data class WaitingPassword(val passwordHint: String = "") : AuthState
    data object Ready : AuthState
    data object LoggingOut : AuthState
    data object Closed : AuthState
    data class Error(val message: String, val retryAfterSeconds: Int? = null) : AuthState
}
