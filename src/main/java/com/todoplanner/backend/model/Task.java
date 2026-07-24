package com.todoplanner.backend.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Task {

    private String id;

    @NotBlank(message = "El nombre de la tarea es obligatorio")
    private String nombre;

    @NotNull(message = "El estado de la tarea es obligatorio")
    private TaskStatus status;

    @NotBlank(message = "La fecha de inicio es obligatoria")
    private String fechaInicio;

    private String fechaFin;

    private String observaciones;

    @NotBlank(message = "El proyecto es obligatorio")
    private String proyecto;

    @NotBlank(message = "El origen es obligatorio")
    private String origen;

    @NotBlank(message = "El responsable es obligatorio")
    private String responsibleId;
}
