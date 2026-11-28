package org.lancam.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import org.lancam.stream.EngineListenerAdapter
import org.lancam.stream.EngineState
import org.lancam.stream.LanCamConfig
import org.lancam.stream.LanCamEngine
import org.lancam.stream.StatsSnapshot
import org.lancam.stream.Tier
import org.json.JSONObject
import java.io.File

/**
 * 演示主界面（纯 Kotlin、零 AndroidX）：
 * - 顶部状态行（EngineState + 档位 + encFps/码率）；
 * - 中间预览容器；底部输入（IP:端口 + 配对码）+ 扫码 + 连接/开始/停止 + 快捷控制；
 * - deep link lancam://pair?h=&p=&c= 预填表单；
 * - last_connection.json（契约 data-file.md 格式）存 filesDir，启动预填。
 */
class MainActivity : Activity() {

    private lateinit var statusText: TextView
    private lateinit var previewContainer: FrameLayout
    private lateinit var editServer: EditText
    private lateinit var editCode: EditText
    private lateinit var btnScan: Button
    private lateinit var btnConnect: Button
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var btnFlip: Button
    private lateinit var btnTorch: Button
    private lateinit var seekZoom: SeekBar
    private lateinit var zoomLabel: TextView

    private val main = Handler(Looper.getMainLooper())

    /** 当前引擎（来自 StreamService companion，进程级单例） */
    private val engine: LanCamEngine? get() = StreamService.engine

    /** 本会话内 attach 的渲染器（旋转重建时释放） */
    private var attachedPreview: android.view.View? = null

    /** 引擎是否已 prepare（区分 UI 刷新） */
    private var enginePrepared = false

