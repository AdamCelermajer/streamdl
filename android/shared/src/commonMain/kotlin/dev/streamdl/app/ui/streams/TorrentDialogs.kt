package dev.streamdl.app.ui.streams

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.torrents.TorrentAnswer
import dev.streamdl.app.torrents.TorrentQuestion
import dev.streamdl.app.torrents.Torrents
import dev.streamdl.app.ui.common.AlertDialog
import dev.streamdl.app.ui.common.TextButton
import dev.streamdl.app.ui.common.formatBytes
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.theme.Palette

/** The questions of `TorrentGate`, over whatever screen is shown (also over the streams sheet). */
@Composable
fun TorrentQuestions() {
    val question by Torrents.gate.question.collectAsStateWithLifecycle()
    question?.let { TorrentQuestionDialog(it) }
}

@Composable
private fun TorrentQuestionDialog(question: TorrentQuestion) {
    val size = question.sizeBytes?.takeIf { it > 0 }?.let { " (${formatBytes(it)})" }.orEmpty()
    AlertDialog(
        onDismissRequest = { question.answer(TorrentAnswer.NO) },
        title = { Text("Watch on mobile data?") },
        text = { Text("It can use more data than the size of the video$size.") },
        confirmButton = { TextButton(onClick = { question.answer(TorrentAnswer.YES) }) { Text("Watch") } },
        dismissButton = { TextButton(onClick = { question.answer(TorrentAnswer.NO) }) { Text("Cancel", color = shade(Palette.TextDim)) } },
        containerColor = Palette.Slate,
    )
}
