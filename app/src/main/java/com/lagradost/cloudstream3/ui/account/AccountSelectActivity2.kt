package com.lagradost.cloudstream3.ui.account

import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lagradost.cloudstream3.CommonActivity
import com.lagradost.cloudstream3.CommonActivity.loadThemes
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.BiometricAuthenticator
import com.lagradost.cloudstream3.utils.BiometricAuthenticator.BiometricCallback
import com.lagradost.cloudstream3.utils.BiometricAuthenticator.biometricPrompt
import com.lagradost.cloudstream3.utils.BiometricAuthenticator.deviceHasPasswordPinLock
import com.lagradost.cloudstream3.utils.BiometricAuthenticator.promptInfo
import com.lagradost.cloudstream3.utils.BiometricAuthenticator.startBiometricAuthentication
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.Account
import com.lagradost.cloudstream3.utils.UIHelper.enableEdgeToEdgeCompat
import com.lagradost.cloudstream3.utils.UIHelper.setNavigationBarColorCompat
import com.lagradost.cloudstream4.AppSettings
import com.lagradost.cloudstream4.compose.CloudStreamThemeAppSettings
import com.lagradost.cloudstream4.state.SearchableData
import com.lagradost.cloudstream4.state.sortByInt
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.collections.immutable.persistentMapOf

