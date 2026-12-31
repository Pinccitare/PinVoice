package com.pinvoice.app.network

import android.content.Context
import android.util.Base64
import com.pinvoice.shared.ClinicalRenderer
import com.pinvoice.shared.ClinicalTemplate
import com.pinvoice.shared.DefaultTemplates
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

@Serializable
data class ParsedBlock(val blockId: String, val content: String)

@Serializable
data class GeminiStructuredResult(
    val selectedTemplateId: String,
    val selectionMode: String = "auto",
    val patientLabel: String = "",
    val blocks: List<ParsedBlock> = emptyList(),
)

data class ProcessedClinicalResult(
    val template: ClinicalTemplate,
    val selectionMode: String,
    val patientLabel: String,
    val blocksContent: Map<String, String>,
    val renderedText: String,
)

/**
 * Chamada direta BYOK para a API REST multimodal do Gemini com thinkingBudget=0 (quando suportado),
 * cache do modelo rápido (2h), pool HTTP/2 compartilhado, prompt ultra-compacto,
 * fallback automático contra 503/429/404/400 e suporte a complemento por voz.
 */
class GeminiApiClient(private val context: Context? = null) {
    companion object {
        private val http = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        private const val PREFS_NAME = "pinvoice_prefs"
        private const val KEY_GOOD_MODEL = "gemini_good_model"
        private const val KEY_GOOD_MODEL_TS = "gemini_good_model_ts"
        private const val KEY_NO_THINK_MODELS = "gemini_no_think_models"
        private const val GOOD_MODEL_TTL_MS = 2L * 60L * 60L * 1000L

        @Volatile
        private var cachedGoodModel: String = ""

        @Volatile
        private var cachedGoodModelTs: Long = 0L

        private val noThinkModels = ConcurrentHashMap.newKeySet<String>()

        @Volatile
        private var noThinkLoadedFromPrefs: Boolean = false
    }

    private val json = Json { ignoreUnknownKeys = true }

    // Cadeia testada ao vivo (4 pools independentes, 1.4s-3.1s)
    private val fallbackModels = listOf(
        "gemini-3.5-flash-lite",
        "gemini-flash-lite-latest",
        "gemini-3.6-flash",
        "gemini-3.5-flash",
    )

    private fun prefs() = context?.applicationContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun ensureNoThinkLoaded() {
        if (noThinkLoadedFromPrefs) return
        val p = prefs() ?: return
        runCatching {
            val saved = p.getStringSet(KEY_NO_THINK_MODELS, null)
            if (!saved.isNullOrEmpty()) {
                noThinkModels.addAll(saved.filter { it.isNotBlank() })
            }
            noThinkLoadedFromPrefs = true
        }
    }

    private fun isNoThinkModel(model: String): Boolean {
        ensureNoThinkLoaded()
        return noThinkModels.contains(model.trim())
    }

    private fun markNoThinkModel(model: String) {
        val clean = model.trim()
        if (clean.isEmpty()) return
        ensureNoThinkLoaded()
        noThinkModels.add(clean)
        prefs()?.let { p ->
            runCatching {
                p.edit().putStringSet(KEY_NO_THINK_MODELS, HashSet(noThinkModels)).apply()
            }
        }
    }

    private fun getGoodModel(): String {
        val now = System.currentTimeMillis()
        if (cachedGoodModel.isNotEmpty() &&
            cachedGoodModel in fallbackModels &&
            (now - cachedGoodModelTs) < GOOD_MODEL_TTL_MS
        ) {
            return cachedGoodModel
        }
        val p = prefs() ?: return ""
        val saved = p.getString(KEY_GOOD_MODEL, "").orEmpty().trim()
        val savedTs = p.getLong(KEY_GOOD_MODEL_TS, 0L)
        return if (saved.isNotEmpty() && saved in fallbackModels && (now - savedTs) < GOOD_MODEL_TTL_MS) {
            cachedGoodModel = saved
            cachedGoodModelTs = savedTs
            saved
        } else {
            ""
        }
    }

