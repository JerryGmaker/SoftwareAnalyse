"""Pool equally sized measure-search runs. Keep every measured latency, including outliers."""
import argparse
import csv
import json
import math
from pathlib import Path


def p95(values):
    return sorted(values)[math.ceil(len(values) * 0.95) - 1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--before", nargs="+", type=Path, required=True)
    parser.add_argument("--after", nargs="+", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    if len(args.before) != len(args.after):
        parser.error("Use the same number of runs per version.")
    reference = json.loads((args.before[0] / "report.json").read_text(encoding="utf-8"))
    queries = list(reference["results"])
    if len(queries) != 8:
        parser.error("Expected all eight search cases.")
    phases = ("warm-1", "warm-20")
    samples = {(case, phase): {"before": [], "after": []} for case in queries for phase in phases}
    repetitions = None
    for version, paths in (("before", args.before), ("after", args.after)):
        for path in paths:
            report = json.loads((path / "report.json").read_text(encoding="utf-8"))
            for key in ("revision", "routes", "results"):
                if report[key] != reference[key]:
                    raise ValueError(f"{path}: changed {key}")
            with (path / "samples.csv").open(encoding="utf-8", newline="") as stream:
                rows = list(csv.DictReader(stream))
            if not rows or any(row["status"] != "200" for row in rows):
                raise ValueError(f"{path}: missing samples or unsuccessful request")
            for (case, phase), group in samples.items():
                values = [float(r["elapsed_ms"]) for r in rows if r["case"] == case and r["phase"] == phase]
                if repetitions is None:
                    repetitions = len(values)
                if not values or len(values) != repetitions or any(not math.isfinite(x) or x < 0 for x in values):
                    raise ValueError(f"{path}: invalid or unbalanced samples for {phase}/{case}")
                group[version].append(values)

    with args.output.open("w", encoding="utf-8", newline="") as stream:
        writer = csv.writer(stream, lineterminator="\n")
        writer.writerow(["case", "phase", "version", "round", "p95_ms"] +
                        [f"sample_{i+1}_ms" for i in range(repetitions)])
        for (case, phase), group in samples.items():
            pooled = {}
            for version, runs in group.items():
                for index, values in enumerate(runs, 1):
                    writer.writerow([case, phase, version, index, p95(values), *values])
                pooled[version] = p95([v for run in runs for v in run])
            before, after = pooled["before"], pooled["after"]
            print(f"{case:20} {phase:7} {before:8.3f} {after:8.3f} {(after / before - 1):+7.1%}"
                  if before else f"{case} {phase}: {before} -> {after}")


if __name__ == "__main__":
    main()
