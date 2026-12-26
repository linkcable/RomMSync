package com.rommsync.app.data.remote

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Part
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming
import retrofit2.http.Url

/**
 * RomM REST API (verified against RomM 4.9.x backend source).
 *
 * Responses are returned as raw [JsonElement]s and mapped in [RommParsers]. RomM's schemas
 * have shifted between releases (e.g. the sync protocol uses `type` in the docs and `action` in
 * clients), so tolerant parsing beats rigid DTOs that break on every server upgrade.
 *
 * All paths are relative; [BaseUrlInterceptor] rewrites them onto the user's server URL
 * (including reverse-proxy sub-paths such as `https://host/romm/`).
 */
interface RommApi {

    // ---- Server info -------------------------------------------------------------------------

    /** `SYSTEM.VERSION` holds the server version. */
    @GET("api/heartbeat")
    suspend fun heartbeat(): JsonObject

    /** Verifies the token (heartbeat is unauthenticated, this is not). */
    @GET("api/users/me")
    suspend fun me(): Response<JsonObject>

    @GET("api/platforms")
    suspend fun platforms(): JsonElement

    // ---- ROM index ---------------------------------------------------------------------------

    @GET("api/roms")
    suspend fun roms(
        @Query("limit") limit: Int,
        @Query("offset") offset: Int,
        @Query("with_files") withFiles: Boolean = true,
        @Query("with_char_index") withCharIndex: Boolean = false,
        @Query("with_rom_id_index") withRomIdIndex: Boolean = false,
        @Query("with_provider_metadata") withProviderMetadata: Boolean = false,
        @Query("platform_ids") platformIds: List<Long>? = null,
        @Query("search_term") searchTerm: String? = null,
    ): JsonElement

    @GET("api/roms/{id}")
    suspend fun rom(@Path("id") romId: Long): JsonObject

    /** Server-side dedup check. 404 when nothing matches. */
    @GET("api/roms/by-hash")
    suspend fun romByHash(
        @Query("md5_hash") md5: String? = null,
        @Query("sha1_hash") sha1: String? = null,
        @Query("crc_hash") crc: String? = null,
    ): Response<JsonElement>

    // ---- ROM download (streamed, resumable via Range) ----------------------------------------

    /** Single physical file of a ROM, addressed by RomFile id. */
    @Streaming
    @GET("api/roms/{fileId}/files/content/{fileName}")
    suspend fun downloadRomFile(
        @Path("fileId") fileId: Long,
        @Path("fileName", encoded = false) fileName: String,
        @Header("Range") range: String? = null,
    ): Response<ResponseBody>

    /** Whole-ROM download (fallback for servers that don't return `files`). */
    @Streaming
    @GET("api/roms/{id}/content/{fileName}")
    suspend fun downloadRom(
        @Path("id") romId: Long,
        @Path("fileName", encoded = false) fileName: String,
        @Header("Range") range: String? = null,
    ): Response<ResponseBody>

    // ---- ROM upload (chunked; max 64 MiB per chunk) ------------------------------------------

    @POST("api/roms/upload/start")
    suspend fun startRomUpload(
        @Header("x-upload-platform") platformId: Long,
        @Header("x-upload-filename") fileName: String,
        @Header("x-upload-total-size") totalSize: Long,
        @Header("x-upload-total-chunks") totalChunks: Int,
        @Body target: JsonObject,
    ): Response<JsonObject>

    @PUT("api/roms/upload/{uploadId}")
    suspend fun uploadRomChunk(
        @Path("uploadId") uploadId: String,
        @Header("x-chunk-index") chunkIndex: Int,
        @Body chunk: RequestBody,
    ): Response<JsonObject>

    @POST("api/roms/upload/{uploadId}/complete")
    suspend fun completeRomUpload(@Path("uploadId") uploadId: String): Response<ResponseBody>

    @POST("api/roms/upload/{uploadId}/cancel")
    suspend fun cancelRomUpload(@Path("uploadId") uploadId: String): Response<ResponseBody>

    // ---- Devices & Device Sync Protocol ------------------------------------------------------

    @POST("api/devices")
    suspend fun registerDevice(@Body body: JsonObject): Response<JsonObject>

    @POST("api/sync/negotiate")
    suspend fun negotiate(@Body body: JsonObject): Response<JsonObject>

    @POST("api/sync/sessions/{sessionId}/complete")
    suspend fun completeSession(
        @Path("sessionId") sessionId: String,
        @Body body: JsonObject,
    ): Response<JsonObject>

    // ---- Saves -------------------------------------------------------------------------------

    @GET("api/saves")
    suspend fun saves(
        @Query("rom_id") romId: Long? = null,
        @Query("device_id") deviceId: String? = null,
        @Query("slot") slot: String? = null,
    ): JsonElement

    @GET("api/saves/{id}")
    suspend fun save(@Path("id") saveId: Long, @Query("device_id") deviceId: String?): JsonObject

    /**
     * Upload a save. Without `overwrite=true` RomM returns **409** when the server copy moved on
     * since this device last synced: that is treated as a conflict, never retried with overwrite
     * unless the user explicitly chose "Keep Local".
     */
    @Multipart
    @POST("api/saves")
    suspend fun uploadSave(
        @Query("rom_id") romId: Long,
        @Query("emulator") emulator: String,
        @Query("slot") slot: String,
        @Query("device_id") deviceId: String?,
        @Query("content_hash") contentHash: String,
        @Query("session_id") sessionId: String?,
        @Query("overwrite") overwrite: Boolean,
        @Part saveFile: MultipartBody.Part,
    ): Response<JsonObject>

    @Streaming
    @GET("api/saves/{id}/content")
    suspend fun downloadSave(
        @Path("id") saveId: Long,
        @Query("device_id") deviceId: String?,
        @Query("session_id") sessionId: String? = null,
    ): Response<ResponseBody>

    /** Used when negotiate supplies an explicit `source` URL. */
    @Streaming
    @GET
    suspend fun downloadAbsolute(@Url url: String): Response<ResponseBody>

    @POST("api/saves/{id}/downloaded")
    suspend fun markSaveDownloaded(@Path("id") saveId: Long, @Body body: JsonObject): Response<ResponseBody>
}
