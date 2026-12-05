package com.vivenotes.desktop.update

import com.vivenotes.desktop.update.zsync.ZsyncControl
import com.vivenotes.localization.Strings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * A numeric `MAJOR.MINOR.BUILD`: the only version an MSI accepts (`packaging/windows/build.ps1`), and
 * a release's tag without its `v`.
 */
internal data class ReleaseVersion(private val parts: List<Int>) : Comparable<ReleaseVersion> {
    override fun compareTo(other: ReleaseVersion): Int {
        for (index in 0 until maxOf(parts.size, other.parts.size)) {
            val difference = parts.getOrElse(index) { 0 }.compareTo(other.parts.getOrElse(index) { 0 })
            if (difference != 0) return difference
        }
        return 0
    }

    override fun toString(): String = parts.joinToString(".")

    companion object {
        private val pattern = Regex("""[vV]?(\d{1,5}(?:\.\d{1,5}){0,3})""")

        fun parse(text: String): ReleaseVersion? = pattern.matchEntire(text.trim())?.groupValues?.get(1)
            ?.split('.')?.map(String::toInt)?.let(::ReleaseVersion)
    }
}

internal data class ReleaseAsset(val name: String, val url: URI, val bytes: Long)

/**
 * A published release this app can install: the installer for this kind of installation, its
 * checksum and, when the release has one, its zsync control file for downloading only what changed.
 * Only an installation that does not install updates itself takes a release without a checksum.
 */
internal data class Release(
    val version: ReleaseVersion,
    val notes: String,
    val installer: ReleaseAsset,
    val checksum: ReleaseAsset?,
    val zsync: ReleaseAsset? = null,
    /** The release's web page, where a person downloads it by hand. */
    val page: URI = GitHubReleaseFeed.LATEST_RELEASE_PAGE,
)

/**
 * The kinds of installation that learn about new releases, each with its own file in every release.
 * All but the Flatpak bundle also install them ([installsItself]).
 */
internal enum class UpdatePackage(val label: String, val installsItself: Boolean = true) {
    WINDOWS_MSI("Windows"),
    APPIMAGE("Linux AppImage"),
    FLATPAK_BUNDLE("Linux Flatpak", installsItself = false);

    /** The installer's name in the release tagged [tag]: what **Attach release artifacts** uploads. */
    fun installerName(tag: String): String = when (this) {
        WINDOWS_MSI -> INSTALLER_NAME
        APPIMAGE -> appImageName(tag.removePrefix("v"))
        FLATPAK_BUNDLE -> flatpakBundleName(tag.removePrefix("v"))
    }
}

/** What `packaging/appimage/build.py` names the image of [version], and every release attaches. */
internal fun appImageName(version: String): String = "ViveNotes-$version-x86_64.AppImage"

/** What `packaging/flatpak/build.py` names the single-file bundle of [version], and every release attaches. */
internal fun flatpakBundleName(version: String): String = "ViveNotes-$version-x86_64.flatpak"

/** The newest published release, or null when there is none to install. Throws when it cannot tell. */
internal fun interface ReleaseFeed {
    fun latest(): Release?
}

/**
 * What `packaging/windows/build.ps1` names the installer and every release attaches. The name carries
 * no version, so `releases/latest/download/ViveNotes-x64.msi` is always the newest installer.
 */
internal const val INSTALLER_NAME = "ViveNotes-x64.msi"

/**
 * GitHub's latest release of the public repository: the newest one that is neither a draft nor a
 * pre-release. Anonymous, which GitHub allows 60 times an hour per address; one check per launch.
 */
internal class GitHubReleaseFeed(
    private val url: URI = LATEST_RELEASE,
    private val userAgent: String,
    private val target: UpdatePackage = UpdatePackage.WINDOWS_MSI,
    private val openConnection: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) : ReleaseFeed {
    override fun latest(): Release? {
        val connection = openConnection(url.toURL()).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", userAgent)
        }
        try {
            return when (val response = connection.responseCode) {
                HttpURLConnection.HTTP_OK ->
                    parseGitHubRelease(connection.inputStream.use { it.readNBytes(MAX_RESPONSE_BYTES) }.decodeToString(), target)
                // GitHub's answer while the repository has no published release.
                HttpURLConnection.HTTP_NOT_FOUND -> null
                else -> throw IOException(Strings.server_returned_http_value(response))
            }
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        val LATEST_RELEASE: URI = URI("https://api.github.com/repos/CrownByte0b/viveNotes-multiplataform/releases/latest")
        /** The latest release's web page, for a release object that names none of its own on GitHub. */
        val LATEST_RELEASE_PAGE: URI = URI("https://github.com/CrownByte0b/viveNotes-multiplataform/releases/latest")
        private const val TIMEOUT_MS = 15_000
        private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
    }
}

