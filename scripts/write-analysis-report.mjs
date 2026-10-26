// Optional documentation exporter. Analysis/runtime/build require Java, not Node.
import fs from "node:fs";
import crypto from "node:crypto";
import { once } from "node:events";

const reportPath = process.argv[2] ?? "docs/provided-analysis.json";
const benchmarkPath = process.argv[3] ?? "docs/Benchmark-Results.txt";
const outputPath = process.argv[4] ?? "docs/Analysis-Report.md";
const report = JSON.parse(fs.readFileSync(reportPath, "utf8"));
if (report.statistics.total_records !== 99998) throw new Error("This exporter describes the supplied 99,998-record dataset");
const raw = fs.readFileSync(benchmarkPath, "utf8");
const environment = raw.slice(0, raw.indexOf("Dataset:")).trim();
const runs = raw.split("\n").filter(line => line.startsWith('{"analysis_period"')).map(JSON.parse);
const macRss = [...raw.matchAll(/(\d+)\s+maximum resident set size/g)].map(match => Number(match[1]));
const linuxRss = [...raw.matchAll(/Maximum resident set size \(kbytes\):\s*(\d+)/g)].map(match => Number(match[1]) * 1024);
const rss = macRss.length ? macRss : linuxRss;
if (runs.length !== 6 || rss.length !== 6) throw new Error("Expected three verified runs per dataset");
const median = values => [...values].sort((a, b) => a - b)[Math.floor(values.length / 2)];
const groups = ["Supplied", "Generated"].map((name, index) => {
    const selected = runs.slice(index * 3, index * 3 + 3);
    return {
        name, records: selected[0].statistics.total_records,
        medianMs: median(selected.map(run => run.metrics.processing_time_ms)),
        throughput: median(selected.map(run => run.metrics.records_per_second)),
        maxHeap: Math.max(...selected.map(run => run.metrics.sampled_heap_used_bytes)),
        maxRss: Math.max(...rss.slice(index * 3, index * 3 + 3)),
        alerts: selected[0].statistics.alerts_generated,
        reduction: selected[0].statistics.noise_reduction_percent
    };
});
const xml = fs.readFileSync("target/site/jacoco/jacoco.xml", "utf8");
const lineCounter = [...xml.matchAll(/type="LINE" missed="(\d+)" covered="(\d+)"/g)].at(-1);
const covered = Number(lineCounter[2]);
const missed = Number(lineCounter[1]);
let tests = 0;
for (const name of fs.readdirSync("target/surefire-reports").filter(name => name.endsWith(".xml"))) {
    tests += Number(fs.readFileSync(`target/surefire-reports/${name}`, "utf8").match(/tests="(\d+)"/)[1]);
}
const hash = crypto.createHash("sha256");
const input = fs.createReadStream("samples/large_test_logs.txt");
input.on("data", chunk => hash.update(chunk));
await once(input, "end");
const digest = hash.digest("hex");
const patterns = {};
const severities = {};
for (const alert of report.alerts) {
    const name = alert.title.split(":")[0];
    patterns[name] = (patterns[name] ?? 0) + 1;
    severities[alert.severity] = (severities[alert.severity] ?? 0) + 1;
}
const count = value => value.toLocaleString("en-US");
const table = (heading, values) => `| ${heading} | Count |\n| --- | ---: |\n`
    + Object.entries(values).map(([key, value]) => `| ${key} | ${count(value)} |`).join("\n");
const stats = report.statistics;
const selected = ["payment provider failure", "database pool exhaustion", "database connection failure",
    "slow database query", "performance degradation", "repeated error"].map(name =>
    report.alerts.find(alert => alert.title.startsWith(name + ":"))).filter(Boolean);
