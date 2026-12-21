package com.autolyrics.lyrics

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

object LrcLibClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .build()

    private val gson = Gson()
    private const val BASE_URL = "https://lrclib.net/api"
    private const val USER_AGENT = "AutoLyrics v1.0 (https://github.com/user/auto-lyrics)"

    data class LrcLibResponse(
        @SerializedName("id") val id: Int?,
        @SerializedName("trackName") val trackName: String?,
        @SerializedName("artistName") val artistName: String?,
        @SerializedName("albumName") val albumName: String?,
        @SerializedName("duration") val duration: Int?,
        @SerializedName("instrumental") val instrumental: Boolean?,
        @SerializedName("plainLyrics") val plainLyrics: String?,
        @SerializedName("syncedLyrics") val syncedLyrics: String?
    )

    fun getLyrics(
        trackName: String,
        artistName: String,
        albumName: String,
        durationSec: Int
    ): LrcLibResponse? {
        // Priority 1: exact match with synced lyrics
        if (durationSec > 0 && albumName.isNotBlank()) {
            val exact = getExact(trackName, artistName, albumName, durationSec)
            if (exact?.syncedLyrics != null) return exact
        }

        // Priority 2: search for synced lyrics (strict title/artist + duration guarded)
        val searchResults = searchAll(trackName, artistName)
        val syncedResult = pickBestMatch(searchResults, trackName, artistName, durationSec, requireSynced = true)
        if (syncedResult != null) return syncedResult

        // Priority 3: exact match without album for synced lyrics
        if (durationSec > 0) {
            val exactNoAlbum = getExact(trackName, artistName, "", durationSec)
            if (exactNoAlbum?.syncedLyrics != null && isAcceptableMatch(exactNoAlbum, trackName, artistName, durationSec)) {
                return exactNoAlbum
            }
        }

        // Priority 4: exact match with any lyrics (including plain)
        if (durationSec > 0 && albumName.isNotBlank()) {
            val exact = getExact(trackName, artistName, albumName, durationSec)
            if (exact?.plainLyrics != null && isAcceptableMatch(exact, trackName, artistName, durationSec)) {
                return exact
            }
        }

        // Priority 5: search result with plain lyrics (strict title/artist + duration guarded)
        val plainResult = pickBestMatch(searchResults, trackName, artistName, durationSec, requireSynced = false)
        if (plainResult != null) return plainResult

        return null
    }

    internal fun pickBestMatch(
        results: List<LrcLibResponse>,
        trackName: String,
        artistName: String,
        durationSec: Int,
        requireSynced: Boolean
    ): LrcLibResponse? {
        return results
            .filter { item ->
                val hasLyrics = if (requireSynced) !item.syncedLyrics.isNullOrBlank() else !item.plainLyrics.isNullOrBlank()
                hasLyrics && item.instrumental != true && isAcceptableMatch(item, trackName, artistName, durationSec)
            }
            .maxByOrNull { item ->
                val durPenalty = if (durationSec > 0 && item.duration != null) {
                    kotlin.math.abs(item.duration - durationSec)
                } else 0
                matchScore(item, trackName, artistName) - durPenalty
            }
    }

    private fun isAcceptableMatch(
        result: LrcLibResponse,
        trackName: String,
        artistName: String,
        durationSec: Int
    ): Boolean {
        if (!withinDuration(result, durationSec)) return false
        val qTitle = MetadataCleaner.normalizeForMatch(MetadataCleaner.cleanTitle(trackName))
        val rTitle = MetadataCleaner.normalizeForMatch(MetadataCleaner.cleanTitle(result.trackName.orEmpty()))
        if (qTitle.isEmpty() || rTitle.isEmpty()) return false
        val titleOk = qTitle == rTitle ||
            (minOf(qTitle.length, rTitle.length) >= 3 && (rTitle.contains(qTitle) || qTitle.contains(rTitle)))
        if (!titleOk) return false

        val qArtist = MetadataCleaner.normalizeForMatch(MetadataCleaner.cleanArtist(artistName))
        val rArtist = MetadataCleaner.normalizeForMatch(MetadataCleaner.cleanArtist(result.artistName.orEmpty()))
        if (qArtist.isNotEmpty() && rArtist.isNotEmpty()) {
            val artistOk = qArtist == rArtist ||
                (minOf(qArtist.length, rArtist.length) >= 2 && (rArtist.contains(qArtist) || qArtist.contains(rArtist)))
            if (!artistOk) return false
        }
        return true
    }

    private fun matchScore(result: LrcLibResponse, trackName: String, artistName: String): Int {
        var score = 0
        val qTitle = MetadataCleaner.normalizeForMatch(MetadataCleaner.cleanTitle(trackName))
        val rTitle = MetadataCleaner.normalizeForMatch(MetadataCleaner.cleanTitle(result.trackName.orEmpty()))
        if (qTitle == rTitle) score += 50 else score += 20
        val qArtist = MetadataCleaner.normalizeForMatch(MetadataCleaner.cleanArtist(artistName))
        val rArtist = MetadataCleaner.normalizeForMatch(MetadataCleaner.cleanArtist(result.artistName.orEmpty()))
        if (qArtist.isNotEmpty() && qArtist == rArtist) score += 40 else if (qArtist.isNotEmpty() && rArtist.isNotEmpty()) score += 20
        return score
    }

    private fun withinDuration(result: LrcLibResponse, durationSec: Int): Boolean {
        if (durationSec <= 0 || result.duration == null) return true
        return kotlin.math.abs(result.duration - durationSec) <= 6
    }

    private fun getExact(
        trackName: String,
        artistName: String,
        albumName: String,
        durationSec: Int
    ): LrcLibResponse? {
        val urlBuilder = "$BASE_URL/get".toHttpUrl().newBuilder()
            .addQueryParameter("track_name", trackName)
            .addQueryParameter("artist_name", artistName)
            .addQueryParameter("album_name", albumName)
            .addQueryParameter("duration", durationSec.toString())

        val request = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", USER_AGENT)
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    gson.fromJson(response.body?.string(), LrcLibResponse::class.java)
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun searchAll(trackName: String, artistName: String): List<LrcLibResponse> {
        val urlBuilder = "$BASE_URL/search".toHttpUrl().newBuilder()
            .addQueryParameter("track_name", trackName)

        if (artistName.isNotBlank()) {
            urlBuilder.addQueryParameter("artist_name", artistName)
        }

        val request = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", USER_AGENT)
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val type = object : TypeToken<List<LrcLibResponse>>() {}.type
                    gson.fromJson(response.body?.string(), type) ?: emptyList()
                } else emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
