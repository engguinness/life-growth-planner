@echo off
chcp 65001 >nul
cd /d "%~dp0"
pip install -q -r requirements.txt
python naver_to_google.py --mode sync
pause
