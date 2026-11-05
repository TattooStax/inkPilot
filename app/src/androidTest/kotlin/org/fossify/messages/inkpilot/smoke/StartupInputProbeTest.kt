package org.fossify.messages.inkpilot.smoke

import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.fossify.messages.R
import org.fossify.messages.inkpilot.ui.StudioHomeActivity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Safe physical probe: the first accessibility action in a fresh shell must navigate. */
@RunWith(AndroidJUnit4::class)
class StartupInputProbeTest {
    @Test fun firstAccessibilityClickOpensPhone() {
        ActivityScenario.launch(StudioHomeActivity::class.java).use { scenario ->
            SmokeViews.await("SMS shell title") {
                var title = ""
                scenario.onActivity {
                    title = it.findViewById<TextView>(R.id.inkpilot_title)?.text?.toString().orEmpty()
                }
                if (title == "SMS") true else null
            }
            SmokeViews.clickDescription("Phone")
            scenario.onActivity { activity ->
                assertEquals("Phone", activity.findViewById<TextView>(R.id.inkpilot_title).text.toString())
            }
        }
    }
}