    private fun rememberGoodModel(model: String) {
        val clean = model.trim()
        if (clean.isEmpty() || clean !in fallbackModels) return
        val now = System.currentTimeMillis()
        cachedGoodModel = clean
        cachedGoodModelTs = now
        prefs()?.let { p ->
            runCatching {
                p.edit()
                    .putString(KEY_GOOD_MODEL, clean)
                    .putLong(KEY_GOOD_MODEL_TS, now)
                    .apply()
            }
        }
    }

    fun processAudio(
        apiKey: String,
        audioFile: File,
        mimeType: String = "audio/mp4",
        model: String = "gemini-3.5-flash-lite",
        templates: List<ClinicalTemplate> = DefaultTemplates.all,
        lockedTemplateId: String? = null,
    ): ProcessedClinicalResult {
        require(apiKey.isNotBlank()) { "Gemini API Key não configurada." }

        val audioBase64 = Base64.encodeToString(audioFile.readBytes(), Base64.NO_WRAP)
        val systemText = buildSystemInstruction(templates, lockedTemplateId)
        val userParts = buildJsonArray {
            add(buildJsonObject {
                put("inlineData", buildJsonObject {
                    put("mimeType", mimeType)
                    put("data", audioBase64)
                })
            })
            add(buildJsonObject {
                put("text", "Ouça o áudio com rigor anti-alucinação. Extraia APENAS fatos clínicos claramente audíveis e pertinentes à consulta (descartando conversa informal, ruído ou fala abafada). Se não houver conteúdo clínico claro, retorne blocks: [] e patientLabel: \"\". Retorne apenas JSON.")
            })
        }

        return executeStructuredCall(
            apiKey = apiKey,
            model = model,
            systemText = systemText,
            userParts = userParts,
            temperature = 0.0,
            templates = templates,
            lockedTemplateId = lockedTemplateId,
        )
    }

    /**
     * Complemento por voz: integra novos achados, exames ou condutas falados em um áudio extra
     * diretamente numa evolução já pronta sem perder o conteúdo existente.
     */
    fun complementAudio(
        apiKey: String,
        audioFile: File,
        existingText: String,
        template: ClinicalTemplate,
        mimeType: String = "audio/mp4",
        model: String = "gemini-3.5-flash-lite",
    ): ProcessedClinicalResult {
        require(apiKey.isNotBlank()) { "Gemini API Key não configurada." }

        val audioBase64 = Base64.encodeToString(audioFile.readBytes(), Base64.NO_WRAP)
        val systemText = buildSystemInstruction(listOf(template), template.id)
        val userParts = buildJsonArray {
            add(buildJsonObject {
                put(
                    "text",
                    "EVOLUÇÃO ATUAL (preserve 100% dos fatos existentes que não forem corrigidos pelo novo áudio):\n$existingText\n\nTAREFA: Ouça o áudio complementar, filtre apenas informações clinicamente pertinentes e claramente audíveis (descartando conversa informal ou ruído, sem inventar nada) e integre os novos achados, exames, condutas ou correções nos blocos corretos do template \"${template.name}\" em linguagem médica técnica e coesa, sem duplicar informações e sem inventar doses/posologias. Retorne o JSON completo atualizado.",
                )
            })
            add(buildJsonObject {
                put("inlineData", buildJsonObject {
                    put("mimeType", mimeType)
                    put("data", audioBase64)
                })
            })
        }

        return executeStructuredCall(
            apiKey = apiKey,
            model = model,
            systemText = systemText,
            userParts = userParts,
            temperature = 0.05,
            templates = listOf(template),
            lockedTemplateId = template.id,
        )
    }

    private class NonRetryableGeminiException(message: String) : IllegalStateException(message)

