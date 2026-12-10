package com.autoromberg.backend.service;

import com.autoromberg.backend.domain.RombergTest;
import com.autoromberg.backend.dto.LiveStatusResponse;
import com.autoromberg.backend.features.FeatureExtractionService;
import com.autoromberg.backend.features.ModelEvaluationService;
import com.autoromberg.backend.features.ModelEvaluationService.LivePrediction;
import com.autoromberg.backend.repository.RombergTestRepository;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class LiveTestService {

	private final RombergTestRepository repository;
	private final FeatureExtractionService features;
	private final ModelEvaluationService models;

	public LiveTestService(
			RombergTestRepository repository,
			FeatureExtractionService features,
			ModelEvaluationService models) {
		this.repository = repository;
		this.features = features;
		this.models = models;
	}

	/** Latest baseline, and the latest test if it was taken after that baseline. */
	public LiveStatusResponse status() {
		RombergTest baseline = repository.findFirstByPhaseOrderByCreatedAtDesc("baseline").orElse(null);
		RombergTest test = repository.findFirstByPhaseOrderByCreatedAtDesc("test").orElse(null);
		if (baseline == null || test == null || !baseline.getId().equals(test.getBaselineId())) {
			test = null;
		}
		return LiveStatusResponse.of(baseline, test);
	}

	public LiveStatusResponse predict(Long testId) throws Exception {
		RombergTest test = findTest(testId);
		RombergTest baseline = repository.findById(test.getBaselineId())
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Baseline for this test is missing"));
		String baselineProblem = FeatureExtractionService.unusableReason(baseline);
		if (baselineProblem != null) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Baseline " + baselineProblem);
		}
		String testProblem = FeatureExtractionService.unusableReason(test);
		if (testProblem != null) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Test " + testProblem);
		}

		List<String> liveRows = features.liveRows(baseline.getCsvContent(), test.getCsvContent());
		LivePrediction prediction;
		try {
			// Only pairs recorded before the baseline train the models, never this pair.
			prediction = models.predict(baseline.getCreatedAt(), liveRows);
		} catch (IllegalStateException ex) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
		}

		test.setPredictedPass(prediction.passed());
		test.setPredictionModel(prediction.modelName());
		test.setPredictionSeed(prediction.seed());
		test.setPredictionAccuracy(prediction.meanAccuracy());
		test.setPredictionSeedAccuracy(prediction.seedAccuracy());
		test.setPredictedAt(Instant.now());
		test.setFeedbackCorrect(null);
		repository.save(test);
		return LiveStatusResponse.of(baseline, test);
	}

	public LiveStatusResponse feedback(Long testId, boolean correct) {
		RombergTest test = findTest(testId);
		if (test.getPredictedPass() == null) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "Run the prediction before giving feedback");
		}
		test.setFeedbackCorrect(correct);
		repository.save(test);
		RombergTest baseline = repository.findById(test.getBaselineId()).orElse(null);
		return LiveStatusResponse.of(baseline, test);
	}

	private RombergTest findTest(Long testId) {
		RombergTest test = repository.findById(testId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Test not found"));
		if (!"test".equals(test.getPhase()) || test.getBaselineId() == null) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Capture " + testId + " is not a live test");
		}
		return test;
	}
}
