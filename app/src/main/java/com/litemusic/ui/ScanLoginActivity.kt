package com.litemusic.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.Camera
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.MediaStore
import android.view.SurfaceHolder
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.litemusic.Api
import com.litemusic.ApiException
import com.litemusic.Prefs
import com.litemusic.R
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 扫码登录（已登录设备授权对方登录）：
 *
 * 本机必须已登录。识别对方设备上的登录二维码后，按官方两步流程授权：
 * 1）扫码上报（type=1）：把对方二维码标记为「已扫码」，响应带回对方平台名，对方显示「请在手机上确认」；
 * 2）本机弹窗确认，用户点「确认登录」→ type=2 真正授权（对方轮询到 803 完成登录）；
 *    点「取消」→ type=3 拒绝本次授权。
 * 只做第 1 步的话对方会一直停在「请在手机上确认」，因此确认弹窗不能省。
 * 本机只负责授权，不会切换本机自己的账号。
 *
 * 识别方式与官方客户端一致：内嵌相机预览、逐帧持续解码（官方 `module/barcode` 用的就是
 * `core/zxing/advance/QRScanView` + `CameraPreview` 的连续取景），对准即识别，不需要按快门。
 * 相机用系统自带的 `android.hardware.Camera`，不引入任何相机依赖；取景不可用时仍保留
 * 「拍照识别」作为兜底（原图整幅 + 原图裁切多尺度解码）。
 */
class ScanLoginActivity : BaseActivity() {

    companion object {
        private const val REQ_CAPTURE = 31
        private const val REQ_CAMERA = 32
        private const val REQ_PICK = 33
        /** 小于这个边长的裁切区域没有识别价值，直接跳过 */
        private const val MIN_CLIP_PX = 96
        /** 账号触发二次安全校验（8810/8821）后的冷却时间：冷却期内不再请求授权，避免风控升级 */
        private const val RISK_COOLDOWN_MS = 5 * 60_000L
        /** 取景框占短边的比例：解码时优先只看这块区域，命中更快 */
        private const val SCAN_RECT_RATIO = 0.72f

        /** 只认二维码，并开启 TRY_HARDER（额外尝试低对比度/倾斜的定位图案） */
        private val DECODE_HINTS: Map<DecodeHintType, Any> = mapOf(
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        )

        fun launch(ctx: Context): Intent = Intent(ctx, ScanLoginActivity::class.java)
    }

    private lateinit var preview: AspectSurfaceView
    private lateinit var status: TextView
    private lateinit var loading: LoadingBar
    private lateinit var retry: MaterialButton
    private lateinit var pickBtn: MaterialButton

    private val handler = Handler(Looper.getMainLooper())
    private var photoFile: File? = null
    /** 已扫到的二维码：确认/取消时复用 */
    private var pendingKey: String = ""
    private var pendingTrace: String = ""
    private var confirmDialog: AlertDialog? = null

