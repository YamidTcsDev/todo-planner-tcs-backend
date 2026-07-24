package com.todoplanner.backend.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.todoplanner.backend.model.Task;
import com.todoplanner.backend.model.TaskImportResult;
import com.todoplanner.backend.model.TaskProgressReport;
import com.todoplanner.backend.model.TaskStatus;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

@Service
public class TaskService {

    private static final String DEFAULT_PROJECT = "General";
    private static final String DEFAULT_ORIGIN = "manual";

    private final ObjectMapper objectMapper;
    private final Path storagePath;
    private final String seedPath;
    private final ResponsibleService responsibleService;

    public TaskService(
            @Value("${tasks.storage.path}") String storagePath,
            @Value("${tasks.seed.path:classpath:static/tasks-seed.json}") String seedPath,
            ResponsibleService responsibleService
    ) {
        this.objectMapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        this.storagePath = Path.of(storagePath);
        this.seedPath = seedPath;
        this.responsibleService = responsibleService;
        initializeStorage();
        applySeedTasks();
    }

    public synchronized List<Task> getAllTasks() {
        return readTasks();
    }

    public synchronized Task createTask(Task task) {
        List<Task> tasks = readTasks();
        normalizeTask(task, false, 0, List.of());
        validateResponsibleId(task.getResponsibleId());

        task.setId(UUID.randomUUID().toString());
        tasks.add(task);
        writeTasks(tasks);
        return task;
    }

    public synchronized Task updateTask(String id, Task updatedTask) {
        List<Task> tasks = readTasks();
        Task existing = tasks.stream()
                .filter(task -> task.getId().equals(id))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No existe la tarea con id: " + id));

        existing.setNombre(updatedTask.getNombre());
        existing.setStatus(updatedTask.getStatus());
        existing.setFechaInicio(updatedTask.getFechaInicio());
        existing.setFechaFin(updatedTask.getFechaFin());
        existing.setObservaciones(updatedTask.getObservaciones());
        existing.setProyecto(updatedTask.getProyecto());
        existing.setOrigen(updatedTask.getOrigen());
        existing.setResponsibleId(updatedTask.getResponsibleId());

        normalizeTask(existing, false, 0, List.of());
        validateResponsibleId(existing.getResponsibleId());

        writeTasks(tasks);
        return existing;
    }

    public synchronized void deleteTask(String id) {
        List<Task> tasks = readTasks();
        boolean removed = tasks.removeIf(task -> task.getId().equals(id));
        if (!removed) {
            throw new IllegalArgumentException("No existe la tarea con id: " + id);
        }
        writeTasks(tasks);
    }

    public synchronized TaskProgressReport generateReport() {
        List<Task> tasks = readTasks();
        Map<TaskStatus, Long> tasksByStatus = tasks.stream()
                .collect(Collectors.groupingBy(Task::getStatus, Collectors.counting()));

        return new TaskProgressReport(tasks.size(), tasksByStatus, tasks);
    }

    public synchronized TaskImportResult importTasksFromFile(String fileName, String content) {
        List<Task> importedTasks = parseTasksFromFile(fileName, content);
        List<Task> storedTasks = readTasks();
        List<String> assignableResponsibleIds = responsibleService.getAllResponsibles().stream()
                .map(item -> item.getId())
                .toList();

        int success = 0;
        int failed = 0;
        int importIndex = 0;

        for (Task task : importedTasks) {
            normalizeTask(task, true, importIndex, assignableResponsibleIds);
            importIndex += 1;

            if (!isValidImportTask(task)) {
                failed += 1;
                continue;
            }

            validateResponsibleId(task.getResponsibleId());
            task.setId(UUID.randomUUID().toString());
            storedTasks.add(task);
            success += 1;
        }

        if (success > 0) {
            writeTasks(storedTasks);
        }

        return TaskImportResult.builder()
                .total(importedTasks.size())
                .success(success)
                .failed(failed)
                .build();
    }

    public synchronized void replaceResponsible(String removedResponsibleId, String replacementResponsibleId) {
        List<Task> tasks = readTasks();
        boolean changed = false;

        for (Task task : tasks) {
            if (removedResponsibleId.equals(task.getResponsibleId())) {
                task.setResponsibleId(replacementResponsibleId);
                changed = true;
            }
        }

        if (changed) {
            writeTasks(tasks);
        }
    }

