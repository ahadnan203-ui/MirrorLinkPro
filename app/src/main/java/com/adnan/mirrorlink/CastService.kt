package com.adnan.mirrorlink

import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.*
import android.hardware.camera2.*
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.util.DisplayMetrics
import android.view.WindowManager
import java.io.*
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

class CastService : Service() {
    companion object {
        const val ACTION_START_SCREEN = "START_SCREEN"
        const val ACTION_START_CAMERA = "START_CAMERA"
        const val ACTION_STOP = "STOP"
        const val PORT = 8080
        @Volatile var isRunning = false
        @Volatile var currentMode = "idle"
        @Volatile var currentPin = "1234"
    }

    private val latestJpeg = AtomicReference<ByteArray?>(null)
    private var serverSocket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var camDevice: CameraDevice? = null
    private var camSession: CameraCaptureSession? = null
    private var useFront = false
    private var torchOn = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        bgThread = HandlerThread("MirrorBg").apply { start() }
        bgHandler = Handler(bgThread!!.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_START_SCREEN -> {
                currentPin = intent.getStringExtra("pin") ?: "1234"
                val code = intent.getIntExtra("resultCode", Activity.RESULT_CANCELED)
                val data = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra("data", Intent::class.java)
                } else {
                    @Suppress("DEPRECATION") intent.getParcelableExtra("data")
                }
                if (data != null) {
                    startFg("স্ক্রিন কাস্ট চালু আছে (PIN: $currentPin)", true)
                    currentMode = "screen"
                    isRunning = true
                    stopCamera()
                    startHttpServer()
                    startScreenCapture(code, data)
                }
            }
            ACTION_START_CAMERA -> {
                currentPin = intent.getStringExtra("pin") ?: "1234"
                startFg("ক্যামেরা স্ট্রিম চালু আছে (PIN: $currentPin)", false)
                currentMode = "camera"
                isRunning = true
                stopScreen()
                startHttpServer()
                openCamera()
            }
        }
        return START_NOT_STICKY
    }

    private fun startFg(text: String, isScreen: Boolean) {
        val chId = "mirrorlink_ch"
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(chId, "MirrorLink Live", NotificationManager.IMPORTANCE_LOW))
        }
        val stopPi = PendingIntent.getService(
            this, 1, Intent(this, CastService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, chId)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }.setContentTitle("MirrorLink Pro LIVE")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_launcher)
            .setOngoing(true)
            .addAction(0, "বন্ধ করো", stopPi)
            .build()
        if (Build.VERSION.SDK_INT >= 30) {
            val t = if (isScreen) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            startForeground(101, n, t)
        } else {
            startForeground(101, n)
        }
    }

    private fun startScreenCapture(resultCode: Int, data: Intent) {
        stopScreen()
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = mpm.getMediaProjection(resultCode, data)
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, bgHandler)

        val dm = DisplayMetrics()
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(dm)
        val scale = (720f / dm.widthPixels.coerceAtLeast(1)).coerceAtMost(1f)
        val w = (dm.widthPixels * scale).toInt().coerceAtLeast(360) and 0xFFFE
        val h = (dm.heightPixels * scale).toInt().coerceAtLeast(640) and 0xFFFE

        imageReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        var lastTs = 0L
        imageReader?.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = SystemClock.uptimeMillis()
                if (now - lastTs < 65L) return@setOnImageAvailableListener
                lastTs = now
                val plane = img.planes[0]
                val buf = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPad = rowStride - pixelStride * w
                val bmp = Bitmap.createBitmap(w + rowPad / pixelStride, h, Bitmap.Config.ARGB_8888)
                bmp.copyPixelsFromBuffer(buf)
                val outBmp = if (rowPad > 0) Bitmap.createBitmap(bmp, 0, 0, w, h) else bmp
                val baos = ByteArrayOutputStream()
                outBmp.compress(Bitmap.CompressFormat.JPEG, 64, baos)
                latestJpeg.set(baos.toByteArray())
                if (outBmp !== bmp) outBmp.recycle()
                bmp.recycle()
            } finally { img.close() }
        }, bgHandler)

        virtualDisplay = projection?.createVirtualDisplay(
            "MirrorLink", w, h, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface, null, bgHandler
        )
    }

    @SuppressLint("MissingPermission")
    private fun openCamera() {
        stopCamera()
        val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val targetFacing = if (useFront) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        val camId = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == targetFacing
        } ?: cm.cameraIdList.firstOrNull() ?: return

        imageReader = ImageReader.newInstance(720, 1280, ImageFormat.JPEG, 2)
        var lastTs = 0L
        imageReader?.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = SystemClock.uptimeMillis()
                if (now - lastTs < 75L) return@setOnImageAvailableListener
                lastTs = now
                val buf = img.planes[0].buffer
                val bytes = ByteArray(buf.remaining())
                buf.get(bytes)
                latestJpeg.set(bytes)
            } finally { img.close() }
        }, bgHandler)

        cm.openCamera(camId, object : CameraDevice.StateCallback() {
            override fun onOpened(dev: CameraDevice) {
                camDevice = dev
                val surf = imageReader?.surface ?: return
                @Suppress("DEPRECATION")
                dev.createCaptureSession(listOf(surf), object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        camSession = s
                        applyCameraRequest(dev, s, surf)
                    }
                    override fun onConfigureFailed(s: CameraCaptureSession) {}
                }, bgHandler)
            }
            override fun onDisconnected(dev: CameraDevice) { dev.close() }
            override fun onError(dev: CameraDevice, error: Int) { dev.close() }
        }, bgHandler)
    }

    private fun applyCameraRequest(dev: CameraDevice, s: CameraCaptureSession, surf: android.view.Surface) {
        val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(surf)
            set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
            set(CaptureRequest.JPEG_QUALITY, 65.toByte())
            set(CaptureRequest.FLASH_MODE, if (!useFront && torchOn) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
        }
        s.setRepeatingRequest(req.build(), null, bgHandler)
    }

    private fun startHttpServer() {
        if (serverSocket != null) return
        pool.execute {
            try {
                serverSocket = ServerSocket(PORT)
                while (isRunning) {
                    val sock = serverSocket?.accept() ?: break
                    pool.execute { handleClient(sock) }
                }
            } catch (_: Exception) {}
        }
    }

    private fun handleClient(sock: Socket) {
        try {
            sock.soTimeout = 10000
            val br = BufferedReader(InputStreamReader(sock.getInputStream()))
            val reqLine = br.readLine() ?: return
            val pathFull = reqLine.split(" ").getOrNull(1) ?: "/"
            val path = pathFull.substringBefore("?")
            val query = pathFull.substringAfter("?", "")
            val params = query.split("&").mapNotNull {
                val p = it.split("="); if (p.size == 2) p[0] to p[1] else null
            }.toMap()

            val os = BufferedOutputStream(sock.getOutputStream())
            if (params["pin"] != currentPin) {
                os.write("HTTP/1.1 401 Unauthorized\r\nContent-Type: text/plain\r\n\r\nWrong PIN".toByteArray())
                os.flush(); return
            }
            when (path) {
                "/status" -> {
                    val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                    val bat = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                    val json = """{"ok":true,"mode":"$currentMode","front":$useFront,"torch":$torchOn,"bat":$bat}"""
                    os.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n$json".toByteArray())
                    os.flush()
                }
                "/cmd" -> {
                    when (params["action"]) {
                        "flip" -> if (currentMode == "camera") { useFront = !useFront; if (useFront) torchOn = false; openCamera() }
                        "torch" -> if (currentMode == "camera" && !useFront) {
                            torchOn = !torchOn
                            val d = camDevice; val s = camSession; val sf = imageReader?.surface
                            if (d != null && s != null && sf != null) applyCameraRequest(d, s, sf)
                        }
                    }
                    os.write("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\nOK".toByteArray())
                    os.flush()
                }
                "/snapshot" -> {
                    val f = latestJpeg.get()
                    if (f != null) {
                        os.write("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: ${f.size}\r\n\r\n".toByteArray())
                        os.write(f)
                    } else os.write("HTTP/1.1 503 Not Ready\r\n\r\n".toByteArray())
                    os.flush()
                }
                "/stream" -> {
                    os.write("HTTP/1.1 200 OK\r\nCache-Control: no-cache\r\nConnection: close\r\nContent-Type: multipart/x-mixed-replace; boundary=frame\r\n\r\n".toByteArray())
                    os.flush()
                    while (isRunning && !sock.isClosed) {
                        val f = latestJpeg.get()
                        if (f != null) {
                            os.write("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${f.size}\r\n\r\n".toByteArray())
                            os.write(f)
                            os.write("\r\n".toByteArray())
                            os.flush()
                        }
                        Thread.sleep(70)
                    }
                }
                else -> {
                    val html = """<!doctype html><html><body style="margin:0;background:#090d16;color:#fff;font-family:sans-serif;text-align:center"><h3 style="color:#38bdf8">MirrorLink Pro Live</h3><img src="/stream?pin=$currentPin" style="max-width:100%;max-height:85vh;border-radius:12px"/></body></html>"""
                    os.write("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n\r\n$html".toByteArray())
                    os.flush()
                }
            }
        } catch (_: Exception) {
        } finally { try { sock.close() } catch (_: Exception) {} }
    }

    private fun stopScreen() {
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        virtualDisplay = null; projection = null; imageReader = null
    }

    private fun stopCamera() {
        try { camSession?.close() } catch (_: Exception) {}
        try { camDevice?.close() } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        camSession = null; camDevice = null; imageReader = null
    }

    override fun onDestroy() {
        isRunning = false; currentMode = "idle"
        stopScreen(); stopCamera()
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        bgThread?.quitSafely()
        super.onDestroy()
    }
}
