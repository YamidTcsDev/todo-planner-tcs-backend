package com.todoplanner.backend.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskProgressReport {

    private int totalTareas;
    private Map<TaskStatus, Long> tareasPorEstado;
    private List<Task> tareas;
}
