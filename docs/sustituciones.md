# Sustituciones de Primaria

## Preparar una sustitución

1. Abre **Sustituciones**. Importa el paquete privado de horarios y guardias en formato JSON. La edición del archivo aparece bajo el selector de docentes.
2. Elige la fecha y marca quién falta. Avanza por los docentes e indica si cada ausencia es de día completo o por horas. Usa **Atrás** o **Editar** para corregirlas.
3. Pulsa **Sustituir** en el resumen. Revisa las coberturas por tramo. **Cambiar** muestra otras opciones disponibles y sus minutos de sustitución. Si falta confirmar una cita o una disponibilidad, responde la consulta antes de asignar ese tramo.
4. Pulsa **Aceptar y registrar**. Puedes guardar los tramos cubiertos y dejar el resto para revisión. En **Registro** puedes consultar el día elegido y su semana, de lunes a domingo. Al cancelar un tramo se conserva la anotación y deja de sumar minutos.

El cálculo cruza las guardias con las clases y las ausencias. Si una ausencia parcial toca una clase, se cubre la sesión completa, repartida en tramos cuando cambia la disponibilidad. El orden es guardia verde, guardia negra y apoyo de PT. A igual prioridad se comparan los minutos del día, después los de la semana y, si el empate continúa, el turno anterior. El registro solo suma coberturas confirmadas que siguen vigentes.

Si comunicas otra ausencia del mismo día, se conservan las sustituciones confirmadas que siguen siendo posibles. Si alguna persona que cubría pasa a estar ausente, la propuesta avisa de qué asignación se cancelará al aceptar y vuelve a buscar cobertura para ese tramo.

## Actualizar el horario

El archivo de horarios contiene datos del centro. Se importa desde el selector privado de Android y queda guardado en el dispositivo junto con el registro. Actualízalo con **Actualizar horario** cuando recibas una revisión. La aplicación valida el nuevo archivo antes de reemplazar el anterior y conserva las sustituciones registradas.

La app calcula con la edición importada. Los cambios del Excel institucional requieren preparar e importar una edición nueva. Guarda los paquetes de cada centro fuera del repositorio y de la APK.

## Formato del paquete

| Campo | Contenido |
| --- | --- |
| `version`, `edition` | Versión del formato (`1`) y nombre visible de la edición |
| `validFrom`, `validThrough` | Fechas ISO incluidas en la vigencia del horario |
| `teachers` | `id` estable, `name`, `primary` y los indicadores opcionales `supportFallback` y `askWhenTied` |
| `activities` | `id` estable, `teacher`, `day`, `start`, `end`, `subject`, `group`, `type` y una `note` opcional |
| `guards` | `teacher`, `day`, `start`, `end` y `priority` (`GREEN` o `BLACK`) |
| `exceptions` | Lista opcional. Cada excepción incluye `id`, `day`, `start`, `end` y pasos ordenados con `teacher`, `priority` y, si se requiere, `question` |

`day` usa 1 para lunes y 7 para domingo. Las horas se guardan en minutos desde medianoche. Así, `540–600` representa de 09:00 a 10:00. Los identificadores de docentes y actividades deben mantenerse entre ediciones para conservar su vínculo con el registro.

Tipos de actividad admitidos: `LESSON` (requiere cobertura), `SUPPORT`, `COMPLEMENTARY`, `PARENTS`, `BLOCKED`, `NOTIFY` (muestra un aviso) y `REVIEW` (requiere revisión). Usa `REVIEW` con horas nulas para una clase cuyo intervalo sigue sin confirmar. En un paso de excepción se admite además la prioridad `SUPPORT` o `CONSULTED` para una disponibilidad confirmada.
