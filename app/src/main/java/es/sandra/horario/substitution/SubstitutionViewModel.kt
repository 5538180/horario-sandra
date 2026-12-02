package es.sandra.horario.substitution

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import es.sandra.horario.data.SchoolCalendarRepository
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class AbsenceStep { TEACHERS, HOURS, REVIEW, PROPOSALS }
internal enum class SubstitutionTab { NEW, REGISTER }

internal data class AbsenceHours(
    val allDay: Boolean = true,
    val start: Int = 9 * 60,
    val end: Int = 11 * 60 + 30
) {
    val label: String
        get() = if (allDay) "Todo el día" else "${Period.labelTime(start)}–${Period.labelTime(end)}"

    fun period(): Period = if (allDay) Period.fullDay else Period(start, end)
}

internal data class SubstitutionState(
    val date: LocalDate = LocalDate.now(),
    val registerDate: LocalDate = date,
    val timetable: SubstitutionTimetable? = null,
    val register: SubstitutionRegister? = null,
    val tab: SubstitutionTab = SubstitutionTab.NEW,
    val step: AbsenceStep = AbsenceStep.TEACHERS,
    val selected: List<String> = emptyList(),
    val hours: Map<String, AbsenceHours> = emptyMap(),
    val teacherIndex: Int = 0,
    val returnToReview: Boolean = false,
    val plan: CoverPlan? = null,
    val answers: Map<Consultation, Boolean> = emptyMap(),
    val choices: Map<String, String> = emptyMap(),
    val busy: String? = "Abriendo sustituciones…",
    val error: String? = null,
    val message: String? = null
) {
    fun hoursOf(teacherId: String): AbsenceHours = hours[teacherId] ?: AbsenceHours()
}

