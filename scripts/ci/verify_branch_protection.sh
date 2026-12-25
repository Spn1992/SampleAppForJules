#!/usr/bin/env bash
set -euo pipefail

# Validates the tracked GitHub default-branch protection ruleset manifest
# (`.github/rulesets/default-branch-protection.json`) against `.github/workflows/ci.yml`
# and optionally audits the live GitHub repository configuration for drift via `gh api`.
#
# Usage:
#   ./scripts/ci/verify_branch_protection.sh [repo-root]
#   ./scripts/ci/verify_branch_protection.sh --live [--repo <owner/repo>] [--repo-root <path>]
#   ./scripts/ci/verify_branch_protection.sh --compare-live <repo-json> <rulesets-json> [--repo-root <path>]
#   ./scripts/ci/verify_branch_protection.sh --self-test

readonly MANIFEST_REL_PATH=".github/rulesets/default-branch-protection.json"
readonly CI_WORKFLOW_REL_PATH=".github/workflows/ci.yml"

usage() {
  cat >&2 <<EOF
Usage:
  $0 [repo-root]
  $0 --live [--repo <owner/repo>] [--repo-root <path>]
  $0 --compare-live <repo-json> <rulesets-json> [--repo-root <path>]
  $0 --self-test
EOF
}

default_repo_root() {
  local script_dir
  script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
  cd "${script_dir}/../.." && pwd
}

workflow_yaml_to_json() {
  local yaml_file="$1"
  if command -v python3 >/dev/null 2>&1 && python3 -c 'import yaml' >/dev/null 2>&1; then
    python3 -c 'import json, sys, yaml; print(json.dumps(yaml.safe_load(open(sys.argv[1], "r", encoding="utf-8"))))' "$yaml_file"
  elif command -v ruby >/dev/null 2>&1 && ruby -ryaml -rjson -e 'exit 0' >/dev/null 2>&1; then
    ruby -ryaml -rjson -e 'puts JSON.generate(YAML.safe_load(File.read(ARGV[0]), aliases: true))' "$yaml_file"
  else
    echo "ERROR: Cannot parse workflow YAML '${yaml_file}': neither python3 (with PyYAML) nor ruby (with stdlib yaml/json) is available." >&2
    return 1
  fi
}

infer_repo() {
  local repo_root="$1"
  if [[ -n "${GITHUB_REPOSITORY:-}" ]]; then
    printf '%s\n' "$GITHUB_REPOSITORY"
    return 0
  fi

  local origin_url=""
  if origin_url="$(git -C "$repo_root" remote get-url origin 2>/dev/null || true)" && [[ -n "$origin_url" ]]; then
    if [[ "$origin_url" =~ github\.com[:/]([^/]+/[^/]+)$ ]]; then
      local slug="${BASH_REMATCH[1]}"
      slug="${slug%.git}"
      printf '%s\n' "$slug"
      return 0
    fi
  fi

  echo "ERROR: Unable to determine GitHub repository slug. Pass --repo <owner/repo> or set GITHUB_REPOSITORY." >&2
  return 1
}

