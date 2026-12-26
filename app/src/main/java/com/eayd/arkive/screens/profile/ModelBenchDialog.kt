package com.eayd.arkive.screens.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.eayd.arkive.ai.bench.BenchBackend
import com.eayd.arkive.ai.bench.BenchFormat
import com.eayd.arkive.ai.bench.BenchNames
import com.eayd.arkive.ai.bench.BenchProbe
import com.eayd.arkive.ai.bench.ModelBench
import com.eayd.arkive.i18n.Txt
import com.eayd.arkive.utils.formatBytes

/**
 * Model ölçümü ekranı. Ölçüm uygulama düzeyinde ([ModelBench]) sürer; ekran yalnızca seçenekleri ve ilerlemeyi
 * gösterir. Ölçüm sürerken ekran açık kalır.
 */
@Composable
internal fun ModelBenchDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val state by ModelBench.state.collectAsState()
    var inventory by remember { mutableStateOf(ModelBench.scan(context)) }
    var charging by remember { mutableStateOf(BenchProbe.isCharging(context)) }
    val models = inventory?.models.orEmpty()
    var selected by remember { mutableStateOf(models.map { it.path }.toSet()) }
    var fresh by remember { mutableStateOf(models.filter { BenchNames.prefersFreshEngine(it.fileName) }.map { it.path }.toSet()) }
    var backend by remember { mutableStateOf(BenchBackend.App) }
    var fast by remember { mutableStateOf(true) }
    // Test rehberindeki gibi her belge 3 kez özetlenir; hızlı deneme için 1 seçilebilir.
    var repeats by remember { mutableStateOf(3) }
    val running = state is ModelBench.State.Running

    val view = LocalView.current
    DisposableEffect(running) {
        view.keepScreenOn = running
        onDispose { view.keepScreenOn = false }
    }

    Dialog(
        onDismissRequest = { if (!running) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
                Text(Txt.bench.title, style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(12.dp))
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    when (val s = state) {
                        is ModelBench.State.Running -> RunningContent(s.progress)
                        else -> {
                            StatusMessage(s)
                            val inv = inventory
                            if (inv == null) {
                                Text(Txt.bench.noFolder)
                            } else {
                                SelectionContainer { Text(Txt.bench.folder(inv.folder.path), style = MaterialTheme.typography.bodySmall) }
                                if (charging) {
                                    Text(Txt.bench.chargingWarning, color = MaterialTheme.colorScheme.error)
                                }
                                Text(Txt.bench.models, style = MaterialTheme.typography.titleMedium)
                                if (inv.models.isEmpty()) Text(Txt.bench.noModels)
                                inv.models.forEach { model ->
                                    val checked = model.path in selected
                                    Row(
                                        modifier = Modifier.fillMaxWidth().toggleable(
                                            value = checked,
                                            role = Role.Checkbox,
                                            onValueChange = { on -> selected = if (on) selected + model.path else selected - model.path },
                                        ),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(checked = checked, onCheckedChange = null)
                                        Spacer(Modifier.width(8.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(model.displayName, style = MaterialTheme.typography.bodyLarge)
                                            Text(
                                                "${model.fileName} · ${formatBytes(model.sizeBytes)}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.outline,
                                            )
                                        }
                                    }
                                    if (checked) {
                                        val reload = model.path in fresh
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(start = 48.dp).toggleable(
                                                value = reload,
                                                role = Role.Switch,
                                                onValueChange = { on -> fresh = if (on) fresh + model.path else fresh - model.path },
                                            ),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(Txt.bench.freshEngine, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                            Switch(checked = reload, onCheckedChange = null)
                                        }
                                    }
                                }
                                HorizontalDivider()
                                Text(
                                    if (inv.documents.isEmpty()) Txt.bench.noDocuments else Txt.bench.documents(inv.documents.size),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                HorizontalDivider()
                                Text(Txt.bench.backend, style = MaterialTheme.typography.titleMedium)
                                listOf(
                                    BenchBackend.App to Txt.bench.backendApp,
                                    BenchBackend.Cpu to Txt.bench.backendCpu,
                                    BenchBackend.Gpu to Txt.bench.backendGpu,
                                ).forEach { (option, label) ->
                                    ChoiceRow(label, selected = backend == option) { backend = option }
                                }
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .toggleable(value = fast, role = Role.Switch, onValueChange = { fast = it })
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(Txt.bench.fastDecoding, style = MaterialTheme.typography.bodyLarge)
                                        Text(Txt.bench.fastDecodingHint, style = MaterialTheme.typography.bodySmall)
                                    }
                                    Switch(checked = fast, onCheckedChange = null)
                                }
                                Text(Txt.bench.repeats, style = MaterialTheme.typography.titleMedium)
                                Row {
                                    (1..3).forEach { n ->
                                        Row(Modifier.weight(1f)) { ChoiceRow(n.toString(), selected = repeats == n) { repeats = n } }
                                    }
                                }
                                Text(Txt.bench.keepOpen, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    if (running) {
                        Button(onClick = ModelBench::stop) { Text(Txt.bench.stop) }
                    } else {
                        TextButton(onClick = {
                            ModelBench.reset()
                            onDismiss()
                        }) { Text(Txt.bench.close) }
                        OutlinedButton(onClick = {
                            ModelBench.reset()
                            inventory = ModelBench.scan(context)
                            charging = BenchProbe.isCharging(context)
                            val paths = inventory?.models.orEmpty().map { it.path }.toSet()
                            selected = selected.intersect(paths).ifEmpty { paths }
                        }) { Text(Txt.bench.refresh) }
                        val inv = inventory
                        val chosen = inv?.models.orEmpty().filter { it.path in selected }
                        Button(
                            onClick = {
                                ModelBench.start(
                                    context,
                                    ModelBench.Options(chosen, backend, repeats, fresh.intersect(chosen.map { it.path }.toSet()), fast),
                                )
                            },
                            enabled = chosen.isNotEmpty() && inv?.documents?.isNotEmpty() == true,
                        ) { Text(Txt.bench.start) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChoiceRow(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun StatusMessage(state: ModelBench.State) {
    val text = when (state) {
        is ModelBench.State.Finished ->
            if (state.count == 0) Txt.bench.nothingToDo(state.resultsPath) else Txt.bench.finished(state.count, state.resultsPath)
        is ModelBench.State.Stopped -> Txt.bench.stopped(state.count)
        is ModelBench.State.Failed -> Txt.bench.failed(state.message)
        else -> null
    } ?: return
    val color = if (state is ModelBench.State.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Text(text, color = color, style = MaterialTheme.typography.bodyLarge)
    HorizontalDivider()
}

@Composable
private fun RunningContent(p: ModelBench.Progress) {
    Text(Txt.bench.progressModel(p.modelIndex, p.modelCount, p.modelName), style = MaterialTheme.typography.titleMedium)
    Text(Txt.bench.progressDocument(p.documentId, p.run, p.repeats))
    Text(p.activity, color = MaterialTheme.colorScheme.primary)
    LinearProgressIndicator(
        progress = { if (p.total > 0) p.finished.toFloat() / p.total else 0f },
        modifier = Modifier.fillMaxWidth(),
    )
    Text(Txt.bench.progressCount(p.finished, p.total))
    Text(Txt.bench.elapsed(BenchFormat.duration(p.elapsedMs)))
    p.remainingMs?.let { Text(Txt.bench.remaining(BenchFormat.duration(it))) }
    p.last?.let { Text(Txt.bench.last(it), style = MaterialTheme.typography.bodySmall) }
    Spacer(Modifier.height(8.dp))
    Text(Txt.bench.keepOpen, style = MaterialTheme.typography.bodySmall)
}