    private fun extractCandidateJson(bodyStr: String): String {
        val root = json.parseToJsonElement(bodyStr).jsonObject
        val parts = root["candidates"]?.jsonArray
            ?.firstOrNull()?.jsonObject
            ?.get("content")?.jsonObject
            ?.get("parts")?.jsonArray
        val raw = parts
            ?.lastOrNull { part ->
                val obj = part.jsonObject
                val isThought = obj["thought"]?.jsonPrimitive?.content == "true"
                !isThought && obj["text"] != null
            }
            ?.jsonObject
            ?.get("text")?.jsonPrimitive?.content
            ?: parts?.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.content
            ?: throw IllegalStateException("Resposta vazia do Gemini.")

        return raw
            .trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
    }

    internal fun shouldSendThinkingZero(model: String): Boolean =
        !model.contains("flash-lite", ignoreCase = true) && !isNoThinkModel(model)

    private fun executeStructuredCall(
        apiKey: String,
        model: String,
        systemText: String,
        userParts: JsonArray,
        temperature: Double,
        templates: List<ClinicalTemplate>,
        lockedTemplateId: String?,
    ): ProcessedClinicalResult {
        val preferred = model.trim().ifEmpty { fallbackModels.first() }
        val good = if (preferred == fallbackModels.first()) getGoodModel() else ""
        val candidates = (listOfNotNull(good.takeIf { it.isNotEmpty() }, preferred) + fallbackModels).distinct()
        var lastException: Exception? = null

        for (candidateModel in candidates) {
            val thinkingModes = if (shouldSendThinkingZero(candidateModel)) listOf(true, false) else listOf(false)
            for (useThinkingZero in thinkingModes) {
                val payload = buildRequestPayload(
                    systemText = systemText,
                    userParts = userParts,
                    temperature = temperature,
                    includeThinkingZero = useThinkingZero,
                )
                val url = "https://generativelanguage.googleapis.com/v1beta/models/$candidateModel:generateContent?key=${apiKey.trim()}"
                val request = Request.Builder()
                    .url(url)
                    .post(payload.toRequestBody("application/json".toMediaType()))
                    .build()

                var retryWithoutThinking = false
                try {
                    http.newCall(request).execute().use { response ->
                        val bodyStr = response.body?.string().orEmpty()
                        if (!response.isSuccessful) {
                            if (useThinkingZero && response.code == 400) {
                                markNoThinkModel(candidateModel)
                                retryWithoutThinking = true
                                return@use
                            }
                            val retryable = response.code in setOf(404, 429, 503)
                            val msg = "Gemini HTTP ${response.code} ($candidateModel): $bodyStr"
                            if (retryable) {
                                lastException = IllegalStateException(msg)
                                return@use
                            }
                            throw NonRetryableGeminiException(msg)
                        }

                        val candidateText = extractCandidateJson(bodyStr)
                        val structured = json.decodeFromString<GeminiStructuredResult>(candidateText)
                        val chosenTemplate = templates.firstOrNull { it.id == (lockedTemplateId ?: structured.selectedTemplateId) }
                            ?: templates.first()

                        val blockMap = structured.blocks
                            .filter { !ClinicalRenderer.isBlockEmpty(it.content) }
                            .associate { it.blockId to it.content.trim() }
                        val rendered = ClinicalRenderer.renderEvolutionBlocks(chosenTemplate, blockMap)

                        rememberGoodModel(candidateModel)
                        return ProcessedClinicalResult(
                            template = chosenTemplate,
                            selectionMode = if (lockedTemplateId != null) "manual" else structured.selectionMode,
                            patientLabel = structured.patientLabel,
                            blocksContent = blockMap,
                            renderedText = rendered,
                        )
                    }
                    if (!retryWithoutThinking) break
                } catch (e: NonRetryableGeminiException) {
                    throw e
                } catch (e: Exception) {
                    lastException = e
                    break
                }
            }
        }

        throw lastException ?: IllegalStateException("Todos os modelos Gemini estão indisponíveis.")
    }

