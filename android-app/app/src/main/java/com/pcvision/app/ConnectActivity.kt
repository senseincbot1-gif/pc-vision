package com.pcvision.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

class ConnectActivity : AppCompatActivity() {

    private lateinit var etServer: TextInputEditText
    private lateinit var btnFindPc: MaterialButton
    private lateinit var tvScanStatus: TextView
    private lateinit var swVrMode: MaterialSwitch
    private lateinit var swFrontCam: MaterialSwitch
    private lateinit var swCinema: MaterialSwitch
    private lateinit var swGyro: MaterialSwitch
    private lateinit var swTrackpad: MaterialSwitch
    private lateinit var tvPermStatus: TextView

    private val prefs by lazy { getSharedPreferences("pcvision_prefs", MODE_PRIVATE) }
    private val scanExecutor = Executors.newSingleThreadExecutor()

    private val camPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            tvPermStatus.visibility = View.GONE
        } else {
            tvPermStatus.visibility = View.VISIBLE
            tvPermStatus.text = "Camera permission denied — launching without hand tracking."
        }
        openVision()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_connect)

        etServer = findViewById(R.id.etServer)
        btnFindPc = findViewById(R.id.btnFindPc)
        tvScanStatus = findViewById(R.id.tvScanStatus)
        swVrMode = findViewById(R.id.swVrMode)
        swFrontCam = findViewById(R.id.swFrontCam)
        swCinema = findViewById(R.id.swCinema)
        swGyro = findViewById(R.id.swGyro)
        swTrackpad = findViewById(R.id.swTrackpad)
        tvPermStatus = findViewById(R.id.tvPermStatus)
        val btnConnect: MaterialButton = findViewById(R.id.btnConnect)

        etServer.setText(prefs.getString("server", "192.168.43.100:8765"))
        swVrMode.isChecked = prefs.getBoolean("vr_mode", false)
        swFrontCam.isChecked = prefs.getBoolean("front_cam", true)
        swCinema.isChecked = prefs.getBoolean("cinema", false)
        swGyro.isChecked = prefs.getBoolean("gyro_enabled", true)
        swTrackpad.isChecked = prefs.getBoolean("trackpad_mode", true)

        btnFindPc.setOnClickListener { startAutoFind() }

        btnConnect.setOnClickListener {
            val server = etServer.text?.toString()?.trim().orEmpty()
            if (server.isEmpty()) {
                etServer.error = "Enter PC IP:Port or tap Find PC"
                return@setOnClickListener
            }

            prefs.edit()
                .putString("server", server)
                .putBoolean("vr_mode", swVrMode.isChecked)
                .putBoolean("front_cam", swFrontCam.isChecked)
                .putBoolean("cinema", swCinema.isChecked)
                .putBoolean("gyro_enabled", swGyro.isChecked)
                .putBoolean("trackpad_mode", swTrackpad.isChecked)
                .apply()

            val hasCam = ContextCompat.checkSelfPermission(
                this, Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED

            if (hasCam) {
                openVision()
            } else {
                camPermLauncher.launch(Manifest.permission.CAMERA)
            }
        }
    }

    private fun startAutoFind() {
        btnFindPc.isEnabled = false
        tvScanStatus.visibility = View.VISIBLE
        tvScanStatus.setTextColor(Color.parseColor("#94A3B8"))
        tvScanStatus.text = "Searching PC on hotspot / Wi-Fi..."

        scanExecutor.execute {
            val found = discoverViaUdp() ?: scanLocalSubnetsForPort8765()
            runOnUiThread {
                btnFindPc.isEnabled = true
                if (found != null) {
                    etServer.setText(found)
                    tvScanStatus.setTextColor(Color.parseColor("#22C55E"))
                    tvScanStatus.text = "Found PC at $found"
                    prefs.edit().putString("server", found).apply()
                } else {
                    tvScanStatus.setTextColor(Color.parseColor("#FBBF24"))
                    tvScanStatus.text = "PC not found. Make sure start_server.bat is running (run as Admin once for Windows Firewall)."
                }
            }
        }
    }

    private fun discoverViaUdp(): String? {
        var socket: DatagramSocket? = null
        return try {
            socket = DatagramSocket().apply {
                broadcast = true
                soTimeout = 1300
            }
            val probe = "PCVISION_DISCOVER".toByteArray(Charsets.UTF_8)
            val targets = HashSet<String>()
            targets.add("255.255.255.255")

            // Add subnet broadcast addresses for hotspot/Wi-Fi interfaces
            for (iface in getLocalIpv4Prefixes()) {
                targets.add("$iface.255")
            }

            for (addrStr in targets) {
                try {
                    val pkt = DatagramPacket(probe, probe.size, InetAddress.getByName(addrStr), 8766)
                    socket.send(pkt)
                } catch (_: Throwable) {
                }
            }

            val buf = ByteArray(1024)
            val resp = DatagramPacket(buf, buf.size)
            socket.receive(resp)
            val text = String(resp.data, 0, resp.length, Charsets.UTF_8)
            val json = JSONObject(text)
            if (json.optString("type") == "pc_vision_server") {
                val port = json.optInt("port", 8765)
                val senderIp = resp.address?.hostAddress ?: return null
                "$senderIp:$port"
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            try {
                socket?.close()
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Fallback when a phone hotspot drops UDP broadcast packets:
     * rapidly checks TCP port 8765 across the active /24 subnet(s).
     */
    private fun scanLocalSubnetsForPort8765(): String? {
        val prefixes = getLocalIpv4Prefixes()
        if (prefixes.isEmpty()) return null

        val found = AtomicReference<String?>(null)
        val pool = Executors.newFixedThreadPool(24)
        try {
            val futures = ArrayList<java.util.concurrent.Future<*>>()
            for (prefix in prefixes) {
                for (host in 1..254) {
                    val ip = "$prefix.$host"
                    futures.add(pool.submit {
                        if (found.get() != null) return@submit
                        try {
                            Socket().use { s ->
                                s.connect(InetSocketAddress(ip, 8765), 140)
                                found.compareAndSet(null, "$ip:8765")
                            }
                        } catch (_: Throwable) {
                        }
                    })
                }
            }
            for (f in futures) {
                if (found.get() != null) break
                try {
                    f.get()
                } catch (_: Throwable) {
                }
            }
        } finally {
            pool.shutdownNow()
        }
        return found.get()
    }

    private fun getLocalIpv4Prefixes(): List<String> {
        val prefixes = LinkedHashSet<String>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val ni = interfaces.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                val addrs = ni.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) {
                            val parts = ip.split(".")
                            if (parts.size == 4) {
                                prefixes.add("${parts[0]}.${parts[1]}.${parts[2]}")
                            }
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return prefixes.toList()
    }

    private fun openVision() {
        val intent = Intent(this, VisionActivity::class.java).apply {
            putExtra("server", etServer.text?.toString()?.trim().orEmpty())
            putExtra("vr_mode", swVrMode.isChecked)
            putExtra("front_cam", swFrontCam.isChecked)
            putExtra("cinema", swCinema.isChecked)
            putExtra("gyro_enabled", swGyro.isChecked)
            putExtra("trackpad_mode", swTrackpad.isChecked)
        }
        startActivity(intent)
    }

    override fun onDestroy() {
        scanExecutor.shutdownNow()
        super.onDestroy()
    }
}
