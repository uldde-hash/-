package com.munimu.banknotifier

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 로컬 저장소.
 * - filesDir/bank_log.jsonl : 전체 기록을 한 줄당 JSON 하나로 계속 append (앱 내부 저장소, 외부 권한 불필요)
 * - SharedPreferences recent_records : 최근 50건 (화면 표시 + 전송 성공/실패 상태 갱신용)
 * - filesDir/bank_log.csv : 내보내기용 CSV (UTF-8 BOM 포함)
 */
object BankLogStore {
    private const val LOG_FILE_NAME = "bank_log.jsonl"
    private const val CSV_FILE_NAME = "bank_log.csv"
    private val lock = Any()

    fun logFile(context: Context): File = File(context.filesDir, LOG_FILE_NAME)
    fun csvFile(context: Context): File = File(context.filesDir, CSV_FILE_NAME)

    fun isDuplicate(context: Context, key: String): Boolean = synchronized(lock) {
        val p = AppConfig.prefs(context)
        val arr = loadArray(p.getString(AppConfig.KEY_DEDUP_KEYS, "[]"))
        for (i in 0 until arr.length()) {
            if (arr.optString(i) == key) return true
        }
        false
    }

    fun rememberKey(context: Context, key: String) = synchronized(lock) {
        val p = AppConfig.prefs(context)
        val arr = loadArray(p.getString(AppConfig.KEY_DEDUP_KEYS, "[]"))
        val list = ArrayList<String>(arr.length() + 1)
        list.add(key)
        for (i in 0 until arr.length()) {
            val v = arr.optString(i)
            if (v.isNotEmpty() && v != key) list.add(v)
        }
        while (list.size > AppConfig.MAX_DEDUP_KEYS) {
            list.removeAt(list.size - 1)
        }
        val out = JSONArray()
        list.forEach { out.put(it) }
        p.edit().putString(AppConfig.KEY_DEDUP_KEYS, out.toString()).apply()
    }

    fun save(context: Context, record: BankRecord) = synchronized(lock) {
        // 1) JSONL 파일에 append
        try {
            logFile(context).appendText(record.toJson().toString() + "\n", Charsets.UTF_8)
        } catch (_: Throwable) {
            // 파일 append 실패해도 최근 기록(SharedPreferences)에는 남긴다
        }

        // 2) 최근 50건을 SharedPreferences에 저장
        val p = AppConfig.prefs(context)
        val arr = loadArray(p.getString(AppConfig.KEY_RECENT_RECORDS, "[]"))
        val list = ArrayList<BankRecord>()
        list.add(record)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val r = BankRecord.fromJson(o)
            if (r.id != record.id) list.add(r)
        }
        while (list.size > AppConfig.MAX_RECENT_RECORDS) {
            list.removeAt(list.size - 1)
        }
        val out = JSONArray()
        list.forEach { out.put(it.toJson()) }
        p.edit().putString(AppConfig.KEY_RECENT_RECORDS, out.toString()).apply()
    }

    /** Webhook 전송 결과를 최근 50건 레코드에 반영한다. */
    fun updateSendStatus(
        context: Context,
        id: String,
        sent: Boolean,
        httpCode: Int,
        message: String
    ) = synchronized(lock) {
        val p = AppConfig.prefs(context)
        val arr = loadArray(p.getString(AppConfig.KEY_RECENT_RECORDS, "[]"))
        var changed = false
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") == id) {
                o.put("sent", sent)
                o.put("httpCode", httpCode)
                o.put("sendMessage", message)
                changed = true
            }
        }
        if (changed) {
            p.edit().putString(AppConfig.KEY_RECENT_RECORDS, arr.toString()).apply()
        }
    }

    fun recent(context: Context): List<BankRecord> = synchronized(lock) {
        val p = AppConfig.prefs(context)
        val arr = loadArray(p.getString(AppConfig.KEY_RECENT_RECORDS, "[]"))
        val list = ArrayList<BankRecord>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list.add(BankRecord.fromJson(o))
        }
        list
    }

    fun clear(context: Context) = synchronized(lock) {
        try {
            logFile(context).delete()
        } catch (_: Throwable) {
        }
        try {
            csvFile(context).delete()
        } catch (_: Throwable) {
        }
        AppConfig.prefs(context).edit()
            .remove(AppConfig.KEY_RECENT_RECORDS)
            .remove(AppConfig.KEY_DEDUP_KEYS)
            .apply()
    }

    /** 전체 JSONL 기록(+최근 50건의 전송 상태)을 CSV 파일로 내보낸다. */
    fun exportCsv(context: Context): File = synchronized(lock) {
        val recentById = recent(context).associateBy { it.id }
        val records = ArrayList<BankRecord>()

        val f = logFile(context)
        if (f.exists()) {
            runCatching {
                f.bufferedReader(Charsets.UTF_8).useLines { lines ->
                    lines.forEach { line ->
                        if (line.isNotBlank()) {
                            runCatching {
                                val o = JSONObject(line)
                                val r = BankRecord.fromJson(o)
                                records.add(recentById[r.id] ?: r)
                            }
                        }
                    }
                }
            }
        }
        if (records.isEmpty()) {
            records.addAll(recentById.values)
        }

        val sb = StringBuilder()
        sb.append('\uFEFF') // Excel에서 한글 깨짐 방지용 BOM
        sb.append(BankRecord.csvHeader()).append("\n")
        records.forEach { sb.append(BankRecord.csvRow(it)).append("\n") }

        val out = csvFile(context)
        out.writeText(sb.toString(), Charsets.UTF_8)
        out
    }

    private fun loadArray(text: String?): JSONArray {
        return try {
            JSONArray(text ?: "[]")
        } catch (_: Throwable) {
            JSONArray()
        }
    }
}
