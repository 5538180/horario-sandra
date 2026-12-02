package es.sandra.horario.substitution

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters
import java.util.UUID

data class Period(val start: Int, val end: Int) {
    init {
        require(start in 0 until MINUTES_PER_DAY && end in (start + 1)..MINUTES_PER_DAY)
    }

    val minutes: Int get() = end - start
    val label: String get() = "${labelTime(start)}–${labelTime(end)}"

    fun overlaps(other: Period): Boolean = start < other.end && other.start < end

    fun contains(other: Period): Boolean = start <= other.start && end >= other.end

    companion object {
        const val MINUTES_PER_DAY = 1440
        val fullDay = Period(0, MINUTES_PER_DAY)

        fun labelTime(minute: Int): String =
            if (minute == MINUTES_PER_DAY) "24:00"
            else LocalTime.of(minute / 60, minute % 60).toString()
    }
}

data class Teacher(
    val id: String,
    val name: String,
    val primary: Boolean,
    val supportFallback: Boolean = false,
    val askWhenTied: Boolean = false
)

enum class ActivityType {
    LESSON, SUPPORT, COMPLEMENTARY, PARENTS, BLOCKED, NOTIFY, REVIEW
}

data class TimetableActivity(
    val id: String,
    val teacherId: String,
    val day: DayOfWeek,
    val period: Period?,
    val subject: String,
    val group: String,
    val type: ActivityType,
    val note: String = ""
) {
    val classLabel: String get() = listOf(subject, group).filter(String::isNotBlank).joinToString(" · ")
}

enum class CoverPriority(val label: String) {
    GREEN("Guardia verde"),
    BLACK("Guardia negra"),
    SUPPORT("Apoyo PT"),
    CONSULTED("Disponibilidad confirmada")
}

data class Guard(
    val teacherId: String,
    val day: DayOfWeek,
    val period: Period,
    val priority: CoverPriority
)

data class ExceptionStep(
    val teacherId: String,
    val priority: CoverPriority,
    val question: String? = null
)

data class CoverException(
    val id: String,
    val day: DayOfWeek,
    val period: Period,
    val steps: List<ExceptionStep>
)

data class SubstitutionTimetable(
    val edition: String,
    val validFrom: LocalDate,
    val validThrough: LocalDate,
    val teachers: List<Teacher>,
    val activities: List<TimetableActivity>,
    val guards: List<Guard>,
    val exceptions: List<CoverException>
) {
    val byTeacherId = teachers.associateBy { it.id }
    val teachingDays = activities.mapTo(mutableSetOf()) { it.day }
}

data class Absence(
    val date: LocalDate,
    val teacherId: String,
    val period: Period
)

data class RegisteredCover(
    val id: String,
    val date: LocalDate,
    val activityId: String,
    val period: Period,
    val absentId: String,
    val absentName: String,
    val substituteId: String,
    val substituteName: String,
    val classLabel: String,
    val priority: CoverPriority,
    val cancelled: Boolean = false
)

data class Workload(val dayMinutes: Int, val weekMinutes: Int)

data class SubstitutionRegister(
    val revision: Long = 0,
    val absences: List<Absence> = emptyList(),
    val covers: List<RegisteredCover> = emptyList()
) {
    fun workload(date: LocalDate, teacherId: String): Workload {
        val weekStart = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val weekEnd = weekStart.plusDays(6)
        val forTeacher = covers.filter { !it.cancelled && it.substituteId == teacherId }
        return Workload(
            dayMinutes = forTeacher.filter { it.date == date }.sumOf { it.period.minutes },
            weekMinutes = forTeacher.filter { it.date in weekStart..weekEnd }.sumOf { it.period.minutes }
        )
    }

    fun confirm(plan: CoverPlan): SubstitutionRegister {
        require(revision == plan.registerRevision) {
            "El registro ha cambiado. Vuelve a calcular la propuesta."
        }
        require(plan.canAccept) { "Completa las elecciones pendientes antes de guardar." }
        val saved = covers.map { cover ->
            if (cover.id in plan.replacedCoverIds) cover.copy(cancelled = true) else cover
        }.toMutableList()
        plan.rows.forEach { row ->
            val selected = row.selected ?: return@forEach
            require(saved.none {
                !it.cancelled && it.date == plan.date && it.period.overlaps(row.period) &&
                    (it.substituteId == selected.teacher.id || it.activityId == row.activity.id)
            }) { "Hay una cobertura simultánea o repetida. Vuelve a calcular." }
            val absent = plan.teacherNames.getValue(row.activity.teacherId)
            saved += RegisteredCover(
                id = UUID.randomUUID().toString(),
                date = plan.date,
                activityId = row.activity.id,
                period = row.period,
                absentId = row.activity.teacherId,
                absentName = absent,
                substituteId = selected.teacher.id,
                substituteName = selected.teacher.name,
                classLabel = row.activity.classLabel,
                priority = selected.priority
            )
        }
        return copy(
            revision = revision + 1,
            absences = (absences + plan.absences).distinct(),
            covers = saved
        )
    }

    fun cancel(coverId: String): SubstitutionRegister {
        if (covers.none { it.id == coverId && !it.cancelled }) return this
        return copy(
            revision = revision + 1,
            covers = covers.map { if (it.id == coverId) it.copy(cancelled = true) else it }
        )
    }
}

data class Consultation(val id: String, val question: String)

data class CoverOption(
    val teacher: Teacher,
    val priority: CoverPriority,
    val workload: Workload
)

data class CoverRow(
    val key: String,
    val activity: TimetableActivity,
    val period: Period,
    val options: List<CoverOption>,
    val selected: CoverOption?,
    val consultations: List<Consultation> = emptyList(),
    val status: String? = null,
    val requiresChoice: Boolean = false
)

data class CoverPlan(
    val date: LocalDate,
    val absences: List<Absence>,
    val teacherNames: Map<String, String>,
    val registerRevision: Long,
    val replacedCoverIds: Set<String>,
    val rows: List<CoverRow>,
    val warnings: List<String>
) {
    val proposedCount: Int get() = rows.count { it.selected != null }
    val pendingCount: Int get() = rows.count { it.selected == null && it.activity.type != ActivityType.NOTIFY }
    val canAccept: Boolean
        get() = (proposedCount > 0 || replacedCoverIds.isNotEmpty()) && rows.none { it.requiresChoice }
}
