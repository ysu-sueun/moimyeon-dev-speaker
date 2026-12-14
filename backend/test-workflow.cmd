@echo off
setlocal
pushd "%~dp0"
set "WORKFLOW_MODE=%~1"
if "%WORKFLOW_MODE%"=="" set "WORKFLOW_MODE=fast"
set "WORKFLOW_FILE=-Dworkflow.file=workflow-scenarios"
if not "%~2"=="" set "WORKFLOW_FILE=-Dworkflow.file=%~2"
if /I "%WORKFLOW_MODE%"=="fast" goto fast
if /I "%WORKFLOW_MODE%"=="node" goto node
if /I "%WORKFLOW_MODE%"=="mysql" goto mysql
echo Usage: test-workflow.cmd [fast^|node^|mysql] [workflow-scenarios\W01-paid-move-and-late-join.json]
set "WORKFLOW_RESULT=2"
goto finish
:fast
call mvn "-Dtest=WorkflowScenarioTest" "%WORKFLOW_FILE%" test
set "WORKFLOW_RESULT=%ERRORLEVEL%"
goto finish
:node
call mvn -Pworkflow-it "%WORKFLOW_FILE%" verify
set "WORKFLOW_RESULT=%ERRORLEVEL%"
goto finish
:mysql
call mvn -Pworkflow-mysql-it "%WORKFLOW_FILE%" verify
set "WORKFLOW_RESULT=%ERRORLEVEL%"
:finish
echo Reports: %CD%\target\workflow-reports
popd
exit /b %WORKFLOW_RESULT%
