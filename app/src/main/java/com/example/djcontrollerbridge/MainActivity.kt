package com.example.djcontrollerbridge

import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    //    -------------------- VARIABLES ---------------------
    private lateinit var logTextView: TextView
    private lateinit var scrollView: ScrollView
//    private var virtualController: VirtualController = null

    // -------------- EVENTS --------------------
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Set up UI
        logTextView = findViewById(R.id.logTextView)
        scrollView = findViewById(R.id.scrollView)
        setupReceivers()

        // Launch virtual Controller
        log("【Virtual DJ Controller】 Starting up... ")
        val intent = Intent(this, VirtualController::class.java)
        startService(intent)

        // Connect the Manager's logs to our UI
//        virtualController.hardwareManager.onLog = { message ->
//            appendLog(message)
//        }

        // Button setup
        findViewById<Button>(R.id.btnScan).setOnClickListener {
            sendBroadcast(Intent(ACTION_SCAN).setPackage(packageName))
        }

    }
    private fun appendLog(text: String) {
        runOnUiThread {
            logTextView.append("$text\n")
            scrollView.post { scrollView.fullScroll(android.widget.ScrollView.FOCUS_DOWN) }
        }
    }

    override fun onResume() {
        super.onResume()

        setupReceivers()
    }

    override fun onPause() {
        super.onPause()
        unregisterReceiver(logReceiver)
        unregisterReceiver(deviceReceiver)
//        virtualController.hardwareManager.unregisterReceivers()
    }

    private val deviceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_DEVICE_FOUND -> {
                    val name = intent.getStringExtra(EXTRA_DEVICE_NAME) ?: "controller"
                    showConnectDialog(name)
                }
                ACTION_DEVICE_NOT_FOUND -> {
                    Toast.makeText(this@MainActivity, "Controller not found.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private val logReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val message = intent?.getStringExtra("log_message")
            if (message != null) appendLog(message)
        }
    } // Receives log updates from the Service (BridgeService -> UI)


    private fun showConnectDialog(deviceName: String) {
        AlertDialog.Builder(this)
            .setTitle("Controller detected")
            .setMessage("Connect to $deviceName?")
            .setPositiveButton("Connect") { _, _ ->
                // call into the controller to connect
                sendBroadcast(Intent(ACTION_CONNECT).setPackage(packageName))
            }
            .setNegativeButton("Not now", null)
            .show()
    }

    // -------------- METHODS --------------------

    private fun setupReceivers () {
        // Listen for logs from the Service
        val filterL = IntentFilter().apply { addAction(ACTION_LOG_UPDATE) }
        val filterD = IntentFilter().apply {
            addAction(ACTION_DEVICE_FOUND)
            addAction(ACTION_DEVICE_NOT_FOUND)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(logReceiver, filterL, Context.RECEIVER_NOT_EXPORTED)
            registerReceiver(deviceReceiver, filterD, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(logReceiver, filterL)
            registerReceiver(deviceReceiver, filterD)

        }
    }





}

