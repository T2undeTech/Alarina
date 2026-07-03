package com.alarina.model.entity;

import com.alarina.model.enums.EvidencePurpose;
import jakarta.persistence.*;
import java.time.Instant;

/**
 * Metadata for one evidence file uploaded against a mandated return's report
 * cluster (proof-upload stage). The bytes live in Cloudinary; this row holds
 * the Cloudinary PUBLIC ID, never a delivery URL — signed URLs are generated
 * fresh at view time with a short expiry (storing one would be a stored
 * derivable that goes stale: derive-don't-store).
 *
 * <p>WRITE-ONCE AUDIT: evidence, once submitted, is part of the record. No
 * party-facing delete or replace exists; rows persist through cure and
 * resolution, like the report timestamps they support.
 *
 * <p>All columns nullable (ddl-auto=update on existing data). Free-text
 * caption is TEXT (return-cluster row-size discipline).
 */
@Entity
@Table(name = "evidence_files")
public class EvidenceFile {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "return_request_id")
    private ReturnRequest returnRequest;

    /**
     * Forward-leg parent (spec Feature 8: dispute-raise evidence). Exactly one
     * of returnRequest / dispute is set per row; both columns are nullable
     * because of ddl-auto=update, and the service sets exactly one.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "dispute_id")
    private Dispute dispute;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "uploaded_by")
    private User uploadedBy;

    @Enumerated(EnumType.STRING)
    @Column(name = "purpose")
    private EvidencePurpose purpose;

    /** Cloudinary public ID — the stable handle; URLs are derived at view time. */
    @Column(name = "public_id", length = 255)
    private String publicId;

    /** Cloudinary resource type as returned by the upload ("image", "raw", ...). */
    @Column(name = "resource_type", length = 20)
    private String resourceType;

    /** File format as returned by the upload ("jpg", "png", "pdf", ...). */
    @Column(name = "format", length = 20)
    private String format;

    /** MIME type detected by Tika from the real bytes before upload. */
    @Column(name = "detected_mime", length = 50)
    private String detectedMime;

    @Column(name = "uploaded_at")
    private Instant uploadedAt;

    @Column(name = "caption", columnDefinition = "TEXT")
    private String caption;

    @PrePersist
    void onCreate() {
        if (uploadedAt == null) {
            uploadedAt = Instant.now();
        }
    }

    public Long getId() { return id; }
    public ReturnRequest getReturnRequest() { return returnRequest; }
    public void setReturnRequest(ReturnRequest returnRequest) { this.returnRequest = returnRequest; }
    public Dispute getDispute() { return dispute; }
    public void setDispute(Dispute dispute) { this.dispute = dispute; }
    public User getUploadedBy() { return uploadedBy; }
    public void setUploadedBy(User uploadedBy) { this.uploadedBy = uploadedBy; }
    public EvidencePurpose getPurpose() { return purpose; }
    public void setPurpose(EvidencePurpose purpose) { this.purpose = purpose; }
    public String getPublicId() { return publicId; }
    public void setPublicId(String publicId) { this.publicId = publicId; }
    public String getResourceType() { return resourceType; }
    public void setResourceType(String resourceType) { this.resourceType = resourceType; }
    public String getFormat() { return format; }
    public void setFormat(String format) { this.format = format; }
    public String getDetectedMime() { return detectedMime; }
    public void setDetectedMime(String detectedMime) { this.detectedMime = detectedMime; }
    public Instant getUploadedAt() { return uploadedAt; }
    public void setUploadedAt(Instant uploadedAt) { this.uploadedAt = uploadedAt; }
    public String getCaption() { return caption; }
    public void setCaption(String caption) { this.caption = caption; }
}