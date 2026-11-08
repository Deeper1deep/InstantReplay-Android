package com.deeper1deep.instantreplay.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class UpdateInfo(
    val versionName: String, val versionCode: Int, val notes: String,
    val downloadUrl: String, val apkSize: Long, val sha256: String,
)

object UpdateLogic {
    const val LATEST_URL = "https://api.github.com/repos/Deeper1deep/InstantReplay-Updates/releases/latest"
    private const val RELEASE_JSON_NAME = "release.json"

    fun isNewer(remoteCode: Int, installedCode: Int) = remoteCode > installedCode

    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { s ->
            val b = ByteArray(64 * 1024)
            while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun parseReleaseJson(json: String): UpdateInfo {
        val o = JSONObject(json)
        return UpdateInfo(
            o.getString("versionName"), o.getInt("versionCode"), o.optString("releaseNotes"),
            o.getString("downloadUrl"), o.optLong("apkSize"), o.getString("sha256").lowercase(),
        )
    }

    /** Accepts only HTTPS downloads from the project's own updates repository. */
    fun isTrustedUrl(url: String) =
        url.startsWith("https://github.com/Deeper1deep/InstantReplay-Updates/releases/download/")

    fun signersEqual(a: Set<String>, b: Set<String>) = a.isNotEmpty() && a == b
}

class Updater(private val context: Context) {

    /** @return info about a newer release, or null when up to date. Blocking: call off the main thread. */
    fun check(): UpdateInfo? {
        val release = JSONObject(httpGet(UpdateLogic.LATEST_URL))
        val assets = release.getJSONArray("assets")
        var jsonUrl: String? = null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.getString("name") == "release.json") jsonUrl = a.getString("browser_download_url")
        }
        requireNotNull(jsonUrl) { "release.json is missing from the latest release" }
        val info = UpdateLogic.parseReleaseJson(httpGet(jsonUrl))
        require(UpdateLogic.isTrustedUrl(info.downloadUrl)) { "Untrusted download URL" }
        return if (UpdateLogic.isNewer(info.versionCode, installedCode())) info else null
    }

    /** Downloads, verifies hash + signing certificate + versionCode, then returns the verified file. */
    fun downloadAndVerify(info: UpdateInfo, onProgress: (Float) -> Unit): File {
        val dir = File(context.cacheDir, "updates").also { it.mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val out = File(dir, "InstantReplay-${info.versionName}.apk")
        val c = open(info.downloadUrl)
        val total = c.contentLengthLong.takeIf { it > 0 } ?: info.apkSize
        c.inputStream.use { i -> out.outputStream().use { o ->
            val b = ByteArray(64 * 1024); var read = 0L
            while (true) {
                val n = i.read(b); if (n < 0) break
                o.write(b, 0, n); read += n
                if (total > 0) onProgress(read.toFloat() / total)
            }
        } }
        if (!UpdateLogic.sha256(out).equals(info.sha256, ignoreCase = true)) {
            out.delete(); error("File integrity check failed (SHA-256 mismatch)")
        }
        val archive = archiveInfo(out) ?: run { out.delete(); error("Downloaded file is not a valid APK") }
        check(archive.packageName == context.packageName) { "APK is for a different app" }
        check(longVersion(archive) > installedCode()) { "APK is not newer than the installed version" }
        val newSigners = signerHashes(archive)
        val mine = signerHashes(installedInfo())
        if (!UpdateLogic.signersEqual(newSigners, mine)) {
            out.delete(); error("Signing certificate does not match the installed app")
        }
        return out
    }

    /** Hands the verified APK to the official system installer (user confirms; no silent install). */
    fun install(apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            apk.inputStream().use { i -> s.openWrite("update.apk", 0, apk.length()).use { o ->
                i.copyTo(o); s.fsync(o)
            } }
            val intent = Intent(context, InstallResultReceiver::class.java).setAction(InstallResultReceiver.ACTION)
            val pi = PendingIntent.getBroadcast(context, id, intent, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            s.commit(pi.intentSender)
        }
    }

    fun installedCode(): Int = longVersion(installedInfo()).toInt()

    @Suppress("DEPRECATION")
    private fun longVersion(p: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun installedInfo(): PackageInfo = if (Build.VERSION.SDK_INT >= 28)
        context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    else context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)

    @Suppress("DEPRECATION")
    private fun archiveInfo(f: File): PackageInfo? = if (Build.VERSION.SDK_INT >= 28)
        context.packageManager.getPackageArchiveInfo(f.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
    else context.packageManager.getPackageArchiveInfo(f.absolutePath, PackageManager.GET_SIGNATURES)

    @Suppress("DEPRECATION")
    private fun signerHashes(p: PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            val si = p.signingInfo ?: return emptySet()
            if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        } else p.signatures
        val md = MessageDigest.getInstance("SHA-256")
        return (sigs ?: emptyArray()).map { md.digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }.toSet()
    }

    private fun open(url: String): HttpURLConnection {
        var u = url
        repeat(5) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 15_000; c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", "InstantReplay-Updater")
            c.setRequestProperty("Accept", "application/vnd.github+json, */*")
            c.instanceFollowRedirects = false
            if (c.responseCode in 300..399) { u = c.getHeaderField("Location"); c.disconnect(); return@repeat }
            check(c.responseCode == 200) { "HTTP ${c.responseCode}" }
            return c
        }
        error("Too many redirects")
    }

    private fun httpGet(url: String) = open(url).inputStream.bufferedReader().use { it.readText() }
}
