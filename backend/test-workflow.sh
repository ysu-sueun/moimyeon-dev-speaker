#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
mode="${1:-fast}"
scenario="${2:-workflow-scenarios}"
case "$mode" in
 fast) mvn -Dtest=WorkflowScenarioTest "-Dworkflow.file=$scenario" test ;;
 node) mvn -Pworkflow-it "-Dworkflow.file=$scenario" verify ;;
 mysql) mvn -Pworkflow-mysql-it "-Dworkflow.file=$scenario" verify ;;
 *) echo 'Usage: bash test-workflow.sh [fast|node|mysql] [scenario file]'; exit 2 ;;
esac
