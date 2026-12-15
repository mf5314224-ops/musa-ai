package com.musa.ai.release

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

// Gemini Batch4: release readiness UI. Shows the gate verdict and
// every blocker verbatim; it never invents a green state.
@Composable
fun ReleaseReadinessScreen(
    result: GoNoGoResult,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
            .testTag("release-readiness-screen"),
    ) {
        Text(
            text = "جاهزية الإصدار",
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            text = result.labelAr,
            style = MaterialTheme.typography.titleLarge,
            color = if (result.go) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.error
            },
            modifier = Modifier
                .padding(vertical = 12.dp)
                .testTag("go-nogo-verdict")
                .semantics { contentDescription = result.labelAr },
        )
        if (result.blockersAr.isEmpty()) {
            Text(
                text = "كل البوابات مثبتة بالأدلة.",
                modifier = Modifier.testTag("go-nogo-no-blockers"),
            )
        } else {
            result.blockersAr.forEach { blocker ->
                Text(
                    text = "• $blocker",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(vertical = 4.dp)
                        .testTag("go-nogo-blocker"),
                )
            }
        }
        Button(
            onClick = onBack,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("release-readiness-back")
                .semantics { contentDescription = "رجوع" },
        ) {
            Text("رجوع")
        }
    }
}
