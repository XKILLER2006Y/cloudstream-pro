package com.lagradost.cloudstream3.utils

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File

/**
 * Fail-closed checks for downloaded update APKs.
 *
 * Android verifies the signer at install time, but that is too late for the
 * package-installer path: an arbitrary package could be committed into a
 * session and shown to the user as "the update". Check the package name and
 * the signer set before any bytes reach an installer session.
 */
object ApkVerification {
    private fun signingFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }

    fun signerCertificates(info: PackageInfo): List<ByteArray> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners
                ?: info.signingInfo?.signingCertificateHistory
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        }
        return signatures?.map { it.toByteArray() }.orEmpty()
    }

    fun installedSignerCertificates(
        packageManager: PackageManager,
        packageName: String,
    ): List<ByteArray>? = try {
        signerCertificates(packageManager.getPackageInfo(packageName, signingFlags()))
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    fun archiveSignerCertificates(
        packageManager: PackageManager,
        apkFile: File,
    ): List<ByteArray>? {
        val info = packageManager.getPackageArchiveInfo(apkFile.absolutePath, signingFlags())
            ?: return null
        return signerCertificates(info)
    }

    /**
     * Throws unless [apkFile] is a valid APK for [expectedPackageName] signed by
     * the same certificate set as the installed app (or the expected package).
     */
    fun requireValidUpdate(context: Context, apkFile: File, expectedPackageName: String) {
        require(apkFile.isFile) { "Update APK is missing" }
        val packageManager = context.packageManager
        val archive = packageManager.getPackageArchiveInfo(apkFile.absolutePath, signingFlags())
            ?: throw IllegalArgumentException("Downloaded update is not a valid APK")
        require(UpdateVerification.packageNamesMatch(expectedPackageName, archive.packageName)) {
            "Downloaded update package '${archive.packageName}' does not match '$expectedPackageName'"
        }

        val expectedSigners =
            installedSignerCertificates(packageManager, expectedPackageName)
                ?: installedSignerCertificates(packageManager, context.packageName)
                ?: throw IllegalArgumentException("No installed signer certificates to verify against")
        val actualSigners = signerCertificates(archive)
        require(UpdateVerification.signingCertificatesMatch(expectedSigners, actualSigners)) {
            "Downloaded update is not signed by the installed app"
        }
    }
}
