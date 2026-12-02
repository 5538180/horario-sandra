package es.sandra.horario.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import es.sandra.horario.substitution.AbsenceHours
import es.sandra.horario.substitution.AbsenceStep
import es.sandra.horario.substitution.Consultation
import es.sandra.horario.substitution.CoverOption
import es.sandra.horario.substitution.CoverPlan
import es.sandra.horario.substitution.CoverPriority
import es.sandra.horario.substitution.CoverRow
import es.sandra.horario.substitution.Period
import es.sandra.horario.substitution.RegisteredCover
import es.sandra.horario.substitution.SubstitutionState
import es.sandra.horario.substitution.SubstitutionTab
import es.sandra.horario.substitution.SubstitutionViewModel
import es.sandra.horario.substitution.Workload
import es.sandra.horario.ui.theme.HorarioTheme
import es.sandra.horario.util.DateUtils
import es.sandra.horario.util.DisplayDatePolicy
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

class SubstitutionActivity : ComponentActivity() {
    private val model by viewModels<SubstitutionViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val date = intent.getStringExtra(EXTRA_DATE)?.let { LocalDate.parse(it) }
            ?: DisplayDatePolicy.preparationDate()
        model.start(date)
        setContent { HorarioTheme { SubstitutionScreen(model, onSchedule = ::finish) } }
    }

    companion object {
        const val EXTRA_DATE = "substitution_default_date"
    }
}

@Composable
internal fun HorarioTabs(substitutions: Boolean, onSchedule: () -> Unit, onSubstitutions: () -> Unit) {
    TabRow(selectedTabIndex = if (substitutions) 1 else 0) {
        Tab(selected = !substitutions, onClick = onSchedule, text = { Text("Horario") })
        Tab(selected = substitutions, onClick = onSubstitutions, text = { Text("Sustituciones") })
    }
}

@Composable
private fun SubstitutionScreen(model: SubstitutionViewModel, onSchedule: () -> Unit) {
    val state by model.state.collectAsState()
    val openDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::importTimetable)
    }
    val import = { openDocument.launch(arrayOf("*/*")) }
    BackHandler(enabled = state.busy != null || state.tab == SubstitutionTab.REGISTER || state.step != AbsenceStep.TEACHERS) {
        if (state.busy == null) {
            if (state.tab == SubstitutionTab.REGISTER) model.tab(SubstitutionTab.NEW) else model.back()
        }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Text(
                "HORARIO SANDRA",
                Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 8.dp),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )
            HorarioTabs(true, onSchedule = { if (state.busy == null) onSchedule() }, onSubstitutions = {})
            if (state.busy != null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    ) {
                        CircularProgressIndicator()
                        Text(state.busy.orEmpty())
                    }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SectionButton("Nueva sustitución", state.tab == SubstitutionTab.NEW, Modifier.weight(1f)) {
                        model.tab(SubstitutionTab.NEW)
                    }
                    SectionButton("Registro", state.tab == SubstitutionTab.REGISTER, Modifier.weight(1f)) {
                        model.tab(SubstitutionTab.REGISTER)
                    }
                }
                key(state.tab, state.step, state.teacherIndex) {
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        state.error?.let { StatusLine(it, isWarning = true) }
                        state.message?.let { StatusLine(it) }
                        when {
                            state.tab == SubstitutionTab.REGISTER -> RegisterView(state, model)
                            state.step == AbsenceStep.HOURS -> HoursStep(state, model)
                            state.step == AbsenceStep.REVIEW -> ReviewStep(state, model)
                            state.step == AbsenceStep.PROPOSALS && state.plan != null ->
                                ProposalsView(checkNotNull(state.plan), state.answers, model)
                            else -> TeacherStep(state, model, import)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionButton(text: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    if (selected) {
        Button(onClick = onClick, modifier = modifier) { Text(text) }
    } else {
        OutlinedButton(onClick = onClick, modifier = modifier) { Text(text) }
    }
}

@Composable
private fun TeacherStep(state: SubstitutionState, model: SubstitutionViewModel, onImport: () -> Unit) {
    val timetable = state.timetable
    var expanded by rememberSaveable { mutableStateOf(false) }
    StepTitle("Paso 1 de 3 · Docentes", "¿Quién falta?")
    if (timetable == null) {
        Text("Importa el paquete privado de horarios y guardias para empezar.")
        Button(onClick = onImport) { Text("Importar horario") }
        return
    }

    DateField("Fecha de la sustitución", state.date, model::setDate)
    OutlinedButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
        Text("Seleccionar docentes (${state.selected.size})", Modifier.weight(1f))
        Icon(Icons.Default.ArrowDropDown, contentDescription = if (expanded) "Cerrar lista" else "Desplegar lista")
    }
    if (expanded) {
        Card(Modifier.fillMaxWidth()) {
            timetable.teachers.sortedBy { it.name }.forEach { teacher ->
                val checked = teacher.id in state.selected
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(checked, role = Role.Checkbox, onValueChange = { model.toggleTeacher(teacher.id) })
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked, onCheckedChange = null)
                    Text(teacher.name)
                }
            }
        }
    }
    if (state.selected.isNotEmpty()) {
        Text(state.selected.joinToString(", ") { timetable.byTeacherId.getValue(it).name })
    }
    Button(onClick = model::next, enabled = state.selected.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
        Text("Siguiente")
    }
    Text("Horario · ${timetable.edition}", style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = onImport) { Text("Actualizar horario") }
}

