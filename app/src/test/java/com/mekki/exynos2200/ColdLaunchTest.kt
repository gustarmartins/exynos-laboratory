package com.mekki.exynos2200

import android.view.View
import androidx.lifecycle.ViewModelProvider
import com.mekki.exynos2200.perf.ExynosPerfViewModel
import com.mekki.exynos2200.perf.HydrationPhase
import com.mekki.exynos2200.root.CommandResult
import com.mekki.exynos2200.root.RootCommandRunner
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ExynosPerfApplication::class)
class ColdLaunchTest {
    @Test fun firstDrawIsAllowedWhileRootAuthorizationIsPending() {
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        val activity = controller.get()
        val pendingRoot = object : RootCommandRunner {
            override suspend fun hasRoot(): Boolean = awaitCancellation()
            override suspend fun run(command: String): CommandResult = error("Root is pending")
        }
        val app = RuntimeEnvironment.getApplication() as ExynosPerfApplication
        val factory = ExynosPerfViewModel.factory(app, pendingRoot)
        val vm = ViewModelProvider(app, factory)[ExynosPerfViewModel::class.java]
        controller.create()
        try {
            assertEquals(HydrationPhase.HYDRATING, vm.state.value.phase)
            val content = activity.findViewById<View>(android.R.id.content)
            assertFalse("Cold launch cancelled its first draw", content.viewTreeObserver.dispatchOnPreDraw())
        } finally {
            controller.destroy()
            app.viewModelStore.clear()
        }
    }
}
