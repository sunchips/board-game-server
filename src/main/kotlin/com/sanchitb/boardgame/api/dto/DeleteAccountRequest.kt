package com.sanchitb.boardgame.api.dto

data class DeleteAccountRequest(
    /** Single-use code from `ASAuthorizationAppleIDCredential.authorizationCode`. */
    val authorizationCode: String? = null,
) {
    // Spring logs bound request bodies at debug level; keep the code out of there.
    override fun toString(): String = "DeleteAccountRequest(authorizationCode=<redacted>)"
}
