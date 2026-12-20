package com.munimu.banknotifier

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var tvPermissionStatus: TextView
    private lateinit var btnPermission: Button
    private lateinit var cbEnabled: CheckBox
    private lateinit var etWebhook: EditText
    private lateinit var etSecret: EditText
    private lateinit var etPackages: EditText
    private lateinit var etKeywords: EditText
    private lateinit var cbKeywordFilter: CheckBox
    private lateinit var btnSave: Button
    private lateinit var btnTest: Button
    private lateinit var tvTestResult: TextView
    private lateinit var btnRefresh: Button
    private lateinit var btnShareCsv: Button
    private lateinit var tvRecordCount: TextView
    private lateinit var tvRecords: TextView
    private lateinit var tvLogPath: TextView
    private lateinit var btnClear: Button

    private val csvExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "bank-csv-export").apply { isDaemon = true }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        loadSettingsIntoUi()
        tvLogPath.text = getString(R.string.log_path, BankLogStore.logFile(this).absolutePath)

        btnPermission.setOnClickListener { openNotificationListenerSettings() }
        btnSave.setOnClickListener {
            if (saveSettingsFromUi()) {
                Toast.makeText(this, R.string.toast_saved, Toast.LENGTH_SHORT).show()
            }
        }
        btnTest.setOnClickListener { runConnectionTest() }
        btnRefresh.setOnClickListener { refreshRecords() }
        btnShareCsv.setOnClickListener { shareCsv() }
        btnClear.setOnClickListener { confirmClear() }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionStatus()
        refreshRecords()
    }

    private fun bindViews() {
        tvPermissionStatus = findViewById(R.id.tvPermissionStatus)
        btnPermission = findViewById(R.id.btnPermission)
        cbEnabled = findViewById(R.id.cbEnabled)
        etWebhook = findViewById(R.id.etWebhook)
        etSecret = findViewById(R.id.etSecret)
        etPackages = findViewById(R.id.etPackages)
        etKeywords = findViewById(R.id.etKeywords)
        cbKeywordFilter = findViewById(R.id.cbKeywordFilter)
        btnSave = findViewById(R.id.btnSave)
        btnTest = findViewById(R.id.btnTest)
        tvTestResult = findViewById(R.id.tvTestResult)
        btnRefresh = findViewById(R.id.btnRefresh)
        btnShareCsv = findViewById(R.id.btnShareCsv)
        tvRecordCount = findViewById(R.id.tvRecordCount)
        tvRecords = findViewById(R.id.tvRecords)
        tvLogPath = findViewById(R.id.tvLogPath)
        btnClear = findViewById(R.id.btnClear)
    }

    private fun loadSettingsIntoUi() {
        val p = AppConfig.prefs(this)
        etWebhook.setText(p.getString(AppConfig.KEY_WEBHOOK_URL, ""))
        etSecret.setText(p.getString(AppConfig.KEY_SECRET, ""))
        etPackages.setText(p.getString(AppConfig.KEY_PACKAGES, AppConfig.DEFAULT_PACKAGES))
        etKeywords.setText(p.getString(AppConfig.KEY_KEYWORDS, AppConfig.DEFAULT_KEYWORDS))
        cbKeywordFilter.isChecked = p.getBoolean(AppConfig.KEY_KEYWORD_FILTER, true)
        cbEnabled.isChecked = p.getBoolean(AppConfig.KEY_ENABLED, true)
    }

    /** 화면의 설정을 저장한다. URL 형식이 잘못되면 false. */
    private fun saveSettingsFromUi(): Boolean {
        val webhook = etWebhook.text.toString().trim()
        if (webhook.isNotEmpty() &&
            !webhook.startsWith("https://", ignoreCase = true) &&
            !webhook.startsWith("http://", ignoreCase = true)
        ) {
            Toast.makeText(this, R.string.toast_url_invalid, Toast.LENGTH_LONG).show()
            return false
        }
        AppConfig.save(
            context = this,
            webhookUrl = webhook,
            secret = etSecret.text.toString().trim(),
            packagesText = etPackages.text.toString(),
            keywordsText = etKeywords.text.toString(),
            keywordFilter = cbKeywordFilter.isChecked,
            enabled = cbEnabled.isChecked
        )
        return true
    }

    private fun runConnectionTest() {
        if (!saveSettingsFromUi()) return
        tvTestResult.text = getString(R.string.test_sending)
        btnTest.isEnabled = false
        WebhookSender.sendTest(this) { result ->
            btnTest.isEnabled = true
            tvTestResult.text = if (result.ok) {
                getString(R.string.test_success, result.httpCode, result.message)
            } else {
                getString(R.string.test_failure, result.httpCode, result.message)
            }
        }
    }

    private fun refreshPermissionStatus() {
        val enabled = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        tvPermissionStatus.text = getString(
            if (enabled) R.string.permission_on else R.string.permission_off
        )
    }

    private fun openNotificationListenerSettings() {
        try {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        } catch (_: Throwable) {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS))
                Toast.makeText(this, "설정 > 알림 > 고급 > 알림 접근 권한에서 켜 주세요.", Toast.LENGTH_LONG).show()
            } catch (_: Throwable) {
                Toast.makeText(this, "설정 화면을 열 수 없어요.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun refreshRecords() {
        val records = BankLogStore.recent(this)
        tvRecordCount.text = getString(
            R.string.records_count,
            records.size,
            AppConfig.MAX_RECENT_RECORDS
        )
        if (records.isEmpty()) {
            tvRecords.text = getString(R.string.records_empty)
            return
        }

        val sb = StringBuilder()
        records.forEachIndexed { index, r ->
            val status = when {
                r.sent -> "Google Drive 전송 완료 (HTTP ${r.httpCode})"
                r.sendMessage.isNotBlank() && r.httpCode == 0 && r.sendMessage.startsWith("로컬") -> r.sendMessage
                r.sendMessage.isNotBlank() -> {
                    val codePart = if (r.httpCode > 0) "HTTP ${r.httpCode}, " else ""
                    "전송 실패 ($codePart${r.sendMessage})"
                }
                else -> "전송 대기"
            }
            sb.append("${index + 1}. [${AppConfig.formatShortTime(r.receivedAt)}] ${r.appName}")
            if (r.direction.isNotBlank()) sb.append(" · ${r.direction}")
            if (r.amount != null) {
                sb.append(" · ${String.format(Locale.KOREA, "%,d", r.amount)}원")
            }
            sb.append("\n   제목: ${r.title.ifBlank { "-" }}")
            val body = listOf(r.text, r.bigText, r.textLines)
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(" / ")
            sb.append("\n   내용: ${body.ifBlank { "-" }}")
            sb.append("\n   상태: $status\n\n")
        }
        tvRecords.text = sb.toString().trimEnd()
    }

    private fun shareCsv() {
        btnShareCsv.isEnabled = false
        csvExecutor.execute {
            try {
                val file = BankLogStore.exportCsv(this)
                val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
                runOnUiThread {
                    btnShareCsv.isEnabled = true
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/csv"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, "은행 알림 기록 CSV")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    try {
                        startActivity(Intent.createChooser(intent, "CSV 내보내기"))
                    } catch (t: Throwable) {
                        Toast.makeText(this, "내보내기 실패: ${t.message}", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (t: Throwable) {
                runOnUiThread {
                    btnShareCsv.isEnabled = true
                    Toast.makeText(this, "CSV 생성 실패: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle(R.string.dialog_clear_title)
            .setMessage(R.string.dialog_clear_message)
            .setPositiveButton(R.string.dialog_clear_ok) { _, _ ->
                BankLogStore.clear(this)
                refreshRecords()
                Toast.makeText(this, R.string.toast_cleared, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.dialog_clear_cancel, null)
            .show()
    }
}
