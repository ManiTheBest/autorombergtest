package com.autoromberg.backend.dto;

import com.autoromberg.backend.domain.RombergTest;
import com.autoromberg.backend.features.FeatureExtractionService;
import java.time.Instant;

public record LiveStatusResponse(Capture baseline, Capture test, Prediction prediction) {

	public record Capture(Long id, Instant createdAt, Integer sampleCount, boolean usable, String problem) {

		static Capture from(RombergTest test) {
			if (test == null) {
				return null;
			}
			String problem = FeatureExtractionService.unusableReason(test);
			return new Capture(test.getId(), test.getCreatedAt(), test.getSampleCount(), problem == null, problem);
		}
	}

	public record Prediction(
			boolean passed,
			String model,
			Long seed,
			Double meanAccuracy,
			Double seedAccuracy,
			Instant predictedAt,
			Boolean feedbackCorrect) {
	}

	public static LiveStatusResponse of(RombergTest baseline, RombergTest test) {
		Prediction prediction = null;
		if (test != null && test.getPredictedPass() != null) {
			prediction = new Prediction(
					test.getPredictedPass(),
					test.getPredictionModel(),
					test.getPredictionSeed(),
					test.getPredictionAccuracy(),
					test.getPredictionSeedAccuracy(),
					test.getPredictedAt(),
					test.getFeedbackCorrect());
		}
		return new LiveStatusResponse(Capture.from(baseline), Capture.from(test), prediction);
	}
}
