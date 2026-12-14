@echo off
setlocal
pushd "%~dp0" || exit /b 1
javac -encoding UTF-8 -d target/ranked-sim src/main/java/kr/moimyeon/api/RankedAllocator.java src/test/java/kr/moimyeon/api/RankedScenario.java src/test/java/kr/moimyeon/api/RankedAllocatorCheck.java
if errorlevel 1 goto failed
if not "%~1"=="" goto single
java -cp target/ranked-sim kr.moimyeon.api.RankedAllocatorCheck
if errorlevel 1 goto failed
for %%F in (ranked-scenarios\*.txt) do (
    echo ==== %%F ====
    java -cp target/ranked-sim kr.moimyeon.api.RankedScenario "%%F"
    if errorlevel 1 goto failed
)
goto passed

:single
java -cp target/ranked-sim kr.moimyeon.api.RankedScenario "%~1"
if errorlevel 1 goto failed

:passed
popd
exit /b 0

:failed
popd
exit /b 1
