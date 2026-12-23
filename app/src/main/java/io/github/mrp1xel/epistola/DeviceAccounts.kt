// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import android.accounts.AccountManager
import android.accounts.AuthenticatorException
import android.accounts.OperationCanceledException
import android.content.Context
import android.content.Intent
import androidx.core.os.BundleCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit
import android.accounts.Account as DeviceAccount

/** Fournit un jeton de connexion ; le second argument est un jeton que le serveur vient de refuser. */
typealias TokenSource = (Account, String?) -> String

class SignInException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Comptes déjà enregistrés dans Android. L'application ne voit que ceux que l'utilisateur choisit dans la fenêtre du système.
 * Android ne donne jamais leur mot de passe : pour Google, il délivre à la place un jeton temporaire.
 */
class DeviceAccounts(ctx: Context) : TokenSource {
    private val manager = AccountManager.get(ctx.applicationContext)

    fun chooser(): Intent = AccountManager.newChooseAccountIntent(null, null, null, null, null, null, null)

    /**
     * Demande l'accès à la boîte Gmail. [consent] affiche la fenêtre d'autorisation de Google et rend la main à sa fermeture.
     * On redemande ensuite le jeton : Google ne prévient pas toujours Android que l'accord est donné, et l'attendre bloquerait sans fin.
     */
    suspend fun authorize(user: String, consent: suspend (Intent) -> Unit) {
        val window = request(user) ?: return
        consent(window)
        if (request(user) != null) throw SignInException("L'accès à Gmail n'a pas été autorisé")
    }

    /** Rend la fenêtre d'autorisation à afficher, ou null si l'accès est déjà accordé. */
    private suspend fun request(user: String): Intent? = withContext(Dispatchers.IO) {
        var window: Intent? = null
        token {
            val r = manager.getAuthToken(DeviceAccount(user, GOOGLE), SCOPE, null, false, null, null).getResult(30, TimeUnit.SECONDS)
            window = BundleCompat.getParcelable(r, AccountManager.KEY_INTENT, Intent::class.java)
            // Dans une autre tâche, Android annoncerait la fermeture de la fenêtre dès son ouverture
            window?.apply { flags = flags and Intent.FLAG_ACTIVITY_NEW_TASK.inv() }
            r.getString(AccountManager.KEY_AUTHTOKEN) ?: if (window != null) "" else null
        }
        window
    }

    override fun invoke(a: Account, refused: String?): String {
        if (refused != null) manager.invalidateAuthToken(a.auth, refused)
        return token { manager.blockingGetAuthToken(DeviceAccount(a.user, a.auth), SCOPE, true) }
    }

    private fun token(get: () -> String?): String = try {
        get() ?: throw SignInException("Accès à Gmail à autoriser de nouveau : ouvrez ce compte dans les Préférences")
    } catch (e: OperationCanceledException) { throw SignInException("Google n'a pas répondu à temps. Réessayez", e)
    } catch (e: AuthenticatorException) { throw SignInException(explainGoogle(e.message), e)
    } catch (e: SecurityException) { throw SignInException("Ce compte Google n'est plus accessible : ajoutez-le de nouveau depuis les Préférences", e)
    } catch (e: IOException) { throw SignInException("Google ne répond pas. Vérifiez la connexion Internet", e) }

    companion object {
        const val GOOGLE = "com.google"
        private const val SCOPE = "oauth2:https://mail.google.com/"

        fun explainGoogle(error: String?): String = when {
            error == null -> "Google a refusé la connexion"
            // Google n'accepte que les applications dont la signature est déclarée dans sa console
            "UNREGISTERED_ON_API_CONSOLE" in error || "INVALID_CLIENT" in error.uppercase() -> "Google ne reconnaît pas cette version d'Epistola. Utilisez un mot de passe d'application"
            // Android transmet « ERROR » quand Google répond ServiceDisabled
            error == "ERROR" || "ServiceDisabled" in error -> "Google bloque l'accès à Gmail pour ce compte. C'est souvent dû à la Protection Avancée, ou à l'administrateur d'un compte professionnel"
            else -> "Google a refusé la connexion ($error)"
        }
    }
}
