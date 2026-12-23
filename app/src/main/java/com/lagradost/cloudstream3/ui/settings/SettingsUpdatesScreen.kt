package com.lagradost.cloudstream3.ui.settings

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.integerArrayResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.lagradost.cloudstream3.BuildConfig
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.CommonActivity.activity
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.MainActivityScreen
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.cloudsync.CloudSyncManager
import com.lagradost.cloudstream3.cloudsync.CloudSyncResult
import com.lagradost.cloudstream3.cloudsync.CloudSyncScheduler
import com.lagradost.cloudstream3.cloudsync.WebDavPasswordAction
import com.lagradost.cloudstream3.cloudsync.WebDavPasswordPolicy
import com.lagradost.cloudstream3.cloudsync.WebDavUrlValidator
import com.lagradost.cloudstream3.services.BackupWorkManager
import com.lagradost.cloudstream3.ui.settings.SettingsFragmentScreen.launchSafe
import com.lagradost.cloudstream3.ui.settings.utils.rememberDirectoryPicker
import com.lagradost.cloudstream3.utils.BackupUtils
import com.lagradost.cloudstream3.utils.BackupUtils.restorePrompt
import com.lagradost.cloudstream3.utils.InAppUpdater.installPreReleaseIfNeeded
import com.lagradost.cloudstream3.utils.SecureStore
import com.lagradost.cloudstream3.utils.UIHelper.navigate
import com.lagradost.cloudstream4.AppSettings
import com.lagradost.cloudstream4.CloudSyncKeys
import com.lagradost.cloudstream4.rememberAppSettings
import com.lagradost.cloudstream4.viewmodels.GithubAction
import com.mihon.material.padding
import com.mihon.presentation.settings.Preference
import com.mihon.presentation.settings.SearchableSettings
import com.mihon.presentation.settings.collectAsState
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

object SettingsUpdatesScreen : SearchableSettings {
    @Composable
    override fun getTitleRes(): String = stringResource(R.string.category_updates)

