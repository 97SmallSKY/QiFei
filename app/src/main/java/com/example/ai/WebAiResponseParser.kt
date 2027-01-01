package com.example.ai

import com.example.domain.SocraticState
import org.json.JSONException
import org.json.JSONObject

internal const val INSIGHT_FIELDS = "diagnosis（综合诊断），highlights、risks、planSteps（亮点、风险、分步计划的字符串数组），" +
    "suggestions（3～6 条建议的对象数组）。每条有 id、title（最多 16 字）、summary、followUpPrompt（可直接追问的指令）、" +
    "actionType（ADD_HABIT、ADJUST_HABIT、ADD_GOAL、ADD_MEMO 或 ADVICE_ONLY）和可选对象 actionPayload。" +
    "习惯使用 habitName（调整时照抄原名）、periodType（DAILY、WEEKLY、MONTHLY、CUSTOM_DAYS）、periodDays、" +
    "timesPerPeriod、rewardPoints、penaltyPoints（奖扣各 1 到 50 分）、sleepCutoff（仅早睡，HH:mm）。" +
    "目标使用 goalTitle、goalDescription。便签使用 memoTitle、checklist（清单字符串数组）。只填写要变更的字段。"

internal enum class AiTask(val title: String, val fields: String) {
    HINT("分步提示", "sincere（布尔，是否认真思考）、frustrationDetected（布尔，是否焦躁）、feedback（简评）、hintText（仅当层提示，未通过时留空）"),
    FEYNMAN("复述整理", "clearEnough（布尔）、probeQuestion（追问）、ahaMoment（顿悟）、polishedArticulation（润色）、tomorrowTeaser（明日问题）"),
    INGEST("导入素材", "title（主题）、questionPrompt（问题）、clueL1（反问）、clueL2（类比）、clueL3（留白骨架）、anchorRef（锚点）、hesitationNotes（犹豫处）"),
    RECEIPT("回执核验", "verified（布尔）、extractedAmountYuan（数字，人民币元）、categorySummary（分类）、withinBudget（布尔）、verdictMessage（核验说明）"),
    REVIEW("微抽查批改", "passed（布尔，是否通过）、feedback（简评）"),
    INSIGHT_ANALYSIS("个人复盘", INSIGHT_FIELDS),
    ACTION_PLAN("执行计划", INSIGHT_FIELDS);

    val isInsight get() = this == INSIGHT_ANALYSIS || this == ACTION_PLAN
}

internal object WebAiResponseParser {
    fun stripJsonCodeFences(raw: String): String {
        val text = raw.trim()
        if (!text.startsWith("```")) return text
        return text.removePrefix("```json").removePrefix("```JSON").removePrefix("```").trimStart()
            .removeSuffix("```").trim()
    }

    private val labels = mapOf(
        "主题" to "title", "标题" to "title", "问题" to "questionPrompt", "开放问题" to "questionPrompt",
        "锚点" to "anchorRef", "犹豫处" to "hesitationNotes", "提示" to "hintText",
        "简评" to "feedback", "反馈" to "feedback", "原因" to "feedback", "是否认真思考" to "sincere",
        "是否焦躁" to "frustrationDetected", "是否清晰" to "clearEnough",
        "追问" to "probeQuestion", "顿悟" to "ahaMoment", "顿悟瞬间" to "ahaMoment",
        "润色" to "polishedArticulation", "润色后的表述" to "polishedArticulation",
        "明日问题" to "tomorrowTeaser", "是否通过" to "passed", "判定" to "passed", "结论" to "passed"
    )
    private val levels = listOf("clueL1", "clueL2", "clueL3")
    private val levelMarker = Regex(
        """(?i)(?:(?:clue|hint)?L([123])|第?([一二三])[级层])\s*(?:提示|线索)?(?:[（(][^）)\n]*[）)])?\s*[:：]"""
    )
    private val jsonStart = Regex("""\{\s*(?:["']|[a-zA-Z]+\s*:|\})""")

    private fun verdict(value: String): Boolean? {
        val word = value.trimStart(' ', '*').takeWhile { it.isLetter() }.lowercase()
        if (word.startsWith("未通过") || word.startsWith("不通过") || word.startsWith("没有通过")) return false
        return when (word) {
            "通过", "是", "true", "pass" -> true
            "否", "false", "fail" -> false
            else -> null
        }
    }

