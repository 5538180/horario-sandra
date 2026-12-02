package es.sandra.horario.substitution

import java.time.LocalDate

object SubstitutionPlanner {
    fun propose(
        timetable: SubstitutionTimetable,
        date: LocalDate,
        absences: List<Absence>,
        register: SubstitutionRegister,
        answers: Map<String, Boolean> = emptyMap(),
        choices: Map<String, String> = emptyMap()
    ): CoverPlan {
        require(date in timetable.validFrom..timetable.validThrough) {
            "La fecha queda fuera de la vigencia del horario importado."
        }
        require(date.dayOfWeek in timetable.teachingDays) { "El horario no incluye clases ese día." }
        require(absences.isNotEmpty() && absences.all {
            it.date == date && it.teacherId in timetable.byTeacherId
        }) { "Selecciona docentes del horario para la fecha elegida." }
        return PlanningDay(timetable, date, absences, register, answers).build(choices)
    }

    private data class Need(val activity: TimetableActivity, val period: Period) {
        val key: String get() = "${activity.id}:${period.start}-${period.end}"
    }

    private data class Supply(
        val options: List<CoverOption> = emptyList(),
        val consultations: List<Consultation> = emptyList()
    ) {
        fun preferred(keep: String? = null): List<CoverOption> {
            val hasGuard = options.any { it.priority == CoverPriority.GREEN || it.priority == CoverPriority.BLACK }
            return if (hasGuard) options.filter { it.priority != CoverPriority.SUPPORT || it.teacher.id == keep }
            else options
        }
    }