const evidence = selected.map(alert => `### ${alert.title}

- ID: \`${alert.alert_id}\`; severity: **${alert.severity}**.
- Timeline: **${alert.timeline.first_occurrence} to ${alert.timeline.last_occurrence}**, ${alert.timeline.total_duration_seconds}s.
- Impact: ${alert.impact.signal_events} eligible events, ${alert.impact.error_count} ERROR/FATAL logs, services ${alert.impact.affected_services.join(", ")}.
- Hypothesis: **${alert.root_cause_analysis.probable_cause}**; leading evidence score **${alert.root_cause_analysis.confidence.toFixed(2)}**, not a probability.
- Evidence: ${alert.root_cause_analysis.evidence.join(" ")}
- Actions: ${alert.suggested_actions.join(" ")}

\`\`\`text
${alert.sample_logs.join("\n")}
\`\`\`
`).join("\n");
const text = `# Supplied Dataset Analysis

Generated from the implemented analyzer's actual JSON output and six cold-JVM benchmark runs. This report is not the assignment's illustrative 847-error scenario.

## Reproduction

\`\`\`sh
make check
./faultsignal analyze --file samples/large_test_logs.txt --config config/application.yaml --format json --output docs/provided-analysis.json
make benchmark
# Optional Node 20+ documentation export, using saved raw benchmark results:
node scripts/write-analysis-report.mjs
\`\`\`

The original PDF and full file were found in Downloads. The two pasted dataset attachments were identical smaller 9,998-record files. The unchanged full dataset has **${count(stats.total_records)} records**, ${count(fs.statSync("samples/large_test_logs.txt").size)} bytes, SHA-256 \`${digest}\`.

## Data Profile

Period: **${report.analysis_period.start} to ${report.analysis_period.end}**. The file spans hours, not one five-minute outage.

${table("Record category", {
    "Parsed": stats.parsed, "Ignored": stats.ignored, "Routine/non-signal": stats.healthy,
    "Eligible signals": stats.eligible_signal_events, "Malformed": stats.malformed,
    "Unsupported": stats.unsupported, "Empty": stats.empty, "Oversized": stats.oversized, "Late": stats.late_records
})}

${table("Format", stats.formats)}

${table("Raw severity before exclusions", stats.levels)}

${table("Service", stats.service_records)}

Application-format records lacking service identity normalize to \`unknown\`; no controller-to-service identity is invented. The JSON also contains raw per-service error/warning counts and accepted signal counts.

## Incidents

**${count(report.alerts.length)} alerts**, ${report.alerts.filter(alert => alert.impact.affected_services.length > 1).length} multi-service groups, and **${report.alerts.filter(alert => alert.root_cause_analysis.probable_cause.startsWith("Unknown")).length} inconclusive hypotheses**.

${table("Alert severity", severities)}

${table("Primary displayed pattern (not total detector matches)", patterns)}

Every incident's samples, candidate scores, observations, actions and timelines are in [provided-analysis.json](provided-analysis.json). Candidates compete by configured evidence weight, graph/target support, subsequent dependent evidence and measured pool saturation. Earlier dependent symptoms, unverified resources, close scores or capped evidence prevent automatic classification.

## Representative Evidence

${evidence}
## Reduction Accounting

- Eligible signal events: **${count(stats.eligible_signal_events)}**.
- Events represented in emitted incidents: **${count(stats.signals_in_emitted_alerts)}**.
- Below-minimum signals: **${count(stats.signals_below_minimum)}**, not successfully grouped events.
- Emitted notifications: **${count(stats.alerts_generated)}**.
- Duplicates removed within emitted groups: **${count(stats.signals_in_emitted_alerts - stats.alerts_generated)}**.

Overall alert reduction: \`100 x (1 - ${stats.alerts_generated}/${stats.eligible_signal_events}) = ${stats.noise_reduction_percent.toFixed(4)}%\`.

Deduplication-only reduction: \`100 x (1 - ${stats.alerts_generated}/${stats.signals_in_emitted_alerts}) = ${stats.deduplication_only_reduction_percent.toFixed(4)}%\`.

Healthy/ignored records do not inflate either denominator. Overall reduction includes minimum-count suppression, which remains separately disclosed. Previously the same supplied file produced 532 alerts, 88.44% overall reduction and 47.43% deduplication-only reduction. The improved engine retains bounded aliases, merges compatible groups when stronger evidence arrives, and does not force unrelated resource failures into one incident.

## Verified Performance

Environment recorded with the benchmark:

\`\`\`text
${environment}
\`\`\`

Raw evidence is in [Benchmark-Results.txt](Benchmark-Results.txt). MB is decimal. Values below are median analysis time/throughput and maximum observed sampled heap/process RSS across three fresh JVMs per input.

| Input | Records | Analysis median | Throughput | Max sampled heap | Max process RSS | Alerts |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
${groups.map(group => `| ${group.name} | ${count(group.records)} | ${(group.medianMs / 1000).toFixed(3)}s | ${count(Math.round(group.throughput))}/s | ${(group.maxHeap / 1e6).toFixed(2)} MB | ${(group.maxRss / 1e6).toFixed(2)} MB | ${group.alerts} |`).join("\n")}

MXBean heap is not OS process RSS. External OS time covers the full CLI, while internal processing time excludes startup/configuration and final rendering. These are local measurements, not portable guarantees or flaky CI timing assertions.

## Acceptance and Limits

- **${tests} passing test invocations; ${(100 * covered / (covered + missed)).toFixed(2)}% line coverage** (${covered} covered / ${covered + missed} executable lines).
- Four assignment scenarios are tested separately. Generated high volume has ${count(groups[1].records)} records, ${groups[1].alerts} independent incidents and ${groups[1].reduction.toFixed(4)}% reduction.
- Missing service/target identity limits correlation. Numeric/ID-shaped targets and durations are not inferred.
- First-N bounded latency sampling can overstate trends for heterogeneous \`unknown\` workloads. Latency alerts are observations, not proof of an upstream mechanism.
- Explicit pool/provider target mappings remain customer configuration assumptions; unverified mappings are now inconclusive.
- Confidence is an uncalibrated leading-candidate score. An inconclusive result can retain a high score when equally strong alternatives or contradictory context exist.
- The complete supplied file is not guaranteed 90/95% deduplication-only reduction; sparse independent failures remain independently actionable. The generated high-volume 95% requirement is evaluated separately.
- Optional extensions are implemented and tested: bounded multiline stack/JSON assembly, HTTP download/local POST ingestion, validated Boolean alert conditions and live JSONL incident lifecycles. Batch reports finalize at EOF; live notifications do not require EOF. See [Extensions.md](Extensions.md).
- No failed-request estimate, absent pool measurement, benchmark number or assignment illustration is presented as an observed supplied-file fact.
`;
fs.writeFileSync(outputPath, text);
console.log(JSON.stringify({ tests, coverage: 100 * covered / (covered + missed), benchmarks: groups, statistics: stats }, null, 2));
