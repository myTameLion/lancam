package org.lancam.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import org.lancam.stream.AspectRatio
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
 * - 顶部状态行（EngineState + 档位 + 画面比例 + encFps/码率），常显不自动隐藏；
 * - 中间预览容器；底部输入（IP:端口 + 配对码）+ 扫码 + 连接/开始/停止 + 快捷控制；
 * - 快捷控制行（翻转/补光/档位/变焦）半透明底，预览/推流期间 4s 无交互自动淡出，点预览区唤回；
 * - 档位与画面比例 Dialog（android.app.AlertDialog）：supportedTiers + availableRatios 单选，
 *   「应用」一次性调 engine.setTier(tier, ratio)，结果由 onMediaState/onError toast 反馈；
 * - sticky immersive 沉浸式全屏（API 30+ insetsController，低版本 systemUiVisibility）；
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
    private lateinit var btnTier: Button
    private lateinit var quickControls: LinearLayout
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

    /** 旋转重建：重新 attach 预览（引擎在 Service companion 中未受影响）；控制区恢复显示并重置计时 */
    override fun onStart() {
        super.onStart()
        if (enginePrepared) attachPreview()
        // 旋转/重建后隐藏状态与计时器重置：快捷控制区恢复可见，重新计时
        showQuickControls()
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
        main.removeCallbacks(hideQuickControlsTask)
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
        btnTier = findViewById(R.id.btn_tier)
        quickControls = findViewById(R.id.quick_controls)
        seekZoom = findViewById(R.id.seek_zoom)
        zoomLabel = findViewById(R.id.zoom_label)

        btnScan.setOnClickListener {
            startActivityIfNeeded(Intent(this, ScannerActivity::class.java), REQ_SCAN)
        }

        btnConnect.setOnClickListener { onConnectClicked() }
        btnStart.setOnClickListener { onStartClicked() }
        btnStop.setOnClickListener { onStopClicked() }

        btnFlip.setOnClickListener {
            pokeQuickControls()
            safeEngine("翻转相机失败") { eng ->
                eng.switchCamera { ok ->
                    if (!ok) Toast.makeText(this, "无可用对面相机", Toast.LENGTH_SHORT).show()
                }
            }
        }

        btnTorch.setOnClickListener {
            pokeQuickControls()
            safeEngine("补光失败") { eng ->
                val ok = eng.setTorch(!torchOn)
                torchOn = if (ok) !torchOn else torchOn
                btnTorch.alpha = if (torchOn) 1.0f else 0.6f
                if (!ok) Toast.makeText(this, "设备无闪光灯或为前置相机", Toast.LENGTH_SHORT).show()
            }
        }

        // 档位入口：弹出档位与画面比例设置 Dialog
        btnTier.setOnClickListener {
            pokeQuickControls()
            showMediaSettingsDialog()
        }

        // 点击预览区任意处：重新显示快捷控制区并重置计时（自动隐藏的唯一唤回入口）
        previewContainer.setOnClickListener { showQuickControls() }

        // 变焦滑条 1.0~10.0（进度 0~90 → ratio = 1 + progress/10）
        seekZoom.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                pokeQuickControls()
                val ratio = 1.0f + progress / 10.0f
                zoomLabel.text = String.format("%.1fx", ratio)
                safeEngine("变焦失败") { eng -> eng.setZoom(ratio) }
            }

            override fun onStartTrackingTouch(bar: SeekBar) {
                pokeQuickControls()
            }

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
        // 进入预览：恢复显示快捷控制区并开始 4s 计时
        showQuickControls()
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
        // 开始推流：重置快捷控制区计时（预览中已隐藏则不打扰）
        scheduleQuickControlsHide()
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
        val ratio = engine?.currentRatio?.label ?: "-"
        val parts = StringBuilder("[$s] 档位 $tier · $ratio")
        stats?.let {
            parts.append(" · encFps %.1f".format(it.encFps))
            parts.append(" · %.2f Mbps".format(it.bitrateBps / 1_000_000.0))
            if (it.cameraFps > 0) parts.append(" · cam %.1f".format(it.cameraFps))
            it.batteryPct?.let { p -> parts.append(" · 电池${p}%") }
            if (it.thermal != "none") parts.append(" · 温度:${it.thermal}")
        }
        statusText.text = parts.toString()
        // 档位按钮同步当前档位 label（未连接时保持"档位"占位）
        btnTier.text = engine?.currentTier?.label ?: getString(R.string.btn_tier)
    }

    private var lastState: EngineState = EngineState.IDLE

    // ───────────────────────── 档位与画面比例 Dialog ─────────────────────────

    /**
     * 单选 Dialog（android.app.AlertDialog，零 AndroidX）：
     * - 画面比例组：availableRatios（能力探测后可能不足三个，如实展示）；
     * - 推流档位组：supportedTiers 全量，default 档标注"（默认）"；
     * - 「应用」一次性调 engine.setTier(selectedTier, selectedRatio)；
     *   不支持时 SDK 报 3001 onError → 已有 onError toast 反馈；成功 → onMediaState toast 反馈。
     */
    private fun showMediaSettingsDialog() {
        val eng = engine
        if (eng == null) {
            Toast.makeText(this, R.string.toast_engine_not_ready, Toast.LENGTH_SHORT).show()
            return
        }
        // 能力列表兜底：探测未完成时 SDK 属性自带默认值（1080p30 / 16:9）
        val tiers = eng.supportedTiers.ifEmpty { listOf(Tier.DEFAULT) }
        val ratios = eng.availableRatios.ifEmpty { listOf(AspectRatio.R16_9) }

        var selectedTier = eng.currentTier
        var selectedRatio = eng.currentRatio

        val view = layoutInflater.inflate(R.layout.dialog_tier, null)
        val rgTier = view.findViewById<RadioGroup>(R.id.rg_tier)
        val rgRatio = view.findViewById<RadioGroup>(R.id.rg_ratio)

        // 档位单选项：如 "1080p30（默认） · 30fps · 4.0Mbps · 1920×1080"，当前档勾选
        val tierById = HashMap<Int, Tier>()
        tiers.forEach { t ->
            val rb = RadioButton(this).apply {
                id = View.generateViewId()
                text = buildString {
                    append(t.label)
                    if (t.isDefault) append(getString(R.string.tier_default_suffix))
                    append(" · ").append(t.fps).append("fps")
                    append(" · ").append("%.1f".format(t.bitrateBps / 1_000_000.0)).append("Mbps")
                    append(" · ").append(t.width).append("×").append(t.height)
                }
                isChecked = t == selectedTier
            }
            tierById[rb.id] = t
            rgTier.addView(rb)
        }
        rgTier.setOnCheckedChangeListener { _, checkedId -> tierById[checkedId]?.let { selectedTier = it } }

        // 比例单选项：16:9 / 4:3 / 1:1，当前比例勾选
        val ratioById = HashMap<Int, AspectRatio>()
        ratios.forEach { r ->
            val rb = RadioButton(this).apply {
                id = View.generateViewId()
                text = r.label
                isChecked = r == selectedRatio
            }
            ratioById[rb.id] = r
            rgRatio.addView(rb)
        }
        rgRatio.setOnCheckedChangeListener { _, checkedId -> ratioById[checkedId]?.let { selectedRatio = it } }

        AlertDialog.Builder(this)
            .setTitle(R.string.dialog_title_media)
            .setView(view)
            .setPositiveButton(R.string.dialog_apply) { _, _ ->
                // 无变化不重复触发编码器重配置；有变化一次调用同时应用 档位+比例
                if (selectedTier != eng.currentTier || selectedRatio != eng.currentRatio) {
                    safeEngine(getString(R.string.toast_tier_fail)) { e ->
                        e.setTier(selectedTier, selectedRatio)
                    }
                }
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    // ───────────────────────── 沉浸式全屏 ─────────────────────────

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 重新获得焦点（含 Dialog 关闭、从扫码页返回）时重新进入沉浸式
        if (hasFocus) enterImmersive()
    }

    /** sticky immersive：全屏隐藏状态栏+导航栏，下滑临时呼出（transient） */
    private fun enterImmersive() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.apply {
                systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsets.Type.systemBars())
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        }
    }

    // ───────────────────────── 快捷控制区自动隐藏 ─────────────────────────

    /** 4s 无交互后隐藏快捷控制区（预览/推流期间）；状态行常显不参与 */
    private val hideQuickControlsTask = Runnable { hideQuickControls() }

    /** 自动隐藏是否生效：预览已 attach 或正在推流 */
    private fun autoHideActive(): Boolean =
        attachedPreview != null || lastState == EngineState.STREAMING

    /** 交互脉冲：确保快捷控制区可见并重置 4s 计时（按钮/滑条/预览点击共用） */
    private fun pokeQuickControls() {
        showQuickControls()
    }

    /** 显示快捷控制区（淡入）并重新计时 */
    private fun showQuickControls() {
        main.removeCallbacks(hideQuickControlsTask)
        // 取消进行中的淡出动画（withEndAction 在 cancel 时不会执行，避免把重新显示的视图又置 GONE）
        quickControls.animate().cancel()
        if (quickControls.visibility != View.VISIBLE) {
            quickControls.alpha = 0f
            quickControls.visibility = View.VISIBLE
        }
        quickControls.animate().alpha(1f).setDuration(180L).start()
        scheduleQuickControlsHide()
    }

    /** 预览/推流期间排定 4s 后淡出；未预览时不排定（保持常显） */
    private fun scheduleQuickControlsHide() {
        main.removeCallbacks(hideQuickControlsTask)
        if (autoHideActive()) {
            main.postDelayed(hideQuickControlsTask, AUTO_HIDE_DELAY_MS)
        }
    }

    /** 淡出后置 GONE（返回点击穿透到预览区唤回） */
    private fun hideQuickControls() {
        quickControls.animate()
            .alpha(0f)
            .setDuration(300L)
            .withEndAction { quickControls.visibility = View.GONE }
            .start()
    }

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

        /** 快捷控制区无交互自动隐藏延时（预览/推流期间） */
        private const val AUTO_HIDE_DELAY_MS = 4000L
    }
}
