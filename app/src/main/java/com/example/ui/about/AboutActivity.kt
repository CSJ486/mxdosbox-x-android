package com.example.ui.about

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.example.BuildConfig
import com.example.databinding.ActivityAboutBinding
import com.example.nativebridge.NativeBridge

class AboutActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAboutBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAboutBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.tvAboutVersion.text =
            "Version ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE}) • ${NativeBridge.PINNED_UPSTREAM_TAG}"
    }
}
