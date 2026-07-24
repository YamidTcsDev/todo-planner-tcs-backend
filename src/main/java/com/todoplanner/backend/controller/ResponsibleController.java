package com.todoplanner.backend.controller;

import com.todoplanner.backend.model.Responsible;
import com.todoplanner.backend.service.ResponsibleService;
import com.todoplanner.backend.service.TaskService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/responsibles")
@CrossOrigin(origins = "http://localhost:4200")
public class ResponsibleController {

    private final ResponsibleService responsibleService;
    private final TaskService taskService;

    public ResponsibleController(ResponsibleService responsibleService, TaskService taskService) {
        this.responsibleService = responsibleService;
        this.taskService = taskService;
    }

    @GetMapping
    public List<Responsible> getAllResponsibles() {
        return responsibleService.getAllResponsibles();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Responsible createResponsible(@Valid @RequestBody Responsible responsible) {
        return responsibleService.createResponsible(responsible);
    }

    @PutMapping("/{id}")
    public Responsible updateResponsible(@PathVariable String id, @Valid @RequestBody Responsible responsible) {
        return responsibleService.updateResponsible(id, responsible);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteResponsible(@PathVariable String id) {
        String replacementId = responsibleService.deleteResponsible(id);
        taskService.replaceResponsible(id, replacementId);
    }
}
