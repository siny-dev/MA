@echo off
setlocal
if /I "%~1"=="candidate" goto candidate
if /I "%~1"=="rollback" goto rollback
if /I "%~1"=="promote" goto promote
if /I "%~1"=="force-update" goto force_update
echo Usage:
echo   Release-Mobile.cmd candidate ^<version-name^> ^<version-code^> [source-commit-or-tag]
echo   Release-Mobile.cmd rollback ^<old-source-commit-or-tag^>
echo   Release-Mobile.cmd promote ^<candidate-tag^>
echo   Release-Mobile.cmd force-update ^<source-version-name-or-code-or-commit^> --message ^<reason^>
exit /b 2
:candidate
py -3 "%~dp0tools\release_mobile.py" candidate %2 %3 %4
exit /b %ERRORLEVEL%
:rollback
py -3 "%~dp0tools\release_mobile.py" rollback %2
exit /b %ERRORLEVEL%
:promote
py -3 "%~dp0tools\release_mobile.py" promote %2
exit /b %ERRORLEVEL%
:force_update
py -3 "%~dp0tools\release_mobile.py" force-update %2 %3 %4 %5 %6 %7 %8 %9
exit /b %ERRORLEVEL%