    private fun buildRequestPayload(
        systemText: String,
        userParts: JsonArray,
        temperature: Double,
        includeThinkingZero: Boolean,
    ): String = buildJsonObject {
        put("systemInstruction", buildJsonObject {
            put("parts", buildJsonArray {
                add(buildJsonObject { put("text", systemText) })
            })
        })
        put("contents", buildJsonArray {
            add(buildJsonObject {
                put("role", "user")
                put("parts", userParts)
            })
        })
        put("generationConfig", buildJsonObject {
            put("temperature", temperature)
            put("responseMimeType", "application/json")
            if (includeThinkingZero) {
                put("thinkingConfig", buildJsonObject { put("thinkingBudget", 0) })
            }
            put("responseSchema", buildJsonObject {
                put("type", "OBJECT")
                put("properties", buildJsonObject {
                    put("selectedTemplateId", buildJsonObject { put("type", "STRING") })
                    put("selectionMode", buildJsonObject {
                        put("type", "STRING")
                        put("enum", buildJsonArray {
                            add(JsonPrimitive("manual"))
                            add(JsonPrimitive("voice"))
                            add(JsonPrimitive("auto"))
                        })
                    })
                    put("patientLabel", buildJsonObject { put("type", "STRING") })
                    put("blocks", buildJsonObject {
                        put("type", "ARRAY")
                        put("items", buildJsonObject {
                            put("type", "OBJECT")
                            put("properties", buildJsonObject {
                                put("blockId", buildJsonObject { put("type", "STRING") })
                                put("content", buildJsonObject { put("type", "STRING") })
                            })
                            put("required", buildJsonArray {
                                add(JsonPrimitive("blockId"))
                                add(JsonPrimitive("content"))
                            })
                        })
                    })
                })
                put("required", buildJsonArray {
                    add(JsonPrimitive("selectedTemplateId"))
                    add(JsonPrimitive("selectionMode"))
                    add(JsonPrimitive("patientLabel"))
                    add(JsonPrimitive("blocks"))
                })
            })
        })
    }.toString()

    private val psEfDefault =
        "- GERAL: BEG, EUPNEICO, ANICTÉRICO, ACIANÓTICO, AFEBRIL, NORMOCORADO, HIDRATADO; - NEURO: GLASGOW 15; - ACV: RCR, BULHAS NORMOFONÉTICAS, S/SOPROS; - AR: MV PRESENTES, SRA, SEM SINAIS DE ESFORÇO RESPIRATÓRIO; - ABD: PLANO, FLÁCIDO, RHA (+), INOCENTE, SEM SINAIS DE IRRITAÇÃO PERITONEAL; - EXT: SEM EDEMAS, PANTURRILHAS LIVRES, TEC <3S, EXTREMIDADES NORMOTÉRMICAS;"