internal class SubstitutionViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = SubstitutionRepository(application)
    private val mutableState = MutableStateFlow(SubstitutionState())
    val state = mutableState.asStateFlow()
    private var started = false

    fun start(date: LocalDate) {
        if (started) return
        started = true
        mutableState.value = mutableState.value.copy(date = date, registerDate = date)
        viewModelScope.launch {
            try {
                val register = withContext(Dispatchers.IO) { repository.register() }
                mutableState.value = mutableState.value.copy(register = register)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                mutate { it.copy(error = "No se pudo leer el registro. Se conserva el archivo sin sobrescribirlo.") }
            }
            try {
                val source = withContext(Dispatchers.IO) { repository.timetable() }
                mutate { it.copy(timetable = source, busy = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                mutate { it.copy(busy = null, error = it.error ?: "No se pudo leer el horario. Vuelve a importarlo.") }
            }
        }
    }

    fun importTimetable(uri: Uri) {
        run("Importando horario…", "No se pudo importar. Comprueba que has elegido un paquete de horarios válido.") {
            val timetable = withContext(Dispatchers.IO) { repository.importTimetable(uri) }
            mutate { it.newDraft().copy(timetable = timetable, message = "Horario importado.") }
        }
    }

    fun tab(tab: SubstitutionTab) = edit { it.copy(tab = tab) }

    fun setDate(date: LocalDate) = edit { it.copy(date = date, registerDate = date) }

    fun setRegisterDate(date: LocalDate) = edit { it.copy(registerDate = date) }

    fun toggleTeacher(id: String) = edit { current ->
        val selected = if (id in current.selected) current.selected - id else current.selected + id
        current.copy(selected = selected)
    }

    fun setHours(hours: AbsenceHours) = edit { current ->
        val id = current.selected.getOrNull(current.teacherIndex) ?: return@edit current
        current.copy(hours = current.hours + (id to hours))
    }

    fun editTeacher(index: Int) = edit {
        it.copy(step = AbsenceStep.HOURS, teacherIndex = index, returnToReview = true)
    }

    fun next() = edit { current ->
        when (current.step) {
            AbsenceStep.TEACHERS -> {
                val problem = dateProblem(current)
                when {
                    problem != null -> current.copy(error = problem)
                    current.selected.isEmpty() -> current.copy(error = "Marca al menos un docente.")
                    else -> current.copy(step = AbsenceStep.HOURS, teacherIndex = 0, returnToReview = false)
                }
            }
            AbsenceStep.HOURS -> {
                val hours = current.hoursOf(current.selected[current.teacherIndex])
                when {
                    !hours.allDay && hours.start >= hours.end ->
                        current.copy(error = "La hora de fin debe ser posterior a la de inicio.")
                    current.returnToReview || current.teacherIndex == current.selected.lastIndex ->
                        current.copy(step = AbsenceStep.REVIEW, returnToReview = false)
                    else -> current.copy(teacherIndex = current.teacherIndex + 1)
                }
            }
            else -> current
        }
    }

    fun back() = edit { current ->
        when (current.step) {
            AbsenceStep.PROPOSALS -> current.copy(step = AbsenceStep.REVIEW)
            AbsenceStep.REVIEW -> current.copy(step = AbsenceStep.HOURS, teacherIndex = current.selected.lastIndex)
            AbsenceStep.HOURS -> when {
                current.returnToReview -> current.copy(step = AbsenceStep.REVIEW, returnToReview = false)
                current.teacherIndex > 0 -> current.copy(teacherIndex = current.teacherIndex - 1)
                else -> current.copy(step = AbsenceStep.TEACHERS)
            }
            else -> current
        }
    }

    fun propose() {
        val current = mutableState.value
        if (current.busy != null || current.step != AbsenceStep.REVIEW) return
        val problem = dateProblem(current)
        if (problem != null) {
            mutate { it.copy(error = problem) }
            return
        }
        calculate(current.copy(choices = emptyMap(), answers = emptyMap()), first = true)
    }

    fun choose(row: CoverRow, option: CoverOption) {
        val current = mutableState.value
        if (current.busy != null || option !in row.options) return
        calculate(current.copy(choices = current.choices + (row.key to option.teacher.id)))
    }

    fun reply(consultation: Consultation, canCover: Boolean) {
        val current = mutableState.value
        if (current.busy != null) return
        calculate(current.copy(answers = current.answers + (consultation to canCover)))
    }

    fun undoReply(consultation: Consultation) {
        val current = mutableState.value
        if (current.busy != null) return
        calculate(current.copy(answers = current.answers - consultation))
    }

    fun accept() {
        val plan = mutableState.value.plan?.takeIf { it.canAccept } ?: return
        run("Guardando sustituciones…", "No se pudo guardar la propuesta. El registro previo se conserva.") {
            val saved = withContext(Dispatchers.IO) { repository.confirm(plan) }
            val count = plan.proposedCount
            val message = when (count) {
                0 -> "Se han actualizado las asignaciones afectadas."
                1 -> "Se ha guardado 1 tramo."
                else -> "Se han guardado $count tramos."
            } + if (plan.pendingCount == 0) "" else " Quedan ${plan.pendingCount} tramos por revisar."
            mutate { it.newDraft().copy(register = saved, tab = SubstitutionTab.REGISTER, registerDate = plan.date, message = message) }
        }
    }

    fun cancel(cover: RegisteredCover) {
        run("Actualizando registro…", "La sustitución no se ha podido cancelar.") {
            val saved = withContext(Dispatchers.IO) { repository.cancel(cover.id) }
            mutate {
                it.copy(register = saved, plan = null, step = AbsenceStep.TEACHERS, message = "Sustitución cancelada.")
            }
        }
    }

    fun newDraft() = edit { it.newDraft().copy(tab = SubstitutionTab.NEW, message = null) }

    private fun calculate(input: SubstitutionState, first: Boolean = false) {
        val timetable = input.timetable ?: return
        val register = input.register ?: return
        run("Sustituyendo…", "No se pudieron calcular las propuestas. Revisa el horario importado.") {
            val absences = input.selected.map { Absence(input.date, it, input.hoursOf(it).period()) }
            val answers = input.answers.mapKeys { (question, _) -> question.id }
            val result = withContext(Dispatchers.Default) {
                SubstitutionPlanner.propose(timetable, input.date, absences, register, answers, input.choices)
            }
            if (first) delay(300)
            val validChoices = input.choices.filter { (key, id) ->
                result.rows.any { it.key == key && it.selected?.teacher?.id == id }
            }
            mutate { it.copy(step = AbsenceStep.PROPOSALS, plan = result, answers = input.answers, choices = validChoices) }
        }
    }

    private fun dateProblem(state: SubstitutionState): String? {
        val timetable = state.timetable ?: return "Importa primero el horario de sustituciones."
        if (state.register == null) return "El registro no está disponible."
        if (state.date !in timetable.validFrom..timetable.validThrough) {
            return "La fecha queda fuera de la vigencia del horario importado."
        }
        SchoolCalendarRepository.eventFor(state.date)?.let { return "Día no lectivo · ${it.title}" }
        if (state.date.dayOfWeek !in timetable.teachingDays) return "El horario no incluye clases ese día."
        return null
    }

    private fun run(busy: String, onFailure: String, task: suspend () -> Unit) {
        if (mutableState.value.busy != null) return
        mutate { it.copy(busy = busy, error = null, message = null) }
        viewModelScope.launch {
            try {
                task()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                mutate { it.copy(error = onFailure) }
            } finally {
                mutate { it.copy(busy = null) }
            }
        }
    }

    private inline fun edit(update: (SubstitutionState) -> SubstitutionState) {
        val current = mutableState.value
        if (current.busy == null) mutableState.value = update(current.copy(error = null))
    }

    private inline fun mutate(update: (SubstitutionState) -> SubstitutionState) {
        mutableState.value = update(mutableState.value)
    }

    private fun SubstitutionState.newDraft() = copy(
        step = AbsenceStep.TEACHERS, selected = emptyList(), hours = emptyMap(), teacherIndex = 0,
        returnToReview = false, choices = emptyMap(), answers = emptyMap(), plan = null
    )
}
