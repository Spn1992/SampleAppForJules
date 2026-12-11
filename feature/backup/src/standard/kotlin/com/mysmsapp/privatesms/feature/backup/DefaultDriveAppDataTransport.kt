package com.mysmsapp.privatesms.feature.backup

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

class HttpsDriveAppDataTransport : DriveAppDataTransport {
    override fun uploadBackupBlob(
        fileName: String,
        ciphertext: ByteArray,
        bearerAccessToken: String,
    ): String {
        val boundary = "privatesms_${UUID.randomUUID()}"
        val url = URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart")
        val conn =
            (url.openConnection() as HttpsURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("Authorization", "Bearer $bearerAccessToken")
                setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
            }
        try {
            val metadataJson =
                JSONObject()
                    .put("name", fileName)
                    .put("parents", JSONArray().put("appDataFolder"))
                    .toString()
            conn.outputStream.use { out ->
                out.write("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n".encodeToByteArray())
                out.write(metadataJson.encodeToByteArray())
                out.write("\r\n--$boundary\r\nContent-Type: application/octet-stream\r\n\r\n".encodeToByteArray())
                out.write(ciphertext)
                out.write("\r\n--$boundary--\r\n".encodeToByteArray())
                out.flush()
            }
            if (conn.responseCode !in 200..299) {
                throw IOException("Drive appDataFolder upload failed with HTTP ${conn.responseCode}")
            }
            val responseBody = conn.inputStream.bufferedReader().use { it.readText() }
            return JSONObject(responseBody).getString("id")
        } finally {
            conn.disconnect()
        }
    }

    override fun downloadBackupBlob(
        fileId: String,
        bearerAccessToken: String,
    ): ByteArray {
        val url = URL("https://www.googleapis.com/drive/v3/files/$fileId?alt=media")
        val conn =
            (url.openConnection() as HttpsURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("Authorization", "Bearer $bearerAccessToken")
            }
        try {
            if (conn.responseCode !in 200..299) {
                throw IOException("Drive appDataFolder download failed with HTTP ${conn.responseCode}")
            }
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }
}

internal fun createDefaultDriveAppDataTransport(): DriveAppDataTransport = HttpsDriveAppDataTransport()
