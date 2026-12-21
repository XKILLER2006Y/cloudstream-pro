package com.lagradost.cloudstream4.viewmodels

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lagradost.cloudstream4.AppSettings
import com.lagradost.cloudstream4.state.ActionHandler
import com.lagradost.cloudstream4.state.DefaultStateContainer
import com.lagradost.cloudstream4.state.SingleActiveQuery
import com.lagradost.cloudstream4.state.StateContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Immutable
data class GithubState(
    val dialog: GithubDialog? = null,
)

@Immutable
sealed class GithubUpdateDialogState {
    data class Error(val error: Throwable) : GithubUpdateDialogState()
    data class DownloadProgress(val progress: Long, val total: Long?) : GithubUpdateDialogState()
    object Loading : GithubUpdateDialogState()
    object NoUpdateFound : GithubUpdateDialogState()
    data class UpdateFound(
        val file: GithubFile,
        val newSha: String?,
        val oldSha: String?,
    ) : GithubUpdateDialogState()
}

@Immutable
data class GithubDialog(
    val isPrerelease: Boolean,
    val isFromUser: Boolean,
    val state: GithubUpdateDialogState,
)

/** GitHub file update package */
@Immutable
data class GithubFile(
    /** File digest, sha:xxx */
    val digest: String?,
    /** File url for download */
    val downloadUrl: String,
    /** Filename without the extension */
    val displayName: String,
    /** Changelog, aka the commit message */
    val changeLog: String,
    /** Name of the tag, aka unique release name like vX.X.X or pre-release */
    val tagName: String,
    /** Unique node id */
    val nodeId: String,
)

@Immutable
sealed class GithubAction {
    object AutoSearchForUpdate : GithubAction()
    object SearchForUpdate : GithubAction()
    object Dismiss : GithubAction()
    data class SkipThisUpdate(val file: GithubFile) : GithubAction()
    data class Update(val file: GithubFile) : GithubAction()
    data class SkipUpdate(val file: GithubFile) : GithubAction()
}

interface AppUpdater {
    @Throws
    suspend fun update(
        settings: AppSettings,
        url: String,
        digest: DigestPair?,
        downloadProgress: (Long, Long?) -> Unit,
    )
}

interface GithubRepository {
    @Throws
    suspend fun getRelease(
        userName: String,
        repository: String,
        prerelease: Boolean,
        prereleaseTag: String,
        contentType: String,
    ): GithubFile

    @Throws
    suspend fun getSha(
        userName: String,
        repository: String,
        tag: String,
    ): String
}

/** Result of parsing a digest string, separating absence from invalid input. */
sealed class DigestParseResult {
    object Missing : DigestParseResult()
    object Malformed : DigestParseResult()
    data class UnsupportedAlgorithm(val algorithm: String) : DigestParseResult()
    data class Valid(val digest: DigestPair) : DigestParseResult()
}

/** The digest pair to verify that a file is correctly downloaded */
data class DigestPair(
    val algorithm: String,
    val digest: ByteArray,
) {
    companion object {
        private const val SHA256_HEX_LENGTH = 64

        private fun normalizeAlgorithm(algorithm: String): String =
            algorithm.trim().lowercase().replace("-", "")

        private fun decodeHex(hex: String): ByteArray? {
            if (hex.length % 2 != 0) return null
            val output = ByteArray(hex.length / 2)
            for (index in output.indices) {
                val high = hex[index * 2].digitToIntOrNull(16) ?: return null
                val low = hex[index * 2 + 1].digitToIntOrNull(16) ?: return null
                output[index] = ((high shl 4) or low).toByte()
            }
            return output
        }

        // "sha256:XXXX" or "sha256-XXXX" -> "sha256", bytearray(XXXX)
        fun parseResult(digestPair: String?): DigestParseResult {
            val raw = digestPair?.trim()
            if (raw.isNullOrEmpty()) return DigestParseResult.Missing

            val separator = when {
                raw.indexOf(':') > 0 -> raw.indexOf(':')
                raw.indexOf('-') > 0 -> raw.indexOf('-')
                else -> return DigestParseResult.Malformed
            }
            val algorithm = raw.substring(0, separator).trim()
            val hex = raw.substring(separator + 1).trim()
            if (algorithm.isEmpty() || hex.isEmpty()) return DigestParseResult.Malformed

            if (normalizeAlgorithm(algorithm) != "sha256") {
                return DigestParseResult.UnsupportedAlgorithm(algorithm)
            }
            if (hex.length != SHA256_HEX_LENGTH) return DigestParseResult.Malformed

            val bytes = decodeHex(hex) ?: return DigestParseResult.Malformed
            return DigestParseResult.Valid(DigestPair("sha256", bytes))
        }

        fun parse(digestPair: String?): DigestPair? =
            (parseResult(digestPair) as? DigestParseResult.Valid)?.digest
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        val other = other as? DigestPair ?: return false

        if (algorithm != other.algorithm) return false
        if (!digest.contentEquals(other.digest)) return false

        return true
    }

    override fun hashCode(): Int {
        var result = algorithm.hashCode()
        result = 31 * result + digest.contentHashCode()
        return result
    }
}