@Composable
private fun HoursStep(state: SubstitutionState, model: SubstitutionViewModel) {
    val id = state.selected[state.teacherIndex]
    val teacher = checkNotNull(state.timetable).byTeacherId.getValue(id)
    val hours = state.hoursOf(id)
    StepTitle("Paso 2 de 3 · Ausencia ${state.teacherIndex + 1} de ${state.selected.size}", teacher.name)
    Text(dateLabel(state.date), style = MaterialTheme.typography.bodyMedium)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TimeMode("Todo el día", hours.allDay, Modifier.weight(1f)) { model.setHours(hours.copy(allDay = true)) }
        TimeMode("Por horas", !hours.allDay, Modifier.weight(1f)) { model.setHours(hours.copy(allDay = false)) }
    }
    if (!hours.allDay) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TimeField("Desde", hours.start, Modifier.weight(1f)) { model.setHours(hours.copy(start = it)) }
            TimeField("Hasta", hours.end, Modifier.weight(1f)) { model.setHours(hours.copy(end = it)) }
        }
    }
    Actions(model::back, if (state.returnToReview) "Guardar cambio" else "Siguiente", model::next)
}

@Composable
private fun TimeMode(text: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Surface(modifier, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp)
                .selectable(selected, role = Role.RadioButton, onClick = onClick)
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(selected, onClick = null)
            Text(text)
        }
    }
}

@Composable
private fun ReviewStep(state: SubstitutionState, model: SubstitutionViewModel) {
    val timetable = checkNotNull(state.timetable)
    StepTitle("Paso 3 de 3 · Revisión", "Revisar ausencias")
    Text(dateLabel(state.date))
    Card(Modifier.fillMaxWidth()) {
        state.selected.forEachIndexed { index, id ->
            if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 12.dp))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(timetable.byTeacherId.getValue(id).name, fontWeight = FontWeight.Medium)
                    Text(state.hoursOf(id).label, style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { model.editTeacher(index) }) { Text("Editar") }
            }
        }
    }
    Actions(model::back, "Sustituir", model::propose)
}

