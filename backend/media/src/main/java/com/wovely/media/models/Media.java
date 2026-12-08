package com.wovely.media.models;

import java.time.Instant;
import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One uploaded file and what we know about it (PLAN.md 8.1). The bytes live in the object store; this document
 * records who owns them, what they are for, and how far they got. {@code outboxPending} marks a READY item whose
 * {@code MediaReady} event has not been published yet (outbox, ADR 0001 pattern).
 */
@Document(collection = "media")
@CompoundIndexes({
    @CompoundIndex(name = "owner_status", def = "{'ownerId': 1, 'status': 1}"),
    @CompoundIndex(name = "status_uploadExpiresAt", def = "{'status': 1, 'uploadExpiresAt': 1}"),
    @CompoundIndex(name = "outbox", def = "{'outboxPending': 1, 'readyAt': 1}", sparse = true),
    @CompoundIndex(name = "import", def = "{'importedFrom': 1, 'attachedTo': 1}", sparse = true),
    @CompoundIndex(name = "analysis", def = "{'analysisPending': 1, 'nextAnalysisAt': 1}", sparse = true),
    @CompoundIndex(name = "analyzed_outbox", def = "{'analyzedOutboxPending': 1}", sparse = true)
})
public class Media {

    @Id
    private String id;
    private String ownerId;
    private EMediaPurpose purpose;
    private EMediaStatus status;

    /** What the client said it would upload; the signed URL holds it to exactly this. */
    private String declaredContentType;
    private long declaredSizeBytes;

    /** Set once READY: the stored, re-encoded image. */
    private String objectKey;
    private String contentType;
    private long sizeBytes;
    private int width;
    private int height;
    private String sha256;

    private String rejectionReason;

    /** What uses this media, e.g. {@code listing:<productId>}; null while unattached (PLAN.md 7.2). */
    private String attachedTo;
    /** Source URL when the image was imported by a migration rather than uploaded. */
    private String importedFrom;
    private Instant createdAt;
    private Instant uploadExpiresAt;
    private Instant readyAt;
    private Boolean outboxPending;

    // Similarity features for "find by photo" (PLAN.md 7.3, ADR 0008); listing and lookup photos only.
    /** 64-bit DCT perceptual hash of the stored image. */
    private Long phash;
    /** L2-normalised CLIP embedding from the vision sidecar; null while vision hasn't answered. */
    private List<Float> embedding;
    private String embeddingModel;
    /** Set while features are missing; the analysis job picks it up at {@code nextAnalysisAt}. */
    private Boolean analysisPending;
    private Instant nextAnalysisAt;
    private int analysisAttempts;
    /** Outbox mark for {@code MediaAnalyzed}, written together with the features. */
    private Boolean analyzedOutboxPending;

    public Media() {
    }

    public static Media pending(String ownerId, EMediaPurpose purpose, String contentType, long sizeBytes,
            Instant now, Instant uploadExpiresAt) {
        Media m = new Media();
        m.ownerId = ownerId;
        m.purpose = purpose;
        m.status = EMediaStatus.PENDING;
        m.declaredContentType = contentType;
        m.declaredSizeBytes = sizeBytes;
        m.createdAt = now;
        m.uploadExpiresAt = uploadExpiresAt;
        return m;
    }

    public boolean isOwnedBy(String userId) {
        return ownerId != null && ownerId.equals(userId);
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getOwnerId() { return ownerId; }
    public EMediaPurpose getPurpose() { return purpose; }
    public EMediaStatus getStatus() { return status; }
    public void setStatus(EMediaStatus status) { this.status = status; }
    public String getDeclaredContentType() { return declaredContentType; }
    public long getDeclaredSizeBytes() { return declaredSizeBytes; }
    public String getObjectKey() { return objectKey; }
    public void setObjectKey(String objectKey) { this.objectKey = objectKey; }
    public String getContentType() { return contentType; }
    public void setContentType(String contentType) { this.contentType = contentType; }
    public long getSizeBytes() { return sizeBytes; }
    public void setSizeBytes(long sizeBytes) { this.sizeBytes = sizeBytes; }
    public int getWidth() { return width; }
    public void setWidth(int width) { this.width = width; }
    public int getHeight() { return height; }
    public void setHeight(int height) { this.height = height; }
    public String getSha256() { return sha256; }
    public void setSha256(String sha256) { this.sha256 = sha256; }
    public String getRejectionReason() { return rejectionReason; }
    public String getAttachedTo() { return attachedTo; }
    public void setAttachedTo(String attachedTo) { this.attachedTo = attachedTo; }
    public String getImportedFrom() { return importedFrom; }
    public void setImportedFrom(String importedFrom) { this.importedFrom = importedFrom; }
    public void setRejectionReason(String rejectionReason) { this.rejectionReason = rejectionReason; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUploadExpiresAt() { return uploadExpiresAt; }
    public Instant getReadyAt() { return readyAt; }
    public void setReadyAt(Instant readyAt) { this.readyAt = readyAt; }
    public Boolean getOutboxPending() { return outboxPending; }
    public void setOutboxPending(Boolean outboxPending) { this.outboxPending = outboxPending; }
    public Long getPhash() { return phash; }
    public void setPhash(Long phash) { this.phash = phash; }
    public List<Float> getEmbedding() { return embedding; }
    public void setEmbedding(List<Float> embedding) { this.embedding = embedding; }
    public String getEmbeddingModel() { return embeddingModel; }
    public void setEmbeddingModel(String embeddingModel) { this.embeddingModel = embeddingModel; }
    public Boolean getAnalysisPending() { return analysisPending; }
    public void setAnalysisPending(Boolean analysisPending) { this.analysisPending = analysisPending; }
    public Instant getNextAnalysisAt() { return nextAnalysisAt; }
    public void setNextAnalysisAt(Instant nextAnalysisAt) { this.nextAnalysisAt = nextAnalysisAt; }
    public int getAnalysisAttempts() { return analysisAttempts; }
    public void setAnalysisAttempts(int analysisAttempts) { this.analysisAttempts = analysisAttempts; }
    public Boolean getAnalyzedOutboxPending() { return analyzedOutboxPending; }
    public void setAnalyzedOutboxPending(Boolean analyzedOutboxPending) { this.analyzedOutboxPending = analyzedOutboxPending; }
}
