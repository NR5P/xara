package io.github.x0rro.xara

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Every rig model this Hamlib build knows, loaded once (it loads libhamlib.so). */
object HamlibModels {
    @Volatile private var cache: List<HamlibRig.Model>? = null

    /** The models, or null if Hamlib cannot load on this phone. */
    fun all(): List<HamlibRig.Model>? = cache ?: run {
        if (!HamlibRig.load()) return null
        HamlibRig.models().also { cache = it }
    }

    fun label(id: Int): String = cache?.firstOrNull { it.id == id }?.toString() ?: "Hamlib model $id"

    /**
     * A baud rate for [id]: [current] when the radio accepts it (a radio's CAT rate is usually set on the
     * radio, so keep what the user chose), else the model's highest rate.
     */
    fun baudFor(id: Int, current: Int): Int {
        val info = HamlibRig.modelInfo(id) ?: return current
        if (!info.serial || info.rateMax <= 0) return current
        return if (current in info.rateMin..info.rateMax) current else info.rateMax
    }
}

/** A searchable list of Hamlib's radios; [pick] gets the chosen model id. */
@Composable
fun RadioPicker(onDismiss: () -> Unit, pick: (Int) -> Unit) {
    var models by remember { mutableStateOf<List<HamlibRig.Model>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val m = withContext(Dispatchers.IO) { HamlibModels.all() }
        if (m == null) failed = true else models = m
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {},
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
        title = { Text("Choose your radio") },
        text = {
            Column {
                OutlinedTextField(
                    query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Search (e.g. FT-857, QMX, IC-7300)") },
                )
                when {
                    failed -> Text("Hamlib is not available on this phone.", Modifier.padding(top = 12.dp))
                    models == null -> Text("Loading radios…", Modifier.padding(top = 12.dp))
                    else -> {
                        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
                        val shown = models!!.filter { m ->
                            val s = m.toString().lowercase()
                            words.all { it in s }
                        }
                        Text(
                            "${shown.size} of ${models!!.size} radios",
                            Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall,
                        )
                        LazyColumn(Modifier.heightIn(max = 420.dp)) {
                            items(shown, key = { it.id }) { m ->
                                Text(
                                    m.toString(),
                                    Modifier.fillMaxWidth().clickable { pick(m.id) }.padding(vertical = 12.dp),
                                )
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }
        },
    )
}
