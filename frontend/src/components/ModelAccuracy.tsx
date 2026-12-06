import fs from "fs";
import path from "path";

type ModelScore = {
  id: string;
  name: string;
  plThresh: number;
  accuracy: number;
  accuracyStd?: number;
  accuracyMin?: number;
  accuracyMax?: number;
  validationAccuracy: number;
  auc: number;
  validationAuc: number;
};

type Report = {
  task: string;
  protocol: string;
  nPairs: number;
  seedRuns?: number;
  seeds?: number[];
  models: ModelScore[];
};

function percent(value: number) {
  return `${Math.round(value * 100)}%`;
}

function percent1(value: number) {
  return `${(value * 100).toFixed(1)}%`;
}

export function ModelAccuracy() {
  const file = path.join(process.cwd(), "public/ml/model_metrics.json");
  if (!fs.existsSync(file)) {
    return (
      <section id="models" className="mx-auto w-full max-w-6xl px-5 py-16 sm:px-8">
        <h2 className="font-display text-3xl tracking-tight text-ink">Eyes open vs eyes closed</h2>
        <p className="mt-3 text-muted">Model accuracies have not been computed yet.</p>
      </section>
    );
  }

  const report = JSON.parse(fs.readFileSync(file, "utf8")) as Report;
  const seedRuns = report.seedRuns ?? 1;
  const ranked = [...report.models].sort((a, b) => b.accuracy - a.accuracy);

  return (
    <section id="models" className="mx-auto w-full max-w-6xl px-5 py-16 sm:px-8 sm:py-20">
      <div className="mb-10 max-w-2xl">
        <p className="font-mono text-[11px] uppercase tracking-[0.22em] text-muted">
          Leave-one-out · {seedRuns} random seeds
        </p>
        <h2 className="mt-2 font-display text-3xl tracking-tight text-ink sm:text-4xl">
          Eyes open vs eyes closed
        </h2>
        <p className="mt-3 text-muted">
          Only ESP32 device captures with at least 1500 samples are used ({report.nPairs} pairs).
          Each recording is cut at 15 seconds. Inside each half, path-length frames are taken every
          3 seconds. Features are the mean, median, standard deviation, skewness, and kurtosis of
          those frames in the second 15 seconds, each minus the same stat from the eyes-open first
          15 seconds. Numbers below are mean test accuracy over {seedRuns} random seeds.
        </p>
      </div>
      <div className="grid gap-px overflow-hidden border border-line bg-line sm:grid-cols-3">
        {ranked.map((model, index) => (
          <article key={model.id} className="bg-panel px-5 py-6">
            <p className="font-mono text-[11px] uppercase tracking-[0.18em] text-muted">
              {index === 0 ? `Best mean · ${model.name}` : model.name}
            </p>
            <p className="mt-3 font-display text-5xl tracking-tight text-ink">
              {percent(model.accuracy)}
            </p>
            <p className="mt-2 text-sm text-muted">
              Mean test accuracy
              {model.accuracyStd != null ? ` ± ${percent1(model.accuracyStd)}` : ""}
            </p>
            {model.accuracyMin != null && model.accuracyMax != null ? (
              <p className="mt-4 text-sm text-foreground">
                Range {percent(model.accuracyMin)} – {percent(model.accuracyMax)}
              </p>
            ) : (
              <p className="mt-4 text-sm text-foreground">
                Validation {percent(model.validationAccuracy)}
              </p>
            )}
            <p className="text-sm text-muted">
              Mean test AUC {model.auc.toFixed(2)} · path length &lt; {model.plThresh.toFixed(4)}
            </p>
          </article>
        ))}
      </div>
    </section>
  );
}
