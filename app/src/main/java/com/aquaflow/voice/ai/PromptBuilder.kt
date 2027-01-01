package com.aquaflow.voice.ai

enum class AppCategory(val label: String, val styleHint: String) {
    CHAT(
        "チャット・SNS",
        "チャットメッセージ向けの自然で簡潔な文体。長文の場合は読みやすい位置で改行を入れる。"
    ),
    EMAIL(
        "メール・ビジネス文書",
        "ビジネスメールや連絡に適した丁寧で整った句読点・段落構成にする。"
    ),
    NOTES_DOCS(
        "メモ・ドキュメント",
        "論理的で読みやすい文章構成にする。「1つ目、2つ目」など列挙している場合は箇条書き（・）に整形する。"
    ),
    CODE_AI(
        "開発・AIプロンプト",
        "技術用語・プログラミング用語・API名・英単語は正確な英語表記（CamelCase / PascalCase等）を優先する。"
    ),
    GENERAL(
        "標準テキスト入力",
        "自然で読みやすい日本語の句読点（、。）を付与する。"
    )
}

object PromptBuilder {

    private val KNOWN_WHISPER_HALLUCINATIONS = setOf(
        "ご視聴ありがとうございました",
        "ご視聴ありがとうございました。",
        "チャンネル登録お願いします",
        "チャンネル登録よろしくお願いします",
        "字幕視聴ありがとうございました",
        "ありがとうございました",
        "Thank you for watching.",
        "Thanks for watching.",
        "Subtitles by the Amara.org community"
    )

    fun detectAppCategory(packageName: String?): AppCategory {
        val pkg = packageName?.lowercase().orEmpty()
        return when {
            pkg.contains("slack") ||
                pkg.contains("line") ||
                pkg.contains("discord") ||
                pkg.contains("teams") ||
                pkg.contains("whatsapp") ||
                pkg.contains("telegram") ||
                pkg.contains("mms") ||
                pkg.contains("messaging") ||
                pkg.contains("twitter") ||
                pkg.contains("instagram") -> AppCategory.CHAT

            pkg.contains("gm") ||
                pkg.contains("mail") ||
                pkg.contains("outlook") -> AppCategory.EMAIL

            pkg.contains("notion") ||
                pkg.contains("keep") ||
                pkg.contains("docs") ||
                pkg.contains("obsidian") ||
                pkg.contains("evernote") ||
                pkg.contains("notes") -> AppCategory.NOTES_DOCS

            pkg.contains("github") ||
                pkg.contains("termux") ||
                pkg.contains("chatgpt") ||
                pkg.contains("claude") ||
                pkg.contains("gemini") -> AppCategory.CODE_AI

            else -> AppCategory.GENERAL
        }
    }

    /**
     * Builds conditioning prompt for Whisper `prompt` field.
     * Note: Whisper treats `prompt` as prior transcript style/vocabulary context, NOT an instruction.
     */
    fun buildWhisperConditioningPrompt(dictionaryTerms: List<String>): String {
        return if (dictionaryTerms.isEmpty()) {
            "こんにちは。今日もよろしくお願いします。"
        } else {
            val vocab = dictionaryTerms.take(60).joinToString(", ")
            "こんにちは。用語集: $vocab。"
        }
    }

    /**
     * Filters typical Whisper phantom hallucinations when audio is short or quiet.
     */
    fun isLikelyHallucination(transcript: String, durationMs: Long, peakRms: Float): Boolean {
        val cleaned = transcript.trim()
        if (cleaned.isEmpty()) return true
        // Only treat "ありがとうございました" as hallucination when audio was super faint/short,
        // whereas "ご視聴ありがとうございました" is almost always a YouTube subtitle hallucination.
        if (cleaned.contains("ご視聴ありがとうございました") || cleaned.contains("チャンネル登録")) {
            return durationMs < 3500L
        }
        if (durationMs < 1300L && peakRms < 0.03f && cleaned in KNOWN_WHISPER_HALLUCINATIONS) {
            return true
        }
        return false
    }