    private class PlanningDay(
        private val timetable: SubstitutionTimetable,
        private val date: LocalDate,
        private val newAbsences: List<Absence>,
        register: SubstitutionRegister,
        private val answers: Map<String, Boolean>
    ) {
        private val absenceByTeacher = (register.absences.filter { it.date == date } + newAbsences)
            .groupBy { it.teacherId }
        private val teacherOrder = absenceByTeacher.keys.withIndex().associate { it.value to it.index }
        private val activityByTeacher = timetable.activities.filter { it.day == date.dayOfWeek }
            .groupBy { it.teacherId }
        private val activities = activityByTeacher.values.flatten()
        private val guards = timetable.guards.filter { it.day == date.dayOfWeek }
        private val exceptions = timetable.exceptions.filter { it.day == date.dayOfWeek }
        private val alreadySaved = register.covers.filter { !it.cancelled && it.date == date }
        private val replaced = alreadySaved.filter { isAbsent(it.substituteId, it.period) }
        private val preserved = alreadySaved - replaced.toSet()
        private val effectiveRegister = register.copy(covers = register.covers - replaced.toSet())
        private val workloads = timetable.teachers.associate { it.id to effectiveRegister.workload(date, it.id) }
        private val lastTurns = effectiveRegister.covers.withIndex().filter { !it.value.cancelled }
            .associate { it.value.substituteId to it.index }

        fun build(manualChoices: Map<String, String>): CoverPlan {
            val affected = activities.filter { activity ->
                activity.type in coverageTypes && absenceByTeacher[activity.teacherId].orEmpty().any { absence ->
                    activity.period?.overlaps(absence.period) ?: true
                }
            }
            val needs = splitNeeds(affected)
            val selected = linkedMapOf<Need, CoverOption>()
            val unavailableChoices = mutableListOf<String>()
            needs.forEach { need ->
                if (need.activity.type != ActivityType.LESSON) return@forEach
                val teacherId = manualChoices[need.key] ?: return@forEach
                val option = supplyFor(need.period, selected).options.find { it.teacher.id == teacherId }
                if (option == null) unavailableChoices += need.period.label else selected[need] = option
            }

            val ordered = needs.sortedWith(compareBy<Need>({ it.period.start }, {
                supplyFor(it.period, emptyMap()).options.size
            }, { teacherOrder.getValue(it.activity.teacherId) }, { it.activity.id }))
            ordered.forEach { need ->
                if (need in selected || need.activity.type != ActivityType.LESSON) return@forEach
                val options = ranked(supplyFor(need.period, selected).preferred(), selected)
                if (!needsDecision(options)) options.firstOrNull()?.let { selected[need] = it }
            }
            // A simultaneous allocation can resolve a previously open choice by using one of its teachers.
            ordered.forEach { need ->
                if (need in selected || need.activity.type != ActivityType.LESSON) return@forEach
                val options = ranked(supplyFor(need.period, selected).preferred(), selected)
                if (!needsDecision(options)) options.firstOrNull()?.let { selected[need] = it }
            }

            val rows = needs.map { need ->
                val assigned = selected[need]
                val otherAssignments = if (assigned == null) selected else selected - need
                val supply = supplyFor(need.period, otherAssignments)
                val options = ranked(supply.preferred(assigned?.teacher?.id), otherAssignments)
                toRow(need, assigned, options, supply.consultations)
            }
            val warnings = affected.filter { it.period == null }.map { activity ->
                "${nameOf(activity.teacherId)} · ${activity.classLabel}: revisa la hora en el horario de origen."
            } + replaced.map { cover ->
                "${cover.period.label} · ${cover.substituteName} ya no puede cubrir ${cover.classLabel}. " +
                    "La asignación anterior se marcará como cancelada al aceptar."
            } + unavailableChoices.distinct().map { period ->
                "La elección anterior de $period ya no está disponible. Se ha revisado ese tramo."
            }
            return CoverPlan(
                date = date,
                absences = newAbsences,
                teacherNames = timetable.teachers.associate { it.id to it.name },
                registerRevision = effectiveRegister.revision,
                replacedCoverIds = replaced.mapTo(mutableSetOf()) { it.id },
                rows = rows,
                warnings = warnings
            )
        }

        private fun splitNeeds(affected: List<TimetableActivity>): List<Need> {
            val periods = activities.mapNotNull { it.period } + guards.map { it.period } +
                exceptions.map { it.period } + alreadySaved.map { it.period } +
                absenceByTeacher.values.flatten().map { it.period }
            val boundaries = periods.flatMap { listOf(it.start, it.end) }.distinct().sorted()
            val bySlice = boundaries.zipWithNext().map { (start, end) ->
                val slice = Period(start, end)
                val active = affected.filter { activity ->
                    activity.period?.contains(slice) == true &&
                        preserved.none { it.activityId == activity.id && it.period.contains(slice) }
                }
                val supply = supplyFor(slice, emptyMap(), recordedAnswers = emptyMap())
                val signature = SliceSignature(
                    active.map { it.id },
                    supply.options.map { it.teacher.id to it.priority },
                    supply.consultations.map { it.id },
                    exceptions.firstOrNull { it.period.contains(slice) }?.id
                )
                Slice(slice, active, signature)
            }
            // Keep a lesson together when the candidates and simultaneous classes are the same.
            val joined = mutableListOf<Slice>()
            bySlice.forEach { next ->
                val previous = joined.lastOrNull()
                if (previous != null && previous.signature == next.signature &&
                    previous.period.end == next.period.start) {
                    joined[joined.lastIndex] = previous.copy(period = Period(previous.period.start, next.period.end))
                } else {
                    joined += next
                }
            }
            return joined.flatMap { slice -> slice.activities.map { Need(it, slice.period) } }
        }

        private fun supplyFor(
            period: Period,
            booked: Map<Need, CoverOption>,
            recordedAnswers: Map<String, Boolean> = answers
        ): Supply {
            fun unavailable(teacherId: String, rejectUnclearActivity: Boolean = true): Boolean =
                isAbsent(teacherId, period) ||
                    activityByTeacher[teacherId].orEmpty().any {
                        it.type in protectedTypes && (it.period?.overlaps(period) ?: rejectUnclearActivity)
                    } ||
                    preserved.any { it.substituteId == teacherId && it.period.overlaps(period) } ||
                    booked.any { (need, option) -> option.teacher.id == teacherId && need.period.overlaps(period) }

            val exception = exceptions.firstOrNull { it.period.contains(period) }
            if (exception != null) {
                for (step in exception.steps) {
                    if (unavailable(step.teacherId, rejectUnclearActivity = step.question == null)) continue
                    if (step.question == null) {
                        if (periodCoveredBy(step.teacherId, period, disposableTypes)) {
                            return Supply(listOf(option(step.teacherId, step.priority)))
                        }
                        continue
                    }
                    val id = "exception:${exception.id}:${step.teacherId}"
                    when (recordedAnswers[id]) {
                        true -> return Supply(listOf(option(step.teacherId, step.priority)))
                        false -> continue
                        null -> return Supply(consultations = listOf(Consultation(id, step.question)))
                    }
                }
                return Supply()
            }

            val options = guards.groupBy { it.teacherId to it.priority }.entries.filter { (key, slots) ->
                val (teacherId, _) = key
                timetable.byTeacherId.getValue(teacherId).primary && !unavailable(teacherId) &&
                    covers(period, slots.map { it.period }) && periodCoveredBy(teacherId, period, disposableTypes)
            }.map { (key, _) -> option(key.first, key.second) }.sortedBy { it.priority }
                .distinctBy { it.teacher.id }.toMutableList()
            val questions = mutableListOf<Consultation>()
            timetable.teachers.filter { it.primary && it.supportFallback && !unavailable(it.id) }.forEach { teacher ->
                if (options.any { it.teacher.id == teacher.id }) return@forEach
                val appointment = activityByTeacher[teacher.id].orEmpty().firstOrNull {
                    it.type == ActivityType.PARENTS && it.period?.contains(period) == true
                }
                if (appointment != null) {
                    val id = "parents:${appointment.id}"
                    when (recordedAnswers[id]) {
                        true -> options += option(teacher.id, CoverPriority.SUPPORT)
                        false -> Unit
                        null -> questions += Consultation(id, "¿${teacher.name} puede cubrir? Confirma que no tiene cita con una familia.")
                    }
                } else if (periodCoveredBy(teacher.id, period, setOf(ActivityType.SUPPORT))) {
                    options += option(teacher.id, CoverPriority.SUPPORT)
                }
            }
            return Supply(options, questions)
        }

        private fun periodCoveredBy(teacherId: String, period: Period, allowed: Set<ActivityType>): Boolean =
            covers(period, activityByTeacher[teacherId].orEmpty().filter { it.type in allowed }.mapNotNull { it.period })

        private fun covers(period: Period, spans: List<Period>): Boolean {
            var coveredTo = period.start
            for (slot in spans.sortedBy { it.start }) {
                if (slot.start > coveredTo) break
                if (slot.end > coveredTo) coveredTo = slot.end
                if (coveredTo >= period.end) return true
            }
            return false
        }

        private fun isAbsent(teacherId: String, period: Period): Boolean =
            absenceByTeacher[teacherId].orEmpty().any { it.period.overlaps(period) }

        private fun nameOf(teacherId: String): String = timetable.byTeacherId.getValue(teacherId).name

        private fun option(teacherId: String, priority: CoverPriority): CoverOption =
            CoverOption(timetable.byTeacherId.getValue(teacherId), priority, workloads.getValue(teacherId))

        private fun ranked(options: List<CoverOption>, booked: Map<Need, CoverOption>): List<CoverOption> {
            val tentative = booked.entries.groupingBy { it.value.teacher.id }
                .fold(0) { total, (need, _) -> total + need.period.minutes }
            return options.sortedWith(compareBy<CoverOption>({ it.priority.ordinal },
                { it.workload.dayMinutes + tentative.getOrDefault(it.teacher.id, 0) },
                { it.workload.weekMinutes + tentative.getOrDefault(it.teacher.id, 0) },
                { lastTurns[it.teacher.id] ?: -1 },
                { it.teacher.name }))
        }

        private fun toRow(
            need: Need,
            selected: CoverOption?,
            options: List<CoverOption>,
            questions: List<Consultation>
        ): CoverRow {
            val activity = need.activity
            if (activity.type == ActivityType.NOTIFY || activity.type == ActivityType.REVIEW) {
                val status = activity.note.ifBlank {
                    if (activity.type == ActivityType.NOTIFY) "Avisar a la docente pertinente"
                    else "Sin cobertura: requiere revisión de la asignatura y el grupo."
                }
                return CoverRow(need.key, activity, need.period, emptyList(), null, status = status)
            }
            val requiresChoice = selected == null && needsDecision(options)
            val status = when {
                selected != null -> null
                requiresChoice -> "Elige entre docentes de la misma prioridad."
                questions.isNotEmpty() -> "Consulta pendiente de respuesta."
                else -> "Sin cobertura: requiere revisión."
            }
            val canOfferConsultations = options.none { it.priority == CoverPriority.GREEN || it.priority == CoverPriority.BLACK }
            return CoverRow(need.key, activity, need.period, options, selected,
                if (canOfferConsultations) questions else emptyList(), status, requiresChoice)
        }
    }

    private data class SliceSignature(
        val classes: List<String>,
        val options: List<Pair<String, CoverPriority>>,
        val consultations: List<String>,
        val exceptionId: String?
    )

    private data class Slice(
        val period: Period,
        val activities: List<TimetableActivity>,
        val signature: SliceSignature
    )

    private fun needsDecision(options: List<CoverOption>): Boolean {
        val firstRank = options.firstOrNull()?.priority ?: return false
        val samePriority = options.takeWhile { it.priority == firstRank }
        return samePriority.size > 1 && samePriority.any { it.teacher.askWhenTied }
    }

    private val coverageTypes = setOf(ActivityType.LESSON, ActivityType.NOTIFY, ActivityType.REVIEW)
    private val protectedTypes = coverageTypes + ActivityType.BLOCKED
    private val disposableTypes = setOf(ActivityType.SUPPORT, ActivityType.COMPLEMENTARY)
}