verify_static_in_root() {
  local root_dir="$1"
  local manifest_path="${root_dir}/${MANIFEST_REL_PATH}"
  local workflow_path="${root_dir}/${CI_WORKFLOW_REL_PATH}"

  if [[ ! -f "$manifest_path" ]]; then
    echo "ERROR: Missing ruleset manifest '${manifest_path}'." >&2
    return 1
  fi
  if [[ ! -f "$workflow_path" ]]; then
    echo "ERROR: Missing CI workflow '${workflow_path}'." >&2
    return 1
  fi

  local workflow_json_file
  workflow_json_file="$(mktemp)"
  trap 'rm -f "${workflow_json_file:-}"' RETURN

  if ! workflow_yaml_to_json "$workflow_path" >"$workflow_json_file"; then
    return 1
  fi

  python3 - "$manifest_path" "$workflow_json_file" <<'PY'
import json
import sys

manifest_path = sys.argv[1]
workflow_json_path = sys.argv[2]

GITHUB_ACTIONS_INTEGRATION_ID = 15368
REQUIRED_GATE_CONTEXT = "build-and-verify"
FORBIDDEN_PR_SKIPPED_CHECKS = {
    "instrumented-sideload-matrix",
    "build-offline-release-apk",
}

errors = []

try:
    with open(manifest_path, "r", encoding="utf-8") as fh:
        manifest = json.load(fh)
except Exception as exc:
    print(f"ERROR: Failed to parse ruleset manifest '{manifest_path}' as JSON: {exc}", file=sys.stderr)
    sys.exit(1)

if not isinstance(manifest, dict):
    print(f"ERROR: Ruleset manifest '{manifest_path}' must be a JSON object.", file=sys.stderr)
    sys.exit(1)

try:
    with open(workflow_json_path, "r", encoding="utf-8") as fh:
        workflow = json.load(fh)
except Exception as exc:
    print(f"ERROR: Failed to parse workflow JSON converted from ci.yml: {exc}", file=sys.stderr)
    sys.exit(1)

if not isinstance(workflow, dict):
    print("ERROR: Parsed ci.yml workflow must be a mapping.", file=sys.stderr)
    sys.exit(1)

# 1. Validate top-level ruleset metadata
name = manifest.get("name")
if not isinstance(name, str) or not name.strip():
    errors.append("Manifest 'name' must be a non-empty string.")

if manifest.get("target") != "branch":
    errors.append(f"Manifest 'target' must be 'branch' (got {manifest.get('target')!r}).")

if manifest.get("enforcement") != "active":
    errors.append(f"Manifest 'enforcement' must be 'active' (got {manifest.get('enforcement')!r}).")

bypass_actors = manifest.get("bypass_actors")
if not isinstance(bypass_actors, list):
    errors.append("Manifest 'bypass_actors' must be a list.")

# 2. Validate conditions target ~DEFAULT_BRANCH
conditions = manifest.get("conditions")
ref_name = conditions.get("ref_name") if isinstance(conditions, dict) else None
include_refs = ref_name.get("include") if isinstance(ref_name, dict) else None
exclude_refs = ref_name.get("exclude") if isinstance(ref_name, dict) else None

if not isinstance(include_refs, list) or "~DEFAULT_BRANCH" not in include_refs:
    errors.append("Manifest 'conditions.ref_name.include' must contain '~DEFAULT_BRANCH'.")
if not isinstance(exclude_refs, list):
    errors.append("Manifest 'conditions.ref_name.exclude' must be a list.")
elif "~DEFAULT_BRANCH" in exclude_refs:
    errors.append("Manifest 'conditions.ref_name.exclude' must not exclude '~DEFAULT_BRANCH'.")

# 3. Validate rules
rules = manifest.get("rules")
if not isinstance(rules, list) or not rules:
    errors.append("Manifest 'rules' must be a non-empty list.")
    rules = []

rules_by_type = {}
for rule in rules:
    if isinstance(rule, dict) and isinstance(rule.get("type"), str):
        rules_by_type.setdefault(rule["type"], []).append(rule)

for required_rule_type in ("deletion", "non_fast_forward", "pull_request", "required_status_checks"):
    if required_rule_type not in rules_by_type:
        errors.append(f"Manifest 'rules' is missing required rule type '{required_rule_type}'.")

manifest_contexts = []
rsc_rules = rules_by_type.get("required_status_checks", [])
if rsc_rules:
    rsc_params = rsc_rules[0].get("parameters")
    if not isinstance(rsc_params, dict):
        errors.append("Manifest 'required_status_checks' rule must include a 'parameters' object.")
    else:
        if rsc_params.get("strict_required_status_checks_policy") is not True:
            errors.append(
                "Manifest 'required_status_checks.parameters.strict_required_status_checks_policy' must be true."
            )
        checks = rsc_params.get("required_status_checks")
        if not isinstance(checks, list) or not checks:
            errors.append(
                "Manifest 'required_status_checks.parameters.required_status_checks' must be a non-empty list."
            )
        else:
            found_gate = False
            for check in checks:
                if not isinstance(check, dict):
                    errors.append(f"Invalid required_status_checks entry: {check!r}.")
                    continue
                ctx = check.get("context")
                integration_id = check.get("integration_id")
                if not isinstance(ctx, str) or not ctx.strip():
                    errors.append(f"Required status check entry has invalid 'context': {check!r}.")
                    continue
                manifest_contexts.append(ctx)
                if ctx in FORBIDDEN_PR_SKIPPED_CHECKS:
                    errors.append(
                        f"Required status check '{ctx}' is skipped on pull_request events and must not be required."
                    )
                if ctx == REQUIRED_GATE_CONTEXT:
                    found_gate = True
                    if integration_id != GITHUB_ACTIONS_INTEGRATION_ID:
                        errors.append(
                            f"Required status check '{REQUIRED_GATE_CONTEXT}' must set "
                            f"'integration_id' to {GITHUB_ACTIONS_INTEGRATION_ID} (GitHub Actions), "
                            f"got {integration_id!r}."
                        )
            if not found_gate:
                errors.append(
                    f"Manifest 'required_status_checks' must require context '{REQUIRED_GATE_CONTEXT}'."
                )

# 4. Validate ci.yml workflow contract
permissions = workflow.get("permissions")
if isinstance(permissions, dict) and permissions.get("administration") is not None:
    errors.append(
        "Workflow '.github/workflows/ci.yml' must not grant workflow-level 'administration' permissions."
    )

jobs = workflow.get("jobs")
if not isinstance(jobs, dict) or not jobs:
    errors.append("Workflow '.github/workflows/ci.yml' must define a non-empty 'jobs' mapping.")
else:
    if REQUIRED_GATE_CONTEXT not in jobs:
        errors.append(
            f"Workflow '.github/workflows/ci.yml' is missing required aggregator job '{REQUIRED_GATE_CONTEXT}'."
        )
    effective_contexts = set()
    for job_id, job_cfg in jobs.items():
        if not isinstance(job_cfg, dict):
            continue
        custom_name = job_cfg.get("name")
        if isinstance(custom_name, str) and custom_name.strip():
            effective_contexts.add(custom_name.strip())
        else:
            effective_contexts.add(str(job_id))
    for ctx in manifest_contexts:
        if ctx not in effective_contexts:
            errors.append(
                f"Required status check context '{ctx}' in manifest does not match any job check context "
                f"in '.github/workflows/ci.yml' (available: {sorted(effective_contexts)})."
            )

if errors:
    for err in errors:
        print(f"ERROR: {err}", file=sys.stderr)
    sys.exit(1)

print(
    f"Verified default-branch ruleset manifest '{name}' against .github/workflows/ci.yml "
    f"(required checks: {', '.join(manifest_contexts)}; strict policy: true)."
)
PY
}

