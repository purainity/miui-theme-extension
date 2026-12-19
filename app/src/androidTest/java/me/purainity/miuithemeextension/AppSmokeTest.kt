package me.purainity.miuithemeextension

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.materialswitch.MaterialSwitch
import me.purainity.miuithemeextension.config.ConfigStore
import me.purainity.miuithemeextension.config.Setting
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppSmokeTest {
    @Test
    fun mainActivityTogglesMasterAndUpdatesChildInteractivity() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = ConfigStore(context)
        val previous = store.read()
        try {
            store.write(Setting.MASTER, false)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val master = activity.findViewById<android.view.View>(R.id.masterRow).findViewById<MaterialSwitch>(R.id.rowSwitch)
                    val third = activity.findViewById<android.view.View>(R.id.thirdThemeRow).findViewById<MaterialSwitch>(R.id.rowSwitch)
                    assertFalse(master.isChecked)
                    assertFalse(third.isEnabled)

                    master.performClick()
                    assertTrue(master.isChecked)
                    assertTrue(third.isEnabled)
                    assertTrue(store.read()[Setting.MASTER])
                }
            }
        } finally {
            Setting.entries.forEach { store.write(it, previous[it]) }
        }
    }

    @Test
    fun aboutActivityLaunchesCleanly() {
        ActivityScenario.launch(AboutActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertFalse(activity.isFinishing)
            }
        }
    }
}
