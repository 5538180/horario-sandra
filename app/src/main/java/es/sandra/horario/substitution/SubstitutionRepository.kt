package es.sandra.horario.substitution

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.time.DayOfWeek
import java.time.LocalDate

internal class SubstitutionRepository(private val context: Context) {
    private val sourceFile = AtomicFile(File(context.noBackupFilesDir, "substitution-timetable.json"))
    private val registerFile = AtomicFile(File(context.noBackupFilesDir, "substitution-register.json"))

    fun timetable(): SubstitutionTimetable? = read(sourceFile)?.let(TimetableJson::decode)

    fun importTimetable(uri: Uri): SubstitutionTimetable {
        val content = context.contentResolver.openInputStream(uri)?.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(output.size() + count <= MAX_SOURCE_BYTES) {
                    "El archivo supera el tamaño máximo del horario."
                }
                output.write(buffer, 0, count)
            }
            output.toByteArray().toString(Charsets.UTF_8)
        } ?: error("No se pudo abrir el archivo de horarios.")
        val timetable = TimetableJson.decode(content)
        synchronized(fileLock) { write(sourceFile, content) }
        return timetable
    }

    fun register(): SubstitutionRegister = synchronized(fileLock) { loadRegister() }

    fun confirm(plan: CoverPlan): SubstitutionRegister = synchronized(fileLock) {
        loadRegister().confirm(plan).also { saveRegister(it) }
    }

    fun cancel(coverId: String): SubstitutionRegister = synchronized(fileLock) {
        val previous = loadRegister()
        val updated = previous.cancel(coverId)
        if (updated != previous) saveRegister(updated)
        updated
    }

    private fun loadRegister(): SubstitutionRegister =
        read(registerFile)?.let(RegisterJson::decode) ?: SubstitutionRegister()

    private fun saveRegister(register: SubstitutionRegister) {
        write(registerFile, RegisterJson.encode(register))
    }

    private fun read(file: AtomicFile): String? =
        try {
            file.readFully().toString(Charsets.UTF_8)
        } catch (_: FileNotFoundException) {
            null
        }

    private fun write(file: AtomicFile, content: String) {
        val output = file.startWrite()
        try {
            output.write(content.toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (failure: Exception) {
            file.failWrite(output)
            throw failure
        }
    }

    private companion object {
        const val MAX_SOURCE_BYTES = 512 * 1024
        val fileLock = Any()
    }
}

internal object TimetableJson {
    fun decode(content: String): SubstitutionTimetable {
        val json = JSONObject(content.removePrefix("\uFEFF"))
        require(json.getInt("version") == 1) { "Formato de horarios no compatible." }
        val edition = json.getString("edition").trim()
        val validFrom = LocalDate.parse(json.getString("validFrom"))
        val validThrough = LocalDate.parse(json.getString("validThrough"))
        require(edition.isNotBlank() && validThrough >= validFrom) { "Revisa la edición y la vigencia del horario." }

        val teachers = json.objects("teachers").map { row ->
            val id = row.identifier("id")
            val name = row.getString("name").trim()
            require(name.isNotEmpty()) { "Hay un docente sin nombre." }
            Teacher(id, name, row.getBoolean("primary"), row.optBoolean("supportFallback"), row.optBoolean("askWhenTied"))
        }
        val teacherIds = teachers.mapTo(mutableSetOf()) { it.id }
        require(teachers.isNotEmpty() && teacherIds.size == teachers.size) {
            "El horario requiere docentes con identificadores únicos."
        }

        fun JSONObject.teacherId(): String = identifier("teacher").also {
            require(it in teacherIds) { "Una fila del horario remite a un docente que falta en el archivo." }
        }

        val activities = json.objects("activities").map { row ->
            val type = ActivityType.valueOf(row.getString("type"))
            val period = if (row.isNull("start") && row.isNull("end")) null else row.period()
            require(period != null || type == ActivityType.REVIEW) {
                "Solo las actividades pendientes de revisión pueden carecer de hora."
            }
            TimetableActivity(
                row.identifier("id"), row.teacherId(), row.day(), period,
                row.getString("subject").trim(), row.optString("group").trim(), type, row.optString("note").trim()
            )
        }
        require(activities.isNotEmpty() && activities.map { it.id }.distinct().size == activities.size) {
            "Faltan actividades o se repiten identificadores en el horario."
        }
        val guards = json.objects("guards").map { row ->
            val priority = CoverPriority.valueOf(row.getString("priority"))
            require(priority == CoverPriority.GREEN || priority == CoverPriority.BLACK) {
                "El cuadro de guardias debe indicar guardia verde o negra."
            }
            Guard(row.teacherId(), row.day(), row.period(), priority)
        }.distinct()
        val exceptions = json.optionalObjects("exceptions").map { row ->
            val steps = row.objects("steps").map {
                ExceptionStep(
                    it.teacherId(), CoverPriority.valueOf(it.getString("priority")),
                    it.optString("question").trim().ifBlank { null }
                )
            }
            require(steps.isNotEmpty() && steps.distinctBy { it.teacherId }.size == steps.size) {
                "Una excepción debe tener pasos con docentes distintos."
            }
            CoverException(row.identifier("id"), row.day(), row.period(), steps)
        }
        require(exceptions.map { it.id }.distinct().size == exceptions.size &&
            exceptions.none { a -> exceptions.any { b -> a.id != b.id && a.day == b.day && a.period.overlaps(b.period) } }) {
            "Las excepciones tienen que identificar tramos sin solaparse."
        }
        return SubstitutionTimetable(edition, validFrom, validThrough, teachers, activities, guards, exceptions)
    }

    private fun JSONObject.day(): DayOfWeek = DayOfWeek.of(getInt("day"))

    private fun JSONObject.identifier(key: String): String = getString(key).also {
        require(it.matches(Regex("[a-zA-Z0-9_-]{1,120}"))) { "Identificador de horario inválido." }
    }
}

private object RegisterJson {
    fun decode(content: String): SubstitutionRegister {
        val json = JSONObject(content)
        require(json.getInt("version") == 1) { "Versión de registro no compatible." }
        val absences = json.objects("absences").map {
            Absence(LocalDate.parse(it.getString("date")), it.getString("teacher"), it.period())
        }
        val covers = json.objects("covers").map {
            RegisteredCover(
                it.getString("id"), LocalDate.parse(it.getString("date")), it.getString("activity"),
                it.period(), it.getString("absent"), it.getString("absentName"), it.getString("substitute"),
                it.getString("substituteName"), it.getString("classLabel"),
                CoverPriority.valueOf(it.getString("priority")), it.optBoolean("cancelled")
            )
        }
        return SubstitutionRegister(json.getLong("revision"), absences, covers)
    }

    fun encode(register: SubstitutionRegister): String {
        val absences = register.absences.map {
            JSONObject().put("date", it.date.toString()).put("teacher", it.teacherId).putPeriod(it.period)
        }
        val covers = register.covers.map {
            JSONObject().put("id", it.id).put("date", it.date.toString()).put("activity", it.activityId)
                .putPeriod(it.period).put("absent", it.absentId).put("absentName", it.absentName)
                .put("substitute", it.substituteId).put("substituteName", it.substituteName)
                .put("classLabel", it.classLabel).put("priority", it.priority.name).put("cancelled", it.cancelled)
        }
        return JSONObject().put("version", 1).put("revision", register.revision)
            .put("absences", JSONArray(absences)).put("covers", JSONArray(covers)).toString()
    }

    private fun JSONObject.putPeriod(period: Period): JSONObject = put("start", period.start).put("end", period.end)
}

private fun JSONObject.period(): Period = Period(getInt("start"), getInt("end"))

private fun JSONObject.objects(key: String): List<JSONObject> = getJSONArray(key).objects()

private fun JSONObject.optionalObjects(key: String): List<JSONObject> = optJSONArray(key)?.objects().orEmpty()

private fun JSONArray.objects(): List<JSONObject> = List(length(), ::getJSONObject)
