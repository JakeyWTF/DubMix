package com.example.subtitles

/**
 * Simple local subtitle segment bound to a project and audio/video track.
 * trackId = 0L represents the original video audio track.
 */
data class SubtitleCue(
    val id: Long,
    val trackId: Long,
    val startMs: Long,
    val endMs: Long,
    val sourceText: String,
    val translatedRu: String = ""
)

enum class SrtExportMode(val suffix: String) {
    ORIGINAL("orig"),
    RUSSIAN("ru"),
    BOTH("both")
}

/**
 * Supported source languages for multilingual Whisper Base STT and NLLB-200 translation to Russian.
 */
enum class SubtitleSourceLang(
    val code: String,
    val shortLabel: String,
    val whisperTokenId: Long?,
    val nllbCode: String,
    val nllbTokenId: Long
) {
    AUTO("auto", "Авто", null, "eng_Latn", 256047L),
    EN("en", "EN", 50259L, "eng_Latn", 256047L),
    JA("ja", "JA", 50266L, "jpn_Jpan", 256079L),
    KO("ko", "KO", 50264L, "kor_Hang", 256098L),
    DE("de", "DE", 50261L, "deu_Latn", 256042L),
    ZH("zh", "ZH", 50260L, "zho_Hans", 256200L),
    FR("fr", "FR", 50265L, "fra_Latn", 256057L),
    ES("es", "ES", 50262L, "spa_Latn", 256161L),
    RU("ru", "RU", 50263L, "rus_Cyrl", 256147L);

    companion object {
        fun fromCode(code: String): SubtitleSourceLang =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: AUTO

        fun fromWhisperTokenId(id: Int): SubtitleSourceLang =
            entries.firstOrNull { it.whisperTokenId?.toInt() == id } ?: EN
    }
}

enum class SubtitlePackKind(val dirName: String, val displayLabel: String) {
    STT_WHISPER_BASE("subs_pack_stt", "Whisper Base (STT)"),
    TRANSLATOR_NLLB("subs_pack_tr", "NLLB-200 (RU)")
}

data class SubtitlePackStatus(
    val sttInstalled: Boolean = false,
    val sttBytes: Long = 0L,
    val sttVersion: String = "",
    val sttRemoteVersion: String = "",
    val sttUpdateAvailable: Boolean = false,
    val translatorInstalled: Boolean = false,
    val translatorBytes: Long = 0L,
    val translatorVersion: String = "",
    val translatorRemoteVersion: String = "",
    val translatorUpdateAvailable: Boolean = false
) {
    val isInstalled: Boolean get() = sttInstalled && translatorInstalled
    val sttReady: Boolean get() = sttInstalled
    val translatorReady: Boolean get() = translatorInstalled
    val anyUpdateAvailable: Boolean get() = sttUpdateAvailable || translatorUpdateAvailable
}

enum class SubtitlePipelineStage {
    IDLE,
    IMPORTING_PACK,
    EXTRACTING_AUDIO,
    LOADING_STT,
    TRANSCRIBING,
    UNLOADING_STT,
    LOADING_TRANSLATOR,
    TRANSLATING,
    UNLOADING_TRANSLATOR,
    DONE,
    ERROR,
    CANCELLED
}

data class SubtitleUiState(
    val cues: List<SubtitleCue> = emptyList(),
    val selectedSourceTrackId: Long = 0L, // 0L = original video audio
    val selectedSourceLang: SubtitleSourceLang = SubtitleSourceLang.AUTO,
    val detectedLang: SubtitleSourceLang? = null,
    val packStatus: SubtitlePackStatus = SubtitlePackStatus(),
    val activePackDownload: SubtitlePackKind? = null,
    val isImportingPack: Boolean = false,
    val packImportProgress: Float = 0f,
    val packImportMessage: String? = null,
    val stage: SubtitlePipelineStage = SubtitlePipelineStage.IDLE,
    val isRunning: Boolean = false,
    val progress: Float = 0f,
    val stepIndex: Int = 0,
    val totalSteps: Int = 1,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val warningMessage: String? = null,
    val isSttLoaded: Boolean = false,
    val isTranslatorLoaded: Boolean = false
)

class SubtitleEngineException(
    val code: SubtitleErrorCode,
    override val message: String,
    cause: Throwable? = null
) : RuntimeException(message, cause)

enum class SubtitleErrorCode {
    PACK_NOT_INSTALLED,
    PACK_CORRUPTED,
    PACK_WRONG_APP,
    PACK_UNSAFE_PATH,
    PACK_INSUFFICIENT_SPACE,
    AUDIO_EXTRACT_FAILED,
    INVALID_BATCH_FORMAT,
    EMPTY_TRANSLATION,
    ENGINE_FAILED
}
