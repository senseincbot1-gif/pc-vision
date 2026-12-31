package com.pcvision.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText

class ConnectActivity : AppCompatActivity() {

    private lateinit var etServer: TextInputEditText
    private lateinit var swVrMode: MaterialSwitch
    private lateinit var swFrontCam: MaterialSwitch
    private lateinit var swCinema: MaterialSwitch
    private lateinit var tvPermStatus: TextView

    private val prefs by lazy { getSharedPreferences("pcvision_prefs", MODE_PRIVATE) }

    private val camPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            tvPermStatus.visibility = View.GONE
            openVision()
        } else {
            tvPermStatus.visibility = View.VISIBLE
            tvPermStatus.text = "Camera permission denied — launching without hand tracking."
            openVision()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_connect)

        etServer = findViewById(R.id.etServer)
        swVrMode = findViewById(R.id.swVrMode)
        swFrontCam = findViewById(R.id.swFrontCam)
        swCinema = findViewById(R.id.swCinema)
        tvPermStatus = findViewById(R.id.tvPermStatus)
        val btnConnect: MaterialButton = findViewById(R.id.btnConnect)

        etServer.setText(prefs.getString("server", "192.168.1.5:8765"))
        swVrMode.isChecked = prefs.getBoolean("vr_mode", false)
        swFrontCam.isChecked = prefs.getBoolean("front_cam", true)
        swCinema.isChecked = prefs.getBoolean("cinema", false)

        btnConnect.setOnClickListener {
            val server = etServer.text?.toString()?.trim().orEmpty()
            if (server.isEmpty()) {
                etServer.error = "Enter PC IP:Port"
                return@setOnClickListener
            }

            prefs.edit()
                .putString("server", server)
                .putBoolean("vr_mode", swVrMode.isChecked)
                .putBoolean("front_cam", swFrontCam.isChecked)
                .putBoolean("cinema", swCinema.isChecked)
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

    private fun openVision() {
        val intent = Intent(this, VisionActivity::class.java).apply {
            putExtra("server", etServer.text?.toString()?.trim().orEmpty())
            putExtra("vr_mode", swVrMode.isChecked)
            putExtra("front_cam", swFrontCam.isChecked)
            putExtra("cinema", swCinema.isChecked)
        }
        startActivity(intent)
    }
}