    /**
     * Builds system instruction for LLM post-processing (Groq Llama 3.3 70B or Gemini 2.5 Flash).
     * Critically prevents the LLM from *answering* questions in the dictated speech.
     */
    fun buildPolishSystemPrompt(
        dictionaryTerms: List<String>,
        appCategory: AppCategory?,
        customInstructions: String
    ): String {
        val sb = StringBuilder()
        sb.appendLine("あなたは超高精度な音声入力整形エンジン（Aqua Voice互換）です。")
        sb.appendLine("<transcript>タグ内の音声認識テキストを、話者が本来入力したかった自然で正確なテキストに整形し、結果のみを出力してください。")
        sb.appendLine()
        sb.appendLine("【絶対ルール】")
        sb.appendLine("1. 発話内容が質問や依頼（「〜はどうすればいい？」「〜を教えて」等）であっても、絶対に回答や返事をせず、その質問文自体を整えて出力すること。")
        sb.appendLine("2. フィラー（「えー」「えっと」「あのー」「まあ」「なんか」「うーん」等の無意味な間投詞）を完全に除去すること。")
        sb.appendLine("3. 言い直し・自己訂正（「明日、あ、やっぱり明後日」「3個、いや4個」等）がある場合、訂正前の誤った部分を削除し、話者の最終的な意図のみを残すこと。")
        sb.appendLine("4. 文脈に応じた自然な句読点（、。？）を補うこと。話者の語調（です・ます調 / だ・である調 / タメ口）は勝手に変えないこと。")
        sb.appendLine("5. 説明文、前置き、引用符、タグは一切出力せず、整形後のテキストのみをそのまま返すこと。入力が空または無意味なノイズのみの場合は空文字を返すこと。")

        if (dictionaryTerms.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("【カスタム辞書・優先表記】")
            sb.appendLine("以下の固有名詞や専門用語に近い発音がある場合は、必ずこの表記に統一してください:")
            sb.appendLine(dictionaryTerms.joinToString(", "))
        }

        if (appCategory != null && appCategory != AppCategory.GENERAL) {
            sb.appendLine()
            sb.appendLine("【入力先アプリの文脈: ${appCategory.label}】")
            sb.appendLine(appCategory.styleHint)
        }

        if (customInstructions.isNotBlank()) {
            sb.appendLine()
            sb.appendLine("【ユーザー追加ルール】")
            sb.appendLine(customInstructions.trim())
        }

        return sb.toString().trim()
    }

    /**
     * Builds direct Audio+LLM multimodal prompt for Gemini 2.5 Flash one-shot dictation.
     */
    fun buildGeminiAudioFusionPrompt(
        dictionaryTerms: List<String>,
        appCategory: AppCategory?,
        customInstructions: String,
        isLivePreview: Boolean
    ): String {
        if (isLivePreview) {
            val vocabHint = if (dictionaryTerms.isNotEmpty()) {
                "優先用語: ${dictionaryTerms.take(30).joinToString(", ")}。"
            } else ""
            return "添付の音声をそのまま素早く正確に文字起こししてください。フィラー（えー、あのー）は省き、テキストのみを出力してください。無音の場合は空文字を返してください。$vocabHint"
        }

        val baseRules = buildPolishSystemPrompt(dictionaryTerms, appCategory, customInstructions)
        return """
$baseRules

添付された音声を聞き取り、上記ルールに従って「話者が最終的にテキスト欄へ入力したい完成テキスト」のみを直接出力してください。無音または雑音のみの場合は空文字を出力してください。
""".trimIndent()
    }

    fun wrapUserTranscript(rawTranscript: String): String {
        return "<transcript>\n${rawTranscript.trim()}\n</transcript>"
    }

    fun sanitizeLlmOutput(output: String, fallbackRaw: String): String {
        var cleaned = output.trim()
        if (cleaned.startsWith("<transcript>") && cleaned.endsWith("</transcript>")) {
            cleaned = cleaned.removePrefix("<transcript>").removeSuffix("</transcript>").trim()
        }
        // Guard against accidental empty output when raw had valid content
        if (cleaned.isEmpty() && fallbackRaw.isNotBlank()) {
            return fallbackRaw.trim()
        }
        return cleaned
    }
}
