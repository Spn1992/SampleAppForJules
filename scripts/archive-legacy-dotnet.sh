#!/usr/bin/env bash
set -euo pipefail

LEGACY_COMMIT="0f87f2869deb1eb6961e539f46e6e9107a020acd"
LEGACY_BRANCH="legacy/dotnet-calculator"
LEGACY_TAG="legacy/dotnet-calculator-v1"

git cat-file -e "${LEGACY_COMMIT}^{commit}"
git branch -f "${LEGACY_BRANCH}" "${LEGACY_COMMIT}"
git tag -f -a "${LEGACY_TAG}" "${LEGACY_COMMIT}" -m "Archive working .NET 8 calculator baseline (12 files, 7 passing xUnit tests)"

git push origin "${LEGACY_BRANCH}:refs/heads/${LEGACY_BRANCH}"
git push origin "${LEGACY_TAG}:refs/tags/${LEGACY_TAG}"
echo "Published ${LEGACY_BRANCH} and ${LEGACY_TAG} at ${LEGACY_COMMIT}."
