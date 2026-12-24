package dev.streamdl.app.ui.streams

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.torrents.TorrentAnswer
import dev.streamdl.app.torrents.TorrentQuestion
import dev.streamdl.app.torrents.Torrents
import dev.streamdl.app.ui.common.formatBytes
import dev.streamdl.app.ui.theme.Palette

/** The questions of `TorrentGate`, over whatever screen is shown (also over the streams sheet). */
@Composable
fun TorrentQuestions() {
    val question by Torrents.gate.question.collectAsStateWithLifecycle()
    question?.let { TorrentQuestionDialog(it) }
}

@Composable
private fun TorrentQuestionDialog(question: TorrentQuestion) {
    val firstUse = question.kind == TorrentQuestion.Kind.FIRST_USE
    val size = question.sizeBytes?.takeIf { it > 0 }?.let { " (${formatBytes(it)})" }.orEmpty()
    val paragraphs = if (firstUse) {
        listOf(
            "Torrents come from other people. They can see your IP address, and the app sends them parts of the video while it loads.",
            "Only use torrents you are allowed to.",
        )
    } else {
        listOf(
            "It can use more data than the size of the video$size.",
        )
    }
    AlertDialog(
        onDismissRequest = { question.answer(TorrentAnswer.NO) },
        title = { Text(if (firstUse) "Before your first torrent" else "Watch on mobile data?") },
        text = {
            // It scrolls: with the largest text sizes it is higher than a phone on its side.
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                paragraphs.forEach { Text(it) }
            }
        },
        confirmButton = {
            TextButton(onClick = { question.answer(TorrentAnswer.YES) }) { Text(if (firstUse) "Continue" else "Watch") }
        },
        dismissButton = {
            TextButton(onClick = { question.answer(TorrentAnswer.NO) }) { Text("Cancel") }
        },
        containerColor = Palette.Slate,
    )
}
