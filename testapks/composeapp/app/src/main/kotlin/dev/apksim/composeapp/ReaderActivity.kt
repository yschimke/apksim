package dev.apksim.composeapp

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * apksim://reader: what the `screenreader` command goes through (scripts/ui-inspect-check.py): two headings, a button,
 * whose text Compose publishes as a node inside it, a row with a long click and an action of its own, and a list.
 */
class ReaderActivity : ComponentActivity() {
  @OptIn(ExperimentalFoundationApi::class)
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContent {
      var did by remember { mutableStateOf("nothing") }
      Column(Modifier.padding(16.dp)) {
        Text("Inbox", Modifier.semantics { heading() })
        Button(onClick = { did = "refreshed" }) { Text("Refresh") }
        Text(
          "Letter",
          Modifier.fillMaxWidth()
            .combinedClickable(onLongClick = { did = "selected" }, onClick = { did = "opened" })
            .padding(16.dp)
            .semantics {
              customActions = listOf(CustomAccessibilityAction("Move to archive") { did = "archived"; true })
            },
        )
        Text("Did: $did")
        Text("Older", Modifier.semantics { heading() })
        LazyColumn { items(60) { Text("Old $it", Modifier.fillMaxWidth().padding(16.dp)) } }
      }
    }
  }
}
