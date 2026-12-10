package com.autoromberg.backend.features;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Service
public class ModelEvaluationService {

	public static final int SEED_RUNS = 10;

	private final FeatureExtractionService features;
	private final Path binary;
	private final Path featureFile;
	private final Path metricsFile;
	private final Path uiMetricsFile;
	private final JsonMapper json = JsonMapper.builder().build();
	private final SecureRandom random = new SecureRandom();

	public ModelEvaluationService(
			FeatureExtractionService features,
			@Value("${rec.engine.binary:../rec_engine/romberg_cv}") String binary,
			@Value("${rec.engine.features:../rec_engine/output/features.txt}") String featureFile,
			@Value("${rec.engine.metrics:../rec_engine/output/model_metrics.json}") String metricsFile,
			@Value("${rec.engine.ui-metrics:../frontend/public/ml/model_metrics.json}") String uiMetricsFile) {
		this.features = features;
		this.binary = Path.of(binary).toAbsolutePath().normalize();
		this.featureFile = Path.of(featureFile).toAbsolutePath().normalize();
		this.metricsFile = Path.of(metricsFile).toAbsolutePath().normalize();
		this.uiMetricsFile = Path.of(uiMetricsFile).toAbsolutePath().normalize();
	}

	public String evaluate() throws Exception {
		return json.writerWithDefaultPrettyPrinter().writeValueAsString(evaluateSeeds(null).report());
	}

	/**
	 * Runs leave-one-out CV for {@link #SEED_RUNS} random seeds on pairs created before {@code before}
	 * (all pairs when null), writes the averaged report for the UI, and returns it with per-seed scores.
	 */
	public SeedEvaluation evaluateSeeds(Instant before) throws Exception {
		List<FeatureExample> examples = features.extract(before);
		if (examples.size() < 8) {
			throw new IllegalStateException("Feature extraction produced " + examples.size()
					+ " examples. Need labeled device eyes-open / eyes-closed pairs (≥"
					+ FeatureExtractionService.MIN_SAMPLES + " samples each) in Neon.");
		}
		writeFeatures(examples);

		List<Long> seeds = new ArrayList<>();
		List<JsonNode> runs = new ArrayList<>();
		for (int i = 0; i < SEED_RUNS; i++) {
			long seed = Integer.toUnsignedLong(random.nextInt());
			Path out = metricsFile.resolveSibling("model_metrics_seed_" + i + ".json");
			run(featureFile.toString(), out.toString(), Long.toString(seed));
			seeds.add(seed);
			runs.add(json.readTree(Files.readString(out)));
		}

		ObjectNode report = json.createObjectNode();
		report.put("task", "eyes open vs eyes closed");
		report.put("protocol", runs.get(0).path("protocol").asString()
				+ " Reported scores are means over " + SEED_RUNS + " random seeds.");
		report.put("nPairs", runs.get(0).path("nPairs").asInt());
		report.put("seedRuns", SEED_RUNS);
		ArrayNode seedArray = report.putArray("seeds");
		seeds.forEach(seedArray::add);

		Map<String, double[]> accuracyBySeed = new LinkedHashMap<>();
		ArrayNode models = report.putArray("models");
		for (JsonNode first : runs.get(0).path("models")) {
			String id = first.path("id").asString();
			double[] acc = new double[SEED_RUNS];
			double valAcc = 0;
			double auc = 0;
			double valAuc = 0;
			Map<Double, Integer> threshCounts = new HashMap<>();
			for (int i = 0; i < SEED_RUNS; i++) {
				JsonNode model = modelById(runs.get(i), id);
				acc[i] = model.path("accuracy").asDouble();
				valAcc += model.path("validationAccuracy").asDouble();
				auc += model.path("auc").asDouble();
				valAuc += model.path("validationAuc").asDouble();
				threshCounts.merge(model.path("plThresh").asDouble(), 1, Integer::sum);
			}
			accuracyBySeed.put(id, acc);
			double mean = mean(acc);
			ObjectNode node = models.addObject();
			node.put("id", id);
			node.put("name", first.path("name").asString());
			node.put("plThresh", threshCounts.entrySet().stream()
					.max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(0.0));
			node.put("accuracy", mean);
			node.put("accuracyStd", std(acc, mean));
			node.put("validationAccuracy", valAcc / SEED_RUNS);
			node.put("auc", auc / SEED_RUNS);
			node.put("validationAuc", valAuc / SEED_RUNS);
			node.put("accuracyMin", min(acc));
			node.put("accuracyMax", max(acc));
			ArrayNode perSeed = node.putArray("seedAccuracies");
			for (double value : acc) {
				perSeed.add(value);
			}
		}

		String text = json.writerWithDefaultPrettyPrinter().writeValueAsString(report);
		Files.writeString(metricsFile, text);
		if (uiMetricsFile.getParent() != null) {
			Files.createDirectories(uiMetricsFile.getParent());
		}
		Files.writeString(uiMetricsFile, text);
		return new SeedEvaluation(report, seeds, accuracyBySeed);
	}

