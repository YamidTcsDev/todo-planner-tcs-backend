package com.todoplanner.backend.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.todoplanner.backend.model.Responsible;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class ResponsibleService {

    private final ObjectMapper objectMapper;
    private final Path storagePath;
    private final String seedPath;

    public ResponsibleService(
            @Value("${responsibles.storage.path}") String storagePath,
            @Value("${responsibles.seed.path:classpath:static/responsibles-seed.json}") String seedPath
    ) {
        this.objectMapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        this.storagePath = Path.of(storagePath);
        this.seedPath = seedPath;
        initializeStorage();
        applySeedResponsibles();
    }

    public synchronized List<Responsible> getAllResponsibles() {
        return readResponsibles().stream()
                .sorted(Comparator.comparing(Responsible::getNombreCompleto, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    public synchronized Responsible createResponsible(Responsible responsible) {
        List<Responsible> responsibles = readResponsibles();
        normalizeResponsible(responsible);
        validateUniqueEmail(responsibles, responsible.getCorreoContacto(), null);

        responsible.setId(UUID.randomUUID().toString());
        responsibles.add(responsible);
        writeResponsibles(responsibles);
        return responsible;
    }

    public synchronized Responsible updateResponsible(String id, Responsible updatedResponsible) {
        List<Responsible> responsibles = readResponsibles();
        Responsible existing = responsibles.stream()
                .filter(item -> item.getId().equals(id))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No existe el responsable con id: " + id));

        normalizeResponsible(updatedResponsible);
        validateUniqueEmail(responsibles, updatedResponsible.getCorreoContacto(), id);

        existing.setNombreCompleto(updatedResponsible.getNombreCompleto());
        existing.setCorreoContacto(updatedResponsible.getCorreoContacto());
        existing.setTelefono(updatedResponsible.getTelefono());

        writeResponsibles(responsibles);
        return existing;
    }

    public synchronized String deleteResponsible(String id) {
        List<Responsible> responsibles = readResponsibles();
        Responsible existing = responsibles.stream()
                .filter(item -> item.getId().equals(id))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No existe el responsable con id: " + id));

        if (responsibles.size() <= 1) {
            throw new IllegalArgumentException("Debe existir al menos un responsable en el sistema");
        }

        String replacementId = responsibles.stream()
                .filter(item -> !item.getId().equals(id))
                .findFirst()
                .map(Responsible::getId)
                .orElseThrow(() -> new IllegalArgumentException("No se encontró responsable de reemplazo"));

        responsibles.remove(existing);
        writeResponsibles(responsibles);
        return replacementId;
    }

    public synchronized boolean existsById(String id) {
        if (id == null || id.isBlank()) {
            return false;
        }
        return readResponsibles().stream().anyMatch(item -> item.getId().equals(id));
    }

    public synchronized String getDefaultResponsibleId() {
        return getAllResponsibles().stream()
                .map(Responsible::getId)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No hay responsables registrados"));
    }

    public synchronized Optional<Responsible> findByEmail(String email) {
        if (email == null || email.isBlank()) {
            return Optional.empty();
        }
        String normalized = normalizeEmail(email);
        return readResponsibles().stream()
                .filter(item -> normalizeEmail(item.getCorreoContacto()).equals(normalized))
                .findFirst();
    }

    public synchronized Map<String, String> getResponsibleNamesById() {
        return readResponsibles().stream()
                .collect(Collectors.toMap(Responsible::getId, Responsible::getNombreCompleto));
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
            throw new IllegalStateException("No se pudo inicializar el archivo de responsables", e);
        }
    }

    private void applySeedResponsibles() {
        List<Responsible> current = readResponsibles();
        List<Responsible> seeds = readSeedResponsibles();
        boolean changed = false;

        for (Responsible currentResponsible : current) {
            changed = normalizeResponsible(currentResponsible) || changed;
        }

        for (Responsible seed : seeds) {
            normalizeResponsible(seed);
            Optional<Responsible> existing = current.stream()
                .filter(item ->
                    normalizeEmail(item.getCorreoContacto()).equals(normalizeEmail(seed.getCorreoContacto()))
                        || normalizeName(item.getNombreCompleto()).equals(normalizeName(seed.getNombreCompleto()))
                )
                    .findFirst();

            if (existing.isPresent()) {
                Responsible found = existing.get();
                boolean rowChanged = false;
                if (!found.getNombreCompleto().equals(seed.getNombreCompleto())) {
                    found.setNombreCompleto(seed.getNombreCompleto());
                    rowChanged = true;
                }
                if (!found.getTelefono().equals(seed.getTelefono())) {
                    found.setTelefono(seed.getTelefono());
                    rowChanged = true;
                }
                changed = changed || rowChanged;
                continue;
            }

            seed.setId(UUID.randomUUID().toString());
            current.add(seed);
            changed = true;
        }

        if (changed) {
            writeResponsibles(current);
        }
    }

    private List<Responsible> readSeedResponsibles() {
        if (!seedPath.startsWith("classpath:")) {
            return new ArrayList<>();
        }

        String classpathLocation = seedPath.substring("classpath:".length());
        String normalizedLocation = classpathLocation.startsWith("/")
                ? classpathLocation.substring(1)
                : classpathLocation;

        try (InputStream inputStream = ResponsibleService.class.getClassLoader().getResourceAsStream(normalizedLocation)) {
            if (inputStream == null) {
                return new ArrayList<>();
            }

            return objectMapper.readValue(inputStream, new TypeReference<List<Responsible>>() {
            });
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo leer el archivo semilla de responsables", e);
        }
    }

    private List<Responsible> readResponsibles() {
        try {
            if (!Files.exists(storagePath)) {
                return new ArrayList<>();
            }
            return objectMapper.readValue(storagePath.toFile(), new TypeReference<List<Responsible>>() {
            });
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo leer el archivo de responsables", e);
        }
    }

    private void writeResponsibles(List<Responsible> responsibles) {
        try {
            objectMapper.writeValue(storagePath.toFile(), responsibles);
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo guardar el archivo de responsables", e);
        }
    }

    private boolean normalizeResponsible(Responsible responsible) {
        boolean changed = false;

        String name = safeText(responsible.getNombreCompleto());
        if (!name.equals(responsible.getNombreCompleto())) {
            responsible.setNombreCompleto(name);
            changed = true;
        }

        String email = normalizeEmail(responsible.getCorreoContacto());
        if (!email.equals(responsible.getCorreoContacto())) {
            responsible.setCorreoContacto(email);
            changed = true;
        }

        String phone = safeText(responsible.getTelefono());
        if (!phone.equals(responsible.getTelefono())) {
            responsible.setTelefono(phone);
            changed = true;
        }

        if (responsible.getNombreCompleto() == null || responsible.getNombreCompleto().isBlank()) {
            throw new IllegalArgumentException("El nombre completo es obligatorio");
        }
        if (responsible.getCorreoContacto() == null || responsible.getCorreoContacto().isBlank()) {
            throw new IllegalArgumentException("El correo de contacto es obligatorio");
        }
        if (!responsible.getCorreoContacto().contains("@")) {
            throw new IllegalArgumentException("El correo de contacto no es válido");
        }
        if (responsible.getTelefono() == null || responsible.getTelefono().isBlank()) {
            throw new IllegalArgumentException("El número de teléfono es obligatorio");
        }

        return changed;
    }

    private void validateUniqueEmail(List<Responsible> responsibles, String email, String currentId) {
        String normalized = normalizeEmail(email);
        boolean duplicated = responsibles.stream()
                .filter(item -> currentId == null || !item.getId().equals(currentId))
                .anyMatch(item -> normalizeEmail(item.getCorreoContacto()).equals(normalized));
        if (duplicated) {
            throw new IllegalArgumentException("Ya existe un responsable con el mismo correo de contacto");
        }
    }

    private String safeText(String value) {
        return value == null ? "" : value.replace("\uFEFF", "").trim();
    }

    private String normalizeEmail(String value) {
        return safeText(value).toLowerCase(Locale.ROOT);
    }

    private String normalizeName(String value) {
        return safeText(value).toLowerCase(Locale.ROOT);
    }
}
