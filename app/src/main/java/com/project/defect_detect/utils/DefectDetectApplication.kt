package com.project.defect_detect.utils

import android.app.Application
import com.google.android.material.color.DynamicColors

class DefectDetectApplication : Application() {
    override fun onCreate()
    {
        super.onCreate()
        DynamicColors.applyToActivitiesIfAvailable(this)// Android 12+
    }
}