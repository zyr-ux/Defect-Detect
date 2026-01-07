package com.project.defect_detect

import android.Manifest
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.project.defect_detect.databinding.ActivityMainBinding
import com.project.defect_detect.fragments.MainFragment
import com.project.defect_detect.utils.PermissionHandler

class MainActivity : AppCompatActivity()
{
    private lateinit var binding: ActivityMainBinding
    override fun onCreate(savedInstanceState: Bundle?)
    {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.main) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId)
            {
                R.id.nav_photo -> loadSection("Photo")
                R.id.nav_video -> loadSection("Video")
                R.id.nav_sentry -> loadSection("Sentry")
            }
            true
        }

        if (savedInstanceState == null)
        {
            binding.bottomNav.selectedItemId = R.id.nav_photo
        }
    }

    private fun loadSection(title: String)
    {
        supportFragmentManager
            .beginTransaction()
            .replace(R.id.fragment_container, MainFragment.newInstance(title))
            .commit()
    }
}