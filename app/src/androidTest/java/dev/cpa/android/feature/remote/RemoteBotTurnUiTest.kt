package dev.cpa.android.feature.remote

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import dev.cpa.android.R
import dev.cpa.android.core.designsystem.CpaTheme
import dev.cpa.android.data.repository.*
import org.junit.Rule
import org.junit.Test

class RemoteBotTurnUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun botHidesQueueAndActivityButShowsReplyAndProcessing() {
        val message = RemoteEntry("a", "assistant", "", details = RemoteEntryDetails(content = listOf(
            RemoteContent.Thinking("hidden"), RemoteContent.Text("reply"))))
        var queued = ""
        var processing = ""
        compose.setContent { CpaTheme {
            queued = stringResource(R.string.ui_entry_queued)
            processing = stringResource(R.string.bot_turn_background_processing)
            Column {
                UserBubble(RemoteEntry("q", "user", "later", pendingStatus = "queue"), emptyList(), '$', null, showsPendingStatus = false)
                RemoteBotAssistantTurn(RemoteTurn.Assistant(listOf(message), emptyMap(), null), true)
                RemoteBotAssistantTurn(RemoteTurn.Assistant(emptyList(), emptyMap(), null, live = true), true)
            }
        } }
        compose.onNodeWithText("later").assertExists()
        compose.onNodeWithText(queued).assertDoesNotExist()
        compose.onNodeWithText("reply").assertExists()
        compose.onNodeWithText("hidden").assertDoesNotExist()
        compose.onNodeWithContentDescription("copy-reply").assertDoesNotExist()
        compose.onNodeWithContentDescription(processing).assertExists()
    }
}
