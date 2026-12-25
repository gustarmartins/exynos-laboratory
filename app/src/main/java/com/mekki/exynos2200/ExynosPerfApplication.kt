package com.mekki.exynos2200

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.ViewModelProvider
import com.mekki.exynos2200.perf.ExynosPerfViewModel
import com.mekki.exynos2200.ui.theme.ThemeController
import com.topjohnwu.superuser.Shell

class ExynosPerfApplication : Application(), ViewModelStoreOwner {
    // One model per process, so the activity and the service share one queue of root writes.
    override val viewModelStore = ViewModelStore()

    internal fun performanceModel(): ExynosPerfViewModel =
        ViewModelProvider(this, ExynosPerfViewModel.factory(this))[ExynosPerfViewModel::class.java]

    override fun onCreate() {
        super.onCreate()
        appResources = resources
        AppLog.write(this, appString(R.string.log_start, BuildConfig.VERSION_NAME))
        ThemeController.init(this)
        Shell.enableVerboseLogging = BuildConfig.DEBUG
        Shell.setDefaultBuilder(
            Shell.Builder.create()
                .setFlags(Shell.FLAG_MOUNT_MASTER)
                .setTimeout(20),
        )
    }
}

// Keep the Resources object: Android updates its configuration in place.
private lateinit var appResources: android.content.res.Resources

internal fun appString(@androidx.annotation.StringRes id: Int, vararg args: Any?): String =
    if (args.isEmpty()) appResources.getString(id) else appResources.getString(id, *args)
