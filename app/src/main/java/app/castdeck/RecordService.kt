package app.castdeck

import android.annotation.SuppressLint
import android.app.*
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.util.DisplayMetrics
import android.view.*
import android.widget.Toast

class RecordService : Service() {
    companion object {
        const val STOP = "stop"
        var running = false
    }

    private var projection: MediaProjection? = null
    private var recorder: MediaRecorder? = null
    private var display: VirtualDisplay? = null
    private var file: Uri? = null
    private var pfd: ParcelFileDescriptor? = null
    private var recording = false
    private var bubble: TextureView? = null
    private var camera: CameraDevice? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        if (intent == null || intent.action == STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY
        running = true
        val mic = intent.getBooleanExtra("mic", false)
        val cam = intent.getBooleanExtra("cam", false)
        try {
            goForeground(mic, cam)
            record(intent, mic)
            if (cam) showCamera()
        } catch (e: Exception) {
            Toast.makeText(this, "Could not record: ${e.message}", Toast.LENGTH_LONG).show()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun goForeground(mic: Boolean, cam: Boolean) {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("rec", "Recording", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0,
            Intent(this, RecordService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val note = Notification.Builder(this, "rec")
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("Castdeck is recording")
            .setContentText("Tap to stop")
            .setContentIntent(stop)
            .build()
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (Build.VERSION.SDK_INT >= 30) {
            if (mic) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (cam) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        startForeground(1, note, type)
    }

    @Suppress("DEPRECATION")
    private fun record(intent: Intent, mic: Boolean) {
        val data = intent.getParcelableExtra<Intent>("data")!!
        val p = getSystemService(MediaProjectionManager::class.java)
            .getMediaProjection(intent.getIntExtra("code", 0), data)!!
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() = stopSelf()
        }, main)

        val m = DisplayMetrics()
        getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(m)
        val scale = minOf(1f, 720f / minOf(m.widthPixels, m.heightPixels))
        val w = (m.widthPixels * scale).toInt() / 16 * 16
        val h = (m.heightPixels * scale).toInt() / 16 * 16

        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "castdeck-${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Castdeck")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        file = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)!!
        pfd = contentResolver.openFileDescriptor(file!!, "w")!!

        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
        recorder = r
        if (mic) r.setAudioSource(MediaRecorder.AudioSource.MIC)
        r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        r.setVideoSize(w, h)
        r.setVideoFrameRate(30)
        r.setVideoEncodingBitRate(6_000_000)
        if (mic) {
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(128_000)
            r.setAudioSamplingRate(44_100)
        }
        r.setOutputFile(pfd!!.fileDescriptor)
        r.prepare()
        display = p.createVirtualDisplay("castdeck", w, h, m.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null)
        r.start()
        recording = true
    }

    @SuppressLint("MissingPermission", "ClickableViewAccessibility")
    @Suppress("DEPRECATION")
    private fun showCamera() {
        val wm = getSystemService(WindowManager::class.java)
        val params = WindowManager.LayoutParams(330, 440,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START; x = 40; y = 160 }
        val view = TextureView(this)
        var dx = 0f
        var dy = 0f
        view.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_DOWN) {
                dx = e.rawX - params.x
                dy = e.rawY - params.y
            } else if (e.action == MotionEvent.ACTION_MOVE) {
                params.x = (e.rawX - dx).toInt()
                params.y = (e.rawY - dy).toInt()
                wm.updateViewLayout(view, params)
            }
            true
        }
        view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) {
                t.setDefaultBufferSize(640, 480)
                val surface = Surface(t)
                val manager = getSystemService(CameraManager::class.java)
                val front = manager.cameraIdList.firstOrNull {
                    manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) ==
                        CameraCharacteristics.LENS_FACING_FRONT
                } ?: return
                manager.openCamera(front, object : CameraDevice.StateCallback() {
                    override fun onOpened(c: CameraDevice) {
                        camera = c
                        c.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(s: CameraCaptureSession) {
                                val req = c.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                                req.addTarget(surface)
                                runCatching { s.setRepeatingRequest(req.build(), null, main) }
                            }
                            override fun onConfigureFailed(s: CameraCaptureSession) {}
                        }, main)
                    }
                    override fun onDisconnected(c: CameraDevice) = c.close()
                    override fun onError(c: CameraDevice, error: Int) = c.close()
                }, main)
            }
            override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(t: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(t: SurfaceTexture) {}
        }
        wm.addView(view, params)
        bubble = view
    }

    override fun onDestroy() {
        camera?.close()
        bubble?.let { getSystemService(WindowManager::class.java).removeView(it) }
        val saved = recording && runCatching { recorder?.stop() }.isSuccess
        recorder?.release()
        display?.release()
        projection?.stop()
        pfd?.close()
        file?.let {
            if (saved) {
                contentResolver.update(it, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
                Toast.makeText(this, "Saved to Movies/Castdeck", Toast.LENGTH_LONG).show()
            } else contentResolver.delete(it, null, null)
        }
        running = false
        super.onDestroy()
    }
}
