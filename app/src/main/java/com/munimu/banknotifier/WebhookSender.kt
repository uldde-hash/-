package com.munimu.banknotifier

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Google Apps Script 웹 앱(또는 아무 HTTPS Webhook)으로 JSON을 POST 한다.
 *
 * - Content-Type: application/json; charset=utf-8
 * - 보안 토큰(secret)은 JSON 본문의 "secret" 필드와 X-Bank-Secret 헤더에 함께 넣는다.
 *   (Apps Script doPost는 본문의 secret을 읽고, 다른 웹훅 서버는 헤더를 쓸 수 있다.)
 * - Apps Script는 응답을 302 리다이렉트(script.googleusercontent.com)로 돌려주므로
 *   리다이렉트를 수동으로 따라가 최종 200 응답을 확인한다.
 */
object WebhookSender {
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val MAX_REDIRECTS = 4

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "bank-webhook-sender").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    data class Result(val ok: Boolean, val httpCode: Int, val message: String)

    fun sendRecord(context: Context, record: BankRecord, callback: ((Result) -> Unit)? = null) {
        val settings = AppConfig.load(context)
        if (settings.webhookUrl.isBlank()) {
            notify(callback, Result(false, 0, "웹훅 URL이 설정되지 않음"))
            return
        }
        val payload = record.toJson()
        payload.put("secret", settings.secret)
        postJson(settings.webhookUrl, settings.secret, payload, callback)
    }

    fun sendTest(context: Context, callback: ((Result) -> Unit)? = null) {
        val settings = AppConfig.load(context)
        if (settings.webhookUrl.isBlank()) {
            notify(callback, Result(false, 0, "웹훅 URL을 먼저 입력하고 저장해 주세요."))
            return
        }
        val now = System.currentTimeMillis()
        val payload = JSONObject()
        payload.put("id", UUID.randomUUID().toString())
        payload.put("source", "android-app")
        payload.put("test", true)
        payload.put("app", "은행 알림 기록 앱")
        payload.put("package", context.packageName)
        payload.put("title", "연결 테스트")
        payload.put("text", "테스트 알림입니다. 이 행이 보이면 구글 드라이브 연동이 정상입니다.")
        payload.put("amount", JSONObject.NULL)
        payload.put("direction", "테스트")
        payload.put("timestamp", AppConfig.formatIso(now))
        payload.put("timestampMs", now)
        payload.put("message", "[연결 테스트] 은행 알림 기록 앱 → Google Drive")
        payload.put("secret", settings.secret)
        postJson(settings.webhookUrl, settings.secret, payload, callback)
    }

    private fun postJson(
        url: String,
        secret: String,
        payload: JSONObject,
        callback: ((Result) -> Unit)?
    ) {
        executor.execute {
            val result = doPost(url, secret, payload)
            notify(callback, result)
        }
    }

    private fun doPost(url: String, secret: String, payload: JSONObject): Result {
        return try {
            var currentUrl = url
            var method = "POST"
            var bodyBytes: ByteArray? = payload.toString().toByteArray(Charsets.UTF_8)
            var redirects = 0

            while (true) {
                val conn = URL(currentUrl).openConnection() as HttpURLConnection
                var nextLocation: String? = null
                var result: Result? = null
                try {
                    conn.instanceFollowRedirects = false
                    conn.requestMethod = method
                    conn.connectTimeout = CONNECT_TIMEOUT_MS
                    conn.readTimeout = READ_TIMEOUT_MS
                    conn.setRequestProperty("Accept", "application/json")
                    conn.setRequestProperty("User-Agent", "BankNotifierAndroid/1.0")
                    if (secret.isNotBlank()) {
                        conn.setRequestProperty("X-Bank-Secret", secret)
                    }

                    if (method == "POST") {
                        val bytes = bodyBytes ?: ByteArray(0)
                        conn.doOutput = true
                        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                        conn.setFixedLengthStreamingMode(bytes.size)
                        conn.outputStream.use { it.write(bytes) }
                    }

                    val code = conn.responseCode
                    val location = conn.getHeaderField("Location")
                    if (code in 301..308 && !location.isNullOrBlank() && redirects < MAX_REDIRECTS) {
                        nextLocation = URL(URL(currentUrl), location).toString()
                    } else {
                        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                        val text = stream?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                            val sb = StringBuilder()
                            while (true) {
                                val line = reader.readLine() ?: break
                                sb.append(line)
                            }
                            sb.toString()
                        } ?: ""
                        val ok = code in 200..299
                        result = Result(
                            ok = ok,
                            httpCode = code,
                            message = text.trim().take(300).ifBlank { if (ok) "성공" else "응답 없음" }
                        )
                    }
                } finally {
                    conn.disconnect()
                }

                if (result != null) return result
                currentUrl = nextLocation ?: break
                method = "GET"
                bodyBytes = null
                redirects++
            }
            Result(false, 0, "리다이렉트 처리 실패")
        } catch (t: Throwable) {
            Result(false, 0, t.message ?: t.javaClass.simpleName)
        }
    }

    private fun notify(callback: ((Result) -> Unit)?, result: Result) {
        if (callback == null) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            callback(result)
        } else {
            mainHandler.post { callback(result) }
        }
    }
}
