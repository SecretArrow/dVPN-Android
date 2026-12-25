package network.sentinel.dvpn.core.wallet.security

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import java.util.concurrent.Executor
import java.util.function.Consumer

/**
 * Thin wrapper over [BiometricPrompt] used to gate sensitive wallet
 * operations (unlock, mnemonic reveal) behind biometric or device-credential
 * authentication.
 *
 * The wallet module never depends on the sentinel module, so this helper
 * lives here and is invoked by the app layer with an [FragmentActivity].
 */
object BiometricGate {

    /**
     * The authenticator set the prompt accepts: weak biometrics (fingerprint,
     * face) OR the device credential (PIN / pattern / password).
     */
    private const val AUTHENTICATORS =
        BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL

    /**
     * True when ANY of the accepted authenticators is usable — biometric OR
     * device credential.
     *
     * Regression note: this used to check `BIOMETRIC_WEAK` alone, so users
     * protecting their phone with only a PIN/pattern (no enrolled
     * fingerprint) were refused wallet unlock and mnemonic reveal with a
     * "Something went wrong" dialog, even though the prompt itself fully
     * supports device-credential auth. That made the wallet permanently
     * locked — and with it every Connect attempt — after an app restart.
     */
    fun canAuthenticate(context: Context): Boolean =
        BiometricManager.from(context).canAuthenticate(AUTHENTICATORS) ==
            BiometricManager.BIOMETRIC_SUCCESS

    /**
     * Shows a system biometric / device-credential prompt.
     *
     * @param onSuccess invoked on the main executor when authentication
     * succeeded.
     * @param onError invoked with a human-readable error message when the
     * prompt failed or was locked out. User cancellations (back button,
     * negative button, dismissing the prompt) are NOT errors and never
     * invoke this callback — nagging the user with an error dialog for
     * simply closing the prompt was a bug.
     */
    fun authenticate(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
        onSuccess: Runnable,
        onError: Consumer<String>
    ) {
        val executor: Executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onSuccess.run()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    when (errorCode) {
                        // The user backed out / dismissed the prompt: not an
                        // error, stay silent so no dialog nags them.
                        BiometricPrompt.ERROR_USER_CANCELED,
                        BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                        BiometricPrompt.ERROR_CANCELED,
                        -> Unit
                        else -> onError.accept(errString.toString())
                    }
                }

                override fun onAuthenticationFailed() {
                    // A single sensor read failed; the prompt itself keeps
                    // retrying until error/success, so nothing to do here.
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(AUTHENTICATORS)
            .build()
        prompt.authenticate(info)
    }
}