compare_live_snapshots() {
  local root_dir="$1"
  local repo_json_path="$2"
  local rulesets_json_path="$3"
  local repo_slug="${4:-<owner/repo>}"
  local manifest_path="${root_dir}/${MANIFEST_REL_PATH}"

  python3 - "$manifest_path" "$repo_json_path" "$rulesets_json_path" "$repo_slug" <<'PY'
import json
import sys

manifest_path, repo_json_path, rulesets_json_path, repo_slug = sys.argv[1:5]

with open(manifest_path, "r", encoding="utf-8") as fh:
    manifest = json.load(fh)
with open(repo_json_path, "r", encoding="utf-8") as fh:
    repo_data = json.load(fh)
with open(rulesets_json_path, "r", encoding="utf-8") as fh:
    rulesets_raw = json.load(fh)

if not isinstance(repo_data, dict):
    print("ERROR: Repository metadata JSON must be an object.", file=sys.stderr)
    sys.exit(1)

if isinstance(rulesets_raw, dict):
    live_rulesets = [rulesets_raw]
elif isinstance(rulesets_raw, list):
    live_rulesets = [r for r in rulesets_raw if isinstance(r, dict)]
else:
    print("ERROR: Rulesets JSON must be a list or object.", file=sys.stderr)
    sys.exit(1)

drifts = []

# 1. Check repository allow_auto_merge
if repo_data.get("allow_auto_merge") is not True:
    drifts.append(
        f"Repository setting 'allow_auto_merge' is {repo_data.get('allow_auto_merge')!r}; expected true."
    )

# 2. Locate matching live ruleset (prefer exact manifest name, fallback to active ~DEFAULT_BRANCH branch ruleset)
expected_name = manifest.get("name")
matched = None
for rs in live_rulesets:
    if rs.get("name") == expected_name:
        matched = rs
        break

if matched is None:
    for rs in live_rulesets:
        cond = rs.get("conditions") or {}
        ref_name = cond.get("ref_name") or {}
        inc = ref_name.get("include") or []
        if rs.get("target") == "branch" and "~DEFAULT_BRANCH" in inc:
            matched = rs
            break

if matched is None:
    drifts.append(
        f"No live repository ruleset found matching '{expected_name}' or targeting '~DEFAULT_BRANCH' "
        f"(found {len(live_rulesets)} ruleset(s))."
    )
else:
    if matched.get("target") != manifest.get("target"):
        drifts.append(
            f"Live ruleset 'target' is {matched.get('target')!r}; expected {manifest.get('target')!r}."
        )
    if matched.get("enforcement") != manifest.get("enforcement"):
        drifts.append(
            f"Live ruleset 'enforcement' is {matched.get('enforcement')!r}; expected {manifest.get('enforcement')!r}."
        )

    expected_bypass = manifest.get("bypass_actors") or []
    live_bypass = matched.get("bypass_actors") or []
    if len(expected_bypass) == 0 and len(live_bypass) > 0:
        drifts.append(
            f"Live ruleset has {len(live_bypass)} bypass_actors; manifest expects none ([])."
        )

    live_cond = matched.get("conditions") or {}
    live_ref = live_cond.get("ref_name") or {}
    live_inc = live_ref.get("include") or []
    live_exc = live_ref.get("exclude") or []
    if "~DEFAULT_BRANCH" not in live_inc:
        drifts.append(
            f"Live ruleset 'conditions.ref_name.include' ({live_inc!r}) does not include '~DEFAULT_BRANCH'."
        )
    if "~DEFAULT_BRANCH" in live_exc:
        drifts.append("Live ruleset 'conditions.ref_name.exclude' excludes '~DEFAULT_BRANCH'.")

    live_rules = matched.get("rules") or []
    live_rules_by_type = {}
    for rule in live_rules:
        if isinstance(rule, dict) and isinstance(rule.get("type"), str):
            live_rules_by_type.setdefault(rule["type"], []).append(rule)

    for required_rule_type in ("deletion", "non_fast_forward", "pull_request", "required_status_checks"):
        if required_rule_type not in live_rules_by_type:
            drifts.append(f"Live ruleset is missing required rule type '{required_rule_type}'.")

    expected_rsc = next(
        (r.get("parameters") or {} for r in manifest.get("rules", []) if r.get("type") == "required_status_checks"),
        {},
    )
    if "required_status_checks" in live_rules_by_type:
        live_rsc = live_rules_by_type["required_status_checks"][0].get("parameters") or {}
        if live_rsc.get("strict_required_status_checks_policy") is not True:
            drifts.append(
                "Live ruleset 'required_status_checks.parameters.strict_required_status_checks_policy' "
                f"is {live_rsc.get('strict_required_status_checks_policy')!r}; expected true."
            )
        live_checks = live_rsc.get("required_status_checks") or []
        live_pairs = {
            (c.get("context"), c.get("integration_id"))
            for c in live_checks
            if isinstance(c, dict)
        }
        live_contexts = {c.get("context") for c in live_checks if isinstance(c, dict)}
        for exp_check in expected_rsc.get("required_status_checks", []):
            exp_pair = (exp_check.get("context"), exp_check.get("integration_id"))
            if exp_pair not in live_pairs:
                drifts.append(
                    f"Live ruleset is missing required status check context={exp_pair[0]!r} "
                    f"with integration_id={exp_pair[1]!r} (found: {sorted(live_pairs, key=str)})."
                )
        for forbidden in ("instrumented-sideload-matrix", "build-offline-release-apk"):
            if forbidden in live_contexts:
                drifts.append(
                    f"Live ruleset requires PR-skipped status check '{forbidden}', which would block pull requests."
                )

if drifts:
    print(f"ERROR: Branch protection drift detected for '{repo_slug}':", file=sys.stderr)
    for item in drifts:
        print(f"  - {item}", file=sys.stderr)
    print("", file=sys.stderr)
    print("Remediation commands (requires repository admin permissions):", file=sys.stderr)
    print(
        f"  gh api --method POST repos/{repo_slug}/rulesets --input .github/rulesets/default-branch-protection.json",
        file=sys.stderr,
    )
    print(
        f"  gh api --method PATCH repos/{repo_slug} -F allow_auto_merge=true",
        file=sys.stderr,
    )
    sys.exit(1)

default_branch = repo_data.get("default_branch") or "<unknown>"
print(
    f"Verified live branch protection for '{repo_slug}' (default_branch={default_branch}, "
    f"ruleset='{matched.get('name')}', allow_auto_merge=true): zero drift detected."
)
PY
}