    // ---- 内嵌相机预览 ----
    private var camera: Camera? = null
    private var surfaceReady = false
    private var previewWidth = 0
    private var previewHeight = 0
    private var usingPhoto = false
    private var frameIndex = 0
    private val decoding = AtomicBoolean(false)
    private var decodeThread: HandlerThread? = null
    private var decodeHandler: Handler? = null
    private val focusRunnable = object : Runnable {
        override fun run() {
            val cam = camera ?: return
            try {
                cam.autoFocus { _, _ -> }
            } catch (_: Throwable) {
            }
            handler.postDelayed(this, 1500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_scan_login)

        preview = findViewById(R.id.scan_preview)
        status = findViewById(R.id.scan_status)
        loading = findViewById(R.id.scan_loading)
        retry = findViewById(R.id.btn_scan_retry)
        pickBtn = findViewById(R.id.btn_scan_photo)

        findViewById<View>(R.id.btn_scan_cancel).setOnClickListener { finish() }
        retry.setOnClickListener { if (usingPhoto) startPhotoCapture() else startPreview() }
        pickBtn.setOnClickListener { pickImage() }
        // 长按状态文字显示识别参数，排查"扫不到"时用（不影响正常流程）
        status.setOnLongClickListener {
            status.text = getString(
                R.string.scan_debug_info, previewWidth, previewHeight, frameIndex,
            )
            true
        }

        preview.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surfaceReady = true
                if (!usingPhoto) openCamera(holder)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceReady = false
                releaseCamera()
            }
        })

        if (!Prefs.loggedIn) {
            showNeedLogin()
            return
        }
        if (hasCameraPermission()) {
            startPreview()
        } else {
            requestCameraPermission()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        releaseCamera()
        decodeThread?.quitSafely()
        decodeThread = null
        decodeHandler = null
        confirmDialog?.dismiss()
        confirmDialog = null
        photoFile?.delete()
        photoFile = null
        super.onDestroy()
    }

    override fun onStop() {
        // 退到后台就关预览，回来时由 surfaceCreated / onStart 重新打开
        releaseCamera()
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        if (!usingPhoto && Prefs.loggedIn && hasCameraPermission() && surfaceReady && camera == null) {
            openCamera(preview.holder)
        }
    }

    /** 未登录时不能授权他人：引导先登录本机账号 */
    private fun showNeedLogin() {
        loading.hide()
        releaseCamera()
        status.text = getString(R.string.scan_need_login)
        retry.visibility = View.VISIBLE
        retry.text = getString(R.string.login)
        retry.setOnClickListener {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
        }
    }

    // ---------- 相机权限 ----------

    private fun hasCameraPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestCameraPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_CAMERA) return
        if (hasCameraPermission()) {
            startPreview()
        } else {
            usingPhoto = true
            showStatus(getString(R.string.scan_permission_denied), canRetry = true)
        }
    }

    // ---------- 相机预览连续识别 ----------

    private fun startPreview() {
        usingPhoto = false
        loading.hide()
        retry.visibility = View.GONE
        status.text = getString(R.string.scan_preview_tip)
        if (!surfaceReady) return  // 等 surfaceCreated 再开
        if (camera == null) openCamera(preview.holder)
    }

    @Suppress("DEPRECATION")
    private fun openCamera(holder: SurfaceHolder) {
        if (camera != null) return
        val cam = try {
            Camera.open()
        } catch (e: Throwable) {
            null
        }
        if (cam == null) {
            onPreviewUnavailable()
            return
        }
        try {
            val params = cam.parameters ?: throw IllegalStateException("no params")
            params.previewFormat = ImageFormat.NV21
            choosePreviewSize(params)?.let { params.setPreviewSize(it.width, it.height) }
            // 30fps 预览：每帧都尝试解码，不靠抓拍补（设备不支持 30 时保持默认）
            val rates = params.supportedPreviewFrameRates
            if (rates != null && rates.contains(30)) params.previewFrameRate = 30
            bestFocusMode(params.supportedFocusModes)?.let { params.focusMode = it }
            cam.parameters = params

            cam.setDisplayOrientation(displayOrientation())
            cam.setPreviewDisplay(holder)
            // 以相机实际生效的尺寸为准：个别机型会把请求的尺寸改回去
            val applied = try {
                cam.parameters
            } catch (e: Throwable) {
                params
            }
            previewWidth = applied.previewSize.width
            previewHeight = applied.previewSize.height
            applyPreviewAspect()
            // 预分配帧缓冲，避免每帧都新建 byte[]
            val frameBytes = previewWidth * previewHeight * 3 / 2
            repeat(2) { cam.addCallbackBuffer(ByteArray(frameBytes)) }
            cam.setPreviewCallbackWithBuffer { data, c ->
                // 释放相机后仍可能收到最后一帧，这里吞掉异常即可
                try {
                    if (data != null && c != null) onPreviewFrame(data, c)
                } catch (_: Throwable) {
                }
            }
            cam.startPreview()
            camera = cam
            if (applied.focusMode == Camera.Parameters.FOCUS_MODE_AUTO) {
                handler.postDelayed(focusRunnable, 800)
            }
        } catch (e: Throwable) {
            try {
                cam.release()
            } catch (_: Throwable) {
            }
            camera = null
            onPreviewUnavailable()
        }
    }

    /**
     * 按预览的真实宽高比摆放 SurfaceView，避免画面被拉长（二维码变成长方形）。
     * 预览数据是横向的，竖屏显示时需要把宽高比倒过来。
     */
    private fun applyPreviewAspect() {
        if (previewWidth <= 0 || previewHeight <= 0) return
        val portrait = when (windowManager.defaultDisplay.rotation) {
            android.view.Surface.ROTATION_90, android.view.Surface.ROTATION_270 -> false
            else -> true
        }
        preview.aspect = if (portrait) {
            previewHeight.toFloat() / previewWidth
        } else {
            previewWidth.toFloat() / previewHeight
        }
    }

    /** 预览画面按当前屏幕方向摆正（竖屏 90°，横屏/平板也能正过来） */
    @Suppress("DEPRECATION")
    private fun displayOrientation(): Int {
        val info = Camera.CameraInfo()
        Camera.getCameraInfo(0, info)
        val rotation = windowManager.defaultDisplay.rotation
        val degrees = when (rotation) {
            android.view.Surface.ROTATION_90 -> 90
            android.view.Surface.ROTATION_180 -> 180
            android.view.Surface.ROTATION_270 -> 270
            else -> 0
        }
        val result = (info.orientation - degrees + 360) % 360
        return if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) (360 - result) % 360 else result
    }

    /** 预览尺寸取 1080p（接近的优先），码点更多、密集二维码更容易识别 */
    private fun choosePreviewSize(params: Camera.Parameters): Camera.Size? {
        val sizes = params.supportedPreviewSizes ?: return null
        if (sizes.isEmpty()) return null
        val target = 1920L * 1080L
        return sizes.filter { it.width.toLong() * it.height <= target * 2 }
            .minByOrNull { Math.abs(it.width.toLong() * it.height - target) }
            ?: sizes.minByOrNull { it.width.toLong() * it.height }
    }

    private fun bestFocusMode(modes: List<String>?): String? {
        val m = modes ?: return null
        return when {
            m.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE) ->
                Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            m.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO) ->
                Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO
            m.contains(Camera.Parameters.FOCUS_MODE_AUTO) -> Camera.Parameters.FOCUS_MODE_AUTO
            else -> null
        }
    }

    /** 预览帧回调（相机线程）：把 Y 平面拷到工作线程解码，上一帧没解完就跳过当前帧 */
    private fun onPreviewFrame(data: ByteArray, cam: Camera) {
        if (!decoding.compareAndSet(false, true)) {
            cam.addCallbackBuffer(data)
            return
        }
        val w = previewWidth
        val h = previewHeight
        if (w <= 0 || h <= 0 || data.size < w * h) {
            decoding.set(false)
            cam.addCallbackBuffer(data)
            return
        }
        // setPreviewCallbackWithBuffer 的缓冲要尽快归还，所以只拷 Y 平面（灰度）给解码线程
        val y = ByteArray(w * h)
        System.arraycopy(data, 0, y, 0, y.size)
        cam.addCallbackBuffer(data)

        ensureDecodeThread()
        val index = frameIndex++
        decodeHandler?.post {
            val text = try {
                decodeFrame(y, w, h, index)
            } catch (e: Throwable) {
                null
            }
            decoding.set(false)
            if (!text.isNullOrEmpty()) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    onQrFound(text)
                }
            }
        }
    }

    private fun ensureDecodeThread() {
        if (decodeThread != null) return
        val t = HandlerThread("qr-decode")
        t.start()
        decodeThread = t
        decodeHandler = Handler(t.looper)
    }

    /**
     * 解码一帧预览：先解取景框中心区域（码更"大"），再解整帧；
     * 每 3 帧补一次反色（深色主题二维码），每 4 帧补一次全局直方图（拍屏幕的摩尔纹更稳）。
     */
    private fun decodeFrame(y: ByteArray, w: Int, h: Int, index: Int): String? {
        val side = (minOf(w, h) * SCAN_RECT_RATIO).toInt()
        if (side >= MIN_CLIP_PX) {
            val center = PlanarYUVLuminanceSource(
                y, w, h, (w - side) / 2, (h - side) / 2, side, side, false,
            )
            readQr(center, true)?.let { return it }
            if (index % 3 == 0) readQr(center.invert(), true)?.let { return it }
        }
        val full = PlanarYUVLuminanceSource(y, w, h, 0, 0, w, h, false)
        readQr(full, true)?.let { return it }
        if (index % 3 == 0) readQr(full.invert(), true)?.let { return it }
        if (index % 4 == 0) readQr(full, false)?.let { return it }
        return null
    }

    /** 预览不可用（无相机/被占用）：退回拍照识别 */
    private fun onPreviewUnavailable() {
        usingPhoto = true
        showStatus(getString(R.string.scan_camera_missing), canRetry = true)
        retry.text = getString(R.string.scan_photo)
    }

    @Suppress("DEPRECATION")
    private fun releaseCamera() {
        handler.removeCallbacks(focusRunnable)
        val cam = camera ?: return
        camera = null
        try {
            cam.setPreviewCallbackWithBuffer(null)
            cam.stopPreview()
            cam.release()
        } catch (_: Throwable) {
        }
    }

    /** 连续识别到二维码：先关预览再走授权，避免重复回调 */
    private fun onQrFound(text: String) {
        releaseCamera()
        onQrContent(text)
    }

    // ---------- 相册上传 ----------

    /** 从相册选一张带二维码的图片解码：适合二维码在电脑屏幕上、手机取景拍不清的情况 */
    private fun pickImage() {
        releaseCamera()
        loading.hide()
        showStatus(getString(R.string.scan_pick_tip), canRetry = false)
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent.createChooser(intent, getString(R.string.scan_pick_image)), REQ_PICK)
        } catch (e: Exception) {
            fail(getString(R.string.scan_camera_missing))
        }
    }

    /**
     * 失败后立刻把内嵌预览恢复起来继续扫，避免停在最后一帧像"卡死"。
     * 预览本身打不开时（已退回拍照识别）保留原有提示。
     */
    private fun resumePreview(message: String) {
        startPreview()
        if (usingPhoto) return
        loading.hide()
        status.text = message
        retry.visibility = View.GONE
        retry.isEnabled = true
    }

    /** 相册图片可能很大，原图字节直接交给 BitmapRegionDecoder 按区域解码 */
    private fun decodePicked(uri: android.net.Uri?) {
        if (uri == null) {
            resumePreview(getString(R.string.scan_pick_cancelled))
            return
        }
        releaseCamera()
        showStatus(getString(R.string.scan_processing), canRetry = false)
        loading.show()
        Thread {
            val text = runCatching {
                contentResolver.openInputStream(uri)?.use { it.readBytes() }?.let { decodeJpeg(it) }
            }.getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (text.isNullOrEmpty()) {
                    resumePreview(getString(R.string.scan_decode_failed))
                } else {
                    onQrContent(text)
                }
            }
        }.start()
    }

    // ---------- 拍照兜底 ----------

    private fun startPhotoCapture() {
        usingPhoto = true
        releaseCamera()
        retry.isEnabled = false
        val dir = File(cacheDir, "scan")
        if (!dir.exists() && !dir.mkdirs()) {
            showStatus(getString(R.string.scan_camera_missing), canRetry = true)
            retry.isEnabled = true
            return
        }
        val file = File(dir, "qr_${System.currentTimeMillis()}.jpg")
        photoFile?.delete()
        photoFile = file
        val uri = try {
            FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        } catch (e: Exception) {
            showStatus(getString(R.string.scan_camera_missing), canRetry = true)
            retry.isEnabled = true
            return
        }
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, uri)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        showStatus(getString(R.string.scan_tip), canRetry = false)
        loading.show()
        // 拍摄时本页被相机盖住，提示只能靠 Toast 带过去
        Toast.makeText(this, R.string.scan_tip, Toast.LENGTH_LONG).show()
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_CAPTURE)
        } catch (e: Exception) {
            // 没有相机应用 / 被系统拦截
            fail(getString(R.string.scan_camera_missing))
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK) {
            if (resultCode != Activity.RESULT_OK || data?.data == null) {
                // 取消选图：直接把内嵌预览恢复，别停在最后一帧像卡死
                resumePreview(getString(R.string.scan_pick_cancelled))
                return
            }
            decodePicked(data.data)
            return
        }
        if (requestCode != REQ_CAPTURE) return
        // 个别相机应用拍完仍返回 RESULT_CANCELED：只要照片已写入就继续识别
        val shot = photoFile
        val hasPhoto = shot != null && shot.isFile && shot.length() > 0L
        if (resultCode != Activity.RESULT_OK && !hasPhoto) {
            fail(getString(R.string.scan_capture_cancelled))
            return
        }
        decodeAsync(shot)
    }

    private fun decodeAsync(file: File?) {
        if (file == null || !file.isFile || file.length() == 0L) {
            fail(getString(R.string.scan_decode_failed))
            return
        }
        Thread {
            val text = runCatching { decodeQr(file) }.getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (text.isNullOrEmpty()) {
                    fail(getString(R.string.scan_decode_failed))
                } else {
                    onQrContent(text)
                }
            }
        }.start()
    }

    /** 拍照兜底：从相册/系统相机拿到的文件解码 */
    private fun decodeQr(file: File): String? = decodeImage(
        try {
            BitmapRegionDecoder.newInstance(file.absolutePath, false)
        } catch (e: Throwable) {
            null
        },
    )

    /** 相册上传的图片：原图字节直接交给 BitmapRegionDecoder 按区域解码，不落盘 */
    private fun decodeJpeg(bytes: ByteArray): String? = decodeImage(
        try {
            BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)
        } catch (e: Throwable) {
            null
        },
    )

    /**
     * 全程按**原始分辨率**解码，不做任何缩放/压缩（缩放会把码点压到 1~2 像素，直接识别不出来）：
     * 先扫整张图，没命中再按原图像素裁切画面中心与四角补扫，裁切只解码目标区域、不缩放。
     * 每块依次尝试局部阈值、反色（深色主题/夜景二维码）、全局直方图（拍屏幕的摩尔纹、反光更稳）。
     */
    private fun decodeImage(decoder: BitmapRegionDecoder?): String? {
        if (decoder == null) return null
        try {
            val w = decoder.width
            val h = decoder.height
            if (w <= 0 || h <= 0) return null
            val minSide = minOf(w, h)
            fun square(x: Int, y: Int, side: Int): String? {
                if (side < MIN_CLIP_PX) return null
                return decodeRegion(decoder, Rect(x, y, x + side, y + side))
            }

            // 1) 整张图原图
            decodeRegion(decoder, Rect(0, 0, w, h))?.let { return it }
            // 2) 画面中心（用户一般把二维码对准取景框中间）
            val center = (minSide * 0.62f).toInt()
            square((w - center) / 2, (h - center) / 2, center)?.let { return it }
            // 3) 四个角落：二维码偏出中心时补扫
            val corner = (minSide * 0.52f).toInt()
            val xs = intArrayOf(0, w - corner, 0, w - corner)
            val ys = intArrayOf(0, 0, h - corner, h - corner)
            for (i in 0 until 4) square(xs[i], ys[i], corner)?.let { return it }
            // 4) 中心再裁小一档：二维码在画面里只占很小一块时
            val inner = (minSide * 0.34f).toInt()
            return square((w - inner) / 2, (h - inner) / 2, inner)
        } finally {
            decoder.recycle()
        }
    }

    /** 原分辨率解码一块区域（不缩放）；内存不够时退回 RGB_565 再试一次，仍不行就跳过本区域 */
    private fun decodeRegion(decoder: BitmapRegionDecoder, rect: Rect): String? {
        val bmp = decodeRect(decoder, rect, Bitmap.Config.ARGB_8888)
            ?: decodeRect(decoder, rect, Bitmap.Config.RGB_565)
            ?: return null
        return try {
            decodeBitmap(bmp)
        } finally {
            bmp.recycle()
        }
    }

    private fun decodeRect(
        decoder: BitmapRegionDecoder,
        rect: Rect,
        config: Bitmap.Config,
    ): Bitmap? = try {
        decoder.decodeRegion(rect, BitmapFactory.Options().apply { inPreferredConfig = config })
    } catch (e: Throwable) {
        null  // OOM 等异常由调用方降级处理
    }

    /**
     * 单张位图依次尝试三种二值化组合：
     * 局部阈值（常规）、反色（深色主题/夜景下的二维码）、全局直方图（拍屏幕的摩尔纹、反光更稳）。
     */
    private fun decodeBitmap(bmp: Bitmap): String? {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return null
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        val source = RGBLuminanceSource(w, h, pixels)
        return readQr(source, true)
            ?: readQr(source.invert(), true)
            ?: readQr(source, false)
    }

    private fun readQr(source: LuminanceSource, hybrid: Boolean): String? {
        val bitmap = BinaryBitmap(
            if (hybrid) HybridBinarizer(source) else GlobalHistogramBinarizer(source),
        )
        return try {
            MultiFormatReader().apply { setHints(DECODE_HINTS) }.decodeWithState(bitmap).text
        } catch (e: Throwable) {
            null
        }
    }

    // ---------- 授权确认 ----------

    private fun onQrContent(raw: String) {
        val key = extractKey(raw)
        if (key.isNullOrEmpty()) {
            fail(getString(R.string.scan_invalid_code))
            return
        }
        // 刚被官方二次安全校验拦过：冷却期内不再请求授权接口，避免把风控等级越撞越高
        val remain = Prefs.qrRiskBlockUntil - System.currentTimeMillis()
        if (remain > 0) {
            fail(getString(R.string.scan_verify_wait, ((remain + 59_999) / 60_000).toString()))
            return
        }
        pendingKey = key
        pendingTrace = extractTraceId(raw)
        retry.isEnabled = false
        showStatus(getString(R.string.scan_processing), canRetry = false)
        loading.show()
        // 1) 扫码上报：对方二维码变成「已扫码待确认」，同时拿到对方平台名
        Api.qrAuthStep(pendingKey, pendingTrace, Api.QR_TYPE_SCAN) { r ->
            if (isFinishing || isDestroyed) return@qrAuthStep
            val e = r.exceptionOrNull()
            if (e != null) {
                if (onVerifyRequired(e)) return@qrAuthStep
                fail(readableError(e))
                return@qrAuthStep
            }
            val json = r.getOrThrow()
            val code = json.optInt("code", 200)
            if (code == 200) askConfirm(json.optString("platform")) else failForCode(code)
        }
    }

    /** 2) 本机确认（官方在这一步弹授权页）：同意走 type=2 真正授权，取消走 type=3 */
    private fun askConfirm(platform: String) {
        loading.hide()
        showStatus(getString(R.string.scan_wait_confirm), canRetry = false)
        val device = platform.trim().ifEmpty { getString(R.string.scan_auth_unknown_device) }
        confirmDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.scan_auth_title)
            .setMessage(getString(R.string.scan_auth_message, device))
            .setCancelable(false)
            .setPositiveButton(R.string.scan_auth_ok) { _, _ -> authorize(Api.QR_TYPE_AGREE) }
            .setNegativeButton(R.string.scan_auth_cancel) { _, _ -> authorize(Api.QR_TYPE_REJECT) }
            .show()
            .also { ThemeAccent.applyDialog(it, this) }
    }

    private fun authorize(type: Int) {
        // 点任一按钮后弹窗自动消失，这里只清引用，避免 onDestroy 重复 dismiss
        confirmDialog = null
        loading.show()
        showStatus(getString(R.string.scan_processing), canRetry = false)
        Api.qrAuthStep(pendingKey, pendingTrace, type) { r ->
            if (isFinishing || isDestroyed) return@qrAuthStep
            val e = r.exceptionOrNull()
            if (e != null) {
                if (onVerifyRequired(e)) return@qrAuthStep
                fail(readableError(e))
                return@qrAuthStep
            }
            val code = r.getOrThrow().optInt("code", 200)
            when {
                // 拒绝授权是用户的主动选择，服务端不管回什么状态都按「已取消」收尾
                type == Api.QR_TYPE_REJECT -> onRejected()
                code == 200 -> onConfirmSuccess()
                else -> failForCode(code)
            }
        }
    }

    /** 二维码过期 / 本机掉线 / 二维码不可用等统一处理 */
    private fun failForCode(code: Int) {
        when (code) {
            800 -> fail(getString(R.string.scan_expired))
            301 -> showNeedLogin()
            400 -> fail(getString(R.string.scan_invalid_code))
            else -> fail(getString(R.string.scan_confirm_failed, code.toString()))
        }
    }

    /** 用户点了「取消」：服务端拒绝本次授权，对方不会登录 */
    private fun onRejected() {
        loading.hide()
        pendingKey = ""
        pendingTrace = ""
        showStatus(getString(R.string.scan_auth_cancelled), canRetry = true)
        retry.isEnabled = true
    }

    /**
     * 二维码内容可能是 `https://music.163.com/login?codekey=xxx` 之类的链接，
     * 也可能只有一串 unikey；两种都兼容。
     */
    private fun extractKey(raw: String): String? {
        val text = raw.trim()
        Regex("[?&#]codekey=([A-Za-z0-9-]+)").find(text)?.let { return it.groupValues[1] }
        Regex("codekey/([A-Za-z0-9-]+)").find(text)?.let { return it.groupValues[1] }
        if (text.length in 32..512 && text.all { it.isLetterOrDigit() || it == '-' }) return text
        return null
    }

    /** 官方会把二维码里的 login_traceId 作为 clientTraceId 回传给确认接口；没有则为空 */
    private fun extractTraceId(raw: String): String =
        Regex("[?&#]login_traceId=([A-Za-z0-9-]+)").find(raw)?.groupValues?.get(1) ?: ""

    private fun onConfirmSuccess() {
        loading.hide()
        showStatus(getString(R.string.scan_confirm_success), canRetry = false)
        retry.visibility = View.GONE
        Toast.makeText(this, R.string.scan_confirm_success, Toast.LENGTH_SHORT).show()
        handler.postDelayed({ if (!isFinishing && !isDestroyed) finish() }, 900)
    }

    private fun fail(message: String) {
        loading.hide()
        showStatus(message, canRetry = true)
        retry.isEnabled = true
    }

    private fun showStatus(text: String, canRetry: Boolean) {
        status.text = text
        retry.visibility = if (canRetry) View.VISIBLE else View.GONE
        if (canRetry) retry.text = getString(R.string.scan_retry)
    }

    /**
     * 8810/8821 是账号维度的二次安全校验（官方 k3 里单独分支交给登录错误处理，与通道无关）：
     * 换通道无用，继续连撞只会让风控等级更高，所以这里记冷却时间并给出可操作的提示。
     * @return true 表示已按安全校验处理（调用方直接结束流程）
     */
    private fun onVerifyRequired(e: Throwable): Boolean {
        val code = (e as? ApiException)?.code ?: return false
        if (code != 8810 && code != 8821) return false
        Prefs.qrRiskBlockUntil = System.currentTimeMillis() + RISK_COOLDOWN_MS
        fail(getString(R.string.scan_verify_required, code.toString()))
        return true
    }

    /** 服务端文案原样展示，同时带上错误码，便于定位是风控(8810/8821/-460)还是参数问题 */
    private fun readableError(e: Throwable): String {
        val code = (e as? ApiException)?.code
        if (code != null && isRiskCode(code)) {
            return getString(R.string.scan_risk_blocked, code.toString())
        }
        val msg = e.message?.trim()
        if (msg.isNullOrEmpty() || msg.equals("null", true)) {
            return getString(R.string.scan_failed, code?.toString() ?: "-")
        }
        return if (code != null) {
            getString(R.string.scan_failed_code, msg, code.toString())
        } else {
            getString(R.string.scan_failed, msg)
        }
    }

    /** 官方风控类错误码：10001~10004（登录风控）、8810/8821（二次安全校验）、-460/-462（签名/IP 风控） */
    private fun isRiskCode(code: Int): Boolean =
        code in 10001..10004 || code == 8810 || code == 8821 || code == -460 || code == -462
}
