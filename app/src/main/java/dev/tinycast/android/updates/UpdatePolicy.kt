package dev.tinycast.android.updates

import androidx.annotation.StringRes
import dev.tinycast.android.R
import dev.tinycast.android.tr
import java.net.URI

internal data class UpdateAsset(val name: String, val url: String, val bytes: Long)
internal data class NightlyRelease(val tag: String, val title: String, val notes: String, val published: String, val assets: List<UpdateAsset>)
internal data class UpdateManifest(val format: Int, val packageName: String, val versionCode: Long, val versionName: String,
                                   val commit: String, val apk: String, val sha256: String, val bytes: Long)
internal data class UpdateCandidate(val release: NightlyRelease, val manifest: UpdateManifest, val apk: UpdateAsset, val checksums: UpdateAsset)
internal data class ArchiveIdentity(val packageName: String, val versionCode: Long, val versionName: String, val signers: Set<String>, val minSdk: Int)

/** A failure for the Updates screen, which also reads it after a change of language. */
internal class UpdateProblem(@StringRes private val id: Int, private vararg val values: Any?) : IllegalArgumentException() {
    override val message: String get() = tr(id, *values)
}
internal fun must(value: Boolean, @StringRes problem: Int) { if (!value) throw UpdateProblem(problem) }

internal object UpdatePolicy {
    const val PACKAGE = "dev.tinycast.android"
    const val MANIFEST = "droidcast-update.json"
    const val CHECKSUMS = "SHA256SUMS.txt"
    const val MAX_APK = 128L * 1024 * 1024
    const val MAX_METADATA = 32L * 1024
    const val FEED = "https://api.github.com/repos/moikdev/droidcast/releases?per_page=100"
    private val token = Regex("[A-Za-z0-9._-]{1,180}")
    private val hash = Regex("[a-fA-F0-9]{64}")

    fun assetUrl(tag: String, name: String): String {
        must(tag.startsWith("nightly-") && token.matches(tag) && tag != "." && tag != "..", R.string.custom_unsupported_release_tag)
        must(token.matches(name) && name != "." && name != "..", R.string.custom_unsupported_release_asset)
        return "https://github.com/moikdev/droidcast/releases/download/$tag/$name"
    }
    fun validateAsset(release: NightlyRelease, asset: UpdateAsset, max: Long) {
        must(asset.url == assetUrl(release.tag, asset.name) && asset.bytes in 1..max, R.string.custom_invalid_release_asset_address_or_size)
    }
    fun candidate(release: NightlyRelease, manifest: UpdateManifest): UpdateCandidate {
        must(manifest.format == 1 && manifest.packageName == PACKAGE, R.string.custom_this_update_is_not_for_droidcast)
        must(manifest.versionCode in 1..2_100_000_000 && manifest.versionName.isNotBlank() && manifest.versionName.length <= 80, R.string.custom_invalid_update_version)
        must(Regex("[a-f0-9]{40}").matches(manifest.commit) && hash.matches(manifest.sha256), R.string.custom_invalid_update_identity)
        must(manifest.apk.endsWith(".apk", true) && manifest.bytes in 1..MAX_APK, R.string.custom_invalid_apk_metadata)
        val apk = release.assets.singleOrNull { it.name == manifest.apk } ?: throw UpdateProblem(R.string.custom_release_apk_is_missing_or_ambiguous)
        val sums = release.assets.singleOrNull { it.name == CHECKSUMS } ?: throw UpdateProblem(R.string.custom_release_checksum_is_missing_or_ambiguous)
        validateAsset(release, apk, MAX_APK); validateAsset(release, sums, MAX_METADATA)
        must(apk.bytes == manifest.bytes, R.string.custom_apk_size_does_not_match_release_metadata)
        return UpdateCandidate(release, manifest, apk, sums)
    }
    fun checksum(text: String, filename: String): String {
        val found = text.lineSequence().mapNotNull { line ->
            Regex("^([a-fA-F0-9]{64}) [ *](.+)$").matchEntire(line.trimEnd())?.let {
                if (it.groupValues[2] == filename) it.groupValues[1].lowercase() else null
            }
        }.toList()
        must(found.size == 1, R.string.custom_apk_checksum_is_missing_or_ambiguous)
        return found.single()
    }
    fun verifyArchive(candidate: UpdateManifest, archive: ArchiveIdentity, installed: ArchiveIdentity, sdk: Int) {
        must(archive.packageName == PACKAGE && archive.packageName == installed.packageName, R.string.custom_apk_package_does_not_match_droidcast)
        must(archive.versionCode == candidate.versionCode && archive.versionName == candidate.versionName, R.string.custom_apk_version_does_not_match_release_metadata)
        must(archive.versionCode > installed.versionCode, R.string.custom_this_apk_is_not_newer_than_the_installed)
        must(archive.minSdk <= sdk, R.string.custom_this_update_requires_a_newer_android_version)
        must(archive.signers.isNotEmpty() && archive.signers == installed.signers, R.string.custom_apk_signing_certificate_does_not_match_the)
    }
    fun transportUrl(value: String): URI {
        val uri = URI(value)
        must(uri.scheme == "https" && uri.userInfo == null && uri.port == -1 && uri.fragment == null &&
            uri.host in setOf("api.github.com", "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com"), R.string.custom_update_download_must_use_an_approved_https)
        return uri
    }
}
