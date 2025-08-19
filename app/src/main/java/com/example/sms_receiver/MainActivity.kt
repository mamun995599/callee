package com.example.callee

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.Formatter
import android.widget.*
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    private lateinit var switchServer: Switch
    private lateinit var portInput: EditText
    private lateinit var statusText: TextView
    private lateinit var restartButton: Button
    private lateinit var simSelectionGroup: RadioGroup
    private lateinit var sharedPref: SharedPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        switchServer = findViewById(R.id.switchServer)
        portInput = findViewById(R.id.editPort)
        statusText = findViewById(R.id.textStatus)
        restartButton = findViewById(R.id.restartButton)
        simSelectionGroup = findViewById(R.id.simSelectionGroup)
        sharedPref = getSharedPreferences("callee_prefs", Context.MODE_PRIVATE)

        // Set default port to 8050
        portInput.setText("8050")

        // Load saved SIM selection
        loadSimSelection()

        // Request CALL_PHONE permission
        if (checkSelfPermission(Manifest.permission.CALL_PHONE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), 101)
        }

        // Request READ_PHONE_STATE permission
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), 103)
        }

        // Request notification permission on Android 13+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 102)
            }
        }

        switchServer.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                // Check CALL_PHONE permission
                if (checkSelfPermission(Manifest.permission.CALL_PHONE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    Toast.makeText(this, "❌ Phone permission required", Toast.LENGTH_SHORT).show()
                    switchServer.isChecked = false
                    requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), 101)
                    return@setOnCheckedChangeListener
                }

                // Check READ_PHONE_STATE permission
                if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    Toast.makeText(this, "❌ Phone state permission required", Toast.LENGTH_SHORT).show()
                    switchServer.isChecked = false
                    requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), 103)
                    return@setOnCheckedChangeListener
                }

                // Check notification permission on Android 13+
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    Toast.makeText(this, "❌ Notification permission required", Toast.LENGTH_SHORT).show()
                    switchServer.isChecked = false
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 102)
                    return@setOnCheckedChangeListener
                }

                val port = portInput.text.toString().toIntOrNull() ?: 8050
                val intent = Intent(this, WebSocketService::class.java)
                intent.putExtra("port", port)
                startService(intent)

                val ip = getLocalIpAddress()
                statusText.text = "✅ ws://$ip:$port"
                statusText.setTextColor(getColor(android.R.color.holo_green_dark))
            } else {
                stopService(Intent(this, WebSocketService::class.java))
                statusText.text = "❌ Callee is OFF"
                statusText.setTextColor(getColor(android.R.color.holo_red_dark))
            }
        }

        restartButton.setOnClickListener {
            // Stop and restart the service
            stopService(Intent(this, WebSocketService::class.java))
            Thread.sleep(1000) // Wait for service to stop

            val port = portInput.text.toString().toIntOrNull() ?: 8050
            val intent = Intent(this, WebSocketService::class.java)
            intent.putExtra("port", port)
            startService(intent)

            Toast.makeText(this, "Service restarted", Toast.LENGTH_SHORT).show()

            // Update status
            val ip = getLocalIpAddress()
            statusText.text = "✅ ws://$ip:$port"
            statusText.setTextColor(getColor(android.R.color.holo_green_dark))
        }

        // Handle SIM selection
        simSelectionGroup.setOnCheckedChangeListener { group, checkedId ->
            val selectedSim = when (checkedId) {
                R.id.sim1RadioButton -> 0
                R.id.sim2RadioButton -> 1
                else -> 2 // Ask
            }
            saveSimSelection(selectedSim)
        }

        // Check battery optimization
        checkBatteryOptimization()
    }

    private fun loadSimSelection() {
        val savedSimSelection = sharedPref.getInt("sim_selection", 2) // Default: Ask
        when (savedSimSelection) {
            0 -> simSelectionGroup.check(R.id.sim1RadioButton)
            1 -> simSelectionGroup.check(R.id.sim2RadioButton)
            2 -> simSelectionGroup.check(R.id.askRadioButton)
        }
    }

    private fun saveSimSelection(simSelection: Int) {
        sharedPref.edit().putInt("sim_selection", simSelection).apply()
    }

    private fun getLocalIpAddress(): String {
        return try {
            val wm = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
            Formatter.formatIpAddress(wm.connectionInfo.ipAddress)
        } catch (e: Exception) {
            "127.0.0.1"
        }
    }

    private fun checkBatteryOptimization() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val powerManager = getSystemService(POWER_SERVICE) as android.os.PowerManager
            val packageName = packageName
            if (!powerManager.isIgnoringBatteryOptimizations(packageName)) {
                val intent = Intent()
                intent.action = Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
                intent.data = Uri.parse("package:$packageName")
                startActivity(intent)
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            101 -> {
                if (grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    Toast.makeText(this, "✅ Phone permission granted", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "❌ Phone permission denied", Toast.LENGTH_LONG).show()
                }
            }
            102 -> {
                if (grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    Toast.makeText(this, "✅ Notification permission granted", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "❌ Notification permission denied. Service may not run properly.", Toast.LENGTH_LONG).show()
                }
            }
            103 -> {
                if (grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    Toast.makeText(this, "✅ Phone state permission granted", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "❌ Phone state permission denied", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}