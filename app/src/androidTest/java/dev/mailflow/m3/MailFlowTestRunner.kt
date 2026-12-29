package dev.mailflow.m3

import android.app.Application
import android.content.Context
import androidx.test.runner.AndroidJUnitRunner

/** The sample UI tests exercise Korean labels even when CI runs an English system image. */
class MailFlowTestRunner : AndroidJUnitRunner() {
    override fun callApplicationOnCreate(app: Application) {
        app.getSharedPreferences("appearance", Context.MODE_PRIVATE).edit().putString("language", "ko").apply()
        super.callApplicationOnCreate(app)
    }
}
