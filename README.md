# Todo Planner Backend

API REST para gestionar tareas y responsables, soportar importacion masiva (JSON/CSV/TXT) y generar reportes ejecutivos en Excel.

## 1. Finalidad

Este backend resuelve tres necesidades operativas clave:

- Gestion de tareas con reglas de validacion.
- Administracion de responsables y reasignacion segura al eliminar.
- Reporteria de avance y riesgos con exportacion XLSX.

## 2. Stack

- Java 21
- Spring Boot 4.1.0
- Spring Web + Validation
- Jackson
- springdoc OpenAPI (Swagger UI)
- Apache POI (Excel)
- Persistencia en archivos JSON locales

## 3. Arquitectura

```mermaid
flowchart TB
  Client[Frontend Angular / Cliente HTTP] --> C1[TaskController]
  Client --> C2[ResponsibleController]

  C1 --> TS[TaskService]
  C2 --> RS[ResponsibleService]
  C2 --> TS

  TS --> TASKS[(tasks.json)]
  TS --> TSEED[(tasks-seed.json)]
  RS --> RESPS[(responsibles.json)]
  RS --> RSEED[(responsibles-seed.json)]

  TS --> XLSX[Generacion Excel POI]
  TS --> REPORT[TaskProgressReport]
```

## 4. Flujo de importacion

```mermaid
sequenceDiagram
  participant U as Usuario
  participant FE as Frontend
  participant TC as TaskController
  participant TS as TaskService
  participant RS as ResponsibleService

  U->>FE: Carga archivo json/csv/txt
  FE->>TC: POST /api/tasks/import (multipart file)
  TC->>TS: importTasksFromFile(fileName, content)
  TS->>TS: Parse segun extension
  TS->>TS: Normaliza campos y estado
  TS->>RS: Resuelve responsibleId por correo o default
  TS->>TS: Valida y persiste tareas exitosas
  TS-->>TC: TaskImportResult(total, success, failed)
  TC-->>FE: Resultado de importacion
```

## 5. Configuracion

Archivo:

- src/main/resources/application.properties

Valores por defecto:

- server.port=8080
- tasks.storage.path=src/main/resources/static/tasks.json
- tasks.seed.path=classpath:static/tasks-seed.json
- responsibles.storage.path=src/main/resources/static/responsibles.json
- responsibles.seed.path=classpath:static/responsibles-seed.json
- springdoc.api-docs.path=/api-docs
- springdoc.swagger-ui.path=/swagger-ui.html

## 6. Endpoints

Base URL local:

- http://localhost:8080

Tareas:

- GET /api/tasks
- POST /api/tasks
- PUT /api/tasks/{id}
- DELETE /api/tasks/{id}
- POST /api/tasks/import
- GET /api/tasks/report
- GET /api/tasks/report/export

Responsables:

- GET /api/responsibles
- POST /api/responsibles
- PUT /api/responsibles/{id}
- DELETE /api/responsibles/{id}

Swagger:

- UI: http://localhost:8080/swagger-ui.html
- OpenAPI JSON: http://localhost:8080/api-docs

## 7. Modelo de datos (resumen)

Task:

- id
- nombre
- status
- fechaInicio
- fechaFin
- observaciones
- proyecto
- origen
- responsibleId

Responsible:

- id
- nombreCompleto
- correoContacto
- telefono

## 8. Reglas de negocio relevantes

- El estado invalido en importacion se normaliza a por iniciar.
- Si fechaInicio viene vacia en importacion, se usa fecha actual.
- Si proyecto u origen vienen vacios, se asignan valores por defecto.
- Si responsibleId no viene, intenta resolver por correo; si no, usa responsable por defecto.
- Al eliminar un responsable, las tareas se reasignan automaticamente a otro responsable existente.
- Debe existir al menos un responsable en el sistema.

## 9. Exportacion de reporte Excel

Endpoint:

- GET /api/tasks/report/export

Entrega un .xlsx con hojas:

- Resumen Ejecutivo
- Detalle Tareas
- Riesgos

Incluye metricas globales, distribucion por estado/proyecto/responsable, y trazabilidad operativa por tarea.

## 10. Ejecucion local

Prerequisitos:

- JDK 21
- Gradle Wrapper incluido

Comandos:

```bash
# Ejecutar API
./gradlew bootRun

# Compilar
./gradlew build

# Tests
./gradlew test
```

En Windows PowerShell:

```powershell
.\gradlew.bat bootRun
.\gradlew.bat build
.\gradlew.bat test
```

## 11. Formatos de importacion soportados

JSON:

```json
[
  {
    "nombre": "Analisis funcional",
    "status": "por iniciar",
    "fechaInicio": "2026-08-01",
    "fechaFin": "2026-08-05",
    "observaciones": "Coordinar kickoff",
    "proyecto": "HCIS",
    "origen": "import",
    "responsableCorreo": "responsable@empresa.com"
  }
]
```

CSV:

```csv
nombre,estado,fechaInicio,fechaFin,observaciones,proyecto,origen,responsableCorreo
Analisis funcional,por iniciar,2026-08-01,2026-08-05,Coordinar kickoff,HCIS,import,responsable@empresa.com
```

TXT:

```txt
Analisis funcional|por iniciar|2026-08-01|2026-08-05|Coordinar kickoff|HCIS|import|responsable@empresa.com
```

## 12. Estructura de carpetas

```text
src/main/java/com/todoplanner/backend/
  controller/
  model/
  service/
src/main/resources/
  application.properties
  static/
    tasks.json
    tasks-seed.json
    responsibles.json
    responsibles-seed.json
```

## 13. Troubleshooting rapido

- Error SSL al hacer push: configurar git local con http.sslBackend=schannel.
- Error de importacion: validar delimitadores, encabezados y codificacion UTF-8.
- tasks/responsibles vacios o corruptos: revisar archivos JSON en src/main/resources/static.
- Swagger no abre: validar que la app este arriba en puerto 8080.

## 14. Proximos pasos sugeridos

- Migrar persistencia a base de datos (PostgreSQL) con Flyway.
- Agregar autenticacion y autorizacion por rol.
- Auditoria de cambios por entidad.
- Tests de integracion para importacion y exportacion.