@Composable
private fun ProposalsView(plan: CoverPlan, answered: Map<Consultation, Boolean>, model: SubstitutionViewModel) {
    var optionsKey by rememberSaveable { mutableStateOf<String?>(null) }
    var askAccept by rememberSaveable { mutableStateOf(false) }
    StepTitle(dateLabel(plan.date), "Propuestas de sustitución")
    plan.warnings.forEach { StatusLine(it, isWarning = true) }
    if (plan.rows.isEmpty()) Text("No quedan clases con horario confirmado por cubrir para estas ausencias.")
    if (plan.rows.isNotEmpty()) {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(horizontal = 4.dp, vertical = 6.dp)) {
                Text("Hora", Modifier.width(72.dp), style = MaterialTheme.typography.labelLarge)
                Text("Clase y cobertura", style = MaterialTheme.typography.labelLarge)
            }
            plan.rows.forEach { row ->
                HorizontalDivider()
                ProposalRow(row, plan.teacherNames.getValue(row.activity.teacherId),
                    onOptions = { optionsKey = row.key }, onReply = model::reply)
            }
        }
    }
    if (answered.isNotEmpty()) {
        Text("Consultas respondidas", fontWeight = FontWeight.Medium)
        answered.forEach { (question, available) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    question.question + if (available) " Puede cubrir." else " No puede cubrir.",
                    Modifier.weight(1f), style = MaterialTheme.typography.bodySmall
                )
                TextButton(onClick = { model.undoReply(question) }) { Text("Deshacer") }
            }
        }
    }
    if (plan.rows.any { it.requiresChoice }) {
        StatusLine("Elige docente en los tramos marcados antes de aceptar.", isWarning = true)
    }
    Actions(model::back, "Aceptar y registrar", {
        if (plan.pendingCount > 0 || plan.replacedCoverIds.isNotEmpty()) askAccept = true else model.accept()
    }, enabled = plan.canAccept)

    plan.rows.firstOrNull { it.key == optionsKey }?.let { row ->
        OptionsDialog(row, onDismiss = { optionsKey = null }) { option ->
            optionsKey = null
            model.choose(row, option)
        }
    }
    if (askAccept) {
        val details = buildList {
            add("Se registrarán ${plan.proposedCount} tramos con cobertura.")
            if (plan.pendingCount > 0) add("${plan.pendingCount} tramos quedan pendientes de revisión.")
            if (plan.replacedCoverIds.isNotEmpty()) {
                add("Se cancelarán ${plan.replacedCoverIds.size} asignaciones afectadas por las ausencias.")
            }
        }
        AlertDialog(
            onDismissRequest = { askAccept = false },
            title = { Text("Confirmar sustituciones") },
            text = { Text(details.joinToString(" ")) },
            confirmButton = { TextButton(onClick = { askAccept = false; model.accept() }) { Text("Confirmar") } },
            dismissButton = { TextButton(onClick = { askAccept = false }) { Text("Seguir revisando") } }
        )
    }
}

@Composable
private fun ProposalRow(
    row: CoverRow,
    absent: String,
    onOptions: () -> Unit,
    onReply: (Consultation, Boolean) -> Unit
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 10.dp)) {
        Column(Modifier.width(72.dp)) {
            Text(Period.labelTime(row.period.start), fontWeight = FontWeight.Bold)
            Text("a ${Period.labelTime(row.period.end)}", style = MaterialTheme.typography.bodySmall)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(row.activity.classLabel, fontWeight = FontWeight.SemiBold)
            Text("Falta $absent", style = MaterialTheme.typography.bodySmall)
            row.selected?.let { option ->
                Text(option.teacher.name)
                PriorityLabel(option.priority)
            }
            row.status?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            val alternativeCount = row.options.count { it.teacher.id != row.selected?.teacher?.id }
            if (alternativeCount > 0) {
                val label = when {
                    row.selected == null -> "Ver $alternativeCount opciones"
                    alternativeCount == 1 -> "Cambiar · 1 alternativa"
                    else -> "Cambiar · $alternativeCount alternativas"
                }
                OutlinedButton(onClick = onOptions) { Text(label) }
            }
            row.consultations.forEach { question ->
                Text(question.question, style = MaterialTheme.typography.bodySmall)
                Column {
                    TextButton(onClick = { onReply(question, true) }) { Text("Puede cubrir") }
                    TextButton(onClick = { onReply(question, false) }) { Text("No puede cubrir") }
                }
            }
        }
    }
}

