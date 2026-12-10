package app.encore.drive

import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant

data class DriveFile(
    val id: String,
    val name: String,
    val mimeType: String,
    val size: Long,
    val md5: String?,
    val modified: Long,
    val created: Long,
    val parent: String?,
) {
    val isFolder get() = mimeType == FOLDER
    val ext get() = name.substringAfterLast('.', "").lowercase()

    companion object {
        const val FOLDER = "application/vnd.google-apps.folder"
        const val SHORTCUT = "application/vnd.google-apps.shortcut"
    }
}

data class DriveUser(val name: String, val email: String, val photo: String?)

/** Minimal Drive v3 REST client (read-only). All calls block: run them off the main thread. */
class Drive(private val auth: GoogleAuth) {

    private val base = "https://www.googleapis.com/drive/v3"
    private val fileFields =
        "id,name,mimeType,size,md5Checksum,modifiedTime,createdTime,parents,shortcutDetails(targetId,targetMimeType)"

    fun about(): DriveUser {
        val o = getJson("$base/about?fields=user(displayName,emailAddress,photoLink)").getJSONObject("user")
        return DriveUser(o.optString("displayName"), o.optString("emailAddress"), o.optString("photoLink").ifBlank { null })
    }

    fun file(id: String): DriveFile =
        parse(getJson("$base/files/$id?supportsAllDrives=true&fields=${enc(fileFields)}"), null)

    /** Children of a folder ("root" = My Drive). Shortcuts are resolved to their targets. */
    fun children(folderId: String, foldersOnly: Boolean = false): List<DriveFile> {
        var q = "'$folderId' in parents and trashed=false"
        if (foldersOnly) q += " and (mimeType='${DriveFile.FOLDER}' or mimeType='${DriveFile.SHORTCUT}')"
        return list(q, folderId).filter { !foldersOnly || it.isFolder }
    }

    /** Folders other people shared with this account. */
    fun sharedFolders(): List<DriveFile> =
        list("sharedWithMe and mimeType='${DriveFile.FOLDER}' and trashed=false", null)

    private fun list(q: String, parent: String?): List<DriveFile> {
        val out = ArrayList<DriveFile>()
        var page: String? = null
        do {
            val url = buildString {
                append("$base/files?pageSize=1000&supportsAllDrives=true&includeItemsFromAllDrives=true")
                append("&orderBy=").append(enc("folder,name"))
                append("&q=").append(enc(q))
                append("&fields=").append(enc("nextPageToken,files($fileFields)"))
                if (page != null) append("&pageToken=").append(enc(page))
            }
            val o = getJson(url)
            val arr = o.optJSONArray("files")
            if (arr != null) for (i in 0 until arr.length()) out += parse(arr.getJSONObject(i), parent)
            page = o.optString("nextPageToken").ifBlank { null }
        } while (page != null)
        return out
    }

    private fun parse(o: JSONObject, parent: String?): DriveFile {
        var id = o.getString("id")
        var mime = o.optString("mimeType")
        o.optJSONObject("shortcutDetails")?.let {
            id = it.optString("targetId", id)
            mime = it.optString("targetMimeType", mime)
        }
        return DriveFile(
            id = id,
            name = o.optString("name"),
            mimeType = mime,
            size = o.optString("size").toLongOrNull() ?: 0L,
            md5 = o.optString("md5Checksum").ifBlank { null },
            modified = time(o.optString("modifiedTime")),
            created = time(o.optString("createdTime")),
            parent = parent ?: o.optJSONArray("parents")?.optString(0),
        )
    }

    private fun time(s: String): Long = runCatching { Instant.parse(s).toEpochMilli() }.getOrDefault(0L)

    /**
     * Opens the raw bytes of a file from [start] (inclusive) to [endInclusive] (or to the end).
     * Drive sends the exact original bytes: nothing is transcoded.
     */
    fun open(id: String, start: Long, endInclusive: Long? = null): InputStream {
        val url = "$base/files/$id?alt=media&supportsAllDrives=true&acknowledgeAbuse=false"
        val c = connect(url) { conn ->
            if (start > 0 || endInclusive != null) {
                conn.setRequestProperty("Range", "bytes=$start-" + (endInclusive?.toString() ?: ""))
            }
        }
        val code = c.responseCode
        if (code != 200 && code != 206) {
            val msg = runCatching { c.errorStream?.bufferedReader()?.readText() }.getOrNull()
            c.disconnect()
            throw IOException("Drive HTTP $code ${msg?.take(200) ?: ""}")
        }
        if (start > 0 && code == 200) {
            // Server ignored the range: skip ahead manually.
            val s = c.inputStream
            var left = start
            while (left > 0) {
                val k = s.skip(left)
                if (k <= 0) break
                left -= k
            }
            return s
        }
        return c.inputStream
    }

    fun bytes(id: String, start: Long, endInclusive: Long): ByteArray = open(id, start, endInclusive).use { it.readBytes() }

    private fun getJson(url: String): JSONObject {
        val c = connect(url) {}
        val code = c.responseCode
        val body = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
        c.disconnect()
        if (code !in 200..299) throw IOException("Drive HTTP $code: ${body.take(300)}")
        return JSONObject(body)
    }

    /** Connects with a bearer token; on 401 refreshes the token once and retries. */
    private fun connect(url: String, setup: (HttpURLConnection) -> Unit): HttpURLConnection {
        repeat(2) { attempt ->
            val token = auth.tokenBlocking()
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.setRequestProperty("Authorization", "Bearer $token")
            setup(c)
            if (c.responseCode == 401 && attempt == 0) {
                c.disconnect()
                auth.invalidateBlocking(token)
            } else {
                return c
            }
        }
        throw IOException("Drive: not authorized")
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
