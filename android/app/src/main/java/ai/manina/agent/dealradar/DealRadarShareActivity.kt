package ai.manina.agent.dealradar

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast

/** System share target ("分享给 DealRadar"): text/links go to leads; image screenshots go to Haixia quote capture + OCR. */
class DealRadarShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bridge = (applicationContext as ai.manina.agent.App).dealRadarBridge
        when (intent?.action) {
            Intent.ACTION_SEND -> handleSend(bridge, listOfNotNull(intent.streamUri()))
            Intent.ACTION_SEND_MULTIPLE -> handleSend(bridge, intent.streamUris())
            Intent.ACTION_VIEW -> {
                val data = intent.data?.toString()
                if (data?.startsWith("http") == true) startText(bridge, data)
                else openMain()
            }
            else -> openMain()
        }
    }

    private fun intent.streamUri(): Uri? =
        if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else @Suppress("DEPRECATION") getParcelableExtra(Intent.EXTRA_STREAM)

    private fun intent.streamUris(): List<Uri> {
        val list = if (Build.VERSION.SDK_INT >= 33) getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") getParcelableArrayListExtra(Intent.EXTRA_STREAM)
        return list.orEmpty()
    }

    private fun handleSend(bridge: DealRadarBridge, uris: List<Uri>) {
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
            ?: intent.getStringExtra(Intent.EXTRA_SUBJECT)
        val images = uris.filter { (contentResolver.getType(it) ?: "").startsWith("image/") || it.scheme == "content" || it.scheme == "file" }
        when {
            !text.isNullOrBlank() && text.contains("http") -> startText(bridge, text)
            text.isNullOrBlank() && images.isNotEmpty() -> finishShare { done -> bridge.shareImages(images, done) }
            !text.isNullOrBlank() -> AlertDialog.Builder(this)
                .setTitle("分享到 DealRadar")
                .setMessage("将这段文字作为货源线索导入？\n\n${text.take(200)}")
                .setPositiveButton("导入线索") { _, _ -> startText(bridge, text) }
                .setNegativeButton("取消") { _, _ -> finish() }
                .setOnCancelListener { finish() }
                .show()
            else -> openMain()
        }
    }

    private fun startText(bridge: DealRadarBridge, text: String) {
        finishShare { done -> bridge.shareText(text, done) }
    }

    private fun finishShare(work: ((String) -> Unit) -> Unit) {
        Toast.makeText(applicationContext, "正在上传到 DealRadar…", Toast.LENGTH_SHORT).show()
        var finished = false
        val finishOnce = {
            if (!finished && !isFinishing) { finished = true; finish() }
        }
        window.decorView.postDelayed(Runnable(finishOnce), 30_000)
        work { msg ->
            runOnUiThread {
                Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show()
                window.decorView.postDelayed(Runnable(finishOnce), 600)
            }
        }
    }

    private fun openMain() {
        startActivity(Intent().setClassName(this, "ai.manina.agent.MainActivity"))
        finish()
    }
}
