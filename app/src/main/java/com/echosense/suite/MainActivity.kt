package com.echosense.suite

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.echosense.suite.ui.EchoSenseShell
import com.echosense.suite.ui.accel.AccelLabViewModel
import com.echosense.suite.ui.gestures.AirGesturesViewModel
import com.echosense.suite.ui.slam.RoomSlamViewModel
import com.echosense.suite.ui.sleep.NightCompanionViewModel
import com.echosense.suite.ui.sonar.SonarViewModel
import com.echosense.suite.ui.theme.EchoSenseTheme
import com.echosense.suite.ui.tv.TvHubViewModel

class MainActivity : ComponentActivity() {
    private val sonarViewModel: SonarViewModel by viewModels()
    private val roomSlamViewModel: RoomSlamViewModel by viewModels()
    private val nightCompanionViewModel: NightCompanionViewModel by viewModels()
    private val airGesturesViewModel: AirGesturesViewModel by viewModels()
    private val tvHubViewModel: TvHubViewModel by viewModels()
    private val accelLabViewModel: AccelLabViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            EchoSenseTheme {
                EchoSenseShell(
                    sonarViewModel = sonarViewModel,
                    roomSlamViewModel = roomSlamViewModel,
                    nightCompanionViewModel = nightCompanionViewModel,
                    airGesturesViewModel = airGesturesViewModel,
                    tvHubViewModel = tvHubViewModel,
                    accelLabViewModel = accelLabViewModel,
                )
            }
        }
    }
}
