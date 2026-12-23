package li.gkd.app.crash

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONObject

/**
 * 崩溃显示页：独立轻量 Activity，跑在 :crash 进程。
 * 不用 Compose，不依赖 Application 初始化；只读崩溃记录文件。
 * 上次崩溃后用户再点开应用先看到这一页，复制堆栈或继续进入应用。
 */
class CrashDisplayActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val report = CrashPending.readLatest(this)
        val fullText = report?.fullText ?: "没有找到崩溃记录。"

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        root.addView(TextView(this).apply {
            text = "应用上次崩溃了"
            textSize = 20f
            setTextColor(Color.BLACK)
        })
        root.addView(TextView(this).apply {
            text = report?.summary ?: "没有找到崩溃记录。"
            textSize = 14f
            setTextColor(Color.DKGRAY)
            setPadding(0, dp(8), 0, dp(8))
        })
        val stackView = TextView(this).apply {
            text = report?.stackTrace ?: fullText
            textSize = 12f
            setTextColor(Color.BLACK)
            setTextIsSelectable(true)
        }
        root.addView(
            ScrollView(this).apply { addView(stackView) },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ),
        )
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(12), 0, 0)
        }
        buttons.addView(Button(this).apply {
            text = "复制全部"
            setOnClickListener {
                val clipboard =
                    getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("DustSkip crash", fullText))
                Toast.makeText(this@CrashDisplayActivity, "已复制", Toast.LENGTH_SHORT).show()
            }
        })
        buttons.addView(Button(this).apply {
            text = "继续进入应用"
            setOnClickListener {
                CrashPending.clear(this@CrashDisplayActivity)
                val intent = Intent().apply {
                    setClassName(packageName, "li.gkd.app.MainActivity")
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP,
                    )
                    putExtra(CrashPending.EXTRA_BYPASS, true)
                }
                startActivity(intent)
                finish()
            }
        })
        root.addView(buttons)
        setContentView(root)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

/** 崩溃待显示标记与记录读取，不依赖任何应用初始化。 */
object CrashPending {
    const val EXTRA_BYPASS = "crash_display_bypass"
    private const val MARKER = "crash-pending.txt"

    class Report(
        val summary: String,
        val stackTrace: String,
        val fullText: String,
    )

    fun mark(context: Context) {
        try {
            val latest = latestCrashFile(context) ?: return
            File(context.filesDir, MARKER).writeText(latest.name)
        } catch (_: Exception) {
        }
    }

    fun hasPending(context: Context): Boolean =
        try {
            File(context.filesDir, MARKER).exists()
        } catch (_: Exception) {
            false
        }

    fun clear(context: Context) {
        try {
            File(context.filesDir, MARKER).delete()
        } catch (_: Exception) {
        }
    }

    fun readLatest(context: Context): Report? {
        val file = try {
            val marker = File(context.filesDir, MARKER)
            val name = if (marker.exists()) marker.readText().trim() else ""
            val named = File(File(context.filesDir, "crash"), name)
            if (name.isNotEmpty() && named.exists()) named else latestCrashFile(context)
        } catch (_: Exception) {
            null
        } ?: return null
        return try {
            val json = JSONObject(file.readText())
            val mtime = json.optLong("mtime")
            val timeText = if (mtime > 0L) {
                SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                    .format(Date(mtime))
            } else {
                ""
            }
            val versionName = json.optString("versionName")
            val versionCode = json.optInt("versionCode")
            val stack = json.optString("stackTrace")
            val summary = buildString {
                if (timeText.isNotEmpty()) append("时间：").append(timeText).append('\n')
                append("版本：").append(versionName)
                if (versionCode != 0) append(" (").append(versionCode).append(')')
                val name = json.optString("name")
                if (name.isNotEmpty()) append('\n').append(name)
                val message = json.optString("message")
                if (message.isNotEmpty()) append(": ").append(message)
            }
            Report(summary, stack, summary + "\n\n" + stack)
        } catch (_: Exception) {
            val raw = try {
                file.readText()
            } catch (_: Exception) {
                return null
            }
            Report("崩溃记录", raw, raw)
        }
    }

    private fun latestCrashFile(context: Context): File? =
        File(context.filesDir, "crash")
            .listFiles()
            .orEmpty()
            .filter { it.isFile }
            .maxByOrNull { it.lastModified() }
}
