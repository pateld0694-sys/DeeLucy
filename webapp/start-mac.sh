#!/bin/bash
# Starts the Bed Check web app. First run creates a Python virtual environment.
cd "$(dirname "$0")"
if [ ! -d .venv ]; then
  echo "First run: setting up Python environment..."
  python3 -m venv .venv || { echo "Python 3 is required: install it from python.org"; exit 1; }
  .venv/bin/pip install -q -r requirements.txt
fi
.venv/bin/python app.py
