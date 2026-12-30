package com.pinvoice.app.network

import android.content.Context
import com.pinvoice.app.data.EvolutionEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit

data class AuthSessionState(
    val isSignedIn: Boolean,
    val userId: String?,
    val email: String?,
)

/**
 * Cliente leve (OkHttp) para Supabase Auth (JWT + refresh automático) e
 * sincronização bidirecional exclusiva de TEXTO com o Supabase.
 * Enquanto o usuário não estiver logado, mantém fallback para PERSONAL_USER_ID
 * durante a transição antes de aplicar `003_restore_auth_rls.sql`.
 */
class SupabaseSyncClient(private val context: Context) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }
    private val prefs = context.getSharedPreferences("pinvoice_prefs", Context.MODE_PRIVATE)
    private val authPrefs = context.getSharedPreferences("pinvoice_auth_prefs", Context.MODE_PRIVATE)

    companion object {
        const val DEFAULT_SUPABASE_URL = "https://sqiyhfwdkafbjjsrhghs.supabase.co"
        const val DEFAULT_SUPABASE_ANON_KEY = "sb_publishable_ovqYL0J_ZlT033x2zZaz6g_m5fRSdh5"
        const val PERSONAL_USER_ID = "00000000-0000-0000-0000-000000000001"
        private const val REFRESH_BUFFER_MS = 5L * 60L * 1000L
        private val authLock = Any()
    }

    fun normalizeUrl(raw: String): String =
        raw.trim().replace(Regex("/rest/v1/?$", RegexOption.IGNORE_CASE), "").trimEnd('/')

    private fun resolveConfig(): Pair<String, String> {
        val baseUrl = normalizeUrl(prefs.getString("sb_url", "").orEmpty().ifBlank { DEFAULT_SUPABASE_URL })
        val anonKey = prefs.getString("sb_anon_key", "").orEmpty().trim().ifBlank { DEFAULT_SUPABASE_ANON_KEY }
        return Pair(baseUrl, anonKey)
    }

    fun isConfigured(): Boolean {
        val (url, key) = resolveConfig()
        return url.isNotBlank() && key.isNotBlank()
    }

    fun getLastSyncStatus(): String = prefs.getString("sb_last_sync_status", "").orEmpty()

    fun getAuthState(): AuthSessionState = synchronized(authLock) {
        val access = authPrefs.getString("access_token", "").orEmpty()
        val refresh = authPrefs.getString("refresh_token", "").orEmpty()
        val userId = authPrefs.getString("user_id", "").orEmpty().ifBlank { null }
        val email = authPrefs.getString("user_email", "").orEmpty().ifBlank { null }
        val signedIn = access.isNotBlank() || refresh.isNotBlank()
        AuthSessionState(
            isSignedIn = signedIn && userId != null,
            userId = userId,
            email = email,
        )
    }

    private fun saveAuthSession(body: String, fallbackEmail: String? = null): AuthSessionState =
        synchronized(authLock) {
            val obj = json.parseToJsonElement(body).jsonObject
            val accessToken = obj["access_token"]?.jsonPrimitive?.contentOrNull
                ?: throw IllegalStateException("Resposta Auth sem access_token.")
            val refreshToken = obj["refresh_token"]?.jsonPrimitive?.contentOrNull
                ?: authPrefs.getString("refresh_token", "").orEmpty()
            val expiresInSec = obj["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600L
            val userObj = obj["user"]?.jsonObject
            val userId = userObj?.get("id")?.jsonPrimitive?.contentOrNull
                ?: authPrefs.getString("user_id", "").orEmpty()
            val email = userObj?.get("email")?.jsonPrimitive?.contentOrNull
                ?: fallbackEmail
                ?: authPrefs.getString("user_email", "").orEmpty()

            if (userId.isBlank()) {
                throw IllegalStateException("Resposta Auth sem user.id.")
            }

            authPrefs.edit()
                .putString("access_token", accessToken)
                .putString("refresh_token", refreshToken)
                .putLong("expires_at_ms", System.currentTimeMillis() + (expiresInSec * 1000L))
                .putString("user_id", userId)
                .putString("user_email", email)
                .apply()

            AuthSessionState(
                isSignedIn = true,
                userId = userId,
                email = email.ifBlank { null },
            )
        }

    private fun clearLocalSession() = synchronized(authLock) {
        authPrefs.edit().clear().apply()
    }

    fun signInWithPassword(email: String, password: String): AuthSessionState {
        val (baseUrl, anonKey) = resolveConfig()
        if (baseUrl.isBlank() || anonKey.isBlank()) {
            throw IllegalStateException("Configure URL e chave do Supabase.")
        }
        val payload = buildJsonObject {
            put("email", email.trim())
            put("password", password)
        }.toString()

        val req = Request.Builder()
            .url("$baseUrl/auth/v1/token?grant_type=password")
            .addHeader("apikey", anonKey)
            .addHeader("Content-Type", "application/json")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()

        http.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                val msg = runCatching {
                    val obj = json.parseToJsonElement(body).jsonObject
                    obj["error_description"]?.jsonPrimitive?.contentOrNull
                        ?: obj["msg"]?.jsonPrimitive?.contentOrNull
                        ?: obj["message"]?.jsonPrimitive?.contentOrNull
                }.getOrNull() ?: "HTTP ${res.code}"
                throw IllegalStateException(msg)
            }
            return saveAuthSession(body, fallbackEmail = email.trim())
        }
    }

    fun sendPasswordRecovery(email: String): Boolean {
        val (baseUrl, anonKey) = resolveConfig()
        if (baseUrl.isBlank() || anonKey.isBlank()) return false
        val payload = buildJsonObject {
            put("email", email.trim())
        }.toString()
        val req = Request.Builder()
            .url("$baseUrl/auth/v1/recover")
            .addHeader("apikey", anonKey)
            .addHeader("Content-Type", "application/json")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()
        return http.newCall(req).execute().use { it.isSuccessful }
    }

    fun signOut() {
        val (baseUrl, anonKey) = resolveConfig()
        val access = synchronized(authLock) {
            authPrefs.getString("access_token", "").orEmpty()
        }
        if (baseUrl.isNotBlank() && anonKey.isNotBlank() && access.isNotBlank()) {
            runCatching {
                val req = Request.Builder()
                    .url("$baseUrl/auth/v1/logout")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $access")
                    .post("{}".toRequestBody("application/json".toMediaType()))
                    .build()
                http.newCall(req).execute().close()
            }
        }
        clearLocalSession()
        prefs.edit().putString("sb_last_sync_status", "Sessão encerrada").apply()
    }

    private fun refreshSessionIfNeeded(force: Boolean = false): String? = synchronized(authLock) {
        val access = authPrefs.getString("access_token", "").orEmpty()
        val refresh = authPrefs.getString("refresh_token", "").orEmpty()
        val expiresAtMs = authPrefs.getLong("expires_at_ms", 0L)

        if (access.isBlank() && refresh.isBlank()) return null

        val expiringSoon = System.currentTimeMillis() + REFRESH_BUFFER_MS >= expiresAtMs
        if (!force && !expiringSoon && access.isNotBlank()) {
            return access
        }
        if (refresh.isBlank()) {
            clearLocalSession()
            return null
        }

        val (baseUrl, anonKey) = resolveConfig()
        if (baseUrl.isBlank() || anonKey.isBlank()) return access.ifBlank { null }

        val payload = buildJsonObject {
            put("refresh_token", refresh)
        }.toString()
        val req = Request.Builder()
            .url("$baseUrl/auth/v1/token?grant_type=refresh_token")
            .addHeader("apikey", anonKey)
            .addHeader("Content-Type", "application/json")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()

        return runCatching {
            http.newCall(req).execute().use { res ->
                val body = res.body?.string().orEmpty()
                if (res.isSuccessful) {
                    saveAuthSession(body)
                    authPrefs.getString("access_token", null)
                } else if (res.code == 400 || res.code == 401) {
                    clearLocalSession()
                    null
                } else {
                    access.ifBlank { null }
                }
            }
        }.getOrElse { access.ifBlank { null } }
    }

    private fun resolveAuthHeaderAndUserId(forceRefresh: Boolean = false): Triple<String, String, String>? {
        val (baseUrl, anonKey) = resolveConfig()
        if (baseUrl.isBlank() || anonKey.isBlank()) return null

        val refreshedToken = refreshSessionIfNeeded(force = forceRefresh)
        val userId = synchronized(authLock) {
            if (!refreshedToken.isNullOrBlank()) {
                authPrefs.getString("user_id", "").orEmpty().ifBlank { PERSONAL_USER_ID }
            } else {
                prefs.getString("sb_user_id", "").orEmpty().ifBlank { PERSONAL_USER_ID }
            }
        }
        val bearer = if (!refreshedToken.isNullOrBlank()) refreshedToken else anonKey
        return Triple(baseUrl, anonKey, "$bearer|$userId")
    }

    private fun executeWithAuth(
        buildRequest: (baseUrl: String, anonKey: String, bearer: String, userId: String) -> Request,
    ): Response? {
        val cfg = resolveAuthHeaderAndUserId(forceRefresh = false) ?: return null
        val (baseUrl, anonKey, packed) = cfg
        val sep = packed.indexOf('|')
        val bearer = packed.substring(0, sep)
        val userId = packed.substring(sep + 1)

        val first = http.newCall(buildRequest(baseUrl, anonKey, bearer, userId)).execute()
        if (first.code != 401 || !getAuthState().isSignedIn) {
            return first
        }
        first.close()

        val retryCfg = resolveAuthHeaderAndUserId(forceRefresh = true) ?: return null
        val (rUrl, rKey, rPacked) = retryCfg
        val rSep = rPacked.indexOf('|')
        val rBearer = rPacked.substring(0, rSep)
        val rUserId = rPacked.substring(rSep + 1)
        return http.newCall(buildRequest(rUrl, rKey, rBearer, rUserId)).execute()
    }

    /**
     * Puxa evoluções válidas (não expiradas) da nuvem (gravadas no PC, Relógio ou outro dispositivo).
     */
    fun fetchEvolutions(limit: Int = 100): List<EvolutionEntity> {
        val nowIso = Instant.now().toString()
        val response = executeWithAuth { baseUrl, anonKey, bearer, _ ->
            Request.Builder()
                .url("$baseUrl/rest/v1/evolutions?select=*&expires_at=gt.$nowIso&order=created_at.desc&limit=$limit")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $bearer")
                .get()
                .build()
        } ?: return emptyList()

        response.use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                val hint = if (res.code == 401 || res.code == 403) {
                    "Faça login em Config"
                } else {
                    "Erro pull HTTP ${res.code}"
                }
                prefs.edit().putString("sb_last_sync_status", hint).apply()
                throw IllegalStateException("Supabase HTTP ${res.code}: ${body.take(120)}")
            }

            val arr = json.parseToJsonElement(body).jsonArray
            val list = arr.mapNotNull { el ->
                runCatching {
                    val obj = el.jsonObject
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val createdIso = obj["created_at"]?.jsonPrimitive?.contentOrNull
                    val purgedIso = obj["audio_purged_at"]?.jsonPrimitive?.contentOrNull
                    val createdMs = createdIso?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
                        ?: System.currentTimeMillis()
                    val purgedMs = purgedIso?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
                        ?: createdMs

                    EvolutionEntity(
                        id = id,
                        templateId = obj["template_id"]?.jsonPrimitive?.contentOrNull ?: "clinica",
                        templateName = obj["template_name"]?.jsonPrimitive?.contentOrNull ?: "Clínica",
                        selectionMode = obj["selection_mode"]?.jsonPrimitive?.contentOrNull ?: "auto",
                        patientLabel = obj["patient_label"]?.jsonPrimitive?.contentOrNull ?: "",
                        renderedText = obj["rendered_text"]?.jsonPrimitive?.contentOrNull ?: "",
                        copilotJson = "{}",
                        sourceDevice = obj["source_device"]?.jsonPrimitive?.contentOrNull ?: "web",
                        audioPurgedAtEpochMs = purgedMs,
                        createdAtEpochMs = createdMs,
                    )
                }.getOrNull()
            }
            prefs.edit().putString("sb_last_sync_status", "Nuvem ativa (${list.size})").apply()
            return list
        }
    }

    /**
     * Envia ou atualiza o texto processado/editado para a tabela `evolutions` no Supabase.
     */
    fun upsertEvolutionText(
        id: String,
        templateId: String,
        templateName: String,
        selectionMode: String,
        patientLabel: String,
        blocksContent: Map<String, String> = emptyMap(),
        renderedText: String,
        sourceDevice: String,
        createdAtEpochMs: Long? = null,
        ttlHours: Long = 24L,
    ): Boolean {
        val safeMode = when (selectionMode.lowercase()) {
            "manual" -> "manual"
            "voice" -> "voice"
            else -> "auto"
        }
        val safeDevice = when (sourceDevice.lowercase()) {
            "wear" -> "wear"
            "web" -> "web"
            else -> "android"
        }

        val now = Instant.now()
        val createdAt = createdAtEpochMs?.let { Instant.ofEpochMilli(it) } ?: now
        val expiresAt = now.plus(ttlHours, ChronoUnit.HOURS)

        val blocksJson = buildJsonObject {
            for ((k, v) in blocksContent) put(k, v)
        }

        val response = executeWithAuth { baseUrl, anonKey, bearer, userId ->
            val payload = buildJsonObject {
                put("id", id)
                put("user_id", userId)
                put("template_id", templateId)
                put("template_name", templateName)
                put("selection_mode", safeMode)
                put("patient_label", patientLabel)
                put("blocks_content", blocksJson)
                put("rendered_text", renderedText)
                put("source_device", safeDevice)
                put("audio_purged_at", now.toString())
                put("expires_at", expiresAt.toString())
                put("created_at", createdAt.toString())
                put("updated_at", now.toString())
            }.toString()

            Request.Builder()
                .url("$baseUrl/rest/v1/evolutions")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $bearer")
                .addHeader("Content-Type", "application/json")
                .addHeader("Prefer", "resolution=merge-duplicates")
                .post(payload.toRequestBody("application/json".toMediaType()))
                .build()
        } ?: run {
            prefs.edit().putString("sb_last_sync_status", "Supabase não configurado").apply()
            return false
        }

        return response.use { res ->
            val ok = res.isSuccessful
            val statusMsg = when {
                ok -> "Sincronizado"
                res.code == 401 || res.code == 403 -> "Faça login em Config"
                else -> "Erro sync HTTP ${res.code}"
            }
            prefs.edit().putString("sb_last_sync_status", statusMsg).apply()
            ok
        }
    }

    /**
     * Atualiza apenas `patient_label`, `rendered_text` e `updated_at` via PATCH,
     * preservando `blocks_content` original (ex.: evoluções gravadas no PC).
     * Se o registro ainda não existir na nuvem, faz fallback para upsert completo.
     */
    fun updateEvolutionFieldsOrUpsert(
        entity: EvolutionEntity,
        patientLabel: String,
        renderedText: String,
    ): Boolean {
        val now = Instant.now()
        val patchPayload = buildJsonObject {
            put("patient_label", patientLabel)
            put("rendered_text", renderedText)
            put("updated_at", now.toString())
        }.toString()

        val response = executeWithAuth { baseUrl, anonKey, bearer, _ ->
            Request.Builder()
                .url("$baseUrl/rest/v1/evolutions?id=eq.${entity.id}")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $bearer")
                .addHeader("Content-Type", "application/json")
                .addHeader("Prefer", "return=representation")
                .patch(patchPayload.toRequestBody("application/json".toMediaType()))
                .build()
        } ?: run {
            prefs.edit().putString("sb_last_sync_status", "Supabase não configurado").apply()
            return false
        }

        val updatedExisting = response.use { res ->
            val body = res.body?.string().orEmpty().trim()
            if (res.isSuccessful && body.startsWith("[") && body != "[]") {
                prefs.edit().putString("sb_last_sync_status", "Sincronizado").apply()
                true
            } else {
                false
            }
        }
        if (updatedExisting) return true

        return upsertEvolutionText(
            id = entity.id,
            templateId = entity.templateId,
            templateName = entity.templateName,
            selectionMode = entity.selectionMode,
            patientLabel = patientLabel,
            renderedText = renderedText,
            sourceDevice = entity.sourceDevice,
            createdAtEpochMs = entity.createdAtEpochMs,
        )
    }

    fun deleteEvolution(id: String): Boolean {
        val response = executeWithAuth { baseUrl, anonKey, bearer, _ ->
            Request.Builder()
                .url("$baseUrl/rest/v1/evolutions?id=eq.$id")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $bearer")
                .delete()
                .build()
        } ?: return false
        return runCatching { response.use { it.isSuccessful } }.getOrDefault(false)
    }

    fun clearAllEvolutions(): Boolean {
        val response = executeWithAuth { baseUrl, anonKey, bearer, _ ->
            Request.Builder()
                .url("$baseUrl/rest/v1/evolutions?id=neq.00000000-0000-0000-0000-000000000000")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $bearer")
                .delete()
                .build()
        } ?: return false
        return runCatching { response.use { it.isSuccessful } }.getOrDefault(false)
    }
}