private val json = Json { ignoreUnknownKeys = true }

/**
 * The release [target] can install from a GitHub release object, or null when it is a draft or
 * pre-release, its tag is not a version, or it lacks a finished installer over HTTPS, or the checksum
 * of one that [target] installs itself.
 */
internal fun parseGitHubRelease(text: String, target: UpdatePackage = UpdatePackage.WINDOWS_MSI): Release? {
    val release = json.parseToJsonElement(text).jsonObject
    if (release.flag("draft") || release.flag("prerelease")) return null
    val tag = release.text("tag_name") ?: return null
    val version = ReleaseVersion.parse(tag) ?: return null
    val assets = release["assets"]?.jsonArray?.map { it.jsonObject }.orEmpty()
    fun asset(name: String, maxBytes: Long = MAX_INSTALLER_BYTES): ReleaseAsset? {
        val entry = assets.firstOrNull { it.text("name") == name } ?: return null
        // GitHub lists an upload under way as "open"; only an "uploaded" asset is complete.
        if (entry.text("state")?.let { it != "uploaded" } == true) return null
        val url = entry.text("browser_download_url")?.let { runCatching { URI(it) }.getOrNull() } ?: return null
        val bytes = entry["size"]?.jsonPrimitive?.longOrNull ?: return null
        return ReleaseAsset(name, url, bytes).takeIf { isTrustedDownload(url) && bytes in 1..maxBytes }
    }
    val installer = asset(target.installerName(tag.trim())) ?: return null
    val checksum = asset("${installer.name}.sha256")
    if (checksum == null && target.installsItself) return null
    val zsync = asset("${installer.name}.zsync", ZsyncControl.MAX_BYTES.toLong())
    // Only GitHub's own page: the browser opens it without asking.
    val page = release.text("html_url")?.let { runCatching { URI(it) }.getOrNull() }
        ?.takeIf { it.scheme == "https" && it.host == "github.com" } ?: GitHubReleaseFeed.LATEST_RELEASE_PAGE
    return Release(version, plainReleaseNotes(release.text("body").orEmpty()), installer, checksum, zsync, page)
}

/** An installer larger than this is not one of ours; the MSI is about 240 MB, the AppImage and the Flatpak 320 MB. */
internal const val MAX_INSTALLER_BYTES = 2_000_000_000L

/**
 * HTTPS, or plain HTTP to this computer, where a test or a local mirror serves releases. An installer
 * is never fetched in the clear from anywhere else.
 */
internal fun isTrustedDownload(url: URI): Boolean = when (url.scheme?.lowercase()) {
    "https" -> !url.host.isNullOrEmpty()
    // Only names that cannot resolve elsewhere: a DNS answer could change between check and connect.
    "http" -> url.host?.lowercase()?.let { host ->
        host == "localhost" || host == "[::1]" || Regex("""127\.\d{1,3}\.\d{1,3}\.\d{1,3}""").matches(host)
    } == true
    else -> false
}

/**
 * A release's Markdown notes as the dialog's plain text: headings and emphasis markers dropped, list
 * items as bullets, links as their words. Long notes are cut; the release page has the rest.
 */
internal fun plainReleaseNotes(markdown: String): String {
    val text = markdown.replace("\r\n", "\n").lineSequence().map { line ->
        line.trimEnd()
            .replace(Regex("""^\s{0,3}#{1,6}\s+"""), "")
            .replace(Regex("""^(\s*)[*+-]\s+"""), "$1• ")
            .replace(Regex("""!?\[([^\]]*)]\([^)]*\)"""), "$1")
            .replace(Regex("""\*\*|__|`"""), "")
    }.joinToString("\n").replace(Regex("""\n{3,}"""), "\n\n").trim()
    return if (text.length <= MAX_NOTES_CHARS) text else text.take(MAX_NOTES_CHARS).trimEnd() + "…"
}

private const val MAX_NOTES_CHARS = 2_000

private fun JsonObject.text(key: String): String? = this[key]?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }

private fun JsonObject.flag(key: String): Boolean = this[key]?.let { runCatching { it.jsonPrimitive.booleanOrNull }.getOrNull() } == true
