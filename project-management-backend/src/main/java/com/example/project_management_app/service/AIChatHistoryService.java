package com.example.project_management_app.service;

import com.example.project_management_app.dto.AIConversationDto;
import com.example.project_management_app.entity.AIConversation;
import com.example.project_management_app.repository.AIConversationRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@Service
@Transactional
public class AIChatHistoryService {

    private final AIConversationRepository conversationRepository;
    private final AccountService accountService;

    public AIChatHistoryService(AIConversationRepository conversationRepository, AccountService accountService) {
        this.conversationRepository = conversationRepository;
        this.accountService = accountService;
    }

    public AIConversationDto create(AIConversationDto.CreateRequest request) {
        AIConversation conversation = new AIConversation(accountService.getCurrentUser(), request.title());
        request.messages().forEach(message -> conversation.addMessage(message.role(), message.content()));
        return toDto(conversationRepository.saveAndFlush(conversation));
    }

    @Transactional(readOnly = true)
    public List<AIConversationDto> findAll() {
        return conversationRepository.findByUserIdOrderByCreatedAtDescIdDesc(currentUserId()).stream()
                .map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public AIConversationDto findById(Long id) {
        return toDto(findOwnedConversation(id));
    }

    public AIConversationDto append(Long id, AIConversationDto.AppendRequest request) {
        AIConversation conversation = findOwnedConversation(id);
        request.messages().forEach(message -> conversation.addMessage(message.role(), message.content()));
        return toDto(conversationRepository.saveAndFlush(conversation));
    }

    public void delete(Long id) {
        conversationRepository.delete(findOwnedConversation(id));
    }

    public void deleteAll() {
        conversationRepository.deleteAll(conversationRepository.findByUserIdOrderByCreatedAtDescIdDesc(currentUserId()));
    }

    private Long currentUserId() {
        return accountService.getCurrentUser().getId();
    }

    private AIConversation findOwnedConversation(Long id) {
        return conversationRepository.findByIdAndUserId(id, currentUserId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Conversation not found"));
    }

    private AIConversationDto toDto(AIConversation conversation) {
        return new AIConversationDto(conversation.getId(), conversation.getTitle(), conversation.getCreatedAt(),
                conversation.getMessages().stream().map(message -> new AIConversationDto.MessageDto(
                        message.getId(), message.getRole(), message.getContent(), message.getCreatedAt())).toList());
    }
}
