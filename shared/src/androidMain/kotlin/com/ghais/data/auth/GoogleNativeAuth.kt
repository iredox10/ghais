package com.ghais.data.auth

import androidx.activity.ComponentActivity
import androidx.credentials.Credential
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import java.lang.ref.WeakReference

/**
 * Holds the foreground [ComponentActivity] so platform auth flows that need an
 * Activity context (Google Credential Manager) can run from shared code.
 * Registered by `MainActivity.onCreate`; public so the app module can call it.
 */
object ActivityHolder {
    private var ref: WeakReference<ComponentActivity>? = null

    fun register(activity: ComponentActivity) {
        ref = WeakReference(activity)
    }

    fun current(): ComponentActivity? = ref?.get()
}

/**
 * Native Google sign-in via Credential Manager: returns a Google ID token for
 * [serverClientId] (must be the Google Cloud **Web** client ID) without
 * leaving the app. Throws [GetCredentialCancellationException] when the user
 * dismisses the sheet — callers should surface "cancelled", not fall back.
 */
internal object GoogleNativeAuth {

    suspend fun getIdToken(
        activity: ComponentActivity,
        serverClientId: String,
    ): String {
        val credentialManager = CredentialManager.create(activity)

        // 1. Explicit "Sign in with Google" button flow (recommended by Google
        //    for button taps; avoids One Tap cooldown / NoCredentialException).
        val signInWithGoogleOption = GetSignInWithGoogleOption.Builder(serverClientId)
            .build()
        val primaryRequest = GetCredentialRequest.Builder()
            .addCredentialOption(signInWithGoogleOption)
            .build()

        try {
            val result = credentialManager.getCredential(activity, primaryRequest)
            return extractIdToken(result.credential)
        } catch (e: GetCredentialCancellationException) {
            throw e
        } catch (primaryError: GetCredentialException) {
            android.util.Log.w(
                "GoogleNativeAuth",
                "GetSignInWithGoogleOption failed (${primaryError::class.simpleName}: ${primaryError.message}), trying GetGoogleIdOption fallback",
                primaryError,
            )
            // 2. Fallback to GetGoogleIdOption (One Tap / authorized accounts).
            val googleIdOption = GetGoogleIdOption.Builder()
                .setFilterByAuthorizedAccounts(false)
                .setServerClientId(serverClientId)
                .setAutoSelectEnabled(false)
                .build()
            val fallbackRequest = GetCredentialRequest.Builder()
                .addCredentialOption(googleIdOption)
                .build()
            try {
                val result = credentialManager.getCredential(activity, fallbackRequest)
                return extractIdToken(result.credential)
            } catch (e: GetCredentialCancellationException) {
                throw e
            } catch (_: NoCredentialException) {
                throw AuthUserException("No Google accounts on this device. Add one in Settings, or log in with email.")
            } catch (fallbackError: GetCredentialException) {
                android.util.Log.w(
                    "GoogleNativeAuth",
                    "GetGoogleIdOption fallback failed (${fallbackError::class.simpleName}: ${fallbackError.message})",
                    fallbackError,
                )
                throw AuthUserException("Google sign-in is unavailable right now. Log in with email instead.")
            }
        }
    }

    private fun extractIdToken(credential: Credential): String {
        return try {
            GoogleIdTokenCredential.createFrom(credential.data).idToken
        } catch (_: IllegalArgumentException) {
            throw AuthUserException("Google returned an unexpected credential. Log in with email instead.")
        } catch (_: GoogleIdTokenParsingException) {
            throw AuthUserException("Google returned an unexpected credential. Log in with email instead.")
        }
    }
}
