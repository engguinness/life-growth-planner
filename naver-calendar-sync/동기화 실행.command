#!/bin/bash
cd "$(dirname "$0")"
pip3 install -q -r requirements.txt
python3 naver_to_google.py --mode sync
read -p "엔터를 누르면 창이 닫힙니다"
