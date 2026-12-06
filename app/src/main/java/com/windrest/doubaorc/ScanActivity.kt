package com.windrest.doubaorc

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors

/**
 * 扫一扫：只认一种东西，通道行 `host/topic#key`。
 *
 * 扫到就结束本页并把字符串回给调用方，写入配置与是否重连都由调用方决定，
 * 这一页不碰 SharedPreferences，避免扫错一次就把已有通道覆盖掉。
 *
 * 继承 ComponentActivity 而不是裸 Activity：CameraX 绑定时要求宿主是 LifecycleOwner，
 * 裸 Activity 会抛 ClassCastException，相机还没打就开始报错。
 */
class ScanActivity : ComponentActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var hint: TextView
    private val analysis = Executors.newSingleThreadExecutor()
    private val reader = MultiFormatReader()
    private var handled = false
    private var provider: ProcessCameraProvider? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ui = Ui(this)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        previewView = PreviewView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        root.addView(previewView)

        hint = TextView(this).apply {
            text = "对准豆包发来的二维码"
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, ui.dp(28), 0, ui.dp(28))
            setBackgroundColor(Color.parseColor("#B3000000"))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.BOTTOM }
        }
        root.addView(hint)

        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(ui.textButton("取消") { finish() })
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.TOP or Gravity.START; topMargin = ui.dp(12) }
        })

        setContentView(root)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
        } else {
            start()
        }
    }

    override fun onRequestPermissionsResult(
        code: Int,
        permissions: Array<out String>,
        results: IntArray
    ) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code != REQ_CAMERA) return
        if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            start()
        } else {
            hint.text = "没有相机权限，也可以回到设置里手动粘贴通道"
        }
    }

    private fun start() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val p = try {
                future.get()
            } catch (t: Throwable) {
                hint.text = "相机不可用：${t.message ?: t.javaClass.simpleName}"
                return@addListener
            }
            provider = p
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val frame = ImageAnalysis.Builder()
                // 只取最新一帧，排队解码只会越扫越慢
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also { it.setAnalyzer(analysis) { img -> decode(img) } }
            try {
                p.unbindAll()
                p.bindToLifecycle(
                    this as LifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    frame
                )
            } catch (t: Throwable) {
                hint.text = "相机打不开：${t.message ?: t.javaClass.simpleName}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun decode(image: ImageProxy) {
        try {
            if (handled) return
            val plane = image.planes[0]
            val buffer = plane.buffer
            val data = ByteArray(buffer.remaining())
            buffer.get(data)
            val w = image.width
            val h = image.height
            val source = PlanarYUVLuminanceSource(data, plane.rowStride, h, 0, 0, w, h, false)
            val text = try {
                reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
            } catch (_: Throwable) {
                null
            } finally {
                reader.reset()
            } ?: return
            val channel = extract(text) ?: run {
                hint.post { hint.text = "这不是通道码，继续对准二维码" }
                return
            }
            handled = true
            runOnUiThread {
                setResult(RESULT_OK, Intent().putExtra(EXTRA_TEXT, channel))
                finish()
            }
        } finally {
            image.close()
        }
    }

    /** 容忍二维码里带 url 前缀或包裹一层 JSON；无线调试的配对码也认。 */
    private fun extract(raw: String): String? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        if (s.startsWith("WIFI:T:ADB", true)) return s
        if (s.startsWith("{")) {
            return try {
                val o = org.json.JSONObject(s)
                val topic = o.optString("topic")
                if (topic.isEmpty()) null
                else {
                    val host = o.optString("server", Config.DEFAULT_SERVER)
                        .removePrefix("https://").removePrefix("http://").trimEnd('/')
                    "$host/$topic#${o.optString("key")}"
                }
            } catch (_: Throwable) {
                null
            }
        }
        val body = s.substringAfter("://", s).substringAfter("doubaorc:", s)
        return if (body.contains("/") && body.contains("#")) body.trim('/') else null
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            provider?.unbindAll()
        } catch (_: Throwable) {
        }
        analysis.shutdown()
    }

    companion object {
        const val EXTRA_TEXT = "channel"
        private const val REQ_CAMERA = 71
    }
}