audit_live() {
  local root_dir="$1"
  local repo="$2"

  verify_static_in_root "$root_dir"

  if ! command -v gh >/dev/null 2>&1; then
    echo "ERROR: 'gh' CLI is required for --live branch protection auditing." >&2
    return 1
  fi

  local tmp_dir
  tmp_dir="$(mktemp -d)"
  trap 'rm -rf "${tmp_dir:-}"' RETURN

  local repo_json="${tmp_dir}/repo.json"
  local list_json="${tmp_dir}/rulesets-list.json"
  local details_json="${tmp_dir}/rulesets-details.json"

  if ! gh api "repos/${repo}" >"$repo_json"; then
    echo "ERROR: Failed to fetch repository metadata for '${repo}' via 'gh api'." >&2
    return 1
  fi

  if ! gh api --paginate --slurp "repos/${repo}/rulesets?includes_parents=false" >"$list_json"; then
    echo "ERROR: Failed to list repository rulesets for '${repo}' via 'gh api'." >&2
    return 1
  fi

  local ruleset_ids=()
  while IFS= read -r rs_id; do
    [[ -n "$rs_id" ]] && ruleset_ids+=("$rs_id")
  done < <(python3 - "$list_json" <<'PY'
import json
import sys

with open(sys.argv[1], "r", encoding="utf-8") as fh:
    raw = json.load(fh)

items = []
if isinstance(raw, list):
    for elem in raw:
        if isinstance(elem, list):
            items.extend(elem)
        elif isinstance(elem, dict):
            items.append(elem)
elif isinstance(raw, dict):
    items.append(raw)

for item in items:
    if isinstance(item, dict) and item.get("id") is not None:
        print(item["id"])
PY
)

  if [[ "${#ruleset_ids[@]}" -eq 0 ]]; then
    printf '[]\n' >"$details_json"
  else
    local detail_files=()
    local rs_id detail_file
    for rs_id in "${ruleset_ids[@]}"; do
      detail_file="${tmp_dir}/ruleset-${rs_id}.json"
      if ! gh api "repos/${repo}/rulesets/${rs_id}" >"$detail_file"; then
        echo "ERROR: Failed to fetch ruleset '${rs_id}' details for '${repo}' via 'gh api'." >&2
        return 1
      fi
      detail_files+=("$detail_file")
    done

    python3 - "$details_json" "${detail_files[@]}" <<'PY'
import json
import sys

out_path = sys.argv[1]
result = []
for path in sys.argv[2:]:
    with open(path, "r", encoding="utf-8") as fh:
        result.append(json.load(fh))
with open(out_path, "w", encoding="utf-8") as fh:
    json.dump(result, fh)
PY
  fi

  compare_live_snapshots "$root_dir" "$repo_json" "$details_json" "$repo"
}

