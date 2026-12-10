"use client";

import { useCallback, useEffect, useState } from "react";

const API_BASE = process.env.NEXT_PUBLIC_API_URL ?? "http://localhost:8080";

type Capture = {
  id: number;
  createdAt: string;
  sampleCount: number;
  usable: boolean;
  problem: string | null;
};

type Prediction = {
  passed: boolean;
  model: string;
  seed: number;
  meanAccuracy: number;
  seedAccuracy: number;
  predictedAt: string;
  feedbackCorrect: boolean | null;
};

type LiveStatus = {
  baseline: Capture | null;
  test: Capture | null;
  prediction: Prediction | null;
};

function formatTime(iso: string) {
  return new Intl.DateTimeFormat(undefined, { timeStyle: "medium" }).format(new Date(iso));
}

function percent(value: number) {
  return `${Math.round(value * 100)}%`;
}

async function readError(res: Response) {
  const text = await res.text();
  try {
    const body = JSON.parse(text);
    return body.message || body.detail || body.error || text;
  } catch {
    return text || `Request failed (${res.status})`;
  }
}

function CaptureLine({ label, capture }: { label: string; capture: Capture }) {
  return (
    <p className="mt-1 text-sm text-muted">
      {label} #{capture.id} at {formatTime(capture.createdAt)} ·{" "}
      {capture.sampleCount.toLocaleString()} samples
      {capture.usable ? null : (
        <span className="block text-danger">Not usable: {capture.problem}</span>
      )}
    </p>
  );
}

export function LiveTest() {
  const [status, setStatus] = useState<LiveStatus | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState<"predict" | "feedback" | null>(null);

  const load = useCallback(async () => {
    try {
      const res = await fetch(`${API_BASE}/api/live/status`, { cache: "no-store" });
      if (!res.ok) throw new Error(await readError(res));
      setStatus((await res.json()) as LiveStatus);
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not reach the Spring API");
    }
  }, []);

  useEffect(() => {
    const first = setTimeout(() => void load(), 0);
    const timer = setInterval(() => void load(), 3000);
    return () => {
      clearTimeout(first);
      clearInterval(timer);
    };
  }, [load]);

  async function post(path: string, body?: unknown) {
    setError(null);
    const res = await fetch(`${API_BASE}${path}`, {
      method: "POST",
      headers: body ? { "Content-Type": "application/json" } : undefined,
      body: body ? JSON.stringify(body) : undefined,
    });
    if (!res.ok) throw new Error(await readError(res));
    setStatus((await res.json()) as LiveStatus);
  }

  async function runPrediction(testId: number) {
    setBusy("predict");
    try {
      await post(`/api/live/${testId}/predict`);
    } catch (err) {
      setError(err instanceof Error ? err.message : "Prediction failed");
    } finally {
      setBusy(null);
    }
  }

  async function sendFeedback(testId: number, correct: boolean) {
    setBusy("feedback");
    try {
      await post(`/api/live/${testId}/feedback`, { correct });
    } catch (err) {
      setError(err instanceof Error ? err.message : "Saving feedback failed");
    } finally {
      setBusy(null);
    }
  }

  const baseline = status?.baseline ?? null;
  const test = status?.test ?? null;
  const prediction = status?.prediction ?? null;

  let headline = "Waiting for baseline";
  if (baseline && !test) headline = "Baseline entered";
  if (test && !prediction) headline = "Test entered";
  if (prediction) headline = prediction.passed ? "Pass" : "Fail";

  return (
    <section id="live" className="mx-auto w-full max-w-6xl px-5 py-16 sm:px-8 sm:py-20">
      <div className="mb-8 max-w-2xl">
        <p className="font-mono text-[11px] uppercase tracking-[0.22em] text-muted">Live test</p>
        <h2 className="mt-2 font-display text-3xl tracking-tight text-ink sm:text-4xl">
          {headline}
        </h2>
        <p className="mt-3 text-muted">
          Type <span className="font-mono text-foreground">baseline</span> in the Serial Monitor for
          the eyes-open capture, then <span className="font-mono text-foreground">test</span> for the
          capture to classify. Captures need at least 1,500 samples.
        </p>
      </div>

      {error ? (
        <div className="mb-6 border border-danger/20 bg-danger-soft px-5 py-4 text-sm text-danger">
          {error}
        </div>
      ) : null}

      <div className="border border-line bg-panel/90 px-5 py-6 shadow-[0_18px_40px_rgba(12,26,36,0.05)]">
        {!baseline ? (
          <p className="text-muted">No baseline captured yet.</p>
        ) : (
          <CaptureLine label="Baseline" capture={baseline} />
        )}
        {test ? <CaptureLine label="Test" capture={test} /> : null}

        {test && !prediction ? (
          <div className="mt-6">
            <p className="font-display text-xl text-ink">
              Run the models on this test and predict pass or fail?
            </p>
            <p className="mt-1 text-sm text-muted">
              Trains on every earlier pair with 10 random seeds, picks the model with the highest
              mean test accuracy and its best seed, then classifies this test.
            </p>
            <button
              type="button"
              disabled={busy !== null || !test.usable || !baseline?.usable}
              onClick={() => void runPrediction(test.id)}
              className="cta-primary mt-4 rounded-md bg-accent px-5 py-2.5 text-sm font-semibold text-white disabled:opacity-60"
            >
              {busy === "predict" ? "Training 10 seeds…" : "Yes"}
            </button>
          </div>
        ) : null}

        {test && prediction ? (
          <div className="mt-6">
            <p
              className={`font-display text-5xl tracking-tight ${
                prediction.passed ? "text-accent-deep" : "text-danger"
              }`}
            >
              {prediction.passed ? "Passed" : "Failed"}
            </p>
            <p className="mt-2 text-sm text-muted">
              {prediction.passed
                ? "Sway looks like eyes open relative to the baseline."
                : "Sway looks like eyes closed relative to the baseline."}{" "}
              {prediction.model} · seed {prediction.seed} · mean test accuracy{" "}
              {percent(prediction.meanAccuracy)} (this seed {percent(prediction.seedAccuracy)})
            </p>

            {prediction.feedbackCorrect == null ? (
              <div className="mt-6">
                <p className="font-display text-xl text-ink">Was this prediction correct?</p>
                <div className="mt-3 flex gap-3">
                  <button
                    type="button"
                    disabled={busy !== null}
                    onClick={() => void sendFeedback(test.id, true)}
                    className="cta-primary rounded-md bg-accent px-5 py-2.5 text-sm font-semibold text-white disabled:opacity-60"
                  >
                    Correct
                  </button>
                  <button
                    type="button"
                    disabled={busy !== null}
                    onClick={() => void sendFeedback(test.id, false)}
                    className="cta-secondary rounded-md border border-line bg-white px-5 py-2.5 text-sm font-medium text-foreground disabled:opacity-60"
                  >
                    Incorrect
                  </button>
                </div>
              </div>
            ) : (
              <p className="mt-6 text-sm text-foreground">
                Feedback saved: the prediction was{" "}
                {prediction.feedbackCorrect ? "correct" : "incorrect"}. This pair is now labeled{" "}
                {prediction.passed === prediction.feedbackCorrect ? "pass" : "fail"} and will be used
                when the models train for future live tests.
              </p>
            )}
          </div>
        ) : null}
      </div>
    </section>
  );
}
