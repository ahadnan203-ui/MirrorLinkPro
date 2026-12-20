package com.adnan.mirrorlink

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.widget.*
import java.net.Inet4Address
import java.net.NetworkInterface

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

        col.addView(tv("MirrorLink Pro", 28f, "#38BDF8", true))
        col.addView(tv("একই Wi-Fi-তে লাইভ স্ক্রিন কাস্ট ও ক্যামেরা", 13f, "#94A3B8"))
        statusTv = tv("", 14f, "#10B981").apply { setPadding(0, 14, 0, 20) }
        col.addView(statusTv)

        val ip = getLocalIp()
        val senderCard = card().apply {
            addView(tv("১. Sender মোড (এই ফোন শেয়ার করো)", 17f, "#FFFFFF", true))
            addView(tv("এই ফোনের Wi-Fi IP: $ip", 14f, "#60A5FA").apply { setPadding(0, 8, 0, 12) })
            addView(tv("সিকিউরিটি PIN (৪ সংখ্যা):", 12f, "#94A3B8"))
            myPinEt = input(prefs.getString("my_pin", "2580") ?: "2580", true)
            addView(myPinEt)
            addView(btn("স্ক্রিন কাস্ট শুরু করো", "#2563EB") {
                savePin()
                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                @Suppress("DEPRECATION") startActivityForResult(mpm.createScreenCaptureIntent(), REQ_SCREEN)
            })
            addView(btn("ক্যামেরা স্ট্রিম শুরু করো", "#0284C7") {
                savePin()
                if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAM)
                } else startCamService()
            })
            addView(btn("স্ট্রিমিং বন্ধ করো", "#7F1D1D") {
                startService(Intent(this@MainActivity, CastService::class.java).setAction(CastService.ACTION_STOP))
                updateStatus()
            })
        }
        col.addView(senderCard)

        val viewerCard = card().apply {
            addView(tv("২. Viewer মোড (অন্য ফোন লাইভ দেখো)", 17f, "#FFFFFF", true))
            addView(tv("অন্য ফোনের IP:", 12f, "#94A3B8").apply { setPadding(0, 12, 0, 0) })
            targetIpEt = input(prefs.getString("target_ip", "192.168.") ?: "192.168.", false)
            addView(targetIpEt)
            addView(tv("অন্য ফোনের PIN:", 12f, "#94A3B8"))
            targetPinEt = input(prefs.getString("target_pin", "2580") ?: "2580", true)
            addView(targetPinEt)
            addView(btn("লাইভ ভিউ কানেক্ট করো", "#059669") {
                val tip = targetIpEt.text.toString().trim()
                val tpin = targetPinEt.text.toString().trim()
                prefs.edit().putString("target_ip", tip).putString("target_pin", tpin).apply()
                startActivity(Intent(this@MainActivity, ViewerActivity::class.java).putExtra("ip", tip).putExtra("pin", tpin))
            })
        }
        col.addView(viewerCard)

        col.addView(tv("টিপস: যেকোনো ব্রাউজারে দেখতে → http://$ip:8080/?pin=${myPinEt.text}", 12f, "#64748B"))
        setContentView(root)
        updateStatus()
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
            val i = Intent(this, CastService::class.java)
                .setAction(CastService.ACTION_START_SCREEN)
                .putExtra("resultCode", resultCode).putExtra("data", data).putExtra("pin", p)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
            updateStatus()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == REQ_CAM && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startCamService()
        }
    }

    private fun updateStatus() {
        statusTv.text = if (CastService.isRunning) "● LIVE চালু আছে (${CastService.currentMode.uppercase()} • PIN: ${CastService.currentPin})" else "● স্ট্যান্ডবাই — রেডি"
    }

    private fun getLocalIp(): String {
        try {
            val en = NetworkInterface.getNetworkInterfaces()
            while (en.hasMoreElements()) {
                val intf = en.nextElement()
                val addrs = intf.inetAddresses
                while (addrs.hasMoreElements()) {
                    val a = addrs.nextElement()
                    if (!a.isLoopbackAddress && a is Inet4Address) return a.hostAddress ?: "0.0.0.0"
                }
            }
        } catch (_: Exception) {}
        return "0.0.0.0"
    }

    private fun tv(t: String, s: Float, c: String, b: Boolean = false) = TextView(this).apply {
        text = t; textSize = s; setTextColor(Color.parseColor(c)); if (b) paint.isFakeBoldText = true
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(32, 28, 32, 28)
        background = GradientDrawable().apply { setColor(Color.parseColor("#111827")); cornerRadius = 28f; setStroke(2, Color.parseColor("#1E293B")) }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = 28 }
    }

    private fun input(valStr: String, num: Boolean) = EditText(this).apply {
        setText(valStr); setTextColor(Color.WHITE); textSize = 15f
        inputType = if (num) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT
        background = GradientDrawable().apply { setColor(Color.parseColor("#0F172A")); cornerRadius = 16f; setStroke(2, Color.parseColor("#334155")) }
        setPadding(24, 18, 24, 18)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = 8; bottomMargin = 16 }
    }

    private fun btn(t: String, bg: String, onClick: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; textSize = 14f; setTextColor(Color.WHITE)
        background = GradientDrawable().apply { setColor(Color.parseColor(bg)); cornerRadius = 18f }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = 14 }
        setOnClickListener { onClick() }
    }
}
