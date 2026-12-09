package edu.vjec.campusday

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun UpdateGateScreen(state: UpdateState, update: () -> Boolean, retry: () -> Unit, exit: () -> Unit) {
    BackHandler(onBack = exit)
    Box(
        Modifier.fillMaxSize().background(Canvas).windowInsetsPadding(WindowInsets.safeDrawing).padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(Modifier.widthIn(max = 400.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (state.screen == UpdateScreen.CHECKING) {
                CircularProgressIndicator()
                Text("Checking for updates", style = MaterialTheme.typography.titleLarge)
            } else {
                var browserUnavailable by remember(state.policy?.apkUrl) { mutableStateOf(false) }
                Text("Update required", style = MaterialTheme.typography.headlineLarge)
                Body("Install the latest Campus Day APK to continue.")
                Button({ browserUnavailable = !update() }, Modifier.fillMaxWidth()) { Text("Update now") }
                OutlinedButton(retry, Modifier.fillMaxWidth(), enabled = !state.checking) {
                    Text(if (state.checking) "Checking for updates…" else "Retry")
                }
                if (browserUnavailable) Text("Couldn’t open a browser.", color = AlertInk)
            }
        }
    }
}
