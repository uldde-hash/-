package com.munimu.banknotifier

import android.app.Notification
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import java.util.Locale
import java.util.UUID

/**
 * 은행 앱 알림이 뜰 때만 OS가 깨워서 호출하는 경량 NotificationListenerService.
 *
 * - 포그라운드 상주 서비스가 아니고, 알림이 없을 때는 프로세스가 잠들어 있음.
 * - 대상 패키지(기업은행·토스 등) → 그룹 요약 알림 제외 → 키워드 필터 → 중복 제거 순으로 통과한 알림만
 *   로컬(JSONL + 최근 50건)에 기록하고, 웹훅 URL(Google Apps Script)이 있으면 비동기로 전송한다.
 */
class BankNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.i(TAG, "알림 접근 서비스 연결됨")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn == null) return
        try {
            handleNotification(sbn)
        } catch (t: Throwable) {
            Log.w(TAG, "알림 처리 중 오류", t)
        }
    }

    private fun handleNotification(sbn: StatusBarNotification) {
        val settings = AppConfig.load(this)
        if (!settings.enabled) return

        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return
        if (pkg.lowercase(Locale.ROOT) !in settings.packages) return

        val notification = sbn.notification ?: return
        // 그룹 요약(여러 알림 묶음) 알림은 실제 내역이 아니므로 건너뛴다.
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val titleBig = extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString()?.trim() }
            ?.filter { it.isNotEmpty() }
            ?.distinct()
            ?.joinToString(" / ")
            .orEmpty()

        val combined = listOf(title, titleBig, text, bigText, textLines, subText)
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(" ")
        if (combined.isBlank()) return

        // 키워드 필터 (기본: 입금|출금|이체|결제|승인)
        if (settings.keywordFilterEnabled && settings.keywords.isNotEmpty()) {
            val matched = settings.keywords.any { combined.contains(it, ignoreCase = true) }
            if (!matched) return
        }

        // 중복 알림 방지: 같은 알림(패키지+id+postTime+내용)이 다시 전달되면 건너뛴다.
        val dedupKey = listOf(
            pkg,
            sbn.id.toString(),
            sbn.tag ?: "",
            sbn.postTime.toString(),
            combined.hashCode().toString()
        ).joinToString("|")
        synchronized(dedupLock) {
            if (BankLogStore.isDuplicate(this, dedupKey)) return
            BankLogStore.rememberKey(this, dedupKey)
        }

        val amount = extractAmount(combined)
        val direction = detectDirection(combined)
        val record = BankRecord(
            id = UUID.randomUUID().toString(),
            receivedAt = System.currentTimeMillis(),
            postedAt = sbn.postTime,
            packageName = pkg,
            appName = resolveAppName(pkg),
            title = title.ifBlank { titleBig },
            text = text,
            bigText = if (bigText == text) "" else bigText,
            textLines = textLines,
            subText = subText,
            amount = amount,
            direction = direction,
            sent = false,
            httpCode = 0,
            sendMessage = if (settings.webhookUrl.isBlank()) "로컬저장(웹훅 미설정)" else ""
        )
        BankLogStore.save(this, record)
        Log.i(TAG, "기록됨: ${record.appName} / ${record.direction} / ${record.amount ?: "-"} / ${record.title}")

        if (settings.webhookUrl.isNotBlank()) {
            val appContext = applicationContext
            WebhookSender.sendRecord(appContext, record) { result ->
                BankLogStore.updateSendStatus(appContext, record.id, result.ok, result.httpCode, result.message)
            }
        }
    }

    private fun resolveAppName(pkg: String): String {
        return try {
            val pm = packageManager
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            pkg
        } catch (_: Throwable) {
            pkg
        }
    }

    /** '입금', '출금', '결제', '승인', '이체' 중 먼저 나오는 것을 구분으로 삼는다. */
    private fun detectDirection(text: String): String {
        val order = listOf("입금", "출금", "결제", "승인", "이체")
        for (keyword in order) {
            if (text.contains(keyword, ignoreCase = true)) return keyword
        }
        return ""
    }

    /**
     * "10,000원", "10,000 원", "₩10,000" 같은 금액을 찾는다.
     * "잔액 1,234,567원"처럼 잔액/잔여/한도가 앞에 붙은 숫자는 우선 건너뛴다.
     */
    private fun extractAmount(text: String): Long? {
        val wonRegex = Regex("""([0-9][0-9,]{0,14})\s*원""")
        val matches = wonRegex.findAll(text).toList()
        if (matches.isNotEmpty()) {
            val candidates = matches.filter { m ->
                val start = maxOf(0, m.range.first - 8)
                val prefix = text.substring(start, m.range.first)
                !prefix.contains("잔액") && !prefix.contains("잔여") && !prefix.contains("한도")
            }.ifEmpty { matches }
            for (m in candidates) {
                val value = m.groupValues[1].replace(",", "").toLongOrNull()
                if (value != null && value > 0) return value
            }
        }

        val symbolRegex = Regex("""(?:₩|KRW)\s*([0-9][0-9,]{0,14})""")
        val symbolMatch = symbolRegex.find(text)
        if (symbolMatch != null) {
            val value = symbolMatch.groupValues[1].replace(",", "").toLongOrNull()
            if (value != null && value > 0) return value
        }
        return null
    }

    companion object {
        private const val TAG = "BankNotifier"
        private val dedupLock = Any()
    }
}