run_self_test() {
  local tmp_dir
  tmp_dir="$(mktemp -d)"
  trap 'rm -rf "${tmp_dir:-}"' RETURN

  local valid_root="${tmp_dir}/valid"
  mkdir -p "${valid_root}/.github/rulesets" "${valid_root}/.github/workflows"

  cat > "${valid_root}/${MANIFEST_REL_PATH}" <<'EOF'
{
  "name": "Default branch build-and-verify protection",
  "target": "branch",
  "enforcement": "active",
  "bypass_actors": [],
  "conditions": {
    "ref_name": {
      "include": ["~DEFAULT_BRANCH"],
      "exclude": []
    }
  },
  "rules": [
    { "type": "deletion" },
    { "type": "non_fast_forward" },
    {
      "type": "pull_request",
      "parameters": {
        "dismiss_stale_reviews_on_push": false,
        "require_code_owner_review": false,
        "require_last_push_approval": false,
        "required_approving_review_count": 0,
        "required_review_thread_resolution": false
      }
    },
    {
      "type": "required_status_checks",
      "parameters": {
        "do_not_enforce_on_create": false,
        "strict_required_status_checks_policy": true,
        "required_status_checks": [
          { "context": "build-and-verify", "integration_id": 15368 }
        ]
      }
    }
  ]
}
EOF

  cat > "${valid_root}/${CI_WORKFLOW_REL_PATH}" <<'EOF'
name: Android CI
on: [pull_request, push]
permissions:
  contents: read
jobs:
  quick-checks:
    runs-on: ubuntu-latest
    steps:
      - run: echo ok
  build-and-verify:
    needs: [quick-checks]
    runs-on: ubuntu-latest
    steps:
      - run: echo ok
EOF

  # 1) Valid static fixture must pass
  if ! verify_static_in_root "$valid_root" >/dev/null; then
    echo "SELF-TEST FAILED: expected valid static fixture to pass" >&2
    return 1
  fi

  # 2) Inactive enforcement must fail
  local bad_enforcement="${tmp_dir}/bad_enforcement"
  cp -R "$valid_root" "$bad_enforcement"
  python3 - "${bad_enforcement}/${MANIFEST_REL_PATH}" <<'PY'
import json, sys
p = sys.argv[1]
d = json.load(open(p))
d["enforcement"] = "evaluate"
json.dump(d, open(p, "w"))
PY
  if verify_static_in_root "$bad_enforcement" >/dev/null 2>&1; then
    echo "SELF-TEST FAILED: expected non-active enforcement to fail" >&2
    return 1
  fi

  # 3) strict_required_status_checks_policy=false must fail
  local bad_strict="${tmp_dir}/bad_strict"
  cp -R "$valid_root" "$bad_strict"
  python3 - "${bad_strict}/${MANIFEST_REL_PATH}" <<'PY'
import json, sys
p = sys.argv[1]
d = json.load(open(p))
for r in d["rules"]:
    if r["type"] == "required_status_checks":
        r["parameters"]["strict_required_status_checks_policy"] = False
json.dump(d, open(p, "w"))
PY
  if verify_static_in_root "$bad_strict" >/dev/null 2>&1; then
    echo "SELF-TEST FAILED: expected strict_required_status_checks_policy=false to fail" >&2
    return 1
  fi

  # 4) Missing deletion/non_fast_forward/pull_request rule must fail
  local missing_rule="${tmp_dir}/missing_rule"
  cp -R "$valid_root" "$missing_rule"
  python3 - "${missing_rule}/${MANIFEST_REL_PATH}" <<'PY'
import json, sys
p = sys.argv[1]
d = json.load(open(p))
d["rules"] = [r for r in d["rules"] if r["type"] != "non_fast_forward"]
json.dump(d, open(p, "w"))
PY
  if verify_static_in_root "$missing_rule" >/dev/null 2>&1; then
    echo "SELF-TEST FAILED: expected missing non_fast_forward rule to fail" >&2
    return 1
  fi

  # 5) Requiring PR-skipped job must fail
  local pr_skipped="${tmp_dir}/pr_skipped"
  cp -R "$valid_root" "$pr_skipped"
  python3 - "${pr_skipped}/${MANIFEST_REL_PATH}" <<'PY'
import json, sys
p = sys.argv[1]
d = json.load(open(p))
for r in d["rules"]:
    if r["type"] == "required_status_checks":
        r["parameters"]["required_status_checks"].append(
            {"context": "instrumented-sideload-matrix", "integration_id": 15368}
        )
json.dump(d, open(p, "w"))
PY
  if verify_static_in_root "$pr_skipped" >/dev/null 2>&1; then
    echo "SELF-TEST FAILED: expected PR-skipped check instrumented-sideload-matrix to be rejected" >&2
    return 1
  fi

  # 6) Missing build-and-verify job in ci.yml must fail
  local missing_job="${tmp_dir}/missing_job"
  cp -R "$valid_root" "$missing_job"
  cat > "${missing_job}/${CI_WORKFLOW_REL_PATH}" <<'EOF'
name: Android CI
on: [pull_request]
permissions:
  contents: read
jobs:
  quick-checks:
    runs-on: ubuntu-latest
    steps:
      - run: echo ok
EOF
  if verify_static_in_root "$missing_job" >/dev/null 2>&1; then
    echo "SELF-TEST FAILED: expected missing build-and-verify job in ci.yml to fail" >&2
    return 1
  fi

  # 7) Divergent job name override on build-and-verify must fail
  local renamed_job="${tmp_dir}/renamed_job"
  cp -R "$valid_root" "$renamed_job"
  cat > "${renamed_job}/${CI_WORKFLOW_REL_PATH}" <<'EOF'
name: Android CI
on: [pull_request]
permissions:
  contents: read
jobs:
  build-and-verify:
    name: Renamed Gate
    runs-on: ubuntu-latest
    steps:
      - run: echo ok
EOF
  if verify_static_in_root "$renamed_job" >/dev/null 2>&1; then
    echo "SELF-TEST FAILED: expected mismatched build-and-verify job name to fail" >&2
    return 1
  fi

  # 8) Live comparison: passing fixture must succeed
  local repo_ok="${tmp_dir}/repo_ok.json"
  local rulesets_ok="${tmp_dir}/rulesets_ok.json"
  cat > "$repo_ok" <<'EOF'
{
  "default_branch": "feat/calculator-spa-10429529913694183197",
  "allow_auto_merge": true
}
EOF
  python3 - "${valid_root}/${MANIFEST_REL_PATH}" "$rulesets_ok" <<'PY'
import json, sys
manifest = json.load(open(sys.argv[1]))
manifest["id"] = 42
json.dump([manifest], open(sys.argv[2], "w"))
PY
  if ! compare_live_snapshots "$valid_root" "$repo_ok" "$rulesets_ok" "Spn1992/SampleAppForJules" >/dev/null; then
    echo "SELF-TEST FAILED: expected matching live snapshot to pass" >&2
    return 1
  fi

  # 9) Live comparison: empty rulesets [] must fail closed
  local rulesets_empty="${tmp_dir}/rulesets_empty.json"
  printf '[]\n' > "$rulesets_empty"
  if compare_live_snapshots "$valid_root" "$repo_ok" "$rulesets_empty" "Spn1992/SampleAppForJules" >/dev/null 2>&1; then
    echo "SELF-TEST FAILED: expected empty live rulesets [] to fail closed" >&2
    return 1
  fi

  # 10) Live comparison: allow_auto_merge=false must fail closed
  local repo_no_automerge="${tmp_dir}/repo_no_automerge.json"
  cat > "$repo_no_automerge" <<'EOF'
{
  "default_branch": "feat/calculator-spa-10429529913694183197",
  "allow_auto_merge": false
}
EOF
  if compare_live_snapshots "$valid_root" "$repo_no_automerge" "$rulesets_ok" "Spn1992/SampleAppForJules" >/dev/null 2>&1; then
    echo "SELF-TEST FAILED: expected allow_auto_merge=false to fail closed" >&2
    return 1
  fi

  # 11) Live comparison: wrong integration_id on build-and-verify must fail closed
  local rulesets_bad_int="${tmp_dir}/rulesets_bad_int.json"
  python3 - "$rulesets_ok" "$rulesets_bad_int" <<'PY'
import json, sys
data = json.load(open(sys.argv[1]))
for r in data[0]["rules"]:
    if r["type"] == "required_status_checks":
        r["parameters"]["required_status_checks"][0]["integration_id"] = None
json.dump(data, open(sys.argv[2], "w"))
PY
  if compare_live_snapshots "$valid_root" "$repo_ok" "$rulesets_bad_int" "Spn1992/SampleAppForJules" >/dev/null 2>&1; then
    echo "SELF-TEST FAILED: expected wrong integration_id in live ruleset to fail closed" >&2
    return 1
  fi

  echo "verify_branch_protection.sh self-test passed."
}

