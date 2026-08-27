package com.alarina.config;

import com.alarina.model.entity.User;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.UserRepository;
import com.alarina.service.AuditService;
import com.alarina.util.PhoneNumberCanonicalizer;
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
    private final AuditService auditService;

    @Value("${alarina.admin.email}")
    private String adminEmail;

    @Value("${alarina.admin.password}")
    private String adminPassword;

    @Value("${alarina.admin.full-name}")
    private String adminFullName;

    @Value("${alarina.admin.phone}")
    private String adminPhone;

    public DataInitializer(UserRepository userRepository,
                           PasswordEncoder passwordEncoder,
                           AuditService auditService) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.auditService = auditService;
    }

    @Override
    public void run(String... args) {
        String email = adminEmail.trim().toLowerCase();

        // Deliberately checks the ADMIN role, not a specific email address.
        // An admin can change their own email, and a guard that watches an
        // editable value will let a second admin be seeded the moment the
        // first one renames itself. That is how this platform ended up with
        // a duplicate admin holding a password from git history.
        //
        // This also skips when the only admin exists but is disabled. That is
        // intended. Recovering from an admin lockout is a deliberate operation,
        // never an automatic one - auto-creating a privileged account as a
        // recovery path is the same defect class this guard exists to close.
        if (userRepository.existsByRole(UserRole.ADMIN)) {
            log.info("An administrator account already exists - skipping seed");
            return;
        }

        if (userRepository.existsByEmail(email)) {
            log.warn("Cannot seed the first administrator: {} is already taken by a"
                    + " non-admin account. Set alarina.admin.email to a free address.", email);
            return;
        }

        java.util.List<String> seedPwViolations =
                com.alarina.validation.PasswordPolicy.validate(adminPassword);
        if (!seedPwViolations.isEmpty()) {
            throw new IllegalStateException(
                    "Cannot seed the administrator: alarina.admin.password does not meet "
                            + "the password policy: " + String.join(" ", seedPwViolations)
                            + " Set a compliant value and restart.");
        }

        log.warn("No administrator account found - seeding {} from"
                + " alarina.admin.password. Change this password immediately.", email);

        User admin = new User();
        admin.setEmail(email);
        admin.setPasswordHash(passwordEncoder.encode(adminPassword));
        admin.setFullName(adminFullName);
        admin.setPhoneNumber(PhoneNumberCanonicalizer.canonicalizeOrThrow(adminPhone));
        admin.setRole(UserRole.ADMIN);
        admin.setKycStatus(KycStatus.VERIFIED);
        admin.setEnabled(true);
        admin.setUnpaidFeeCount(0);

        User saved = userRepository.save(admin);
        auditService.recordAdminSeeded(saved);
        log.info("Seeded admin account: {} (role=ADMIN, kyc=VERIFIED)", email);
    }
}