package com.todoplanner.backend.model;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Responsible {

    private String id;

    @NotBlank(message = "El nombre completo es obligatorio")
    private String nombreCompleto;

    @NotBlank(message = "El correo de contacto es obligatorio")
    @Email(message = "El correo de contacto no es válido")
    private String correoContacto;

    @NotBlank(message = "El número de teléfono es obligatorio")
    private String telefono;
}