    public synchronized byte[] exportGlobalReportExcel() {
        List<Task> tasks = readTasks().stream()
                .sorted(Comparator.comparing(Task::getProyecto, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
                        .thenComparing(Task::getStatus, Comparator.nullsLast(Comparator.comparing(TaskStatus::getValue, String.CASE_INSENSITIVE_ORDER)))
                        .thenComparing(Task::getFechaInicio, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
                        .thenComparing(Task::getNombre, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)))
                .toList();

        var responsibles = responsibleService.getAllResponsibles();
        Map<String, String> responsibleNames = responsibles.stream()
                .collect(Collectors.toMap(item -> item.getId(), item -> item.getNombreCompleto()));
        Map<String, String> responsibleEmails = responsibles.stream()
                .collect(Collectors.toMap(item -> item.getId(), item -> item.getCorreoContacto()));
        Map<String, String> responsiblePhones = responsibles.stream()
                .collect(Collectors.toMap(item -> item.getId(), item -> item.getTelefono()));

        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
            ExcelStyles styles = createStyles(workbook);

            Sheet summarySheet = workbook.createSheet("Resumen Ejecutivo");
            writeSummary(summarySheet, tasks, responsibleNames, styles);

            Sheet tasksSheet = workbook.createSheet("Detalle Tareas");
            writeTasksSheet(tasksSheet, tasks, responsibleNames, responsibleEmails, responsiblePhones, styles);

            Sheet risksSheet = workbook.createSheet("Riesgos");
            writeRisksSheet(risksSheet, tasks, responsibleNames, responsibleEmails, responsiblePhones, styles);

            workbook.write(outputStream);
            return outputStream.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo generar el informe Excel", e);
        }
    }

    private void writeSummary(
            Sheet summarySheet,
            List<Task> tasks,
            Map<String, String> responsibleNames,
            ExcelStyles styles
    ) {
        Map<TaskStatus, Long> byStatus = tasks.stream()
                .collect(Collectors.groupingBy(Task::getStatus, Collectors.counting()));

        Map<String, Long> byProject = tasks.stream()
                .collect(Collectors.groupingBy(task -> safeText(task.getProyecto(), DEFAULT_PROJECT), Collectors.counting()));

        Map<String, List<Task>> byResponsible = tasks.stream()
                .collect(Collectors.groupingBy(task -> {
                    String responsibleName = responsibleNames.get(task.getResponsibleId());
                    return responsibleName == null || responsibleName.isBlank() ? "Sin asignar" : responsibleName;
                }));

        long completed = byStatus.getOrDefault(TaskStatus.TERMINADA, 0L);
        long total = tasks.size();
        long pending = Math.max(0, total - completed);
        double completion = total == 0 ? 0.0 : (completed * 100.0) / total;

        AtomicInteger rowIndex = new AtomicInteger(0);
        Row title = summarySheet.createRow(rowIndex.getAndIncrement());
        Cell titleCell = title.createCell(0);
        titleCell.setCellValue("Informe Global de Avances - Todo Planner");
        titleCell.setCellStyle(styles.titleStyle());
        summarySheet.addMergedRegion(new CellRangeAddress(0, 0, 0, 4));

        Row metadata = summarySheet.createRow(rowIndex.getAndIncrement());
        writeLabeledMetric(metadata, 0, "Fecha de generación", LocalDate.now().toString(), styles);

        rowIndex.incrementAndGet();

        Row kpiHeader = summarySheet.createRow(rowIndex.getAndIncrement());
        Cell kpiHeaderCell = kpiHeader.createCell(0);
        kpiHeaderCell.setCellValue("Resumen general");
        kpiHeaderCell.setCellStyle(styles.sectionHeaderStyle());
        summarySheet.addMergedRegion(new CellRangeAddress(kpiHeader.getRowNum(), kpiHeader.getRowNum(), 0, 2));

        Row totalRow = summarySheet.createRow(rowIndex.getAndIncrement());
        writeLabeledMetric(totalRow, 0, "Total tareas", String.valueOf(total), styles);

        Row completedRow = summarySheet.createRow(rowIndex.getAndIncrement());
        writeLabeledMetric(completedRow, 0, "Tareas terminadas", String.valueOf(completed), styles);

        Row pendingRow = summarySheet.createRow(rowIndex.getAndIncrement());
        writeLabeledMetric(pendingRow, 0, "Tareas pendientes", String.valueOf(pending), styles);

        Row completionRow = summarySheet.createRow(rowIndex.getAndIncrement());
        writeLabeledMetric(completionRow, 0, "% de avance", String.format("%.1f%%", completion), styles);

        rowIndex.incrementAndGet();

        Row byStatusTitle = summarySheet.createRow(rowIndex.getAndIncrement());
        Cell byStatusCell = byStatusTitle.createCell(0);
        byStatusCell.setCellValue("Distribución por estado");
        byStatusCell.setCellStyle(styles.sectionHeaderStyle());
        summarySheet.addMergedRegion(new CellRangeAddress(byStatusTitle.getRowNum(), byStatusTitle.getRowNum(), 0, 2));

        for (TaskStatus status : TaskStatus.values()) {
            Row row = summarySheet.createRow(rowIndex.getAndIncrement());
            writeLabeledMetric(row, 0, status.getValue(), String.valueOf(byStatus.getOrDefault(status, 0L)), styles);
        }

        rowIndex.incrementAndGet();

        Row byProjectTitle = summarySheet.createRow(rowIndex.getAndIncrement());
        Cell byProjectCell = byProjectTitle.createCell(0);
        byProjectCell.setCellValue("Distribución por proyecto");
        byProjectCell.setCellStyle(styles.sectionHeaderStyle());
        summarySheet.addMergedRegion(new CellRangeAddress(byProjectTitle.getRowNum(), byProjectTitle.getRowNum(), 0, 2));

        byProject.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(String.CASE_INSENSITIVE_ORDER))
                .forEach(entry -> {
                    Row row = summarySheet.createRow(rowIndex.getAndIncrement());
                    writeLabeledMetric(row, 0, entry.getKey(), String.valueOf(entry.getValue()), styles);
                });

