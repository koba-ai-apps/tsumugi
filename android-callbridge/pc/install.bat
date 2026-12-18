@echo off
rem callbridge (phone bridge) PC receiver: install for this user. Double-click to run.
rem "install.bat --which" only prints the python it would use (for tests).
setlocal EnableDelayedExpansion
cd /d "%~dp0"
set "PY="
set /a BEST=-1
rem count only pythoncore-<num>.<num>-64 (skip -32, 3.14t and other names); pick the highest version by number
for /d %%D in ("%LOCALAPPDATA%\Python\pythoncore-*-64") do (
  if exist "%%D\python.exe" (
    for /f "tokens=1-4* delims=-." %%a in ("%%~nxD") do (
      if /i "%%a"=="pythoncore" if "%%d"=="64" if "%%e"=="" (
        echo %%b.%%c| findstr /r /x "[0-9][0-9]*\.[0-9][0-9]*" >nul && (
          set /a V=%%b*100+%%c
          if !V! gtr !BEST! (
            set /a BEST=!V!
            set "PY=%%D\python.exe"
          )
        )
      )
    )
  )
)
rem 0.6.5: when no pythoncore-64 is found, try the py launcher with -3, then python on PATH. The Microsoft Store stub under WindowsApps is skipped.
if not defined PY (
  for /f "delims=" %%P in ('py -3 -c "import sys;print(sys.executable)" 2^>nul') do set "PY=%%P"
)
if not defined PY (
  for /f "delims=" %%P in ('where python 2^>nul') do (
    set "CAND=%%P"
    if not defined PY (
      echo !CAND!| findstr /i /c:"\WindowsApps" >nul || set "PY=!CAND!"
    )
  )
)
if "%~1"=="--which" (
  echo !PY!
  exit /b 0
)
if not defined PY (
  echo Python 3 was not found. Looked in %LOCALAPPDATA%\Python, then py -3, then python on PATH. Install Python 3 from python.org and run this again.
  pause
  exit /b 1
)
"!PY!" callbridge_pc.py install
pause
