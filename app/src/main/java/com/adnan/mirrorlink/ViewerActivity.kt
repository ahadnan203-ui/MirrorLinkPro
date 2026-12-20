package com.adnan.mirrorlink

import android.app.Activity
import android.content.ContentValues
import android.graphics.*
import android.os.*
import android.provider.MediaStore
import android.view.Gravity
import android.widget.*
import org.json.JSONObject
import java.io.*
import java.net.HttpURLConnection
import java.net.URL

class ViewerActivity : Activity() {
    private lateinit var imgView: ImageView
    private lateinit var infoTv: TextView
    @Volatile private var active = true
    @Volatile private var lastBmp: Bitmap? = null
    private lateinit var ip: String
    private lateinit var pin: String

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ip = intent.getStringExtra("ip") ?: ""
        pin = intent.getStringExtra("pin") ?: "1234"

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#090D16"))
        }
        infoTv = TextView(this).apply {
            text = "কানেক্ট হচ্ছে... $ip"
            textSize = 14f
            setTextColor(Color.parseColor("#38BDF8"))
            setPadding(24, 24, 24, 16)
            setBackgroundColor(Color.parseColor("#111827"))
        }
        root.addView(infoTv)

        imgView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            setBackgroundColor(Color.BLACK)
        }
        root.addView(imgView)

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(16, 18, 16, 22)
            setBackgroundColor(Color.parseColor("#111827"))
        }
        bar.addView(ctlBtn("ক্যামেরা সুইচ") { sendCmd("flip") })
        bar.addView(ctlBtn("ফ্ল্যাশ") { sendCmd("torch") })
        bar.addView(ctlBtn("স্ক্রিনশট") { saveShot() })
        bar.addView(ctlBtn("বন্ধ", "#7F1D1D") { finish() })
        root.addView(bar)
        setContentView(root)

        startStream()
        startStatusPoll()
    }

    private fun startStream() {
        Thread {
            while (active) {
                try {
                    val conn = URL("http://$ip:8080/snapshot?pin=$pin").openConnection() as HttpURLConnection
                    conn.connectTimeout = 2500; conn.readTimeout = 2500
                    if (conn.responseCode == 401) {
                        runOnUiThread { infoTv.text = "PIN ভুল হয়েছে!" }
                        break
                    }
                    if (conn.responseCode == 200) {
                        val bmp = BitmapFactory.decodeStream(BufferedInputStream(conn.inputStream))
                        if (bmp != null) {
                            lastBmp = bmp
                            runOnUiThread { imgView.setImageBitmap(bmp) }
                        }
                    }
                    conn.disconnect()
                } catch (_: Exception) {
                    runOnUiThread { infoTv.text = "পুনরায় কানেক্ট হচ্ছে... ($ip)" }
                    Thread.sleep(600)
                }
                Thread.sleep(85)
            }
        }.start()
    }

    private fun startStatusPoll() {
        Thread {
            while (active) {
                try {
                    val conn = URL("http://$ip:8080/status?pin=$pin").openConnection() as HttpURLConnection
                    conn.connectTimeout = 2000; conn.readTimeout = 2000
                    if (conn.responseCode == 200) {
                        val txt = conn.inputStream.bufferedReader().readText()
                        val o = JSONObject(txt)
                        val mode = if (o.optString("mode") == "camera") "ক্যামেরা" else "স্ক্রিন"
                        val bat = o.optInt("bat", -1)
                        val torch = if (o.optBoolean("torch")) " | টর্চ ON" else ""
                        runOnUiThread { infoTv.text = "LIVE • $mode • ব্যাটারি: $bat%$torch" }
                    }
                    conn.disconnect()
                } catch (_: Exception) {}
                Thread.sleep(3000)
            }
        }.start()
    }

    private fun sendCmd(action: String) {
        Thread {
            try {
                val c = URL("http://$ip:8080/cmd?pin=$pin&action=$action").openConnection() as HttpURLConnection
                c.connectTimeout = 2000; c.readTimeout = 2000
                c.responseCode; c.disconnect()
            } catch (_: Exception) {}
        }.start()
    }

    private fun saveShot() {
        val bmp = lastBmp ?: return toast("এখনো কোনো ফ্রেম আসেনি!")
        try {
            val name = "MirrorLink_${System.currentTimeMillis()}.jpg"
            val vals = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MirrorLink")
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, vals)
            if (uri != null) {
                contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                toast("স্ক্রিনশট সেভ হয়েছে: Pictures/MirrorLink")
            }
        } catch (e: Exception) { toast("সেভ করা যায়নি: ${e.message}") }
    }

    private fun ctlBtn(txt: String, bg: String = "#1E293B", onClick: () -> Unit) = Button(this).apply {
        text = txt; isAllCaps = false; textSize = 12f
        setBackgroundColor(Color.parseColor(bg)); setTextColor(Color.WHITE)
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lp.setMargins(6, 0, 6, 0); layoutParams = lp
        setOnClickListener { onClick() }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
    override fun onDestroy() { active = false; super.onDestroy() }
}
