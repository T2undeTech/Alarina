package com.alarina.config;

import com.cloudinary.Cloudinary;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Cloudinary client, configured from the cloudinary.url property. In
 * production this is supplied by the CLOUDINARY_URL environment variable
 * (Spring's relaxed binding maps CLOUDINARY_URL -> cloudinary.url, and env
 * vars win at high precedence), so the real secret is never committed —
 * same discipline as the AES key. Tests supply a dummy via test properties.
 * Fails fast at boot with a clear message if no value is present, rather
 * than failing obscurely at first upload.
 */
@Configuration
public class CloudinaryConfig {

    @org.springframework.beans.factory.annotation.Value("${cloudinary.url:}")
    private String cloudinaryUrl;

    @Bean
    public Cloudinary cloudinary() {
        String url = cloudinaryUrl;
        if (url == null || url.isBlank()) {
            throw new IllegalStateException(
                    "cloudinary.url is not set (supplied in production by the "
                            + "CLOUDINARY_URL environment variable, format: "
                            + "cloudinary://api_key:api_secret@cloud_name). Set it in the "
                            + "run configuration; do not commit a real value.");
        }
        Cloudinary cloudinary = new Cloudinary(url);
        cloudinary.config.secure = true;
        return cloudinary;
    }
}