    @Composable
    override fun getPreferences(): List<Preference> {
        val settings = rememberAppSettings()

        val selectFileSelector = rememberDirectoryPicker("SettingsUpdatesScreen") { uri, visual ->
            settings.backup.path.set(uri)
            settings.backup.visualPath.set(visual)
        }

        val visualBackupPath by settings.backup.visualPath.collectAsState()
        var showDialog by remember { mutableStateOf(false) }

        val context = LocalContext.current
        val resources = LocalResources.current
        val coroutineScope = rememberCoroutineScope()
        val cloudSyncEnabled by settings.cloudSync.enabled.collectAsState()
        val cloudSyncUrl by settings.cloudSync.webDavUrl.collectAsState()
        val cloudSyncLastSyncAt by settings.cloudSync.lastSyncAt.collectAsState()
        val cloudSyncLastChanged by settings.cloudSync.lastChangedKeys.collectAsState()
        val cloudSyncLastError by settings.cloudSync.lastError.collectAsState()
        var showCloudSyncDialog by remember { mutableStateOf(false) }
        var cloudSyncRunning by remember { mutableStateOf(false) }

        val cloudSyncStatus: String = when {
            !cloudSyncEnabled -> stringResource(R.string.cloud_sync_status_disabled)
            cloudSyncRunning -> stringResource(R.string.cloud_sync_syncing)
            cloudSyncLastError == CloudSyncKeys.ERROR_AUTHORIZATION ->
                stringResource(R.string.cloud_sync_status_auth)

            cloudSyncLastError.isNotBlank() ->
                stringResource(R.string.cloud_sync_status_error, cloudSyncLastError)

            cloudSyncLastSyncAt > 0 -> pluralStringResource(
                R.plurals.cloud_sync_status_success,
                cloudSyncLastChanged,
                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                    .format(Date(cloudSyncLastSyncAt)),
                cloudSyncLastChanged,
            )

            else -> stringResource(R.string.cloud_sync_never)
        }

        if (showDialog) {
            com.lagradost.cloudstream3.ui.settings.logcat.LogcatDialog {
                showDialog = false
            }
        }

        if (showCloudSyncDialog) {
            CloudSyncSettingsDialog(settings) {
                showCloudSyncDialog = false
            }
        }

        val githubViewModel = MainActivityScreen.githubViewModel()

        return persistentListOf(
            Preference.PreferenceGroup(
                title = stringResource(R.string.pref_category_app_updates),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(R.string.check_for_update),
                        subtitle = BuildConfig.VERSION_NAME,
                        icon = painterResource(R.drawable.mobile_arrow_down_24px),
                        onClick = {
                            githubViewModel?.onAction(GithubAction.SearchForUpdate)
                        }
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(R.string.install_prerelease),
                        icon = painterResource(R.drawable.mobile_code_24px),
                        enabled = BuildConfig.FLAVOR == "stable",
                        onClick = {
                            activity?.installPreReleaseIfNeeded()
                        }
                    ),

                    Preference.PreferenceItem.ListPreference(
                        title = stringResource(R.string.apk_installer_settings),
                        subtitle = stringResource(R.string.apk_installer_settings_des),
                        icon = painterResource(R.drawable.mobile_wrench_24px),
                        entries = integerArrayResource(R.array.apk_installer_values).zip(
                            stringArrayResource(R.array.apk_installer_pref)
                        ).toMap(),
                        preference = settings.updates.apkInstaller
                    ),

                    Preference.PreferenceItem.SwitchPreference(
                        title = stringResource(R.string.updates_settings),
                        subtitle = stringResource(R.string.updates_settings_des),
                        icon = painterResource(R.drawable.notifications_active_24px),
                        preference = settings.updates.showAppUpdates
                    )
                )
            ),
            Preference.PreferenceGroup(
                title = stringResource(R.string.pref_category_backup),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(R.string.backup_settings),
                        icon = painterResource(R.drawable.save_as_24px),
                        onClick = {
                            BackupUtils.backup(activity)
                        }
                    ),
                    Preference.PreferenceItem.ListPreference(
                        title = stringResource(R.string.backup_frequency),
                        icon = painterResource(R.drawable.save_clock_24px),
                        entries = integerArrayResource(R.array.periodic_work_values).zip(
                            stringArrayResource(R.array.periodic_work_names)
                        ).toMap(),
                        preference = settings.backup.frequency,
                        onValueChanged = { value ->
                            BackupWorkManager.enqueuePeriodicWork(
                                CloudStreamApp.context,
                                value.toLong()
                            )
                            return@ListPreference true
                        }
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(R.string.backup_path_title),
                        icon = painterResource(R.drawable.folder_24px),
                        subtitle = visualBackupPath,
                        onClick = {
                            // This is not a ListPreference because the old selection system is
                            // broken af. This needs to be refactored to QuickNovels download path
                            // system.
                            selectFileSelector.launchSafe(Uri.EMPTY)
                        }
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(R.string.restore_settings),
                        icon = painterResource(R.drawable.restore_page_24px),
                        onClick = {
                            activity?.restorePrompt()
                        }
                    ),
                )
            ),
            Preference.PreferenceGroup(
                title = stringResource(R.string.pref_category_cloud_sync),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.SwitchPreference(
                        title = stringResource(R.string.cloud_sync_enabled),
                        subtitle = stringResource(R.string.cloud_sync_enabled_summary),
                        icon = painterResource(R.drawable.save_as_24px),
                        preference = settings.cloudSync.enabled,
                        onValueChanged = { value ->
                            if (value) {
                                CloudSyncManager.primeLocalJournal(context)
                            }
                            CloudSyncScheduler.schedule(
                                context,
                                if (value) settings.cloudSync.intervalHours.get().toLong() else 0L,
                            )
                            true
                        }
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(R.string.cloud_sync_webdav),
                        subtitle = if (cloudSyncUrl.isBlank()) {
                            stringResource(R.string.cloud_sync_not_configured)
                        } else {
                            cloudSyncUrl
                        },
                        icon = painterResource(R.drawable.save_as_24px),
                        onClick = {
                            showCloudSyncDialog = true
                        }
                    ),
                    Preference.PreferenceItem.ListPreference(
                        title = stringResource(R.string.cloud_sync_interval),
                        icon = painterResource(R.drawable.save_clock_24px),
                        entries = integerArrayResource(R.array.periodic_work_values).zip(
                            stringArrayResource(R.array.periodic_work_names)
                        ).toMap(),
                        preference = settings.cloudSync.intervalHours,
                        enabled = cloudSyncEnabled,
                        onValueChanged = { value ->
                            CloudSyncScheduler.schedule(
                                context,
                                if (cloudSyncEnabled) value.toLong() else 0L,
                            )
                            true
                        }
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(R.string.cloud_sync_sync_now),
                        subtitle = cloudSyncStatus,
                        icon = painterResource(R.drawable.restore_page_24px),
                        enabled = cloudSyncEnabled && !cloudSyncRunning,
                        onClick = {
                            if (!cloudSyncRunning) {
                                coroutineScope.launch {
                                    cloudSyncRunning = true
                                    val result = CloudSyncManager.sync(context)
                                    cloudSyncRunning = false
                                    when (result) {
                                        is CloudSyncResult.Success -> showToast(
                                            resources.getQuantityString(
                                                R.plurals.cloud_sync_result_success,
                                                result.changedKeys,
                                                result.changedKeys,
                                            )
                                        )

                                        CloudSyncResult.AuthorizationRequired ->
                                            showToast(R.string.cloud_sync_status_auth)

                                        CloudSyncResult.Disabled ->
                                            showToast(R.string.cloud_sync_status_disabled)

                                        is CloudSyncResult.Unavailable -> showToast(
                                            resources.getString(
                                                R.string.cloud_sync_status_error,
                                                result.message,
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    ),
                )
            ),
            Preference.PreferenceGroup(
                title = stringResource(R.string.pref_category_extensions),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.SwitchPreference(
                        title = stringResource(R.string.automatic_plugin_updates),
                        icon = painterResource(R.drawable.extension_24px),
                        preference = settings.plugins.autoUpdate,
                    ),

                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(R.string.test_extensions),
                        subtitle = stringResource(R.string.test_extensions_summary),
                        icon = painterResource(R.drawable.baseline_network_ping_24),
                        onClick = {
                            activity?.navigate(R.id.navigation_test_providers)
                        })
                )
            ),
            Preference.PreferenceGroup(
                title = stringResource(R.string.pref_category_actions),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(R.string.show_log_cat),
                        icon = painterResource(R.drawable.article_24px),
                        onClick = {
                            showDialog = true
                        }
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(R.string.redo_setup_process),
                        icon = painterResource(R.drawable.construction_24px),
                        onClick = {
                            activity?.navigate(R.id.navigation_setup_language)
                        }
                    ),
                )
            )
        )
    }
}

