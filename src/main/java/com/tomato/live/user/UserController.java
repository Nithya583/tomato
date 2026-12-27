package com.tomato.live.user;

import com.tomato.live.auth.AuthenticatedUser;
import com.tomato.live.auth.SecurityUtils;
import com.tomato.live.common.exception.ForbiddenException;
import com.tomato.live.common.exception.ResourceNotFoundException;
import com.tomato.live.user.UserDtos.UserResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/users")
@Tag(name = "Users", description = "User profile management")
public class UserController {

    private final UserRepository userRepository;

    public UserController(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @GetMapping("/me")
    @Operation(summary = "Get the current user's profile")
    public ResponseEntity<UserResponse> me() {
        AuthenticatedUser current = SecurityUtils.currentUser();
        User user = userRepository.findById(current.userId())
                .orElseThrow(() -> new ResourceNotFoundException("USER_NOT_FOUND", "User not found"));
        return ResponseEntity.ok(UserResponse.from(user));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get a user by ID (self or ADMIN)")
    public ResponseEntity<UserResponse> getById(@PathVariable UUID id) {
        AuthenticatedUser current = SecurityUtils.currentUser();
        if (current.role() != Role.ADMIN && !current.userId().equals(id)) {
            throw new ForbiddenException("FORBIDDEN", "Cannot view another user's profile");
        }
        User user = userRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("USER_NOT_FOUND", "User not found: " + id));
        return ResponseEntity.ok(UserResponse.from(user));
    }

    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "List all users (ADMIN only)")
    public ResponseEntity<List<UserResponse>> listAll() {
        List<UserResponse> users = userRepository.findAll().stream()
                .map(UserResponse::from)
                .toList();
        return ResponseEntity.ok(users);
    }
}