    private val engineListener = object : EngineListenerAdapter() {
        override fun onState(state: EngineState) {
            main.post { refreshStatus(state, null) }
        }

        override fun onStats(stats: StatsSnapshot) {
            main.post { refreshStatus(null, stats) }
        }

        override fun onMediaState(tier: Tier, reason: String) {
            main.post { Toast.makeText(this@MainActivity, "档位：${tier.label}（$reason）", Toast.LENGTH_SHORT).show() }
        }

        override fun onError(error: org.lancam.stream.LanCamError) {
            main.post {
                Toast.makeText(this@MainActivity, "错误 ${error.code}: ${error.message}", Toast.LENGTH_LONG).show()
                // 1001 配对码错误：提示重新扫码/输入（契约处置：不自动重试）
                if (error.code == 1001) editCode.requestFocus()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        bindViews()
        loadLastConnection()

        // deep link：lancam://pair?h=&p=&c=
        handleDeepLink(intent)

        // 运行权限：CAMERA（必需）+ POST_NOTIFICATIONS（13+，前台服务通知）
        requestRequiredPermissions()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDeepLink(intent)
    }

    /** 旋转重建：重新 attach 预览（引擎在 Service companion 中未受影响） */
    override fun onStart() {
        super.onStart()
        if (enginePrepared) attachPreview()
    }

    override fun onStop() {
        releasePreview()
        super.onStop()
    }

    override fun onDestroy() {
        // 引擎随进程存活；仅本 Activity 真正退出且服务未运行时释放
        if (isFinishing && StreamService.engine != null && enginePrepared) {
            // 服务可能仍在跑（前台推流中）；由通知栏停止按钮或用户重置引擎
            StreamService.engine?.setListener(engineListenerPlaceholder)
        }
        super.onDestroy()
    }

    private val engineListenerPlaceholder = object : EngineListenerAdapter() {}

    // ───────────────────────── 视图与交互 ─────────────────────────

    private fun bindViews() {
        statusText = findViewById(R.id.status_text)
        previewContainer = findViewById(R.id.preview_container)
        editServer = findViewById(R.id.edit_server)
        editCode = findViewById(R.id.edit_code)
        btnScan = findViewById(R.id.btn_scan)
        btnConnect = findViewById(R.id.btn_connect)
        btnStart = findViewById(R.id.btn_start)
        btnStop = findViewById(R.id.btn_stop)
        btnFlip = findViewById(R.id.btn_flip)
        btnTorch = findViewById(R.id.btn_torch)
        seekZoom = findViewById(R.id.seek_zoom)
        zoomLabel = findViewById(R.id.zoom_label)

        btnScan.setOnClickListener {
            startActivityIfNeeded(Intent(this, ScannerActivity::class.java), REQ_SCAN)
        }

        btnConnect.setOnClickListener { onConnectClicked() }
        btnStart.setOnClickListener { onStartClicked() }
        btnStop.setOnClickListener { onStopClicked() }

        btnFlip.setOnClickListener {
            safeEngine("翻转相机失败") { eng ->
                eng.switchCamera { ok ->
                    if (!ok) Toast.makeText(this, "无可用对面相机", Toast.LENGTH_SHORT).show()
                }
            }
        }

        btnTorch.setOnClickListener {
            safeEngine("补光失败") { eng ->
                val ok = eng.setTorch(!torchOn)
                torchOn = if (ok) !torchOn else torchOn
                btnTorch.alpha = if (torchOn) 1.0f else 0.6f
                if (!ok) Toast.makeText(this, "设备无闪光灯或为前置相机", Toast.LENGTH_SHORT).show()
            }
        }

        // 变焦滑条 1.0~10.0（进度 0~90 → ratio = 1 + progress/10）
        seekZoom.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val ratio = 1.0f + progress / 10.0f
                zoomLabel.text = String.format("%.1fx", ratio)
                safeEngine("变焦失败") { eng -> eng.setZoom(ratio) }
            }

            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
        })
    }

    /** 引擎调用防崩包装：SDK 抛异常只提示不闪退 */
    private inline fun safeEngine(failHint: String, block: (LanCamEngine) -> Unit) {
        try {
            engine?.let(block)
        } catch (e: Exception) {
            Toast.makeText(this, "$failHint：${e.message ?: e.javaClass.simpleName}", Toast.LENGTH_SHORT).show()
        }
    }

    private var torchOn = false

    private fun onConnectClicked() {
        val host = editServer.text.toString().trim()
        val code = editCode.text.toString().trim()
        if (host.isEmpty() || code.isEmpty()) {
            Toast.makeText(this, "请填写服务地址与配对码", Toast.LENGTH_SHORT).show()
            return
        }
        if (!code.matches(Regex("^[0-9]{6}$"))) {
            Toast.makeText(this, "配对码须为 6 位数字", Toast.LENGTH_SHORT).show()
            return
        }

        // 生成 serverUrl：ws://host:port/ws（契约）
        val url = buildServerUrl(host)

        val eng = StreamService.obtainEngine(this)
        eng.setListener(engineListener)

        if (!enginePrepared) {
            val config = LanCamConfig(
                serverUrl = url,
                pairCode = code,
                deviceName = Build.MODEL ?: "Android 推流端",
                tier = Tier.DEFAULT,
                autoReconnect = true,
            )
            try {
                eng.prepare(config)
                enginePrepared = true
            } catch (e: Exception) {
                Toast.makeText(this, "初始化失败：${e.message}", Toast.LENGTH_LONG).show()
                return
            }
        }

        attachPreview()
        saveLastConnection(host, code)
        btnStart.isEnabled = true
        Toast.makeText(this, "已连接信令（后台），预览中", Toast.LENGTH_SHORT).show()
    }

    private fun onStartClicked() {
        // 前台服务保活（camera 类型），再启动推流
        val svcIntent = Intent(this, StreamService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(svcIntent)
            } else {
                startService(svcIntent)
            }
            engine?.startStreaming()
        } catch (e: Exception) {
            Toast.makeText(this, "启动推流失败：${e.message ?: e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
            return
        }
        btnStop.isEnabled = true
        btnStart.isEnabled = false
    }

    private fun onStopClicked() {
        try {
            engine?.stopStreaming()
            stopService(Intent(this, StreamService::class.java))
        } catch (e: Exception) {
            Toast.makeText(this, "停止失败：${e.message ?: e.javaClass.simpleName}", Toast.LENGTH_SHORT).show()
        }
        btnStop.isEnabled = false
        btnStart.isEnabled = true
    }

    // ───────────────────────── 预览 ─────────────────────────

    private fun attachPreview() {
        if (attachedPreview != null || !enginePrepared) return
        val eng = engine ?: return
        try {
            attachedPreview = eng.attachPreview(previewContainer)
        } catch (e: Exception) {
            Toast.makeText(this, "预览附加失败：${e.message ?: e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
        }
    }

    private fun releasePreview() {
        attachedPreview?.let {
            previewContainer.removeView(it)
            attachedPreview = null
        }
    }

    // ───────────────────────── 状态行 ─────────────────────────

    private fun refreshStatus(state: EngineState?, stats: StatsSnapshot?) {
        if (state != null) lastState = state
        val s = lastState
        val tier = engine?.currentTier?.label ?: "-"
        val parts = StringBuilder("[$s] 档位 $tier")
        stats?.let {
            parts.append(" · encFps %.1f".format(it.encFps))
            parts.append(" · %.2f Mbps".format(it.bitrateBps / 1_000_000.0))
            if (it.cameraFps > 0) parts.append(" · cam %.1f".format(it.cameraFps))
            it.batteryPct?.let { p -> parts.append(" · 电池${p}%") }
            if (it.thermal != "none") parts.append(" · 温度:${it.thermal}")
        }
        statusText.text = parts.toString()
    }

    private var lastState: EngineState = EngineState.IDLE

    // ───────────────────────── deep link 与持久化 ─────────────────────────

    /** lancam://pair?h=192.168.1.20&p=8080&c=123456 → 预填表单（解析逻辑在 PairUrlParser，纯 Kotlin 可单测） */
    private fun handleDeepLink(intent: Intent?) {
        val data = intent?.data ?: return
        val info = PairUrlParser.parse(data.scheme, data.host, data.query) ?: return
        editServer.setText(if (info.port == 8080) info.host else "${info.host}:${info.port}")
        editCode.setText(info.code)
    }

    /** 扫码返回结果（ScannerActivity setResult）预填 */
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SCAN && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            handleDeepLink(Intent(Intent.ACTION_VIEW, uri))
        }
    }

    private fun lastConnectionFile(): File = File(filesDir, "last_connection.json")

    /** 读取 last_connection.json 预填（契约 data-file.md） */
    private fun loadLastConnection() {
        try {
            val f = lastConnectionFile()
            if (!f.exists()) return
            val obj = JSONObject(f.readText())
            val host = obj.optString("host", "")
            val port = obj.optInt("port", 8080)
            val code = obj.optString("code", "")
            if (host.isNotEmpty()) editServer.setText(if (port > 0) "$host:$port" else host)
            if (code.isNotEmpty()) editCode.setText(code)
        } catch (_: Exception) {
        }
    }

    /** 保存 last_connection.json（契约：{host, port, code, publisherId, savedAt}） */
    private fun saveLastConnection(host: String, code: String) {
        try {
            val (h, p) = splitHostPort(host)
            val obj = JSONObject()
                .put("host", h)
                .put("port", p)
                .put("code", code)
                .put("publisherId", engine?.publisherId ?: "")
                .put("savedAt", java.time.Instant.now().toString())
            lastConnectionFile().writeText(obj.toString())
        } catch (_: Exception) {
        }
    }

    // ───────────────────────── 工具 ─────────────────────────

    private fun buildServerUrl(input: String): String {
        val (host, port) = splitHostPort(input)
        return "http://$host:$port"
    }

    private fun splitHostPort(input: String): Pair<String, Int> {
        val idx = input.lastIndexOf(':')
        return if (idx > 0) {
            input.substring(0, idx) to (input.substring(idx + 1).toIntOrNull() ?: 8080)
        } else {
            input to 8080
        }
    }

    // ───────────────────────── 权限 ─────────────────────────

    private fun requestRequiredPermissions() {
        val needed = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= 33) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = needed.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), REQ_PERMS)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMS) {
            if (grantResults.any { it == PackageManager.PERMISSION_DENIED } && permissions.contains(Manifest.permission.CAMERA)) {
                Toast.makeText(this, R.string.camera_permission_needed, Toast.LENGTH_LONG).show()
            }
        }
    }

    companion object {
        private const val REQ_SCAN = 100
        private const val REQ_PERMS = 101
    }
}
