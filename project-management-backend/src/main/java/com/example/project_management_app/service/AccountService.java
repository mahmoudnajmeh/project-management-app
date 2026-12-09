package com.example.project_management_app.service;

import com.example.project_management_app.dto.*;
import com.example.project_management_app.entity.User;
import org.springframework.web.multipart.MultipartFile;

/**
 * Defines account registration, authentication, profile updates, and password
 * recovery operations. Current-user operations use the authenticated principal.
 */
public interface AccountService {
    User registerUser(UserDto userDto);
    String loginUser(LoginRequest loginRequest);
    User getCurrentUser();
    User updateUser(UserDto userDto);
    User updateUser(User user);
    void deleteUser(Long userId);
    User updateProfilePicture(MultipartFile file) throws Exception;
    void changePassword(PasswordChangeRequest passwordRequest);

    /**
     * Replaces the account's existing reset tokens and emails a new reset link.
     *
     * @param request the email address identifying the account
     * @throws Exception if the account is missing or the reset email cannot be sent
     */
    void sendPasswordResetEmail(ForgotPasswordRequest request) throws Exception;

    void resetPassword(ResetPasswordRequest request);
    boolean validateResetToken(String token);
    User processOAuthLogin(String email, String name, String provider);
    void updateUserActivity(Long userId);
}