    private fun compactBlockHint(blockId: String, hint: String, templateId: String? = null): String = when (blockId) {
        "qp" -> "Queixa principal concisa e tempo de evolução (apenas o citado)."
        "hpp" -> "História patológica pregressa (comorbidades, cirurgias, alergias citadas)."
        "habitos_muc" -> "Hábitos de vida e Medicações de Uso Contínuo (MUC) com posologias citadas."
        "cabecalho" -> "Identificação clínica objetiva (nome, idade, sexo, acompanhante/procedimento/DIH se citados)."
        "hda" -> "Prosa médica cronológica e concisa (queixas, início, evolução, fatores moduladores e negativas pertinentes; sem conversa paralela)."
        "subjetivo" -> "HDA/motivo da consulta em redação semiológica concisa + antecedentes, medicações e hábitos relevantes citados."
        "evolucao_24h" -> "Evolução 12h/24h objetiva (consciência, O2, hemodinâmica, curva térmica, dieta, diurese, evacuações, queixas no período)."
        "exames_complementares" -> "Resultados objetivos e datas relevantes de exames laboratoriais, imagem, ECG ou culturas citados."
        "exame_fisico", "objetivo" -> when {
            templateId == "ps" || hint.contains("EXAME FÍSICO PS", ignoreCase = true) ->
                "EF PS (6 linhas com hífen em CAIXA ALTA; altere PONTUALMENTE o que foi achado ou contradizer QP/HDA, mantendo o padrão nos demais): $psEfDefault"
            hint.contains("RESTRITO", ignoreCase = true) ->
                "EF RESTRITO: somente o descrito no áudio (FO/drenos se citados)."
            else ->
                "EF COMPLETO (6 linhas: Geral, Neuro, ACV, AR, ABD, EXT; altere só o achado/contradito pela QP/HDA, fisiológico nos demais)."
        }
        "hipoteses", "avaliacao" -> if (templateId == "ps") {
            "Hipóteses diagnósticas diretas e objetivas."
        } else {
            "Lista numerada (1., 2., 3.) com subitens a), b), c) por problema."
        }
        "condutas" -> if (templateId == "ps") {
            "Condutas diretas (medicações/exames/orientações/retorno; dose/via só se falada; alertas em CAIXA ALTA)."
        } else {
            "Manejo por problema (fármaco/dose/via/dia ATB só se falado; alertas em CAIXA ALTA)."
        }
        "plano" -> "Condutas por problema (fármaco/dose/via só se falado), orientações clínicas, retorno e pendências (- ...)."
        "pendencias" -> "Lista com hífen (- ...) de exames, pareceres e reavaliações."
        "antecedentes" -> "Comorbidades, medicações habituais, pareceres, HF e hábitos clinicamente relevantes (só o citado)."
        else -> if (hint.length > 140) hint.take(137) + "..." else hint
    }

    private fun compactCatalogJson(
        templates: List<ClinicalTemplate>,
        lockedTemplateId: String?,
    ): String {
        val relevant = if (lockedTemplateId != null) {
            templates.filter { it.id == lockedTemplateId }.ifEmpty { templates }
        } else {
            templates
        }
        return buildJsonArray {
            for (tpl in relevant) {
                add(buildJsonObject {
                    put("id", tpl.id)
                    put("name", tpl.name)
                    if (lockedTemplateId == null && tpl.voiceTriggers.isNotEmpty()) {
                        put("voice", buildJsonArray { tpl.voiceTriggers.forEach { add(JsonPrimitive(it)) } })
                    }
                    if (lockedTemplateId == null && tpl.clinicalKeywords.isNotEmpty()) {
                        put("kw", buildJsonArray { tpl.clinicalKeywords.forEach { add(JsonPrimitive(it)) } })
                    }
                    put("blocks", buildJsonArray {
                        tpl.blocks.filter { it.enabled }.forEach { b ->
                            add(buildJsonObject {
                                put("id", b.id)
                                put("title", b.title)
                                put("hint", compactBlockHint(b.id, b.hint, tpl.id))
                            })
                        }
                    })
                })
            }
        }.toString()
    }

    private fun getStyleRule(lockedTemplateId: String?): String = when (lockedTemplateId) {
        "cirurgica" -> "ESTILO CIRÚRGICA: direto (HDA+evolução juntas) + EF SOMENTE descrito."
        "ps" -> "ESTILO PS: direto (QP, HDA, HPP, HÁBITOS/MUC, EX. FÍSICO padrão PS em 6 linhas com hífen em CAIXA ALTA, HD e CD)."
        "clinica" -> "ESTILO CLÍNICA: cronológico completo + EF COMPLETO fisiológico nos não citados."
        "uti" -> "ESTILO UTI: direto/cronológico + EF COMPLETO fisiológico nos não citados."
        "aps" -> "ESTILO APS: método SOAP + EF COMPLETO fisiológico nos não citados."
        else -> "ESTILO: CIRÚRGICA direto+EF SOMENTE descrito; PS direto (QP/HDA/HPP/HÁBITOS-MUC/EX. FÍSICO PS/HD/CD); CLÍNICA/UTI/APS EF COMPLETO."
    }

