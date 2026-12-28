package com.elvyn.app.selftest

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.elvyn.core.common.PersonaMood
import com.elvyn.core.designsystem.Elvyn
import com.elvyn.core.designsystem.ElvynTheme
import com.elvyn.core.designsystem.mascot.CocoFigure
import com.elvyn.core.designsystem.mascot.CocoPose
import com.elvyn.core.designsystem.mascot.ElvynMascot

/** Shows every face and pose of Coco at once, for a picture of them. The app itself has no such screen. */
class CocoActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val animate = intent.getBooleanExtra("animate", false)
        val ground = if (intent.getBooleanExtra("light", false)) Color(0xFFF6F6FA) else Elvyn.Background
        val large = intent.getBooleanExtra("large", false)
        setContent {
            ElvynTheme {
                if (large) Large(ground) else Column(Modifier.fillMaxSize().background(ground).safeDrawingPadding().padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (moods in PersonaMood.entries.chunked(4)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            for (mood in moods) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    ElvynMascot(mood, size = 92.dp, animate = animate)
                                    Text(mood.name.lowercase(), color = Elvyn.TertiaryReadable)
                                }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        for (mood in PersonaMood.entries.take(7)) ElvynMascot(mood, size = 36.dp, animate = animate)
                    }
                    for (poses in CocoPose.entries.chunked(2)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            for (pose in poses) CocoFigure(pose, 150.dp, animate = animate)
                        }
                    }
                }
            }
        }
    }

    /** As large as on the screens of the app, moving, to see both ends of the tilt. */
    @Composable
    private fun Large(ground: Color) {
        Column(Modifier.fillMaxSize().background(ground).safeDrawingPadding().padding(8.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                CocoFigure(CocoPose.WAVING, 236.dp)
                CocoFigure(CocoPose.READING, 196.dp)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                CocoFigure(CocoPose.ASLEEP, 168.dp)
                CocoFigure(CocoPose.THUMBS_UP, 188.dp)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                for (mood in listOf(PersonaMood.CONTENT, PersonaMood.WORRIED, PersonaMood.HAPPY)) ElvynMascot(mood, size = 124.dp)
            }
        }
    }
}
