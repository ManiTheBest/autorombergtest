package com.autoromberg.backend.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "romberg_tests")
public class RombergTest {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false, updatable = false)
	private Instant createdAt;

	@Column(nullable = false)
	private Integer durationMs;

	@Column(nullable = false)
	private Integer sampleCount;

	@Column(unique = true)
	private String sessionName;

	private String source;

	/** 1 = eyes open, 0 = eyes closed. Null on a live test until feedback supplies the label. */
	@Column(name = "eyes_open", nullable = true)
	private Short eyesOpen;

	@Column(nullable = false, columnDefinition = "TEXT")
	private String csvContent;

	/** "baseline" or "test" for live captures started from the Serial Monitor. Null for plain 1/0 captures. */
	private String phase;

	/** For a live test: the baseline capture it is compared against. */
	private Long baselineId;

	/** Model verdict for a live test: true = pass (eyes-open-like), false = fail (eyes-closed-like). */
	private Boolean predictedPass;

	private String predictionModel;

	private Long predictionSeed;

	/** Mean test accuracy (over the seed runs) of the model used for the prediction. */
	private Double predictionAccuracy;

	/** Test accuracy of the chosen model on the chosen seed. */
	private Double predictionSeedAccuracy;

	private Instant predictedAt;

	/** User feedback on the prediction. Only live tests with feedback are used for training. */
	private Boolean feedbackCorrect;

	@PrePersist
	void onCreate() {
		if (createdAt == null) {
			createdAt = Instant.now();
		}
	}

	public Long getId() {
		return id;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public Integer getDurationMs() {
		return durationMs;
	}

	public void setDurationMs(Integer durationMs) {
		this.durationMs = durationMs;
	}

	public Integer getSampleCount() {
		return sampleCount;
	}

	public void setSampleCount(Integer sampleCount) {
		this.sampleCount = sampleCount;
	}

	public String getSessionName() {
		return sessionName;
	}

	public void setSessionName(String sessionName) {
		this.sessionName = sessionName;
	}

	public String getSource() {
		return source;
	}

	public void setSource(String source) {
		this.source = source;
	}

	public Short getEyesOpen() {
		return eyesOpen;
	}

	public void setEyesOpen(Short eyesOpen) {
		this.eyesOpen = eyesOpen;
	}

	public String getCsvContent() {
		return csvContent;
	}

	public void setCsvContent(String csvContent) {
		this.csvContent = csvContent;
	}

	public String getPhase() {
		return phase;
	}

	public void setPhase(String phase) {
		this.phase = phase;
	}

	public Long getBaselineId() {
		return baselineId;
	}

	public void setBaselineId(Long baselineId) {
		this.baselineId = baselineId;
	}

	public Boolean getPredictedPass() {
		return predictedPass;
	}

	public void setPredictedPass(Boolean predictedPass) {
		this.predictedPass = predictedPass;
	}

	public String getPredictionModel() {
		return predictionModel;
	}

	public void setPredictionModel(String predictionModel) {
		this.predictionModel = predictionModel;
	}

	public Long getPredictionSeed() {
		return predictionSeed;
	}

	public void setPredictionSeed(Long predictionSeed) {
		this.predictionSeed = predictionSeed;
	}

	public Double getPredictionAccuracy() {
		return predictionAccuracy;
	}

	public void setPredictionAccuracy(Double predictionAccuracy) {
		this.predictionAccuracy = predictionAccuracy;
	}

	public Double getPredictionSeedAccuracy() {
		return predictionSeedAccuracy;
	}

	public void setPredictionSeedAccuracy(Double predictionSeedAccuracy) {
		this.predictionSeedAccuracy = predictionSeedAccuracy;
	}

	public Instant getPredictedAt() {
		return predictedAt;
	}

	public void setPredictedAt(Instant predictedAt) {
		this.predictedAt = predictedAt;
	}

	public Boolean getFeedbackCorrect() {
		return feedbackCorrect;
	}

	public void setFeedbackCorrect(Boolean feedbackCorrect) {
		this.feedbackCorrect = feedbackCorrect;
	}

	/** Ground truth from feedback: true = really passed. Null until the user gives feedback. */
	public Boolean confirmedPass() {
		if (feedbackCorrect == null || predictedPass == null) {
			return null;
		}
		return feedbackCorrect ? predictedPass : !predictedPass;
	}
}
