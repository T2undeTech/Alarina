package com.alarina.service;

import com.alarina.controller.dto.RegisterRequest;
import com.alarina.exception.EntityValidationException;
import com.alarina.model.entity.User;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.UserRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    public UserService(UserRepository userRepository, PasswordEncoder passwordEncoder) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @Transactional(rollbackFor = Exception.class)
    public User register(RegisterRequest request) {
        String email = request.email().trim().toLowerCase();

        // Guard 1: email must be unique
        if (userRepository.existsByEmail(email)) {
            throw new EntityValidationException(
                    "An account with email " + email + " already exists.");
        }

        // Guard 2: admin role cannot be self-registered (must be seeded or admin-created)
        if (request.role() == UserRole.ADMIN) {
            throw new EntityValidationException(
                    "Admin accounts cannot be created through the registration endpoint.");
        }

        User user = new User();
        user.setEmail(email);
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setFullName(request.fullName().trim());
        user.setPhoneNumber(request.phoneNumber().trim());
        user.setRole(request.role());
        user.setKycStatus(KycStatus.NOT_SUBMITTED);
        user.setEnabled(true);
        user.setUnpaidFeeCount(0);
        // createdAt / updatedAt set by User.@PrePersist

        return userRepository.save(user);
    }

    public User findByEmail(String email) {
        return userRepository.findByEmail(email.trim().toLowerCase())
                .orElseThrow(() -> new EntityValidationException(
                        "User not found with email: " + email));
    }

    public User findById(Long id) {
        return userRepository.findById(id)
                .orElseThrow(() -> new EntityValidationException(
                        "User not found with id: " + id));
    }
}