package com.phishguard.app.gmail

import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.tasks.await

/**
 * Google sign-in + Gmail permission through Google Play services' AuthorizationClient.
 * Needs an "Android" OAuth client in Google Cloud for package com.phishguard.app and the
 * SHA-1 of keystore/phishguard.jks (see README). The App Password option (ImapGmail) needs none of this.
 */
object GmailAuth {
    const val PACKAGE = "com.phishguard.app"
    const val SHA1 = "05:F5:73:88:EF:EA:6D:7D:37:4C:B2:18:B6:1D:4D:07:31:AA:9C:4A"

    val SCOPES = listOf(
        Scope("https://www.googleapis.com/auth/gmail.modify"), // read, move to spam, trash
        Scope("https://www.googleapis.com/auth/gmail.send"),   // reply
    )

    fun request(): AuthorizationRequest =
        AuthorizationRequest.builder().setRequestedScopes(SCOPES).build()

    /** Starts authorization; if the result hasResolution() the UI must launch its pendingIntent. */
    suspend fun authorize(ctx: Context): AuthorizationResult =
        Identity.getAuthorizationClient(ctx).authorize(request()).await()

    /** Access token without any UI, or null if the user still has to sign in / consent. */
    suspend fun tokenSilently(ctx: Context): String? {
        val r = authorize(ctx.applicationContext)
        return if (r.hasResolution()) null else r.accessToken
    }

    /** Turns a Google sign-in failure into what the user has to fix. */
    fun describe(e: Throwable): String {
        val code = (e as? ApiException)?.statusCode
        return when (code) {
            CommonStatusCodes.DEVELOPER_ERROR, 12500 ->
                "Google rejected this app (error ${code}). An Android OAuth client is missing in Google Cloud, " +
                    "or its package/SHA-1 is wrong. It must be package $PACKAGE with SHA-1 $SHA1, " +
                    "the Gmail API must be enabled and your address added as a test user. " +
                    "Or use the App Password option below, which needs none of this."
            CommonStatusCodes.CANCELED, 12501 -> "Sign-in cancelled."
            CommonStatusCodes.NETWORK_ERROR -> "No internet connection."
            CommonStatusCodes.SIGN_IN_REQUIRED -> "No Google account on this phone: add one in Android Settings → Accounts."
            null -> "Google sign-in failed: ${e.message ?: e.javaClass.simpleName}"
            else -> "Google sign-in failed (code $code: ${CommonStatusCodes.getStatusCodeString(code)}). " +
                "Try the App Password option below."
        }
    }
}
