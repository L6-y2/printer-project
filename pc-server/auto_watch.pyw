"""
Silent USB Watcher for HP LaserJet 1010.
Runs on Windows Startup via pythonw.exe. When HP LaserJet 1010 is plugged in,
ensures the printer is registered on DOT4_001 and launches server.py if not running.
Designed & Owned by Omar Mahmoud Kamal © 2026
"""

import os
import socket
import subprocess
import time

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
SERVER_SCRIPT = os.path.join(BASE_DIR, "server.py")
PORT = 9191


def is_server_running() -> bool:
    try:
        with socket.create_connection(("127.0.0.1", PORT), timeout=0.6):
            return True
    except OSError:
        return False


def is_hp1010_usb_connected() -> bool:
    cmd = (
        "Get-PnpDevice -PresentOnly -ErrorAction SilentlyContinue | "
        "Where-Object { $_.InstanceId -match 'VID_03F0&PID_0C17' } | "
        "Select-Object -First 1 -ExpandProperty Status"
    )
    try:
        res = subprocess.run(
            ["powershell", "-NoProfile", "-WindowStyle", "Hidden", "-Command", cmd],
            capture_output=True,
            text=True,
            timeout=6,
            creationflags=0x08000000,  # CREATE_NO_WINDOW
        )
        return "OK" in (res.stdout or "")
    except Exception:
        return False


def ensure_printer_registered():
    cmd = (
        "if (-not (Get-Printer -Name 'HP LaserJet 3055 PCL5' -ErrorAction SilentlyContinue)) { "
        "Add-Printer -Name 'HP LaserJet 3055 PCL5' -DriverName 'HP LaserJet 3055 PCL5' -PortName 'DOT4_001' -ErrorAction SilentlyContinue "
        "}"
    )
    try:
        subprocess.run(
            ["powershell", "-NoProfile", "-WindowStyle", "Hidden", "-Command", cmd],
            capture_output=True,
            timeout=10,
            creationflags=0x08000000,
        )
    except Exception:
        pass


def main():
    was_connected = False
    while True:
        connected = is_hp1010_usb_connected()
        if connected and not was_connected:
            ensure_printer_registered()
            if not is_server_running():
                subprocess.Popen(
                    ["pythonw", SERVER_SCRIPT],
                    cwd=BASE_DIR,
                    creationflags=0x08000000,
                )
        was_connected = connected
        time.sleep(3)


if __name__ == "__main__":
    main()
