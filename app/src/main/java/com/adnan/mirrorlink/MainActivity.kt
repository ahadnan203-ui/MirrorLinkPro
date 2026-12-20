package com.adnan.mirrorlink

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.widget.*
import java.net.DatagramPacket
import java.net.DatagramSocket

class MainActivity : Activity() {
    private val REQ_SCREEN = 1001
    private val REQ_CAM = 1002
    private lateinit var myPinEt: EditText
    private lateinit var targetIpEt: EditText
    private lateinit var targetPinEt: EditText
    private lateinit var statusTv: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1003)
        }
        val prefs = getSharedPreferences("mirror_prefs", Context.MODE_PRIVATE)
        val root = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#090D16")) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 44, 40, 40) }
        root.addView(col)

        col.addView(tv("MirrorLink Pro v2.0", 26f, "#38BDF8", true))
        col.addView(tv("অটো-কানেক্ট • লাইভ স্ক্রিন ও ক্যামেরা • 720p", 13f, "#94A3B8"))
        statusTv = tv("", 14f, "#10B981").apply { setPadding(0, 12, 0, 18) }
        col.addView(statusTv)

        val ip = CastService.findBestLocalIp()
        col.addView(card().apply {
            addView(tv("১. Sender মোড (ফোন ২ — শেয়ার)", 16f, "#FFFFFF", true))
            addView(tv("Wi-Fi / Hotspot IP: $ip", 14f, "#60A5FA").apply { setPadding(0, 6, 0, 10) })
            addView(tv("সিকিউরিটি PIN (৪ সংখ্যা):", 12f, "#94A3B8"))
            myPinEt = input(prefs.getString("my_pin", "2580") ?: "2580", true)
            addView(myPinEt)
            addView(btn("ক্যামেরা স্ট্রিম শুরু করো (১-বার পারমিশন)", "#0284C7") {
                savePin()
                if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
                    requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAM)
                else startCamService()
            })
            addView(btn("স্ক্রিন কাস্ট শুরু করো", "#2563EB") {
                savePin()
                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                @Suppress("DEPRECATION") startActivityForResult(mpm.createScreenCaptureIntent(), REQ_SCREEN)
            })
            addView(btn("স্ট্রিমিং বন্ধ করো", "#7F1D1D") {
                startService(Intent(this@MainActivity, CastService::class.java).setAction(CastService.ACTION_STOP))
                updateStatus()
            })
        })

        col.addView(card().apply {
            addView(tv("২. Viewer মোড (মেইন ফোন — লাইভ দেখো)", 16f, "#FFFFFF", true))
            addView(btn("⚡ অটো খুঁজে কানেক্ট করো (IP লাগবে না!)", "#059669") { autoFindAndConnect() })
            addView(tv("অথবা ম্যানুয়াল IP:", 12f, "#94A3B8").apply { setPadding(0, 8, 0, 0) })
            targetIpEt = input(prefs.getString("target_ip", "192.168.") ?: "192.168.", false)
            addView(targetIpEt)
            addView(tv("অন্য ফোনের PIN:", 12f, "#94A3B8"))
            targetPinEt = input(prefs.getString("target_pin", "2580") ?: "2580", true)
            addView(targetPinEt)
            addView(btn("লাইভ ভিউ কানেক্ট করো", "#1E40AF") {
                openViewer(targetIpEt.text.toString().trim(), targetPinEt.text.toString().trim())
            })
        })
        col.addView(tv("ব্রাউজারে দেখতে: http://$ip:8080/status?pin=${myPinEt.text}", 12f, "#64748B"))
        setContentView(root); updateStatus()
    }

    private fun autoFindAndConnect() {
        val pin = targetPinEt.text.toString().trim().ifEmpty { "2580" }
        statusTv.text = "🔍 একই Wi-Fi/Hotspot-এ দ্বিতীয় ফোন খোঁজা হচ্ছে..."
        Thread {
            var foundIp: String? = null
            try {
                DatagramSocket(CastService.DISCOVERY_PORT).use { ds ->
                    ds.soTimeout = 4000
                    val buf = ByteArray(256)
                    val pkt = DatagramPacket(buf, buf.size)
                    ds.receive(pkt)
                    val msg = String(pkt.data, 0, pkt.length)
                    if (msg.startsWith("MIRRORLINK|")) {
                        val parts = msg.split("|")
                        foundIp = parts.getOrNull(1)?.takeIf { it.startsWith("192.") || it.startsWith("10.") } ?: pkt.address.hostAddress
                    }
                }
            } catch (_: Exception) {}
            runOnUiThread {
                if (foundIp != null) {
                    targetIpEt.setText(foundIp)
                    Toast.makeText(this, "পাওয়া গেছে: $foundIp", Toast.LENGTH_SHORT).show()
                    openViewer(foundIp!!, pin)
                } else {
                    updateStatus()
                    Toast.makeText(this, "কোনো Sender পাওয়া যায়নি! দ্বিতীয় ফোনে স্ট্রিমিং চালু আছে ও Hotspot ঠিক আছে কি না দেখো।", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun openViewer(ip: String, pin: String) {
        getSharedPreferences("mirror_prefs", Context.MODE_PRIVATE).edit()
            .putString("target_ip", ip).putString("target_pin", pin).apply()
        startActivity(Intent(this, ViewerActivity::class.java).putExtra("ip", ip).putExtra("pin", pin))
    }

    override fun onResume() { super.onResume(); updateStatus() }
    private fun savePin() {
        val p = myPinEt.text.toString().trim().ifEmpty { "2580" }
        getSharedPreferences("mirror_prefs", Context.MODE_PRIVATE).edit().putString("my_pin", p).apply()
    }
    private fun startCamService() {
        val p = myPinEt.text.toString().trim().ifEmpty { "2580" }
        val i = Intent(this, CastService::class.java).setAction(CastService.ACTION_START_CAMERA).putExtra("pin", p)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
        updateStatus()
    }
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SCREEN && resultCode == RESULT_OK && data != null) {
            val p = myPinEt.text.toString().trim().ifEmpty { "2580" }
            val i = Intent(this, CastService::class.java).setAction(CastService.ACTION_START_SCREEN)
                .putExtra("resultCode", resultCode).putExtra("data", data).putExtra("pin", p)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
            updateStatus()
        }
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == REQ_CAM && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) startCamService()
    }
    private fun updateStatus() {
        statusTv.text = if (CastService.isRunning) "● LIVE চালু আছে (${CastService.currentMode.uppercase()} • IP: ${CastService.findBestLocalIp()})" else "● স্ট্যান্ডবাই — রেডি"
    }
    private fun tv(t: String, s: Float, c: String, b: Boolean = false) = TextView(this).apply {
        text = t; textSize = s; setTextColor(Color.parseColor(c)); if (b) paint.isFakeBoldText = true
    }
    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(30, 26, 30, 26)
        background = GradientDrawable().apply { setColor(Color.parseColor("#111827")); cornerRadius = 26f; setStroke(2, Color.parseColor("#1E293B")) }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = 24 }
    }
    private fun input(valStr: String, num: Boolean) = EditText(this).apply {
        setText(valStr); setTextColor(Color.WHITE); textSize = 15f
        inputType = if (num) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT
        background = GradientDrawable().apply { setColor(Color.parseColor("#0F172A")); cornerRadius = 14f; setStroke(2, Color.parseColor("#334155")) }
        setPadding(22, 16, 22, 16)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = 6; bottomMargin = 14 }
    }
    private fun btn(t: String, bg: String, onClick: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; textSize = 13.5f; setTextColor(Color.WHITE)
        background = GradientDrawable().apply { setColor(Color.parseColor(bg)); cornerRadius = 16f }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = 12 }
        setOnClickListener { onClick() }
    }
}
