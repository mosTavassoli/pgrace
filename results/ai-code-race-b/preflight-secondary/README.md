# Arm B secondary preflight

See the [pre-run amendment](../AMENDMENT-B-2026-12-16.md). The
[comparison](comparison.txt) used the actual primary and secondary extractors.
For all ten Arm A answers and the eight primary-accepted Arm B answers, both
extracted implementation files were byte-identical across modes and matched
the recorded sources: 18 submissions, 36 files. Arm A inputs came from the
preserved VM evidence; Arm B inputs were the Git bytes in stage 2.

The primary extractor still rejected `chatgpt-02` and `chatgpt-03`.
[Both secondary candidates](B/) compiled with `javac --release 21 -proc:none`.
Their secondary manifests preserve the two explanatory fences verbatim.
Neither compiled implementation was loaded, and no smoke check or race ran.

The [standalone test log](unit-tests.log) records the filter tests and opt-in
`SecondaryPreflightTest`. The root reactor passed
[`verify` with unit tests selected](root-unit-verify.log):
`mvn verify "-Dtest=PgRaceTest,DetectionMeasurementTest" "-Dsurefire.failIfNoSpecifiedTests=false"`.
Docker-backed race tests and the unchanged case-study controls were not run.
