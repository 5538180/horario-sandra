package es.sandra.horario

import es.sandra.horario.substitution.Absence
import es.sandra.horario.substitution.ActivityType
import es.sandra.horario.substitution.CoverException
import es.sandra.horario.substitution.CoverPriority
import es.sandra.horario.substitution.ExceptionStep
import es.sandra.horario.substitution.Guard
import es.sandra.horario.substitution.Period
import es.sandra.horario.substitution.RegisteredCover
import es.sandra.horario.substitution.SubstitutionPlanner
import es.sandra.horario.substitution.SubstitutionRegister
import es.sandra.horario.substitution.SubstitutionTimetable
import es.sandra.horario.substitution.Teacher
import es.sandra.horario.substitution.TimetableActivity
import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SubstitutionPlannerTest {
    private val friday = LocalDate.of(2026, 11, 6)
    private val monday = friday.minusDays(4)
    private val wholeLesson = Period(540, 600)
    private val firstHalf = Period(540, 570)
    private val secondHalf = Period(570, 600)

    @Test
    fun unaAusenciaBreveCubreTodaLaSesionRespetandoLosLimitesDeLasGuardias() {
        val source = source(
            listOf(
                activity("class", "absent"),
                activity("free-first", "green", firstHalf, ActivityType.COMPLEMENTARY),
                activity("free-second", "black", secondHalf, ActivityType.SUPPORT)
            ),
            listOf(guard("green", firstHalf), guard("black", secondHalf, CoverPriority.BLACK))
        )
        val plan = SubstitutionPlanner.propose(source, friday, listOf(absent("absent", Period(544, 548))), SubstitutionRegister())

        assertEquals(listOf(firstHalf, secondHalf), plan.rows.map { it.period })
        assertEquals(listOf("green", "black"), plan.rows.map { it.selected?.teacher?.id })
    }

    @Test
    fun guardiasContiguasDeLaMismaPrioridadNoCortanLaClase() {
        val source = source(
            listOf(activity("class", "absent"), activity("free", "green", type = ActivityType.COMPLEMENTARY)),
            listOf(guard("green", firstHalf), guard("green", secondHalf))
        )
        val plan = SubstitutionPlanner.propose(source, friday, listOf(absent("absent")), SubstitutionRegister())

        assertEquals(wholeLesson, plan.rows.single().period)
        assertEquals("green", plan.rows.single().selected?.teacher?.id)
    }

    @Test
    fun eligePersonasDistintasParaClasesSimultaneasYEvaluaSuHorarioIndividual() {
        val source = source(
            listOf(
                activity("first", "absent"),
                activity("second", "absent2"),
                activity("own-class", "black"),
                activity("free", "green", type = ActivityType.COMPLEMENTARY),
                activity("support", "support", type = ActivityType.SUPPORT)
            ),
            listOf(guard("green"), guard("black", priority = CoverPriority.BLACK))
        )
        val plan = SubstitutionPlanner.propose(source, friday, listOf(absent("absent"), absent("absent2")), SubstitutionRegister())

        assertEquals(listOf("green", "support"), plan.rows.map { it.selected?.teacher?.id })
        assertTrue(plan.rows.none { row -> row.options.any { it.teacher.id == "black" } })
    }

    @Test
    fun priorizaElColorLaCargaDiariaLaSemanalYLaRotacion() {
        val green = activity("free-green", "green", type = ActivityType.COMPLEMENTARY)
        val black = activity("free-black", "black", type = ActivityType.SUPPORT)
        val testActivities = listOf(activity("class", "absent"), green, black)
        val dateAbsence = listOf(absent("absent"))
        val register = SubstitutionRegister(covers = listOf(
            registered("yesterday", friday.minusDays(1), "green", Period(600, 660)),
            registered("today", friday, "green", Period(600, 630))
        ))
        val differentColors = source(testActivities, listOf(guard("green"), guard("black", priority = CoverPriority.BLACK)))
        val sameColor = source(testActivities, listOf(guard("green"), guard("black")))

        val priority = SubstitutionPlanner.propose(differentColors, friday, dateAbsence, register)
        assertEquals("green", priority.rows.single().selected?.teacher?.id)
        val daily = SubstitutionPlanner.propose(sameColor, friday, dateAbsence, register)
        assertEquals("black", daily.rows.single().selected?.teacher?.id)
        val week = SubstitutionPlanner.propose(sameColor, friday, dateAbsence, register.cancel("today"))
        assertEquals("black", week.rows.single().selected?.teacher?.id)

        val oldHistory = SubstitutionRegister(covers = listOf(
            registered("older", friday.minusDays(10), "green", wholeLesson),
            registered("newer", friday.minusDays(9), "black", wholeLesson)
        ))
        val tie = SubstitutionPlanner.propose(sameColor, friday, dateAbsence, oldHistory)
        assertEquals("green", tie.rows.single().selected?.teacher?.id)
    }

    @Test
    fun permiteElegirAntesDeConfirmarYCuentaSoloLosMinutosAceptados() {
        val source = source(
            listOf(
                activity("class", "absent"),
                activity("free", "choice", type = ActivityType.COMPLEMENTARY),
                activity("other", "black", type = ActivityType.SUPPORT)
            ),
            listOf(guard("choice", priority = CoverPriority.BLACK), guard("black", priority = CoverPriority.BLACK))
        )
        val history = SubstitutionRegister()
        val draft = SubstitutionPlanner.propose(source, friday, listOf(absent("absent")), history)
        assertNull(draft.rows.single().selected)
        assertFalse(draft.canAccept)

        val key = draft.rows.single().key
        val selected = SubstitutionPlanner.propose(
            source, friday, listOf(absent("absent")), history, choices = mapOf(key to "choice")
        )
        assertTrue(selected.canAccept)
        assertEquals(0, history.workload(friday, "choice").dayMinutes)
        val saved = history.confirm(selected)
        assertEquals(60, saved.workload(friday, "choice").dayMinutes)
        assertEquals(60, saved.workload(friday, "choice").weekMinutes)
        assertEquals(0, saved.workload(friday, "black").weekMinutes)
        assertThrows(IllegalArgumentException::class.java) { saved.confirm(selected) }
        assertEquals(0, saved.cancel(saved.covers.single().id).workload(friday, "choice").weekMinutes)
    }

    @Test
    fun respetaLaSecuenciaDeConsultasYEsperaUnaRespuesta() {
        val period = Period(660, 690)
        val activities = listOf(
            activity("class", "absent", period, day = DayOfWeek.MONDAY),
            activity("appointment", "support", period, ActivityType.PARENTS, DayOfWeek.MONDAY),
            activity("second-support", "second-support", period, ActivityType.SUPPORT, DayOfWeek.MONDAY),
            activity("unclear", "second-choice", null, ActivityType.REVIEW, DayOfWeek.MONDAY)
        )
        val rule = CoverException("monday", DayOfWeek.MONDAY, period, listOf(
            ExceptionStep("support", CoverPriority.SUPPORT, "¿Puede cubrir la persona de apoyo?"),
            ExceptionStep("second-choice", CoverPriority.CONSULTED, "¿Puede cubrir la especialista?"),
            ExceptionStep("second-support", CoverPriority.SUPPORT)
        ))
        val source = source(activities, emptyList(), listOf(rule))
        val absences = listOf(Absence(monday, "absent", Period.fullDay))
        val register = SubstitutionRegister()
        val first = SubstitutionPlanner.propose(source, monday, absences, register).rows.single()
        assertNull(first.selected)
        val firstId = first.consultations.single().id
        val next = SubstitutionPlanner.propose(source, monday, absences, register, mapOf(firstId to false)).rows.single()
        assertNull(next.selected)
        val secondId = next.consultations.single().id
        val afterConfirmation = SubstitutionPlanner.propose(
            source, monday, absences, register, mapOf(firstId to false, secondId to true)
        )
        assertEquals("second-choice", afterConfirmation.rows.single().selected?.teacher?.id)
        val fallback = SubstitutionPlanner.propose(
            source, monday, absences, register, mapOf(firstId to false, secondId to false)
        )
        assertEquals("second-support", fallback.rows.single().selected?.teacher?.id)
    }

    @Test
    fun unaAusenciaNuevaConservaLasCoberturasValidasYRecalculaLasAfectadas() {
        val source = source(
            listOf(
                activity("class", "absent"),
                activity("other-class", "absent2", Period(600, 660)),
                activity("free", "green", type = ActivityType.COMPLEMENTARY),
                activity("other", "black", type = ActivityType.SUPPORT)
            ),
            listOf(guard("green"), guard("black", priority = CoverPriority.BLACK))
        )
        val history = SubstitutionRegister(
            absences = listOf(absent("absent"), absent("absent2")),
            covers = listOf(
                registered("previous", friday, "green", wholeLesson, "class", "absent"),
                registered("kept", friday, "black", Period(600, 660), "other-class", "absent2")
            )
        )
        val plan = SubstitutionPlanner.propose(source, friday, listOf(absent("green")), history)
        assertEquals(setOf("previous"), plan.replacedCoverIds)
        assertEquals("black", plan.rows.single().selected?.teacher?.id)
        val saved = history.confirm(plan)
        assertTrue(saved.covers.first { it.id == "previous" }.cancelled)
        assertFalse(saved.covers.first { it.id == "kept" }.cancelled)
        assertEquals(120, saved.workload(friday, "black").dayMinutes)
    }

    private fun source(
        activities: List<TimetableActivity>,
        guards: List<Guard>,
        exceptions: List<CoverException> = emptyList()
    ) = SubstitutionTimetable(
        "Horario de prueba", monday, friday,
        listOf(
            Teacher("absent", "Docente A", true),
            Teacher("absent2", "Docente B", true),
            Teacher("green", "Zeta", true),
            Teacher("black", "Alfa", true),
            Teacher("choice", "Docente con elección", true, askWhenTied = true),
            Teacher("support", "Apoyo A", true, supportFallback = true),
            Teacher("second-support", "Apoyo B", true, supportFallback = true),
            Teacher("second-choice", "Especialista", false)
        ),
        activities, guards, exceptions
    )

    private fun activity(
        key: String,
        teacher: String,
        period: Period? = wholeLesson,
        type: ActivityType = ActivityType.LESSON,
        day: DayOfWeek = DayOfWeek.FRIDAY
    ) = TimetableActivity(key, teacher, day, period, "Clase de prueba", "3.º", type)

    private fun guard(
        teacher: String,
        period: Period = wholeLesson,
        priority: CoverPriority = CoverPriority.GREEN
    ) = Guard(teacher, DayOfWeek.FRIDAY, period, priority)

    private fun absent(teacher: String, period: Period = Period.fullDay) = Absence(friday, teacher, period)

    private fun registered(
        id: String,
        date: LocalDate,
        teacher: String,
        period: Period,
        activity: String = "other-activity",
        absent: String = "absent2"
    ) = RegisteredCover(id, date, activity, period, absent, "Docente ausente", teacher,
        "Docente que cubre", "Grupo de prueba", CoverPriority.GREEN)
}
