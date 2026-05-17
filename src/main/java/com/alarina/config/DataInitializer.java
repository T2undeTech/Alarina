package com.alarina.config;

import com.alarina.model.entity.User;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
public class DataInitializer implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(DataInitializer.class);

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    @Value("${alarina.admin.email}")
    private String adminEmail;

    @Value("${alarina.admin.password}")
    private String adminPassword;

    @Value("${alarina.admin.full-name}")
    private String adminFullName;

    @Value("${alarina.admin.phone}")
    private String adminPhone;

    public DataInitializer(UserRepository userRepository, PasswordEncoder passwordEncoder) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    public void run(String... args) {
        String email = adminEmail.trim().toLowerCase();

        if (userRepository.existsByEmail(email)) {
            log.info("Admin account already exists: {} - skipping seed", email);
            return;
        }

        User admin = new User();
        admin.setEmail(email);
        admin.setPasswordHash(passwordEncoder.encode(adminPassword));
        admin.setFullName(adminFullName);
        admin.setPhoneNumber(adminPhone);
        admin.setRole(UserRole.ADMIN);
        admin.setKycStatus(KycStatus.VERIFIED);
        admin.setEnabled(true);
        admin.setUnpaidFeeCount(0);

        userRepository.save(admin);
        log.info("Seeded admin account: {} (role=ADMIN, kyc=VERIFIED)", email);
    }
}