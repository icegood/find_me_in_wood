---
name: verify-before-push
description: Run the same checks CI runs (build with lint, unit tests, 95 % line coverage gate) before pushing to main in find me in wood. Use before any commit or push, or when asked whether the change is ready to push.
---

# Verify before push

Run from the repo root. Always source the environment first: without it Gradle picks JDK 25
and fails with "does not provide the required capabilities: [JAVA_COMPILER]".

```sh
source ./env.sh
./gradlew build coverageVerify
```

- `build` includes lint. Running `test` alone missed lint errors that broke CI before.
- Coverage gate: 95 % lines (`COVERAGE_MIN` in `build.gradle.kts`).
- One module while iterating: `./gradlew :transport:wifidirect:testDebugUnitTest`.

Report the result plainly: pass, or the failing task with its error output. Don't push
if anything failed. Pushing to `main` publishes a release; only push when the user asks.
After a push, use the `check-ci` skill.