        rowIndex.incrementAndGet();

        Row byResponsibleTitle = summarySheet.createRow(rowIndex.getAndIncrement());
        Cell byResponsibleCell = byResponsibleTitle.createCell(0);
        byResponsibleCell.setCellValue("Carga por responsable");
        byResponsibleCell.setCellStyle(styles.sectionHeaderStyle());
        summarySheet.addMergedRegion(new CellRangeAddress(byResponsibleTitle.getRowNum(), byResponsibleTitle.getRowNum(), 0, 4));

        Row headers = summarySheet.createRow(rowIndex.getAndIncrement());
        writeHeaderCell(headers, 0, "Responsable", styles);
        writeHeaderCell(headers, 1, "Total", styles);
        writeHeaderCell(headers, 2, "Terminadas", styles);
        writeHeaderCell(headers, 3, "Pendientes", styles);

        byResponsible.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(String.CASE_INSENSITIVE_ORDER))
                .forEach(entry -> {
                    long totalTasks = entry.getValue().size();
                    long completedTasks = entry.getValue().stream()
                            .filter(task -> TaskStatus.TERMINADA.equals(task.getStatus()))
                            .count();
                    long pendingTasks = Math.max(0, totalTasks - completedTasks);

                    Row row = summarySheet.createRow(rowIndex.getAndIncrement());
                    writeDataCell(row, 0, entry.getKey(), styles);
                    writeDataCell(row, 1, String.valueOf(totalTasks), styles);
                    writeDataCell(row, 2, String.valueOf(completedTasks), styles);
                    writeDataCell(row, 3, String.valueOf(pendingTasks), styles);
                });

        for (int i = 0; i <= 4; i++) {
            summarySheet.autoSizeColumn(i);
        }
    }

    private void writeTasksSheet(
            Sheet tasksSheet,
            List<Task> tasks,
            Map<String, String> responsibleNames,
            Map<String, String> responsibleEmails,
            Map<String, String> responsiblePhones,
            ExcelStyles styles
    ) {
        String[] headers = {
                "ID", "Nombre", "Estado", "Fecha Inicio", "Fecha Fin", "Observaciones",
                "Proyecto", "Origen", "Responsable", "Correo Responsable", "Teléfono Responsable",
                "Responsible ID", "Días Transcurridos", "Días para Vencimiento", "Vencida"
        };

        Row headerRow = tasksSheet.createRow(0);
        for (int i = 0; i < headers.length; i++) {
            writeHeaderCell(headerRow, i, headers[i], styles);
        }

        tasksSheet.createFreezePane(0, 1);
        tasksSheet.setAutoFilter(new CellRangeAddress(0, Math.max(tasks.size(), 1), 0, headers.length - 1));

        LocalDate today = LocalDate.now();

        for (int i = 0; i < tasks.size(); i++) {
            Task task = tasks.get(i);
            Row row = tasksSheet.createRow(i + 1);

            String responsibleName = responsibleNames.getOrDefault(task.getResponsibleId(), "Sin asignar");
            String responsibleEmail = responsibleEmails.getOrDefault(task.getResponsibleId(), "");
            String responsiblePhone = responsiblePhones.getOrDefault(task.getResponsibleId(), "");

            LocalDate startDate = parseDate(task.getFechaInicio());
            LocalDate endDate = parseDate(task.getFechaFin());
            String elapsedDays = startDate == null ? "" : String.valueOf(Math.max(0, ChronoUnit.DAYS.between(startDate, today)));
            String remainingDays = endDate == null ? "" : String.valueOf(ChronoUnit.DAYS.between(today, endDate));
            boolean isExpired = endDate != null && endDate.isBefore(today) && !TaskStatus.TERMINADA.equals(task.getStatus());

            writeDataCell(row, 0, task.getId(), styles);
            writeDataCell(row, 1, task.getNombre(), styles);
            writeDataCell(row, 2, task.getStatus() == null ? "" : task.getStatus().getValue(), styles);
            writeDataCell(row, 3, task.getFechaInicio(), styles);
            writeDataCell(row, 4, task.getFechaFin(), styles);
            writeDataCell(row, 5, task.getObservaciones(), styles);
            writeDataCell(row, 6, task.getProyecto(), styles);
            writeDataCell(row, 7, task.getOrigen(), styles);
            writeDataCell(row, 8, responsibleName, styles);
            writeDataCell(row, 9, responsibleEmail, styles);
            writeDataCell(row, 10, responsiblePhone, styles);
            writeDataCell(row, 11, task.getResponsibleId(), styles);
            writeDataCell(row, 12, elapsedDays, styles);
            writeDataCell(row, 13, remainingDays, styles);
            writeDataCell(row, 14, isExpired ? "Sí" : "No", styles);
        }

        for (int i = 0; i < headers.length; i++) {
            tasksSheet.autoSizeColumn(i);
            int currentWidth = tasksSheet.getColumnWidth(i);
            tasksSheet.setColumnWidth(i, Math.min(currentWidth + 512, 18000));
        }
    }

    private void writeRisksSheet(
            Sheet risksSheet,
            List<Task> tasks,
            Map<String, String> responsibleNames,
            Map<String, String> responsibleEmails,
            Map<String, String> responsiblePhones,
            ExcelStyles styles
    ) {
        String[] headers = {
                "Severidad", "Tipo Riesgo", "Nombre", "Estado", "Fecha Inicio", "Fecha Fin",
                "Proyecto", "Origen", "Responsable", "Correo Responsable", "Teléfono Responsable",
                "Días Transcurridos", "Días para Vencimiento", "Observaciones", "ID"
        };

        Row title = risksSheet.createRow(0);
        Cell titleCell = title.createCell(0);
        titleCell.setCellValue("Riesgos Operativos de Tareas");
        titleCell.setCellStyle(styles.titleStyle());
        risksSheet.addMergedRegion(new CellRangeAddress(0, 0, 0, headers.length - 1));

        Row headerRow = risksSheet.createRow(1);
        for (int i = 0; i < headers.length; i++) {
            writeHeaderCell(headerRow, i, headers[i], styles);
        }

        risksSheet.createFreezePane(0, 2);

        LocalDate today = LocalDate.now();
        int rowIndex = 2;

        for (Task task : tasks) {
            LocalDate endDate = parseDate(task.getFechaFin());
            LocalDate startDate = parseDate(task.getFechaInicio());
            long elapsedDays = startDate == null ? 0 : Math.max(0, ChronoUnit.DAYS.between(startDate, today));
            long remainingDays = endDate == null ? Long.MAX_VALUE : ChronoUnit.DAYS.between(today, endDate);

            boolean isBlocked = TaskStatus.BLOQUEADA.equals(task.getStatus());
            boolean isOverdue = endDate != null && endDate.isBefore(today) && !TaskStatus.TERMINADA.equals(task.getStatus());
            boolean isLate = elapsedDays > 30 && !TaskStatus.TERMINADA.equals(task.getStatus());

            if (!isBlocked && !isOverdue && !isLate) {
                continue;
            }

            String riskType;
            String severity;

            if (isOverdue) {
                riskType = "Vencida";
                severity = "Alta";
            } else if (isBlocked) {
                riskType = "Bloqueada";
                severity = "Alta";
            } else {
                riskType = "Atraso potencial";
                severity = "Media";
            }

            Row row = risksSheet.createRow(rowIndex++);
            writeDataCell(row, 0, severity, styles);
            writeDataCell(row, 1, riskType, styles);
            writeDataCell(row, 2, task.getNombre(), styles);
            writeDataCell(row, 3, task.getStatus() == null ? "" : task.getStatus().getValue(), styles);
            writeDataCell(row, 4, task.getFechaInicio(), styles);
            writeDataCell(row, 5, task.getFechaFin(), styles);
            writeDataCell(row, 6, task.getProyecto(), styles);
            writeDataCell(row, 7, task.getOrigen(), styles);
            writeDataCell(row, 8, responsibleNames.getOrDefault(task.getResponsibleId(), "Sin asignar"), styles);
            writeDataCell(row, 9, responsibleEmails.getOrDefault(task.getResponsibleId(), ""), styles);
            writeDataCell(row, 10, responsiblePhones.getOrDefault(task.getResponsibleId(), ""), styles);
            writeDataCell(row, 11, startDate == null ? "" : String.valueOf(elapsedDays), styles);
            writeDataCell(row, 12, endDate == null ? "" : String.valueOf(remainingDays), styles);
            writeDataCell(row, 13, task.getObservaciones(), styles);
            writeDataCell(row, 14, task.getId(), styles);
        }

        int lastDataRow = Math.max(rowIndex - 1, 2);
        risksSheet.setAutoFilter(new CellRangeAddress(1, lastDataRow, 0, headers.length - 1));

        for (int i = 0; i < headers.length; i++) {
            risksSheet.autoSizeColumn(i);
            int currentWidth = risksSheet.getColumnWidth(i);
            risksSheet.setColumnWidth(i, Math.min(currentWidth + 512, 18000));
        }
    }

    private void writeHeaderCell(Row row, int index, String value, ExcelStyles styles) {
        Cell cell = row.createCell(index);
        cell.setCellValue(value == null ? "" : value);
        cell.setCellStyle(styles.headerStyle());
    }

    private void writeDataCell(Row row, int index, String value, ExcelStyles styles) {
        Cell cell = row.createCell(index);
        cell.setCellValue(value == null ? "" : value);
        cell.setCellStyle(styles.bodyStyle());
    }

    private void writeLabeledMetric(Row row, int startColumn, String label, String value, ExcelStyles styles) {
        Cell labelCell = row.createCell(startColumn);
        labelCell.setCellValue(label);
        labelCell.setCellStyle(styles.metricLabelStyle());

        Cell valueCell = row.createCell(startColumn + 1);
        valueCell.setCellValue(value);
        valueCell.setCellStyle(styles.metricValueStyle());
    }

    private LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }

        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException ex) {
            return null;
        }
    }

    private String safeText(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return value;
    }

    private ExcelStyles createStyles(Workbook workbook) {
        Font titleFont = workbook.createFont();
        titleFont.setBold(true);
        titleFont.setFontHeightInPoints((short) 14);

        Font headerFont = workbook.createFont();
        headerFont.setBold(true);

        CellStyle titleStyle = workbook.createCellStyle();
        titleStyle.setFont(titleFont);
        titleStyle.setAlignment(HorizontalAlignment.LEFT);

        CellStyle sectionHeaderStyle = workbook.createCellStyle();
        sectionHeaderStyle.setFont(headerFont);
        sectionHeaderStyle.setFillForegroundColor(IndexedColors.LIGHT_CORNFLOWER_BLUE.getIndex());
        sectionHeaderStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        sectionHeaderStyle.setBorderBottom(BorderStyle.THIN);

        CellStyle headerStyle = workbook.createCellStyle();
        headerStyle.setFont(headerFont);
        headerStyle.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
        headerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        headerStyle.setBorderBottom(BorderStyle.THIN);
        headerStyle.setBorderTop(BorderStyle.THIN);
        headerStyle.setBorderLeft(BorderStyle.THIN);
        headerStyle.setBorderRight(BorderStyle.THIN);

        CellStyle bodyStyle = workbook.createCellStyle();
        bodyStyle.setBorderBottom(BorderStyle.THIN);
        bodyStyle.setBorderTop(BorderStyle.THIN);
        bodyStyle.setBorderLeft(BorderStyle.THIN);
        bodyStyle.setBorderRight(BorderStyle.THIN);

        CellStyle metricLabelStyle = workbook.createCellStyle();
        metricLabelStyle.setFont(headerFont);
        metricLabelStyle.setBorderBottom(BorderStyle.THIN);
        metricLabelStyle.setBorderTop(BorderStyle.THIN);
        metricLabelStyle.setBorderLeft(BorderStyle.THIN);
        metricLabelStyle.setBorderRight(BorderStyle.THIN);

        CellStyle metricValueStyle = workbook.createCellStyle();
        metricValueStyle.setBorderBottom(BorderStyle.THIN);
        metricValueStyle.setBorderTop(BorderStyle.THIN);
        metricValueStyle.setBorderLeft(BorderStyle.THIN);
        metricValueStyle.setBorderRight(BorderStyle.THIN);

        return new ExcelStyles(titleStyle, sectionHeaderStyle, headerStyle, bodyStyle, metricLabelStyle, metricValueStyle);
    }

    private record ExcelStyles(
            CellStyle titleStyle,
            CellStyle sectionHeaderStyle,
            CellStyle headerStyle,
            CellStyle bodyStyle,
            CellStyle metricLabelStyle,
            CellStyle metricValueStyle
    ) {
    }

    private void initializeStorage() {
        try {
            if (storagePath.getParent() != null) {
                Files.createDirectories(storagePath.getParent());
            }
            if (!Files.exists(storagePath)) {
                Files.writeString(storagePath, "[]");
            }
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo inicializar el archivo de tareas", e);
        }
    }

    private void applySeedTasks() {
        List<Task> currentTasks = readTasks();
        List<String> seedResponsibleIds = responsibleService.getAllResponsibles().stream()
                .map(item -> item.getId())
                .toList();

        boolean changed = false;
        int normalizeIndex = 0;
        for (Task task : currentTasks) {
            changed = normalizeTask(task, true, normalizeIndex, seedResponsibleIds) || changed;
            normalizeIndex += 1;
        }

        List<Task> seedTasks = readSeedTasks();
        Set<String> existingKeys = currentTasks.stream()
                .map(this::taskIdentity)
                .collect(Collectors.toSet());

        int seedIndex = 0;
        for (Task seedTask : seedTasks) {
            normalizeTask(seedTask, true, seedIndex, seedResponsibleIds);
            seedIndex += 1;

            String key = taskIdentity(seedTask);
            if (existingKeys.contains(key)) {
                continue;
            }

            seedTask.setId(UUID.randomUUID().toString());
            currentTasks.add(seedTask);
            existingKeys.add(key);
            changed = true;
        }

        if (changed) {
            writeTasks(currentTasks);
        }
    }

    private List<Task> readSeedTasks() {
        if (!seedPath.startsWith("classpath:")) {
            return new ArrayList<>();
        }

        String classpathLocation = seedPath.substring("classpath:".length());
        String normalizedLocation = classpathLocation.startsWith("/")
                ? classpathLocation.substring(1)
                : classpathLocation;

        try (InputStream inputStream = TaskService.class.getClassLoader().getResourceAsStream(normalizedLocation)) {
            if (inputStream == null) {
                return new ArrayList<>();
            }

            return objectMapper.readValue(inputStream, new TypeReference<List<Task>>() {
            });
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo leer el archivo de semillas iniciales", e);
        }
    }

    private List<Task> readTasks() {
        try {
            if (!Files.exists(storagePath)) {
                return new ArrayList<>();
            }
            return objectMapper.readValue(storagePath.toFile(), new TypeReference<List<Task>>() {
            });
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo leer el archivo de tareas", e);
        }
    }

    private void writeTasks(List<Task> tasks) {
        try {
            objectMapper.writeValue(storagePath.toFile(), tasks);
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo guardar el archivo de tareas", e);
        }
    }

    private List<Task> parseTasksFromFile(String fileName, String content) {
        String extension = "txt";
        int dotIndex = fileName.lastIndexOf('.');
        if (dotIndex >= 0 && dotIndex + 1 < fileName.length()) {
            extension = fileName.substring(dotIndex + 1).toLowerCase();
        }

        return switch (extension) {
            case "json" -> parseJsonTasks(content);
            case "csv" -> parseCsvTasks(content);
            case "txt" -> parseTxtTasks(content);
            default -> parseTxtTasks(content);
        };
    }

    private List<Task> parseJsonTasks(String content) {
        try {
            List<Map<String, Object>> data = objectMapper.readValue(content, new TypeReference<List<Map<String, Object>>>() {
            });

            return data.stream()
                    .map(this::mapToTask)
                    .filter(task -> task.getNombre() != null && !task.getNombre().isBlank())
                    .toList();
        } catch (IOException e) {
            throw new IllegalArgumentException("Formato JSON inválido", e);
        }
    }

    private List<Task> parseCsvTasks(String content) {
        List<String> lines = Arrays.stream(content.split("\\r?\\n"))
                .map(String::trim)
                .filter(line -> !line.isEmpty())
                .toList();

        if (lines.isEmpty()) {
            return new ArrayList<>();
        }

        List<String> headerColumns = splitCsvLine(lines.get(0)).stream()
                .map(column -> sanitizeCsvToken(column).toLowerCase())
                .toList();

        boolean hasHeader = headerColumns.stream().anyMatch(column ->
                List.of(
                        "nombre", "status", "estado", "fechainicio", "fecha_inicio",
                        "fechafin", "fecha_fin", "observaciones", "proyecto", "origen", "origin", "fuente",
                        "responsibleid", "responsableid", "responsablecorreo", "responsableemail", "responsibleemail"
                ).contains(column));

        List<String> dataLines = hasHeader ? lines.subList(1, lines.size()) : lines;

        return dataLines.stream()
                .map(line -> taskFromCsvLine(line, hasHeader ? headerColumns : null))
                .filter(task -> task != null && task.getNombre() != null && !task.getNombre().isBlank())
                .toList();
    }

    private List<Task> parseTxtTasks(String content) {
        return Arrays.stream(content.split("\\r?\\n"))
                .map(String::trim)
                .filter(line -> !line.isEmpty())
                .map(line -> {
                    String[] parts = line.split("\\|");
                    Map<String, Object> record = new HashMap<>();
                    record.put("nombre", partAt(parts, 0));
                    record.put("status", partAt(parts, 1));
                    record.put("fechaInicio", partAt(parts, 2));
                    record.put("fechaFin", partAt(parts, 3));
                    record.put("observaciones", partAt(parts, 4));
                    record.put("proyecto", partAt(parts, 5));
                    record.put("origen", partAt(parts, 6));
                    record.put("responsableCorreo", partAt(parts, 7));
                    return mapToTask(record);
                })
                .filter(task -> task.getNombre() != null && !task.getNombre().isBlank())
                .toList();
    }

    private Task taskFromCsvLine(String line, List<String> headerColumns) {
        List<String> values = splitCsvLine(line);
        if (values.isEmpty() || values.get(0).isBlank()) {
            return null;
        }

        if (headerColumns == null) {
            Map<String, Object> record = new HashMap<>();
            record.put("nombre", valueAt(values, 0));
            record.put("status", valueAt(values, 1));
            record.put("fechaInicio", valueAt(values, 2));
            record.put("fechaFin", valueAt(values, 3));
            record.put("observaciones", valueAt(values, 4));
            record.put("proyecto", valueAt(values, 5));
            record.put("origen", valueAt(values, 6));
            record.put("responsableCorreo", valueAt(values, 7));
            return mapToTask(record);
        }

        String nombre = valueByHeader(headerColumns, values, "nombre");
        String status = firstNonBlank(
                valueByHeader(headerColumns, values, "status"),
                valueByHeader(headerColumns, values, "estado")
        );
        String fechaInicio = firstNonBlank(
                valueByHeader(headerColumns, values, "fechainicio"),
                valueByHeader(headerColumns, values, "fecha_inicio")
        );
        String fechaFin = firstNonBlank(
                valueByHeader(headerColumns, values, "fechafin"),
                valueByHeader(headerColumns, values, "fecha_fin")
        );
        String observaciones = valueByHeader(headerColumns, values, "observaciones");
        String proyecto = firstNonBlank(
                valueByHeader(headerColumns, values, "proyecto"),
                valueByHeader(headerColumns, values, "project")
        );
        String origen = firstNonBlank(
                valueByHeader(headerColumns, values, "origen"),
                firstNonBlank(
                        valueByHeader(headerColumns, values, "origin"),
                        valueByHeader(headerColumns, values, "fuente")
                )
        );
        String responsibleId = firstNonBlank(
                valueByHeader(headerColumns, values, "responsibleid"),
                valueByHeader(headerColumns, values, "responsableid")
        );
        String responsibleEmail = firstNonBlank(
                valueByHeader(headerColumns, values, "responsablecorreo"),
                firstNonBlank(
                        valueByHeader(headerColumns, values, "responsableemail"),
                        valueByHeader(headerColumns, values, "responsibleemail")
                )
        );

        Map<String, Object> record = new HashMap<>();
        record.put("nombre", nombre);
        record.put("status", status);
        record.put("fechaInicio", fechaInicio);
        record.put("fechaFin", fechaFin);
        record.put("observaciones", observaciones);
        record.put("proyecto", proyecto);
        record.put("origen", origen);
        record.put("responsibleId", responsibleId);
        record.put("responsableCorreo", responsibleEmail);

        return mapToTask(record);
    }

    private List<String> splitCsvLine(String line) {
        List<String> result = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;

        for (int i = 0; i < line.length(); i++) {
            char character = line.charAt(i);
            if (character == '"') {
                if (inQuotes && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    current.append('"');
                    i += 1;
                } else {
                    inQuotes = !inQuotes;
                }
                continue;
            }

            if (character == ',' && !inQuotes) {
                result.add(current.toString().trim());
                current = new StringBuilder();
                continue;
            }

            current.append(character);
        }

        result.add(current.toString().trim());
        return result.stream().map(this::sanitizeCsvToken).toList();
    }

    private Task mapToTask(Map<String, Object> input) {
        String nombre = asText(input.get("nombre")).trim();
        String status = asText(input.get("status")).trim();
        String fechaInicio = asText(input.get("fechaInicio")).trim();
        String fechaFin = asText(input.get("fechaFin")).trim();
        String observaciones = asText(input.get("observaciones")).trim();
        String proyecto = asText(input.get("proyecto")).trim();
        String origen = asText(input.get("origen")).trim();

        String responsibleId = asText(input.get("responsibleId")).trim();
        if (responsibleId.isBlank()) {
            responsibleId = asText(input.get("responsableId")).trim();
        }

        String responsibleEmail = firstNonBlank(
                asText(input.get("responsableCorreo")).trim(),
                asText(input.get("responsableEmail")).trim()
        );

        if (responsibleId.isBlank() && !responsibleEmail.isBlank()) {
            responsibleId = responsibleService.findByEmail(responsibleEmail)
                    .map(item -> item.getId())
                    .orElse("");
        }

        Task task = new Task();
        task.setNombre(nombre);
        task.setStatus(normalizeStatus(status));
        task.setFechaInicio(fechaInicio.isBlank() ? LocalDate.now().toString() : fechaInicio);
        task.setFechaFin(fechaFin);
        task.setObservaciones(observaciones);
        task.setProyecto(proyecto.isBlank() ? DEFAULT_PROJECT : proyecto);
        task.setOrigen(origen.isBlank() ? "importado" : origen);
        task.setResponsibleId(responsibleId);
        return task;
    }

    private TaskStatus normalizeStatus(String value) {
        if (value == null || value.isBlank()) {
            return TaskStatus.POR_INICIAR;
        }

        try {
            return TaskStatus.fromValue(value);
        } catch (IllegalArgumentException ex) {
            return TaskStatus.POR_INICIAR;
        }
    }

    private boolean isValidImportTask(Task task) {
        return task.getNombre() != null && !task.getNombre().isBlank()
                && task.getFechaInicio() != null && !task.getFechaInicio().isBlank()
                && task.getStatus() != null
                && task.getProyecto() != null && !task.getProyecto().isBlank()
                && task.getOrigen() != null && !task.getOrigen().isBlank()
                && task.getResponsibleId() != null && !task.getResponsibleId().isBlank();
    }

    private String partAt(String[] parts, int index) {
        if (index < 0 || index >= parts.length) {
            return "";
        }
        return parts[index].trim();
    }

    private String valueAt(List<String> values, int index) {
        if (index < 0 || index >= values.size()) {
            return "";
        }
        return values.get(index);
    }

    private String valueByHeader(List<String> headers, List<String> values, String header) {
        int index = headers.indexOf(header);
        if (index < 0 || index >= values.size()) {
            return "";
        }
        return values.get(index);
    }

    private String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first;
        }
        return second == null ? "" : second;
    }

    private String asText(Object value) {
        if (value == null) {
            return "";
        }
        return value.toString().replace("\uFEFF", "");
    }

    private String sanitizeCsvToken(String value) {
        return value == null ? "" : value.replace("\uFEFF", "").trim();
    }

    private boolean normalizeTask(Task task, boolean allowDefaultResponsible, int rowIndex, List<String> rotateResponsibleIds) {
        boolean changed = false;

        String nombre = asText(task.getNombre()).trim();
        if (!nombre.equals(task.getNombre())) {
            task.setNombre(nombre);
            changed = true;
        }

        String fechaInicio = asText(task.getFechaInicio()).trim();
        if (fechaInicio.isBlank()) {
            task.setFechaInicio(LocalDate.now().toString());
            changed = true;
        } else if (!fechaInicio.equals(task.getFechaInicio())) {
            task.setFechaInicio(fechaInicio);
            changed = true;
        }

        String fechaFin = asText(task.getFechaFin()).trim();
        if (!fechaFin.equals(task.getFechaFin())) {
            task.setFechaFin(fechaFin);
            changed = true;
        }

        String observaciones = asText(task.getObservaciones()).trim();
        if (!observaciones.equals(task.getObservaciones())) {
            task.setObservaciones(observaciones);
            changed = true;
        }

        String proyecto = asText(task.getProyecto()).trim();
        if (proyecto.isBlank()) {
            task.setProyecto(DEFAULT_PROJECT);
            changed = true;
        } else if (!proyecto.equals(task.getProyecto())) {
            task.setProyecto(proyecto);
            changed = true;
        }

        String origen = asText(task.getOrigen()).trim();
        if (origen.isBlank()) {
            task.setOrigen(DEFAULT_ORIGIN);
            changed = true;
        } else if (!origen.equals(task.getOrigen())) {
            task.setOrigen(origen);
            changed = true;
        }

        String responsibleId = asText(task.getResponsibleId()).trim();
        if (responsibleId.isBlank() && allowDefaultResponsible) {
            if (!rotateResponsibleIds.isEmpty()) {
                String rotating = rotateResponsibleIds.get(Math.floorMod(rowIndex, rotateResponsibleIds.size()));
                task.setResponsibleId(rotating);
            } else {
                task.setResponsibleId(responsibleService.getDefaultResponsibleId());
            }
            changed = true;
        } else if (!responsibleId.equals(task.getResponsibleId())) {
            task.setResponsibleId(responsibleId);
            changed = true;
        }

        if (task.getStatus() == null) {
            task.setStatus(TaskStatus.POR_INICIAR);
            changed = true;
        }

        return changed;
    }

    private String taskIdentity(Task task) {
        return asText(task.getNombre()).trim().toLowerCase()
                + "|" + asText(task.getProyecto()).trim().toLowerCase()
                + "|" + asText(task.getOrigen()).trim().toLowerCase()
                + "|" + asText(task.getResponsibleId()).trim().toLowerCase();
    }

    private void validateResponsibleId(String responsibleId) {
        if (!responsibleService.existsById(responsibleId)) {
            throw new IllegalArgumentException("El responsable asignado no existe");
        }
    }
}
