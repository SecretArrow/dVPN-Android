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

    /** True when at least weak biometric (or credential) auth is available. */
    fun canAuthenticate(context: Context): Boolean =
        BiometricManager.from(context)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) ==
            BiometricManager.BIOMETRIC_SUCCESS

    /**
     * Shows a system biometric prompt.
     *
     * @param onSuccess invoked on the main executor when authentication
     * succeeded.
     * @param onError invoked with a human-readable error message when the
     * prompt failed, was canceled or was locked out.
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
                    onError.accept(errString.toString())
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
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            .build()
        prompt.authenticate(info)
    }
}
