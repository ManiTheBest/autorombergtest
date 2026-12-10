package com.autoromberg.backend.features;

import com.autoromberg.backend.domain.RombergTest;
import com.autoromberg.backend.repository.RombergTestRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class FeatureExtractionService {

	/** ESP32 capture rate from romberg_capture.ino. */
	public static final double FS = 50.0;
	/** Wall-clock half length used for baseline and evaluation. */
	public static final double HALF_SECONDS = 15.0;
	/** Non-overlapping frame length inside each 15 s half. */
	public static final double FRAME_SECONDS = 3.0;
	private static final Duration PAIR_WINDOW = Duration.ofMinutes(30);

	private final RombergTestRepository repository;

	public FeatureExtractionService(RombergTestRepository repository) {
		this.repository = repository;
	}

	/** Minimum samples for a capture to be used in training or a live prediction. */
	public static final int MIN_SAMPLES = 1500;

	public List<FeatureExample> extract() {
		return extract(null);
	}

	/**
	 * Labeled examples from device pairs created before {@code before} (all pairs when null).
	 * Plain 1/0 captures are paired by time; live baseline/test pairs are included only once the
	 * user has given feedback, with the test labeled by the confirmed pass (0) or fail (1).
	 */
	public List<FeatureExample> extract(Instant before) {
		List<DeviceSession> sessions = loadDeviceSessions(before);
		List<DevicePair> pairs = pairSessions(sessions);

		List<Series> series = new ArrayList<>();
		Map<Integer, Integer> testLabels = new HashMap<>();
		for (DevicePair pair : pairs) {
			series.add(halves(pair.pairId(), 0, parseAccel(pair.open().csvContent())));
			series.add(halves(pair.pairId(), 1, parseAccel(pair.closed().csvContent())));
			testLabels.put(pair.pairId(), 1);
		}
		int nextPairId = pairs.size() + 1;
		for (LivePair live : loadConfirmedLivePairs(before)) {
			int pairId = nextPairId++;
			series.add(halves(pairId, 0, parseAccel(live.baselineCsv())));
			series.add(halves(pairId, 1, parseAccel(live.testCsv())));
			testLabels.put(pairId, live.passed() ? 0 : 1);
		}

		List<FeatureExample> examples = new ArrayList<>();
		for (double thresh : thresholds()) {
			Map<Integer, HalfStats> eo1 = new HashMap<>();
			Map<Integer, HalfStats> eo2 = new HashMap<>();
			Map<Integer, HalfStats> ec2 = new HashMap<>();
			for (Series item : series) {
				// Keep every ≥1500-sample pair: if the threshold filters out all frames,
				// fall back to the unfiltered half so the pair still enters CV.
				HalfStats first = HalfStats.of(keptOrAll(item.firstHalf(), thresh));
				HalfStats second = HalfStats.of(keptOrAll(item.secondHalf(), thresh));
				if (item.role() == 0) {
					eo1.put(item.pairId(), first);
					eo2.put(item.pairId(), second);
				} else {
					ec2.put(item.pairId(), second);
				}
			}
			for (int pairId : eo1.keySet()) {
				HalfStats openFirst = eo1.get(pairId);
				HalfStats openSecond = eo2.get(pairId);
				HalfStats closedSecond = ec2.get(pairId);
				if (openFirst == null || openSecond == null || closedSecond == null) {
					continue;
				}
				if (!openFirst.ok() || !openSecond.ok() || !closedSecond.ok()) {
					continue;
				}
				examples.add(new FeatureExample(thresh, pairId, 0, openSecond.minus(openFirst)));
				examples.add(new FeatureExample(thresh, pairId, testLabels.get(pairId), closedSecond.minus(openFirst)));
			}
		}
		return examples;
	}

	/**
	 * Unlabeled features for a live pair, one row per threshold:
	 * {@code thresh dMean dMedian dStd dSkew dKurtosis} (test second half minus baseline first half).
	 */
	public List<String> liveRows(String baselineCsv, String testCsv) {
		Series baseline = halves(0, 0, parseAccel(baselineCsv));
		Series test = halves(0, 1, parseAccel(testCsv));
		List<String> rows = new ArrayList<>();
		for (double thresh : thresholds()) {
			HalfStats openFirst = HalfStats.of(keptOrAll(baseline.firstHalf(), thresh));
			HalfStats testSecond = HalfStats.of(keptOrAll(test.secondHalf(), thresh));
			if (!openFirst.ok() || !testSecond.ok()) {
				continue;
			}
			double[] d = testSecond.minus(openFirst);
			rows.add(thresh + " " + d[0] + " " + d[1] + " " + d[2] + " " + d[3] + " " + d[4]);
		}
		return rows;
	}

	/** Why a capture cannot be used, or null when it is usable. */
	public static String unusableReason(RombergTest test) {
		if (test.getSampleCount() == null || test.getSampleCount() < MIN_SAMPLES) {
			return "has " + test.getSampleCount() + " samples; at least " + MIN_SAMPLES + " are required";
		}
		if (test.getCsvContent() == null || test.getCsvContent().length() < 1000) {
			return "CSV is empty or too short";
		}
		if (!hasMotion(parseAccel(test.getCsvContent()))) {
			return "accelerometer shows no motion (sensor may be disconnected)";
		}
		return null;
	}

	/** Device accel path lengths are larger than phone uncalibrated (~0.04–0.25). */
	private static List<Double> thresholds() {
		List<Double> grid = new ArrayList<>();
		for (int step = 40; step <= 250; step += 10) {
			grid.add(step / 1000.0);
		}
		return grid;
	}

	private static Series halves(int pairId, int role, List<double[]> rows) {
		int halfSamples = (int) Math.floor(HALF_SECONDS * FS);
		List<Double> first = pathLengths(rows, 0, halfSamples);
		List<Double> second = pathLengths(rows, halfSamples, Math.min(rows.size(), 2 * halfSamples));
		return new Series(pairId, role, first, second);
	}

	private static List<Double> keepUnder(List<Double> values, double thresh) {
		List<Double> kept = new ArrayList<>();
		for (double value : values) {
			if (value < thresh) {
				kept.add(value);
			}
		}
		return kept;
	}

	/** Prefer threshold-filtered frames; if none remain, use the full half. */
	private static List<Double> keptOrAll(List<Double> values, double thresh) {
		List<Double> kept = keepUnder(values, thresh);
		return kept.isEmpty() ? values : kept;
	}

	private List<DeviceSession> loadDeviceSessions(Instant before) {
		List<DeviceSession> sessions = new ArrayList<>();
		for (RombergTest test : repository.findAllByOrderByCreatedAtDesc()) {
			if (test.getSource() != null && !test.getSource().isBlank()) {
				continue;
			}
			// Live baseline/test captures are paired explicitly in loadConfirmedLivePairs.
			if (test.getPhase() != null) {
				continue;
			}
			if (before != null && !test.getCreatedAt().isBefore(before)) {
				continue;
			}
			if (test.getEyesOpen() == null || unusableReason(test) != null) {
				continue;
			}
			sessions.add(new DeviceSession(test.getId(), test.getCreatedAt(), test.getEyesOpen() == 1, test.getCsvContent()));
		}
		sessions.sort(Comparator.comparing(DeviceSession::createdAt));
		return sessions;
	}

	private List<LivePair> loadConfirmedLivePairs(Instant before) {
		List<LivePair> pairs = new ArrayList<>();
		for (RombergTest test : repository.findAllByOrderByCreatedAtDesc()) {
			if (!"test".equals(test.getPhase()) || test.confirmedPass() == null || test.getBaselineId() == null) {
				continue;
			}
			if (before != null && !test.getCreatedAt().isBefore(before)) {
				continue;
			}
			RombergTest baseline = repository.findById(test.getBaselineId()).orElse(null);
			if (baseline == null || unusableReason(baseline) != null || unusableReason(test) != null) {
				continue;
			}
			pairs.add(new LivePair(baseline.getCsvContent(), test.getCsvContent(), test.confirmedPass()));
		}
		return pairs;
	}

	private static List<DevicePair> pairSessions(List<DeviceSession> sessions) {
		List<DevicePair> pairs = new ArrayList<>();
		Set<Long> used = new HashSet<>();
		int pairId = 1;
		for (int i = 0; i < sessions.size(); i++) {
			DeviceSession first = sessions.get(i);
			if (used.contains(first.id())) {
				continue;
			}
			for (int j = i + 1; j < sessions.size(); j++) {
				DeviceSession second = sessions.get(j);
				if (used.contains(second.id())) {
					continue;
				}
				if (first.eyesOpen() == second.eyesOpen()) {
					continue;
				}
				if (Duration.between(first.createdAt(), second.createdAt()).compareTo(PAIR_WINDOW) > 0) {
					break;
				}
				DeviceSession open = first.eyesOpen() ? first : second;
				DeviceSession closed = first.eyesOpen() ? second : first;
				pairs.add(new DevicePair(pairId++, open, closed));
				used.add(first.id());
				used.add(second.id());
				break;
			}
		}
		return pairs;
	}

	static boolean hasMotion(List<double[]> rows) {
		if (rows.size() < 10) {
			return false;
		}
		double mx = 0;
		double my = 0;
		double mz = 0;
		for (double[] row : rows) {
			mx += row[0];
			my += row[1];
			mz += row[2];
		}
		mx /= rows.size();
		my /= rows.size();
		mz /= rows.size();
		double variance = 0;
		for (double[] row : rows) {
			double dx = row[0] - mx;
			double dy = row[1] - my;
			double dz = row[2] - mz;
			variance += dx * dx + dy * dy + dz * dz;
		}
		variance /= rows.size();
		return variance > 1e-4;
	}

	static List<double[]> parseAccel(String csv) {
		String[] lines = csv.split("\\R");
		if (lines.length == 0) {
			return List.of();
		}
		String[] headers = lines[0].split(",");
		int ix;
		int iy;
		int iz;
		try {
			ix = indexOf(headers, "ax");
			iy = indexOf(headers, "ay");
			iz = indexOf(headers, "az");
		} catch (IllegalArgumentException missingAx) {
			ix = indexOf(headers, "x");
			iy = indexOf(headers, "y");
			iz = indexOf(headers, "z");
		}
		List<double[]> rows = new ArrayList<>();
		for (int i = 1; i < lines.length; i++) {
			if (lines[i].isBlank()) {
				continue;
			}
			String[] cols = lines[i].split(",");
			int need = Math.max(ix, Math.max(iy, iz));
			if (cols.length <= need) {
				continue;
			}
			rows.add(new double[] {
					Double.parseDouble(cols[ix]),
					Double.parseDouble(cols[iy]),
					Double.parseDouble(cols[iz])
			});
		}
		return rows;
	}

	/**
	 * Non-overlapping 3 s frames over a wall-clock slice (typically 15 s → 5 frames).
	 */
	static List<Double> pathLengths(List<double[]> xx, int begin, int end) {
		int nPer = (int) Math.floor(FRAME_SECONDS * FS);
		int nInc = nPer;
		List<Double> pl = new ArrayList<>();
		int start = begin;
		while (start + nPer <= end && start + nPer <= xx.size()) {
			double sum = 0;
			int count = 0;
			for (int i = 0; i < nPer - 1; i++) {
				double dx = xx.get(start + i + 1)[0] - xx.get(start + i)[0];
				double dy = xx.get(start + i + 1)[1] - xx.get(start + i)[1];
				double dz = xx.get(start + i + 1)[2] - xx.get(start + i)[2];
				sum += Math.sqrt(dx * dx + dy * dy + dz * dz);
				count++;
			}
			pl.add(count == 0 ? 0 : sum / count);
			start += nInc;
		}
		return pl;
	}

	private static int indexOf(String[] headers, String name) {
		for (int i = 0; i < headers.length; i++) {
			if (headers[i].trim().equalsIgnoreCase(name)) {
				return i;
			}
		}
		throw new IllegalArgumentException("Missing column " + name);
	}

	/** role 0 = eyes-open baseline capture, 1 = the capture being classified. */
	private record Series(int pairId, int role, List<Double> firstHalf, List<Double> secondHalf) {
	}

	private record LivePair(String baselineCsv, String testCsv, boolean passed) {
	}

	private record DeviceSession(long id, Instant createdAt, boolean eyesOpen, String csvContent) {
	}

	private record DevicePair(int pairId, DeviceSession open, DeviceSession closed) {
	}
}
