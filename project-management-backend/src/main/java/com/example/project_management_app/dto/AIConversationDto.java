package com.example.project_management_app.dto;

import com.example.project_management_app.entity.AIChatMessage;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

public record AIConversationDto(Long id, String title, LocalDateTime createdAt, List<MessageDto> messages) {

    public record MessageDto(Long id, AIChatMessage.Role role, String content, LocalDateTime createdAt) {}

    public record MessageRequest(@NotNull AIChatMessage.Role role,
                                 @NotBlank @Size(max = 65535) String content) {}

    public record CreateRequest(@NotBlank @Size(max = 255) String title,
                                @NotNull @Size(max = 100) List<@NotNull @Valid MessageRequest> messages) {}

    public record AppendRequest(@NotEmpty @Size(max = 100) List<@NotNull @Valid MessageRequest> messages) {}
}
