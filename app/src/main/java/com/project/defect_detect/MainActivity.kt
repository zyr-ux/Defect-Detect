package com.project.defect_detect

import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.project.defect_detect.databinding.ActivityMainBinding
import com.project.defect_detect.fragments.MainFragment

class MainActivity : AppCompatActivity()
{
    private lateinit var binding: ActivityMainBinding

    private lateinit var photoFragment: MainFragment
    private lateinit var sentryFragment: MainFragment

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

        if (savedInstanceState == null)
        {
            photoFragment = MainFragment.newInstance("Photo")
            sentryFragment = MainFragment.newInstance("Sentry")

            supportFragmentManager.beginTransaction()
                .add(R.id.fragment_container, photoFragment, "photo")
                .add(R.id.fragment_container, sentryFragment, "sentry")
                .hide(sentryFragment)
                .commit()
        }
        else
        {
            photoFragment = supportFragmentManager.findFragmentByTag("photo") as MainFragment
            sentryFragment = supportFragmentManager.findFragmentByTag("sentry") as MainFragment
        }

        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId)
            {
                R.id.nav_photo -> switchTo(photoFragment, sentryFragment)
                R.id.nav_sentry -> switchTo(sentryFragment, photoFragment)
            }
            true
        }

        if (savedInstanceState == null)
        {
            binding.bottomNav.selectedItemId = R.id.nav_photo
        }
    }

    private fun switchTo(show: MainFragment, hide: MainFragment)
    {
        supportFragmentManager.beginTransaction()
            .hide(hide)
            .show(show)
            .commit()
    }
}