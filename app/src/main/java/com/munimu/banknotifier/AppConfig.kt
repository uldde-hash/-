package com.munimu.banknotifier

import android.content.Context
import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 앱 설정(SharedPreferences)과 공통 포맷 도우미.
 */
object AppConfig {
    const val PREFS_NAME = "bank_notifier_prefs"

    const val KEY_WEBHOOK_URL = "webhook_url"
    const val KEY_SECRET = "secret"
    const val KEY_PACKAGES = "target_packages"
    const val KEY_KEYWORDS = "keywords"
    const val KEY_KEYWORD_FILTER = "keyword_filter_enabled"
    const val KEY_ENABLED = "listener_enabled"
    const val KEY_RECENT_RECORDS = "recent_records"
    const val KEY_DEDUP_KEYS = "dedup_keys"

    /** 기본 대상 앱: 기업은행 i-ONE Bank, 기업은행 neo, 토스 */
    const val DEFAULT_PACKAGES = "com.ibk.android.ionebank\ncom.ibk.neobanking\nviva.republica.toss"

    /** 기본 키워드: 입출금·이체·결제·승인 알림만 기록 */
    const val DEFAULT_KEYWORDS = "입금,출금,이체,결제,승인"

    const val MAX_RECENT_RECORDS = 50
    const val MAX_DEDUP_KEYS = 200

    data class Settings(
        val webhookUrl: String,
        val secret: String,
        val packages: Set<String>,
        val keywords: List<String>,
        val keywordFilterEnabled: Boolean,
        val enabled: Boolean
    )

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(context: Context): Settings {
        val p = prefs(context)
        val packagesText = p.getString(KEY_PACKAGES, DEFAULT_PACKAGES) ?: DEFAULT_PACKAGES
        val keywordsText = p.getString(KEY_KEYWORDS, DEFAULT_KEYWORDS) ?: DEFAULT_KEYWORDS
        return Settings(
            webhookUrl = (p.getString(KEY_WEBHOOK_URL, "") ?: "").trim(),
            secret = (p.getString(KEY_SECRET, "") ?: "").trim(),
            packages = parseList(packagesText).map { it.lowercase(Locale.ROOT) }.toSet(),
            keywords = parseList(keywordsText),
            keywordFilterEnabled = p.getBoolean(KEY_KEYWORD_FILTER, true),
            enabled = p.getBoolean(KEY_ENABLED, true)
        )
    }

    fun save(
        context: Context,
        webhookUrl: String,
        secret: String,
        packagesText: String,
        keywordsText: String,
        keywordFilter: Boolean,
        enabled: Boolean
    ) {
        prefs(context).edit()
            .putString(KEY_WEBHOOK_URL, webhookUrl.trim())
            .putString(KEY_SECRET, secret.trim())
            .putString(KEY_PACKAGES, packagesText.trim())
            .putString(KEY_KEYWORDS, keywordsText.trim())
            .putBoolean(KEY_KEYWORD_FILTER, keywordFilter)
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }

    /** 쉼표, 줄바꿈, 세미콜론, | 로 구분된 목록을 정리한다. */
    fun parseList(text: String): List<String> {
        return text.split(',', '\n', ';', '|')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    fun formatTime(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date(millis))

    fun formatShortTime(millis: Long): String =
        SimpleDateFormat("MM-dd HH:mm:ss", Locale.KOREA).format(Date(millis))

    fun formatIso(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.KOREA).format(Date(millis))
}
