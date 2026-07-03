package com.alarina.config;

import com.cloudinary.Cloudinary;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Cloudinary client, configured EXCLUSIVELY from the CLOUDINARY_URL
 * environment variable (cloudinary://api_key:api_secret@cloud_name).
 * Never placed in application.properties, never committed — same secret
 * discipline as the AES key. Fails fast at boot with a clear message if
 * the variable is missing, rather than failing obscurely at first upload.
 */
@Configuration
public class CloudinaryConfig {

    @Bean
    public Cloudinary cloudinary() {
        String url = System.getenv("CLOUDINARY_URL");
        if (url == null || url.isBlank()) {
            throw new IllegalStateException(
                    "CLOUDINARY_URL environment variable is not set. Evidence upload "
                            + "requires it (format: cloudinary://api_key:api_secret@cloud_name). "
                            + "Set it in the run configuration; do not put it in "
                            + "application.properties.");
        }
        Cloudinary cloudinary = new Cloudinary(url);
        cloudinary.config.secure = true;
        return cloudinary;
    }
}