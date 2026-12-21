package com.mudlej.bareed

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.mudlej.bareed.internal.ReportStore
import com.mudlej.bareed.internal.ReportText
import com.mudlej.bareed.internal.SendScheduler

internal class ReportActivity : AppCompatActivity() {
    private var reportId: String? = null
    private var detailsExpanded = false
    private var mainDialog: AlertDialog? = null
    private var reportDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        val theme = Bareed.config?.themeResId ?: 0
        if (theme != 0) setTheme(theme)
        super.onCreate(savedInstanceState)
        detailsExpanded = savedInstanceState?.getBoolean(KEY_DETAILS_EXPANDED) ?: false
        val id = savedInstanceState?.getString(KEY_REPORT_ID) ?: intent?.getStringExtra(EXTRA_REPORT_ID)
        if (!openReport(id)) {
            finish()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dismissDialogs()
        detailsExpanded = false
        if (!openReport(intent.getStringExtra(EXTRA_REPORT_ID))) {
            finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(KEY_REPORT_ID, reportId)
        outState.putBoolean(KEY_DETAILS_EXPANDED, detailsExpanded)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        dismissDialogs()
        super.onDestroy()
    }

    private fun openReport(id: String?): Boolean {
        if (id == null) return false
        val config = Bareed.config ?: return false
        val store = Bareed.createStore(this, config)
        if (store.readPending(id) == null) return false
        reportId = id
        showPopup(store, config, id)
        return true
    }

    private fun showPopup(store: ReportStore, config: BareedConfig, id: String) {
        val view = layoutInflater.inflate(R.layout.bareed_popup, null)
        val section = view.findViewById<View>(R.id.bareed_details_section)
        section.visibility = if (detailsExpanded) View.VISIBLE else View.GONE
        val detailsButton = view.findViewById<Button>(R.id.bareed_details_button)
        detailsButton.setOnClickListener {
            detailsExpanded = !detailsExpanded
            section.visibility = if (detailsExpanded) View.VISIBLE else View.GONE
        }
        val label = try {
            applicationInfo.loadLabel(packageManager).toString()
        } catch (_: Throwable) {
            packageName
        }
        view.findViewById<Button>(R.id.bareed_view_report_button).setOnClickListener {
            loadFullReport(store, id)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.bareed_title, label))
            .setView(view)
            .setNegativeButton(R.string.bareed_no) { _, _ -> discard(store, id) }
            .setPositiveButton(R.string.bareed_send) { _, _ -> send(store, config, id) }
            .setOnCancelListener { finish() }
            .show()
        dialog.setCanceledOnTouchOutside(false)
        mainDialog = dialog
    }

    private fun loadFullReport(store: ReportStore, id: String) {
        Thread({
            val raw = try {
                store.readPending(id)
            } catch (_: Throwable) {
                null
            }
            if (raw == null) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && reportId == id) finish()
                }
                return@Thread
            }
            val text = ReportText.readable(raw)
            runOnUiThread {
                if (!isFinishing && !isDestroyed && reportId == id) {
                    showReportDialog(text)
                }
            }
        }, "bareed-report").apply { isDaemon = true }.start()
    }

    private fun showReportDialog(text: String) {
        reportDialog?.dismiss()
        val view = layoutInflater.inflate(R.layout.bareed_report, null)
        view.findViewById<TextView>(R.id.bareed_report_text).text = text
        val dialog = MaterialAlertDialogBuilder(this)
            .setView(view)
            .setPositiveButton(R.string.bareed_copy, null)
            .setNegativeButton(R.string.bareed_close, null)
            .create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                copyReport(text)
            }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                dialog.dismiss()
            }
        }
        reportDialog = dialog
        dialog.show()
    }

    private fun copyReport(text: String) {
        try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val label = applicationInfo.loadLabel(packageManager)
            clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
        } catch (_: Throwable) {
        }
    }

    private fun send(store: ReportStore, config: BareedConfig, id: String) {
        val appContext = applicationContext
        Thread({
            try {
                if (store.approve(id)) {
                    SendScheduler.schedule(appContext, config)
                }
            } catch (_: Throwable) {
            }
            runOnUiThread {
                if (!isFinishing && !isDestroyed && shouldFinishForReport(reportId, id)) finish()
            }
        }, "bareed-send").apply { isDaemon = true }.start()
    }

    private fun discard(store: ReportStore, id: String) {
        Thread({
            try {
                store.discardPending(id)
            } catch (_: Throwable) {
            }
            runOnUiThread {
                if (!isFinishing && !isDestroyed && shouldFinishForReport(reportId, id)) finish()
            }
        }, "bareed-discard").apply { isDaemon = true }.start()
    }

    private fun dismissDialogs() {
        try {
            mainDialog?.dismiss()
        } catch (_: Throwable) {
        }
        try {
            reportDialog?.dismiss()
        } catch (_: Throwable) {
        }
        mainDialog = null
        reportDialog = null
    }

    companion object {
        internal const val EXTRA_REPORT_ID = "com.mudlej.bareed.REPORT_ID"
        private const val KEY_REPORT_ID = "report_id"
        private const val KEY_DETAILS_EXPANDED = "details_expanded"
    }
}

internal fun shouldFinishForReport(currentReportId: String?, actionReportId: String): Boolean =
    currentReportId == actionReportId
