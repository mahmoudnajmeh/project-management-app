package com.example.project_management_app.controller;

import com.example.project_management_app.dto.AIConversationDto;
import com.example.project_management_app.service.AIChatHistoryService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.List;

@RestController
@RequestMapping("/api/ai/conversations")
public class AIChatHistoryController {

    private final AIChatHistoryService historyService;

    public AIChatHistoryController(AIChatHistoryService historyService) {
        this.historyService = historyService;
    }

    @PostMapping
    public ResponseEntity<AIConversationDto> create(@Valid @RequestBody AIConversationDto.CreateRequest request) {
        AIConversationDto conversation = historyService.create(request);
        return ResponseEntity.created(URI.create("/api/ai/conversations/" + conversation.id())).body(conversation);
    }

    @GetMapping({"", "/"})
    public List<AIConversationDto> findAll() {
        return historyService.findAll();
    }

    @GetMapping("/{id}")
    public AIConversationDto findById(@PathVariable Long id) {
        return historyService.findById(id);
    }

    @PostMapping("/{id}/messages")
    public AIConversationDto append(@PathVariable Long id, @Valid @RequestBody AIConversationDto.AppendRequest request) {
        return historyService.append(id, request);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        historyService.delete(id);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping
    public ResponseEntity<Void> deleteAll() {
        historyService.deleteAll();
        return ResponseEntity.noContent().build();
    }
}