    // 普通回复按行识别段落，英文使用提示词里的原字段名。没有标签的后续行属于当前段落。
    private fun sections(text: String): JSONObject {
        val fields = JSONObject()
        val lines = text.replace("**", "").replace(levelMarker) {
            val number = it.groupValues[1].ifEmpty { ("一二三".indexOf(it.groupValues[2]) + 1).toString() }
            "\nclueL$number："
        }
        var current = ""
        for (line in lines.lines()) {
            val parts = line.trim().trimStart('-', '•', '#', ' ').split('：', ':', '=', limit = 2)
            val label = parts.first().trim()
            val key = labels[label] ?: label
            if (parts.size == 2 && (key in labels.values || key in levels)) {
                current = key
                fields.put(key, parts.last().trim())
            } else if (current.isNotEmpty() && line.isNotBlank()) {
                fields.put(current, (fields.optString(current) + "\n" + line).trim())
            }
        }
        return fields
    }

    // 只做格式转换。是否允许申请提示、提示层级、答案标记和各任务的必填字段由原状态机和服务控制。
    fun parse(task: AiTask, raw: String, topic: String = "", targetHintLevel: SocraticState? = null): JSONObject {
        val text = stripJsonCodeFences(raw)
        require(text.isNotBlank()) { "请先粘贴网页 AI 的回复。" }
        val start = jsonStart.find(text)
        val fields = if (start != null) {
            try {
                JSONObject(text.substring(start.range.first))
            } catch (_: JSONException) {
                if (!task.isInsight) throw IllegalArgumentException("JSON 不完整，请重新复制整段回复。")
                JSONObject().put("diagnosis", text)
            }
        } else if (task.isInsight) JSONObject().put("diagnosis", text) else sections(text)

        // 网页有时把三个层级都写进一条提示或简评。只取本次申请的层级，不把高阶内容带进提示横幅。
        if (task == AiTask.HINT) {
            val key = when (targetHintLevel) {
                null, SocraticState.HINT_L1 -> "clueL1"
                SocraticState.HINT_L2 -> "clueL2"
                SocraticState.HINT_L3 -> "clueL3"
                else -> throw IllegalArgumentException("请先申请当前层级的提示。")
            }
            for (field in listOf("hintText", "feedback")) {
                val value = fields.opt(field) as? String ?: continue
                if (levelMarker.containsMatchIn(value.replace("**", ""))) fields.put(field, sections(value).optString(key))
            }
            if (levels.any(fields::has)) {
                require(fields.has(key)) { "回复缺少当前层级的提示，请补充后再继续。" }
                fields.put("hintText", fields.opt(key))
                levels.forEach(fields::remove)
            }
        }
        // 结构化回复保留原始类型，缺少判断时不能按通过处理。
        if (start != null && !task.isInsight) return fields

        fun decision(key: String): Boolean? {
            if (!fields.has(key) && !fields.has("passed")) return verdict(text.lineSequence().first())
            val value = fields.optString(key, fields.optString("passed", ""))
            return requireNotNull(verdict(value)) { "请用“通过”或“未通过”明确写出判断。" }
        }
        return when (task) {
            AiTask.HINT -> {
                val sincere = decision("sincere") ?: true
                val hint = if (sincere) fields.optString("hintText", text) else ""
                val frustrated = if (fields.has("frustrationDetected")) decision("frustrationDetected") else false
                // 未通过时不能把下一层提示当作简评展示给用户。
                val comment = if (sincere) hint else text.lineSequence().first().substringBefore("hintText")
                fields.put("sincere", sincere)
                    .put("frustrationDetected", frustrated)
                    .put("feedback", fields.optString("feedback", comment.lineSequence().first().take(1000)))
                    .put("hintText", hint)
            }
            AiTask.FEYNMAN -> {
                val polished = fields.optString("polishedArticulation", text)
                val probeOnly = !fields.has("polishedArticulation") &&
                    (fields.has("probeQuestion") || text.endsWith("？") || text.endsWith("?"))
                if (decision("clearEnough") ?: !probeOnly) {
                    fields.put("clearEnough", true)
                        .put("ahaMoment", fields.optString("ahaMoment", polished.substringBefore('。').take(1500)))
                        .put("polishedArticulation", polished)
                        .put("tomorrowTeaser", fields.optString("tomorrowTeaser", topic.take(500)))
                } else fields.put("clearEnough", false).put("probeQuestion", fields.optString("probeQuestion", text))
            }
            AiTask.INGEST -> fields
            AiTask.REVIEW -> {
                val passed = requireNotNull(decision("passed")) { "请粘贴含“通过”或“未通过”判定和简评的回复。" }
                fields.put("passed", passed).put("feedback", fields.optString("feedback", text))
            }
            AiTask.RECEIPT -> throw IllegalArgumentException("回执核验需要包含金额和判断的完整 JSON。")
            AiTask.INSIGHT_ANALYSIS, AiTask.ACTION_PLAN -> AiInsightReply.read(fields, completeSuggestions = true).json()
        }
    }
}
