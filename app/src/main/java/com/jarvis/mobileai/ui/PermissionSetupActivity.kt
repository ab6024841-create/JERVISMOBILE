package com.jarvis.mobileai.ui

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.jarvis.mobileai.R
import com.jarvis.mobileai.databinding.ActivityPermissionSetupBinding
import com.jarvis.mobileai.utils.PermissionHelper

class PermissionSetupActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPermissionSetupBinding

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPermissionSetupBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnGrantRuntime.setOnClickListener {
            permissionLauncher.launch(PermissionHelper.requiredRuntimePermissions())
        }

        binding.btnOpenAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        binding.btnDoneSetup.setOnClickListener {
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun refreshStatus() {
        val mic = if (PermissionHelper.hasAudioPermission(this)) "✓ GRANTED" else "✗ MISSING"
        val contacts = if (PermissionHelper.hasContactsPermission(this)) "✓ GRANTED" else "✗ MISSING"
        val call = if (PermissionHelper.hasCallPermission(this)) "✓ GRANTED" else "✗ MISSING"

        binding.tvRuntimePermStatus.text = """
            • Microphone (Voice): $mic
            • Contacts (Search):  $contacts
            • Phone (Safe Call):  $call
        """.trimIndent()

        val accEnabled = PermissionHelper.isAccessibilityEnabled(this)
        if (accEnabled) {
            binding.tvAccessibilityStatus.text = "Status: ACTIVE ✓"
            binding.tvAccessibilityStatus.setTextColor(
                ContextCompat.getColor(this, R.color.jarvis_green)
            )
        } else {
            binding.tvAccessibilityStatus.text = "Status: OFF (UI Automation Disabled)"
            binding.tvAccessibilityStatus.setTextColor(
                ContextCompat.getColor(this, R.color.jarvis_amber)
            )
        }
    }
}
