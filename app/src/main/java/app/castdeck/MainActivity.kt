package app.castdeck

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.*

class MainActivity : Activity() {
    private lateinit var mic: CheckBox
    private lateinit var cam: CheckBox

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        mic = CheckBox(this).apply { text = "Record microphone"; isChecked = true }
        cam = CheckBox(this).apply { text = "Floating front camera" }
        val start = Button(this).apply { text = "Start recording"; setOnClickListener { begin() } }
        val stop = Button(this).apply {
            text = "Stop"
            setOnClickListener {
                if (RecordService.running) {
                    startService(Intent(this@MainActivity, RecordService::class.java).setAction(RecordService.STOP))
                }
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
            listOf(mic, cam, start, stop).forEach { addView(it) }
        })
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun begin() {
        if (RecordService.running) return
        val need = mutableListOf<String>()
        if (mic.isChecked && !granted(Manifest.permission.RECORD_AUDIO)) need += Manifest.permission.RECORD_AUDIO
        if (cam.isChecked && !granted(Manifest.permission.CAMERA)) need += Manifest.permission.CAMERA
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) {
            need += Manifest.permission.POST_NOTIFICATIONS
        }
        if (need.isNotEmpty()) {
            requestPermissions(need.toTypedArray(), 1)
            Toast.makeText(this, "Allow access, then tap Start again", Toast.LENGTH_LONG).show()
            // If only notifications were refused, carry on
            if (need != listOf(Manifest.permission.POST_NOTIFICATIONS)) return
        }
        if (cam.isChecked && !Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        val manager = getSystemService(MediaProjectionManager::class.java)
        startActivityForResult(manager.createScreenCaptureIntent(), 2)
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request != 2 || result != RESULT_OK || data == null) return
        startForegroundService(Intent(this, RecordService::class.java)
            .putExtra("code", result)
            .putExtra("data", data)
            .putExtra("mic", mic.isChecked)
            .putExtra("cam", cam.isChecked))
        moveTaskToBack(true)
    }
}