    private val efCoherenceRule =
        "COERÊNCIA DO EF (CRÍTICO): nunca deixe no EF termo normal que contradiga QP/HDA/evolução. Altere PONTUALMENTE só o item discordante (sem mexer nos demais e sem inventar achados não ditados): dor abdominal -> troque/omita \"INOCENTE\"/\"indolor\" (mantenha PLANO/FLÁCIDO/RHA+ se não contraditos); dispneia/falta de ar -> troque \"EUPNEICO\" por \"DISPNEICO\" (ou citado) e ajuste AR só se houver achado/esforço citado; febre -> \"AFEBRIL\"->\"FEBRIL\"; edema/icterícia/cianose/palidez/desidratação/alteração neuro -> troque só o termo afetado; cefaleia ou queixa ativa -> proibido \"sem queixas\"."

    private fun buildSystemInstruction(
        templates: List<ClinicalTemplate>,
        lockedTemplateId: String?,
    ): String {
        val lockRule = if (lockedTemplateId != null) {
            "TRAVA MANUAL: use OBRIGATORIAMENTE \"$lockedTemplateId\" (selectionMode=manual)."
        } else {
            "SELEÇÃO: comando de voz explícito (remova o comando) ou inferência clínica automática."
        }
        val efLine = when (lockedTemplateId) {
            "cirurgica" -> ""
            "ps" -> "\n            EF COMPLETO PS (só se houver conteúdo clínico real; mantenha este formato em 6 linhas com hífen): $psEfDefault\n            $efCoherenceRule"
            else -> "\n            EF COMPLETO fisiológico padrão (não citados): Geral: BEG, corado, hidratado, acianótico, anictérico, afebril | Neuro: Glasgow 15, pupilas isofotorreagentes, sem déficits focais | ACV: RCR 2T, BNF, sem sopros | AR: MV+ bilateral sem RA | ABD: Plano, flácido, RHA+, indolor | EXT: Aquecidas, bem perfundidas, TEC < 3s, sem edema, panturrilhas livres. $efCoherenceRule"
        }
        return """
            Motor clínico PinVoice: redator médico sênior (PT-BR técnico, sem Markdown, sem saudações, sem placeholders).
            1. ANTI-ALUCINAÇÃO (CRÍTICO): transcreva e sintetize EXCLUSIVAMENTE o que foi claramente audível no áudio. NUNCA invente queixas, sintomas, nomes, exames, diagnósticos ou condutas. Se o áudio for silêncio, ruído, fala abafada/ininteligível ou só nome/cumprimentos sem dados clínicos, retorne blocks: [] e patientLabel: "". Na dúvida, omita.
            2. FILTRO DE PERTINÊNCIA CLÍNICA: extraia APENAS fatos clinicamente úteis à consulta/evolução. DESCARTE conversa informal, amenidades, cumprimentos, histórias pessoais sem nexo médico, opiniões de leigos, interrupções, hesitações e repetições orais.
            3. DIARIZAÇÃO E REDAÇÃO MÉDICA: separe Médico vs Paciente/Acompanhante. Converta fala coloquial em prosa médica técnica, concisa, coesa e impessoal em 3ª pessoa ("Refere...", "Nega...", "Em uso de..."), mantendo só a versão final em autocorreções.
            4. $lockRule ${getStyleRule(lockedTemplateId)}$efLine
            5. TEXTO ÚNICO INTEGRADO: medicações, dias de ATB, alertas/suspensões (CAIXA ALTA) em CONDUTAS/PROGRAMAÇÃO e exames/pareceres em PENDÊNCIAS (ou P — PLANO na APS; ou CD: no PS).
            6. SEGURANÇA PRESCRITIVA: NUNCA invente dose, via ou intervalo não falado.
            7. ZERO REPETIÇÃO: nunca repita título do bloco nem fatos; quebras \n entre sistemas do EF e itens/subitens.
            8. OMITA blocos vazios ou sem dados clínicos pertinentes (EF padrão só se houver conteúdo clínico real).
            TEMPLATES:${compactCatalogJson(templates, lockedTemplateId)}
        """.trimIndent()
    }
}
