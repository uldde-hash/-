package com.munimu.banknotifier

import org.json.JSONObject
import java.util.Locale

/**
 * 은행 알림 1건을 나타내는 레코드.
 * Google Apps Script(doPost)로 보내는 JSON에는 app, title, text, timestamp 키가 그대로 들어간다.
 */
data class BankRecord(
    val id: String,
    val receivedAt: Long,
    val postedAt: Long,
    val packageName: String,
    val appName: String,
    val title: String,
    val text: String,
    val bigText: String,
    val textLines: String,
    val subText: String,
    val amount: Long?,
    val direction: String,
    val sent: Boolean,
    val httpCode: Int,
    val sendMessage: String
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("id", id)
        o.put("source", "android-app")
        o.put("app", appName)
        o.put("package", packageName)
        o.put("title", title)
        o.put("text", bodyText())
        o.put("bigText", bigText)
        o.put("textLines", textLines)
        o.put("subText", subText)
        if (amount != null) o.put("amount", amount) else o.put("amount", JSONObject.NULL)
        o.put("direction", direction)
        o.put("timestamp", AppConfig.formatIso(receivedAt))
        o.put("timestampMs", receivedAt)
        o.put("postedAtMs", postedAt)
        o.put("message", message)
        o.put("sent", sent)
        o.put("httpCode", httpCode)
        return o
    }

    /** 대표 본문 텍스트: text → bigText → textLines 순서로 고른다. */
    fun bodyText(): String = when {
        text.isNotBlank() -> text
        bigText.isNotBlank() -> bigText
        textLines.isNotBlank() -> textLines
        else -> subText
    }

    /** 사람이 읽기 쉬운 한 줄 요약. */
    val message: String
        get() {
            val dirPart = if (direction.isNotBlank()) "[$direction] " else ""
            val amountPart = amount?.let { "${formatAmount(it)}원 " } ?: ""
            val body = bodyText()
            return "[$appName] $dirPart$amountPart$body"
                .replace(Regex("\\s+"), " ")
                .trim()
        }

    companion object {
        fun formatAmount(value: Long): String = String.format(Locale.KOREA, "%,d", value)

        fun fromJson(o: JSONObject): BankRecord {
            return BankRecord(
                id = o.optString("id"),
                receivedAt = o.optLong("timestampMs", o.optLong("receivedAt", System.currentTimeMillis())),
                postedAt = o.optLong("postedAtMs", o.optLong("postedAt", 0L)),
                packageName = o.optString("package"),
                appName = o.optString("app"),
                title = o.optString("title"),
                text = o.optString("text"),
                bigText = o.optString("bigText"),
                textLines = o.optString("textLines"),
                subText = o.optString("subText"),
                amount = if (o.isNull("amount")) null else o.optLong("amount"),
                direction = o.optString("direction"),
                sent = o.optBoolean("sent", false),
                httpCode = o.optInt("httpCode", 0),
                sendMessage = o.optString("sendMessage")
            )
        }

        fun csvHeader(): String = "시각,앱,패키지,제목,내용,금액,구분,전송상태"

        fun csvEscape(value: String): String {
            val needsQuote = value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
            return if (needsQuote) "\"" + value.replace("\"", "\"\"") + "\"" else value
        }

        fun csvRow(record: BankRecord): String {
            val status = when {
                record.sent -> "전송완료(${record.httpCode})"
                record.sendMessage.isNotBlank() -> record.sendMessage
                else -> "로컬저장"
            }
            val body = listOf(record.text, record.bigText, record.textLines)
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(" / ")
            return listOf(
                AppConfig.formatTime(record.receivedAt),
                record.appName,
                record.packageName,
                record.title,
                body,
                record.amount?.toString() ?: "",
                record.direction,
                status
            ).joinToString(",") { csvEscape(it) }
        }
    }
}
