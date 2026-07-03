package com.alarina.service;

import com.alarina.exception.EntityValidationException;
import com.cloudinary.Cloudinary;
import com.cloudinary.utils.ObjectUtils;
import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.apache.tika.Tika;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * Generic sensitive-file storage on Cloudinary (proof-upload stage; designed
 * so KYC can adopt it later without redesign). Two responsibilities:
 *
 * <p>1. UPLOAD — Tika-validates the MIME type from the REAL BYTES of the
 * stream (an extension rename cannot fool it), then uploads with
 * type=authenticated so the asset is NOT publicly fetchable. Nothing is ever
 * written to local disk. Returns the Cloudinary handle (public ID, resource
 * type, format) for the caller to persist.
 *
 * <p>2. VIEW — generates a TIME-LIMITED private-download URL (expires_at =
 * now + a short window). This is the standard-plan expiring mechanism:
 * plain signed delivery URLs never expire (their signature has no timestamp),
 * and expiring token-based CDN auth is an advanced-plan feature. The
 * private-download link is non-CDN, which is fine for low-volume evidence
 * viewing.
 */
@Service
public class CloudinaryStorageService {

    private static final Logger log = LoggerFactory.getLogger(CloudinaryStorageService.class);

    /** MIME types accepted for evidence, verified by Tika from real bytes. */
    private static final Set<String> ALLOWED_MIME =
            Set.of("application/pdf", "image/jpeg", "image/png");

    /** Signed view links die this many seconds after generation. */
    private static final long VIEW_URL_TTL_SECONDS = 600;

    private final Cloudinary cloudinary;
    private final Tika tika = new Tika();

    public CloudinaryStorageService(Cloudinary cloudinary) {
        this.cloudinary = cloudinary;
    }

    /** The Cloudinary handle the caller persists on the EvidenceFile row. */
    public record StoredFile(String publicId, String resourceType,
                             String format, String detectedMime) {}

    /**
     * Validates and uploads one file into the given folder ("evidence").
     * Throws EntityValidationException on a disallowed or unreadable type.
     */
    public StoredFile upload(MultipartFile file, String folder) {
        if (file == null || file.isEmpty()) {
            throw new EntityValidationException("No file was provided.");
        }
        String detected;
        try {
            detected = tika.detect(file.getInputStream());
        } catch (IOException e) {
            throw new EntityValidationException(
                    "The file type could not be verified. Please try again.");
        }
        if (!ALLOWED_MIME.contains(detected)) {
            throw new EntityValidationException(
                    "Only PDF, JPG, and PNG files are accepted (detected: "
                            + detected + ").");
        }
        try {
            String publicId = folder + "/" + UUID.randomUUID();
            Map<?, ?> result = cloudinary.uploader().upload(file.getBytes(),
                    ObjectUtils.asMap(
                            "public_id", publicId,
                            "type", "authenticated",
                            "resource_type", "auto",
                            "overwrite", false));
            String storedId = String.valueOf(result.get("public_id"));
            String resourceType = String.valueOf(result.get("resource_type"));
            String format = result.get("format") != null
                    ? String.valueOf(result.get("format")) : null;
            log.info("Evidence uploaded to Cloudinary: publicId={}, resourceType={}, mime={}",
                    storedId, resourceType, detected);
            return new StoredFile(storedId, resourceType, format, detected);
        } catch (IOException e) {
            log.error("Cloudinary upload failed: {}", e.getMessage(), e);
            throw new EntityValidationException(
                    "The upload failed. Please try again.");
        }
    }

    /**
     * A time-limited signed link to view the file — expires VIEW_URL_TTL_SECONDS
     * from now. Generated fresh on every authorized view; never persisted.
     */
    public String timedViewUrl(String publicId, String format, String resourceType) {
        try {
            long expiresAt = Instant.now().getEpochSecond() + VIEW_URL_TTL_SECONDS;
            return cloudinary.privateDownload(publicId,
                    format != null ? format : "",
                    ObjectUtils.asMap(
                            "type", "authenticated",
                            "resource_type", resourceType != null ? resourceType : "image",
                            "expires_at", expiresAt));
        } catch (Exception e) {
            log.error("Failed to generate evidence view URL for {}: {}",
                    publicId, e.getMessage(), e);
            throw new IllegalStateException("Could not generate the evidence link.");
        }
    }
}