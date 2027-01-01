---
name: check-ci
description: Check the GitHub Actions run for the latest push to main of find me in wood (build, tests, coverage, release job) using curl against the GitHub API, since gh is not installed. Use after pushing, or when asked whether CI passed or what release was published.
---

# Check CI

`gh` is not installed. Use `curl` against the GitHub API for `icegood/find_me_in_wood`.

List the latest runs on `main`:

```sh
curl -s -H "Accept: application/vnd.github+json" \
  "https://api.github.com/repos/icegood/find_me_in_wood/actions/runs?branch=main&per_page=3" \
  | python3 -c 'import json,sys; [print(r["id"], r["head_sha"][:7], r["status"], r["conclusion"], r["name"]) for r in json.load(sys.stdin)["workflow_runs"]]'
```

For a run that failed, list its jobs and steps:

```sh
curl -s -H "Accept: application/vnd.github+json" \
  "https://api.github.com/repos/icegood/find_me_in_wood/actions/runs/<run_id>/jobs" \
  | python3 -c 'import json,sys; [print(j["name"], j["conclusion"], [s["name"] for s in j["steps"] if s["conclusion"] == "failure"]) for j in json.load(sys.stdin)["jobs"]]'
```

Pipeline, for reference (`.github/workflows/ci.yml`): build & test → coverage gate → publish
coverage to GitHub Pages → release job (`v0.3.<commit count>`, signed APKs and bundle).

Report the status of the run for the pushed commit. If it is still running, say so; don't
poll in a loop. If it failed, give the failing job and step, and the relevant log lines if
the user asks for them.