@Composable
private fun CloudSyncSettingsDialog(
    settings: AppSettings,
    onDismiss: () -> Unit,
) {
    var url by remember { mutableStateOf(settings.cloudSync.webDavUrl.get()) }
    var urlError by remember { mutableStateOf<String?>(null) }
    val invalidUrlMessage = stringResource(R.string.cloud_sync_url_invalid)
    val passwordUnreadableMessage = stringResource(R.string.cloud_sync_password_unreadable)
    val passwordEncryptFailedMessage = stringResource(R.string.cloud_sync_password_encrypt_failed)
    var username by remember { mutableStateOf(settings.cloudSync.webDavUsername.get()) }
    val storedPasswordCipher = remember { settings.cloudSync.webDavPasswordEncrypted.get() }
    val decryptedPassword = remember(storedPasswordCipher) {
        if (storedPasswordCipher.isEmpty()) "" else SecureStore.decryptOrNull(storedPasswordCipher)
    }
    val passwordDecryptFailed = storedPasswordCipher.isNotEmpty() && decryptedPassword == null
    var password by remember { mutableStateOf(decryptedPassword.orEmpty()) }
    var passwordEdited by remember { mutableStateOf(false) }
    var passwordError by remember {
        mutableStateOf(if (passwordDecryptFailed) passwordUnreadableMessage else null)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = stringResource(R.string.cloud_sync_dialog_title))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = {
                        url = it
                        urlError = null
                    },
                    label = { Text(text = stringResource(R.string.cloud_sync_url)) },
                    placeholder = { Text(text = stringResource(R.string.cloud_sync_url_hint)) },
                    isError = urlError != null,
                    supportingText = urlError?.let { message -> { Text(message) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text(text = stringResource(R.string.cloud_sync_username)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        passwordEdited = true
                        passwordError = null
                    },
                    label = { Text(text = stringResource(R.string.cloud_sync_password)) },
                    isError = passwordError != null,
                    supportingText = passwordError?.let { message -> { Text(message) } },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringResource(R.string.cloud_sync_password_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val trimmedUrl = url.trim()
                    if (trimmedUrl.isNotEmpty() && !WebDavUrlValidator.isAllowed(trimmedUrl)) {
                        urlError = invalidUrlMessage
                        return@TextButton
                    }
                    val passwordAction = WebDavPasswordPolicy.planSave(
                        storedCipher = storedPasswordCipher,
                        decryptSucceeded = decryptedPassword != null,
                        passwordEdited = passwordEdited,
                        newPassword = password,
                        encrypt = SecureStore::encryptOrNull,
                    )
                    if (passwordAction is WebDavPasswordAction.EncryptionFailed) {
                        passwordError = passwordEncryptFailedMessage
                        return@TextButton
                    }
                    settings.cloudSync.webDavUrl.set(trimmedUrl)
                    settings.cloudSync.webDavUsername.set(username.trim())
                    if (passwordAction is WebDavPasswordAction.Save) {
                        settings.cloudSync.webDavPasswordEncrypted.set(passwordAction.cipherText)
                    }
                    onDismiss()
                }
            ) {
                Text(text = stringResource(android.R.string.ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(android.R.string.cancel))
            }
        },
    )
}