mode="static"
repo_root=""
repo_slug=""
compare_repo_json=""
compare_rulesets_json=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    -h|--help)
      usage
      exit 0
      ;;
    --self-test)
      mode="self-test"
      shift
      ;;
    --live)
      mode="live"
      shift
      ;;
    --compare-live)
      if [[ $# -lt 3 ]]; then
        usage
        exit 2
      fi
      mode="compare-live"
      compare_repo_json="$2"
      compare_rulesets_json="$3"
      shift 3
      ;;
    --repo)
      if [[ $# -lt 2 ]]; then
        usage
        exit 2
      fi
      repo_slug="$2"
      shift 2
      ;;
    --repo-root)
      if [[ $# -lt 2 ]]; then
        usage
        exit 2
      fi
      repo_root="$2"
      shift 2
      ;;
    -*)
      usage
      exit 2
      ;;
    *)
      if [[ -n "$repo_root" ]]; then
        usage
        exit 2
      fi
      repo_root="$1"
      shift
      ;;
  esac
done

case "$mode" in
  self-test)
    run_self_test
    ;;
  static)
    [[ -z "$repo_root" ]] && repo_root="$(default_repo_root)"
    verify_static_in_root "$repo_root"
    ;;
  compare-live)
    [[ -z "$repo_root" ]] && repo_root="$(default_repo_root)"
    verify_static_in_root "$repo_root"
    compare_live_snapshots "$repo_root" "$compare_repo_json" "$compare_rulesets_json" "${repo_slug:-<owner/repo>}"
    ;;
  live)
    [[ -z "$repo_root" ]] && repo_root="$(default_repo_root)"
    if [[ -z "$repo_slug" ]]; then
      repo_slug="$(infer_repo "$repo_root")"
    fi
    audit_live "$repo_root" "$repo_slug"
    ;;
esac
