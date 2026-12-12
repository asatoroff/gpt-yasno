@echo off
setlocal
cd /d "%~dp0"
if not exist .venv (
  py -3.11 -m venv .venv
  if errorlevel 1 goto fail
)
call .venv\Scripts\activate
python -m pip install --upgrade pip
pip install -r requirements.txt
if errorlevel 1 goto fail
pyinstaller --noconfirm --clean --windowed --onedir --name Alex ^
  --collect-all vosk --collect-all sounddevice --collect-all pystray ^
  --collect-all PIL main.py
if errorlevel 1 goto fail
if exist models xcopy models dist\Alex\models /E /I /Y
echo BUILD OK: dist\Alex\Alex.exe
pause
exit /b 0
:fail
echo BUILD FAILED. See errors above.
pause
exit /b 1