@Composable
private fun OptionsDialog(row: CoverRow, onDismiss: () -> Unit, onOption: (CoverOption) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Elegir sustituto") },
        text = {
            Column(
                Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(row.period.label + " · " + row.activity.classLabel, style = MaterialTheme.typography.bodySmall)
                row.options.forEach { option ->
                    val selected = row.selected?.teacher?.id == option.teacher.id
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp)
                            .selectable(selected, role = Role.RadioButton, onClick = { onOption(option) }),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        RadioButton(selected, onClick = null)
                        Column {
                            Text(option.teacher.name, fontWeight = FontWeight.Medium)
                            PriorityLabel(option.priority)
                            Text(loadLabel(option.workload), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cerrar") } }
    )
}

@Composable
private fun RegisterView(state: SubstitutionState, model: SubstitutionViewModel) {
    StepTitle("Minutos confirmados por docente", "Registro de sustituciones")
    val register = state.register ?: return
    DateField("Día de referencia", state.registerDate, model::setRegisterDate)
    val monday = state.registerDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val week = monday..monday.plusDays(6)
    val weekCovers = register.covers.filter { !it.cancelled && it.date in week }
    val teachers = weekCovers.associate { it.substituteId to it.substituteName }
    if (teachers.isNotEmpty()) {
        Text("Semana del ${DateUtils.formatDate(week.start)} al ${DateUtils.formatDate(week.endInclusive)}")
        Row(Modifier.fillMaxWidth()) {
            Text("Docente", Modifier.weight(2f), fontWeight = FontWeight.Medium)
            Text("Ese día", Modifier.weight(1f), fontWeight = FontWeight.Medium)
            Text("Semana", Modifier.weight(1f), fontWeight = FontWeight.Medium)
        }
        teachers.toList().sortedBy { it.second }.forEach { (id, name) ->
            val minutes = register.workload(state.registerDate, id)
            HorizontalDivider()
            Row(Modifier.fillMaxWidth()) {
                Text(name, Modifier.weight(2f))
                Text("${minutes.dayMinutes} min", Modifier.weight(1f))
                Text("${minutes.weekMinutes} min", Modifier.weight(1f))
            }
        }
    } else {
        Text("Todavía no hay sustituciones confirmadas en esa semana.")
    }
    val dayCovers = register.covers.filter { it.date == state.registerDate }.sortedBy { it.period.start }
    if (dayCovers.isNotEmpty()) {
        Text("Tramos del día", fontWeight = FontWeight.Bold)
        dayCovers.forEach { cover -> key(cover.id) { RegisterEntry(cover, onCancel = { model.cancel(cover) }) } }
    }
    Button(onClick = model::newDraft, modifier = Modifier.fillMaxWidth()) { Text("Nueva sustitución") }
}

@Composable
private fun RegisterEntry(cover: RegisteredCover, onCancel: () -> Unit) {
    var confirmCancel by rememberSaveable { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(cover.period.label + " · " + cover.classLabel, fontWeight = FontWeight.Medium)
            Text("${cover.substituteName} cubre a ${cover.absentName}")
            if (cover.cancelled) {
                Text("Cancelada", style = MaterialTheme.typography.bodySmall)
            } else {
                PriorityLabel(cover.priority)
                TextButton(onClick = { confirmCancel = true }) { Text("Cancelar tramo") }
            }
        }
    }
    if (confirmCancel) {
        AlertDialog(
            onDismissRequest = { confirmCancel = false },
            title = { Text("Cancelar el tramo") },
            text = { Text("Se conservará en el registro como cancelado y sus minutos dejarán de contar.") },
            confirmButton = { TextButton(onClick = { confirmCancel = false; onCancel() }) { Text("Cancelar tramo") } },
            dismissButton = { TextButton(onClick = { confirmCancel = false }) { Text("Volver") } }
        )
    }
}

@Composable
private fun StepTitle(step: String, title: String) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(step, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
    }
}

@Composable
private fun StatusLine(text: String, isWarning: Boolean = false) {
    Card(
        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        colors = CardDefaults.cardColors(containerColor = if (isWarning) {
            MaterialTheme.colorScheme.errorContainer
        } else MaterialTheme.colorScheme.primaryContainer)
    ) {
        Text(text, Modifier.padding(12.dp))
    }
}

@Composable
private fun Actions(onBack: () -> Unit, label: String, onNext: () -> Unit, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = onBack) { Text("Atrás") }
        Button(onClick = onNext, modifier = Modifier.weight(1f), enabled = enabled) { Text(label) }
    }
}

@Composable
private fun DateField(label: String, date: LocalDate, onSelect: (LocalDate) -> Unit) {
    val context = LocalContext.current
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        OutlinedButton(onClick = {
            DatePickerDialog(context, { _, year, month, dayOfMonth ->
                onSelect(LocalDate.of(year, month + 1, dayOfMonth))
            }, date.year, date.monthValue - 1, date.dayOfMonth).show()
        }, modifier = Modifier.fillMaxWidth()) { Text(dateLabel(date)) }
    }
}

@Composable
private fun TimeField(label: String, time: Int, modifier: Modifier, onSelect: (Int) -> Unit) {
    val context = LocalContext.current
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        OutlinedButton(onClick = {
            TimePickerDialog(context, { _, hour, minute -> onSelect(hour * 60 + minute) },
                time / 60, time % 60, true).show()
        }, modifier = Modifier.fillMaxWidth()) { Text(Period.labelTime(time)) }
    }
}

@Composable
private fun PriorityLabel(priority: CoverPriority) {
    Text(priority.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
}

private fun dateLabel(date: LocalDate): String = "${DateUtils.dayName(date)} · ${DateUtils.formatDate(date)}"

private fun loadLabel(workload: Workload): String =
    "${workload.dayMinutes} min ese día · ${workload.weekMinutes} min esa semana"
