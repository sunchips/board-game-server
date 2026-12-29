package com.sanchitb.boardgame.api

import com.sanchitb.boardgame.api.dto.DeleteAccountRequest
import com.sanchitb.boardgame.auth.AppleTokenRevoker
import com.sanchitb.boardgame.auth.userId
import com.sanchitb.boardgame.service.UserService
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/account")
class AccountController(
    private val users: UserService,
    private val appleTokens: AppleTokenRevoker,
) {

    /**
     * Permanently delete the caller's account with all players and records.
     * The body is optional: it carries a fresh Apple authorization code, which
     * lets us revoke the app's Sign in with Apple grant as well. Revocation runs
     * after the delete has committed and its outcome never changes the answer.
     */
    @DeleteMapping
    fun delete(
        request: HttpServletRequest,
        @RequestBody(required = false) body: DeleteAccountRequest?,
    ): ResponseEntity<Void> {
        val appleSub = users.delete(request.userId())
        if (appleSub != null) appleTokens.revoke(appleSub, body?.authorizationCode)
        return ResponseEntity.noContent().build()
    }
}