/**
 * Cross-platform downloader for updates served by GitHub.
 *
 * To allow this Cross-platform behavior work we split up the UI from the Viewmodel,
 * and the Viewmodel from the installer.
 * ```
 * UI:          Renders the current viewmodel state
 * Viewmodel:   Searches for updates on GitHub
 * AppUpdater:  Installs the update from the raw GitHub url
 *
 * UI -(onAction)-> Viewmodel -(invokes)-> AppUpdater
 *   <---(state)---/        <--(callback)--/
 * ```
 * */
class GithubViewModel(
    val remoteUserName: String,
    val remoteRepository: String,
    val remotePrereleaseTag: String,
    val remoteContentType: String,
    val versionName: String,
    val isPrerelease: Boolean,
    val isDebug: Boolean,
    val buildSha: String,
    val settings: AppSettings,
    val updater: AppUpdater,
    val repository: GithubRepository,
) : ViewModel(), StateContainer<GithubState> by DefaultStateContainer(GithubState()),
    ActionHandler<GithubAction> {
    companion object {
        private val SEMVER_REGEX = Regex("""(\d+)\.(\d+)\.(\d+)""")

        private fun parseSemver(raw: String?): Triple<Int, Int, Int>? {
            val match = raw?.let { SEMVER_REGEX.find(it) } ?: return null
            val major = match.groupValues.getOrNull(1)?.toIntOrNull() ?: return null
            val minor = match.groupValues.getOrNull(2)?.toIntOrNull() ?: return null
            val patch = match.groupValues.getOrNull(3)?.toIntOrNull() ?: return null
            return Triple(major, minor, patch)
        }

        private fun compareSemver(a: Triple<Int, Int, Int>, b: Triple<Int, Int, Int>): Int {
            if (a.first != b.first) return a.first.compareTo(b.first)
            if (a.second != b.second) return a.second.compareTo(b.second)
            return a.third.compareTo(b.third)
        }
    }

    private val updateDispatcher = SingleActiveQuery(Dispatchers.IO)

    override fun onCleared() {
        super.onCleared()
        updateDispatcher.cancelAllNow()
    }

    override fun onAction(action: GithubAction) {
        when (action) {
            GithubAction.SearchForUpdate -> {
                viewModelScope.launch(Dispatchers.IO) {
                    searchForUpdate(prerelease = isPrerelease, fromUser = true)
                }
            }

            GithubAction.Dismiss -> {
                viewModelScope.launch {
                    updateDispatcher.cancel()
                    updateState { copy(dialog = null) }
                }
            }

            is GithubAction.SkipThisUpdate -> {
                settings.updates.skipUpdate.set(action.file.nodeId)
            }

            GithubAction.AutoSearchForUpdate -> {
                if (!isDebug && settings.updates.showAppUpdates.get()) {
                    viewModelScope.launch(Dispatchers.IO) {
                        searchForUpdate(prerelease = isPrerelease, fromUser = false)
                    }
                }
            }

            is GithubAction.SkipUpdate -> {
                settings.updates.skipUpdate.set(action.file.nodeId)
            }

            is GithubAction.Update -> {
                viewModelScope.launch(Dispatchers.IO) {
                    installUpdate(action.file.downloadUrl, action.file.digest)
                }
            }
        }
    }

    /** Cancel the old update, and catch possible errors from the block and show as a new state */
    private suspend fun dispatchUpdate(block: /* @Throws */ suspend () -> Unit) {
        updateDispatcher.launch {
            try {
                block()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                // If it was canceled ignore it as we probably launched another update check
                if (!isActive) {
                    return@launch
                }
                // Otherwise we display the error
                updateState {
                    copy(dialog = dialog?.copy(state = GithubUpdateDialogState.Error(t)))
                }
            }
        }
    }

    private suspend fun installUpdate(url: String, digestPair: String?) = dispatchUpdate {
        val digest = when (val result = DigestPair.parseResult(digestPair)) {
            is DigestParseResult.Valid -> result.digest
            DigestParseResult.Missing ->
                throw com.lagradost.cloudstream3.ErrorLoadingException(
                    "Update is missing a verification digest"
                )
            DigestParseResult.Malformed ->
                throw com.lagradost.cloudstream3.ErrorLoadingException(
                    "Update digest is malformed"
                )
            is DigestParseResult.UnsupportedAlgorithm ->
                throw com.lagradost.cloudstream3.ErrorLoadingException(
                    "Unsupported update digest algorithm: ${result.algorithm}"
                )
        }
        updater.update(
            settings = settings,
            url = url,
            digest = digest,
        ) { progress, total ->
            updateState {
                copy(
                    dialog = dialog?.copy(
                        state = GithubUpdateDialogState.DownloadProgress(
                            progress = progress,
                            total = total
                        )
                    )
                )
            }
        }
        updateState {
            copy(
                dialog = null
            )
        }
    }

    private suspend fun searchForUpdate(
        prerelease: Boolean,
        fromUser: Boolean,
    ) = dispatchUpdate {
        val baseDialog = GithubDialog(
            isPrerelease = prerelease,
            isFromUser = fromUser,
            state = GithubUpdateDialogState.Loading
        )

        updateState {
            copy(dialog = baseDialog)
        }

        // If on pre-release check if the sha matches, as we do not look at the version
        var oldSha: String? = null
        var newSha: String? = null
        if (prerelease) {
            val sha = repository.getSha(
                tag = remotePrereleaseTag,
                userName = remoteUserName,
                repository = remoteRepository,
            )
            oldSha = buildSha.take(7)
            newSha = sha.take(7)

            // Only match the first 7 chars, as that is what is saved
            if (oldSha.isNotBlank() && newSha.isNotBlank() && oldSha == newSha) {
                updateState {
                    copy(dialog = baseDialog.copy(state = GithubUpdateDialogState.NoUpdateFound))
                }
                return@dispatchUpdate
            }
        }

        val release = repository.getRelease(
            prerelease = prerelease,
            userName = remoteUserName,
            repository = remoteRepository,
            prereleaseTag = remotePrereleaseTag,
            contentType = remoteContentType
        )

        if (!prerelease) {
            val remoteVersion = parseSemver(release.tagName) ?: parseSemver(release.displayName)
            val localVersion = parseSemver(versionName)
            val isUpToDate = if (remoteVersion != null && localVersion != null) {
                compareSemver(remoteVersion, localVersion) <= 0
            } else {
                release.displayName == versionName
            }
            if (isUpToDate) {
                updateState {
                    copy(dialog = baseDialog.copy(state = GithubUpdateDialogState.NoUpdateFound))
                }
                return@dispatchUpdate
            }
        }

        // If this was automated, and we have pressed "skip this update" then check the node-id
        if (!fromUser && release.nodeId == settings.updates.skipUpdate.get()) {
            updateState {
                copy(dialog = baseDialog.copy(state = GithubUpdateDialogState.NoUpdateFound))
            }
            return@dispatchUpdate
        }

        updateState {
            copy(
                dialog = baseDialog.copy(
                    state = GithubUpdateDialogState.UpdateFound(
                        file = release,
                        newSha = newSha,
                        oldSha = oldSha
                    )
                )
            )
        }
    }
}