	/**
	 * Trains on every pair recorded before the live test, picks the model with the highest mean
	 * test accuracy and that model's best seed, then classifies the live pair with them.
	 */
	public LivePrediction predict(Instant before, List<String> liveRows) throws Exception {
		if (liveRows.isEmpty()) {
			throw new IllegalStateException("Live baseline/test pair produced no usable features.");
		}
		SeedEvaluation evaluation = evaluateSeeds(before);

		String bestModel = null;
		double bestMean = -1;
		for (Map.Entry<String, double[]> entry : evaluation.accuracyBySeed().entrySet()) {
			double mean = mean(entry.getValue());
			if (mean > bestMean) {
				bestMean = mean;
				bestModel = entry.getKey();
			}
		}
		double[] acc = evaluation.accuracyBySeed().get(bestModel);
		int bestSeedIndex = 0;
		for (int i = 1; i < acc.length; i++) {
			if (acc[i] > acc[bestSeedIndex]) {
				bestSeedIndex = i;
			}
		}
		long seed = evaluation.seeds().get(bestSeedIndex);

		Path liveFile = featureFile.resolveSibling("live_features.txt");
		Path predictionFile = metricsFile.resolveSibling("live_prediction.json");
		Files.writeString(liveFile, "# thresh dMean dMedian dStd dSkew dKurtosis\n" + String.join("\n", liveRows) + "\n");
		run("predict", featureFile.toString(), liveFile.toString(), bestModel, Long.toString(seed),
				predictionFile.toString());
		JsonNode result = json.readTree(Files.readString(predictionFile));

		String modelName = bestModel;
		for (JsonNode model : evaluation.report().path("models")) {
			if (model.path("id").asString().equals(bestModel)) {
				modelName = model.path("name").asString();
			}
		}
		// Label 1 means the test looks like eyes closed relative to the baseline: a fail.
		boolean passed = result.path("label").asInt() == 0;
		return new LivePrediction(passed, bestModel, modelName, seed, bestMean, acc[bestSeedIndex],
				evaluation.report().path("nPairs").asInt());
	}

	private void writeFeatures(List<FeatureExample> examples) throws Exception {
		Files.createDirectories(featureFile.getParent());
		Files.createDirectories(metricsFile.getParent());
		StringBuilder body = new StringBuilder();
		body.append("# thresh pairId label dMean dMedian dStd dSkew dKurtosis\n");
		for (FeatureExample example : examples) {
			body.append(example.toRow()).append('\n');
		}
		Files.writeString(featureFile, body.toString());
	}

	private void run(String... args) throws Exception {
		if (!Files.isExecutable(binary)) {
			throw new IllegalStateException("C++ rec engine not found at " + binary
					+ ". Build it with: clang++ -std=c++17 -O2 -o rec_engine/romberg_cv rec_engine/src/train_cv.cpp");
		}
		List<String> command = new ArrayList<>();
		command.add(binary.toString());
		command.addAll(List.of(args));
		Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
		String log = new String(process.getInputStream().readAllBytes());
		int code = process.waitFor();
		if (code != 0) {
			throw new IllegalStateException("C++ rec engine failed (" + code + "): " + log);
		}
	}

	private static JsonNode modelById(JsonNode run, String id) {
		for (JsonNode model : run.path("models")) {
			if (model.path("id").asString().equals(id)) {
				return model;
			}
		}
		throw new IllegalStateException("Model " + id + " missing from engine output");
	}

	private static double mean(double[] values) {
		double sum = 0;
		for (double value : values) {
			sum += value;
		}
		return sum / values.length;
	}

	private static double std(double[] values, double mean) {
		if (values.length < 2) {
			return 0;
		}
		double sum = 0;
		for (double value : values) {
			sum += (value - mean) * (value - mean);
		}
		return Math.sqrt(sum / (values.length - 1));
	}

	private static double min(double[] values) {
		double result = values[0];
		for (double value : values) {
			result = Math.min(result, value);
		}
		return result;
	}

	private static double max(double[] values) {
		double result = values[0];
		for (double value : values) {
			result = Math.max(result, value);
		}
		return result;
	}

	public record SeedEvaluation(ObjectNode report, List<Long> seeds, Map<String, double[]> accuracyBySeed) {
	}

	public record LivePrediction(
			boolean passed,
			String modelId,
			String modelName,
			long seed,
			double meanAccuracy,
			double seedAccuracy,
			int trainingPairs) {
	}
}