class AccountSelectActivity2 : FragmentActivity(), BiometricCallback {
    companion object {
        var hasLoggedIn: Boolean = false
        const val IS_FROM_MAIN_ACTIVITY = "isFromMainActivity"
        const val IS_EDITING_FROM_MAIN_ACTIVITY = "isEditingFromMainActivity"
        private const val INTERNAL_LAUNCH_TOKEN = "accountSelectInternalToken"
        private val pendingInternalTokens = ConcurrentHashMap.newKeySet<String>()

        /** Builds args for an in-process navigation launch that may skip the lock screen. */
        fun internalLaunchArgs(editingFromMain: Boolean = false): Bundle {
            val token = UUID.randomUUID().toString()
            synchronized(pendingInternalTokens) {
                if (pendingInternalTokens.size >= 16) pendingInternalTokens.clear()
                pendingInternalTokens.add(token)
            }
            return Bundle().apply {
                putString(INTERNAL_LAUNCH_TOKEN, token)
                if (editingFromMain) putBoolean(IS_EDITING_FROM_MAIN_ACTIVITY, true)
            }
        }

        private fun consumeInternalLaunch(intent: Intent?): Boolean {
            val token = intent?.getStringExtra(INTERNAL_LAUNCH_TOKEN) ?: return false
            return synchronized(pendingInternalTokens) { pendingInternalTokens.remove(token) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Exported activity: extras alone are attacker-controlled, so only trust them when
        // they carry an unguessable token issued by an in-process navigation launch.
        val isInternalLaunch = consumeInternalLaunch(intent)

        // Are we editing and coming from MainActivity?
        val isEditingFromMainActivity = isInternalLaunch &&
            intent.getBooleanExtra(IS_EDITING_FROM_MAIN_ACTIVITY, false)

        // Are we invoked from the main activity to edit it?
        val isFromMainActivity = isInternalLaunch

        /**
         * Sometimes we start this activity when we have already logged in
         * For example when using cloudstreamsearch://
         *
         * In those cases we want to just go to the main activity instantly
         **/
        if (hasLoggedIn && !isEditingFromMainActivity && !isFromMainActivity) {
            navigateToMainActivity()
            return
        }

        /**
         * Here we set the themes, this *can* be deferred for faster instant login,
         * but has some consequences that makes it undesirable even if it is slower
         *
         * CommonActivity.init : loads the correct locale for default_account
         * loadThemes : loads the correct color on the toast when logging in
         * */
        CommonActivity.init(this)
        loadThemes(this)
        enableEdgeToEdgeCompat()
        setNavigationBarColorCompat(R.attr.primaryBlackBackground)

        /**
         * To avoid touching the UI layer, we use the raw state before the viewmodel is created
         * to enable us to skip account selection but still use the ergonomics of AccountState
         * */
        val defaultName = getString(R.string.default_account)
        val defaultAccount = Account(
            keyIndex = 0,
            name = defaultName,
            defaultImageIndex = 0,
        )
        val initialState = AccountState(
            canEditAccount = isEditingFromMainActivity,
            lastLoginKeyIndex = DataStoreHelper.selectedKeyIndex,
            accounts = SearchableData.from(
                /** We must always have a default account
                 * even if DataStoreHelper.accounts.size = 0 */
                data = persistentMapOf(defaultAccount.keyIndex to defaultAccount)
                    .puttingAll(DataStoreHelper.accounts.associateBy { it.keyIndex }),
                sortedBy = sortByInt { it.keyIndex }
            )
        )

        val settings = AppSettings(this)
        val skipAccountSelection = settings.security.skipAccountSelection.get()
        val hasBiometricsEnabled = isLayout(PHONE) &&
            settings.security.biometrics.get() &&
            deviceHasPasswordPinLock(this)

        /** Don't show account selection if there is only one account that exists and biometrics is not required */
        if (
            !isFromMainActivity &&
            !isEditingFromMainActivity &&
            !hasBiometricsEnabled &&
            (skipAccountSelection || initialState.accounts.data.size == 1)
        ) {
            /** We must have an account without a pin */
            val currentAccount = initialState.accounts.data[initialState.lastLoginKeyIndex]
            if (
                currentAccount != null &&
                currentAccount.lockPin == null
            ) {
                /**
                 * Show toast if we have many accounts,
                 * as it is unnecessary for 1 account
                 * */
                DataStoreHelper.setAccount(
                    currentAccount,
                    showToast = initialState.accounts.data.size > 1
                )
                /**
                 * We avoid using the viewmodel Login as we
                 * can return *before* we load Compose code!
                 * */
                navigateToMainActivity()
                return
            }
        }

        /**
         * If this app is locked with biometrics,
         * then require that on a startup that is not skipped!
         * */
        if (
            !isFromMainActivity &&
            !isEditingFromMainActivity &&
            isLayout(PHONE) &&
            settings.security.biometrics.get() &&
            deviceHasPasswordPinLock(this)
        ) {
            hasLoggedIn = false
            startBiometricAuthentication(
                this,
                R.string.biometric_authentication_title,
                false
            )
        }

        setContent {
            val viewModel = viewModel<AccountViewModel2> {
                AccountViewModel2(
                    defaultAccount = defaultAccount,
                    initialState = initialState
                )
            }
            val state by viewModel.state.collectAsState()
            LaunchedEffect(state.loggedInWith) {
                if (state.loggedInWith != null) {
                    navigateToMainActivity()
                }
            }
            CloudStreamThemeAppSettings {
                AccountScreen.Content(state, viewModel::onAction)
            }
        }
    }

    private fun sanitizeIntentForMainActivity(sourceIntent: Intent?): Intent {
        val target = Intent(this, MainActivity::class.java)
        if (sourceIntent != null) {
            target.action = sourceIntent.action
            target.setDataAndType(sourceIntent.data, sourceIntent.type)
            target.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return target
    }

    internal fun loginDefaultAccount() {
        DataStoreHelper.setAccount(DataStoreHelper.getDefaultAccount(this))
        navigateToMainActivity()
    }

    private fun navigateToMainActivity() {
        hasLoggedIn = true
        startActivity(sanitizeIntentForMainActivity(intent))
        finish() // Finish the account selection activity
    }

    override fun onAuthenticationSuccess() {
        Log.i(BiometricAuthenticator.TAG, "Authentication successful in AccountSelectActivity2")
        hasLoggedIn = true
        val settings = AppSettings(this)
        val skipAccountSelection = settings.security.skipAccountSelection.get()
        val accounts = DataStoreHelper.getAccounts(this)
        if (skipAccountSelection || accounts.size == 1) {
            val currentAccount = DataStoreHelper.getCurrentAccount() ?: accounts.firstOrNull()
            if (currentAccount != null && currentAccount.lockPin == null) {
                DataStoreHelper.setAccount(
                    currentAccount,
                    showToast = accounts.size > 1
                )
                navigateToMainActivity()
            }
        }
    }

    override fun onAuthenticationError() {
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        BiometricAuthenticator.clear(this)
    }
}