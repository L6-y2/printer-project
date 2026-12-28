"""
LaserJet Bridge — Windows PC Print Server
Designed & Owned by Omar Mahmoud Kamal © 2026
"""

import json
import os
import socket
import sys
import tempfile
import threading
import tkinter as tk
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from tkinter import messagebox, ttk

import fitz  # PyMuPDF
import win32con
import win32print
import win32ui
from PIL import Image, ImageEnhance, ImageWin

PORT = 9191
TARGET_PRINTER = "HP LaserJet 3055 PCL5"

PAPER_SIZES_IN = {
    "A4": (8.27, 11.69),
    "LETTER": (8.5, 11.0),
    "LEGAL": (8.5, 14.0),
    "A5": (5.83, 8.27),
}


def get_local_ip() -> str:
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        ip = s.getsockname()[0]
        s.close()
        return ip
    except Exception:
        return "127.0.0.1"


def find_printer_name() -> str | None:
    printers = [p[2] for p in win32print.EnumPrinters(win32print.PRINTER_ENUM_LOCAL | win32print.PRINTER_ENUM_CONNECTIONS)]
    if TARGET_PRINTER in printers:
        return TARGET_PRINTER
    for name in printers:
        if "1010" in name or "3055" in name or "HP LaserJet" in name:
            return name
    return None


def parse_page_range(range_str: str, total_pages: int) -> list[int]:
    if total_pages <= 0:
        return []
    trimmed = (range_str or "").strip()
    if not trimmed or trimmed.lower() == "all":
        return list(range(total_pages))
    result = []
    seen = set()
    for part in trimmed.split(","):
        token = part.strip()
        if not token:
            continue
        if "-" in token:
            pieces = token.split("-", 1)
            try:
                s = max(1, min(total_pages, int(pieces[0].strip())))
                e = max(1, min(total_pages, int(pieces[1].strip())))
                step = 1 if s <= e else -1
                for p in range(s, e + step, step):
                    if (p - 1) not in seen:
                        seen.add(p - 1)
                        result.append(p - 1)
            except ValueError:
                continue
        else:
            try:
                p = int(token)
                if 1 <= p <= total_pages and (p - 1) not in seen:
                    seen.add(p - 1)
                    result.append(p - 1)
            except ValueError:
                continue
    return result if result else list(range(total_pages))


def apply_contrast_and_mode(img: Image.Image, options: dict) -> Image.Image:
    rgb = img.convert("RGB")
    contrast = options.get("contrast", "NORMAL")
    if contrast == "DARK":
        rgb = ImageEnhance.Contrast(rgb).enhance(1.35)
        rgb = ImageEnhance.Brightness(rgb).enhance(0.88)
    elif contrast == "LIGHT":
        rgb = ImageEnhance.Brightness(rgb).enhance(1.15)
    return rgb


def print_pil_pages(pages: list[Image.Image], printer_name: str, options: dict) -> int:
    copies = max(1, min(99, int(options.get("copies", 1))))
    orientation = options.get("orientation", "PORTRAIT")
    fit_mode = options.get("fitMode", "FIT_PAGE")

    hdc = win32ui.CreateDC()
    hdc.CreatePrinterDC(printer_name)
    try:
        printable_w = hdc.GetDeviceCaps(win32con.HORZRES)
        printable_h = hdc.GetDeviceCaps(win32con.VERTRES)

        hdc.StartDoc("LaserJet Bridge Job")
        printed_count = 0
        for _ in range(copies):
            for raw_page in pages:
                page = raw_page
                if orientation == "LANDSCAPE" and page.width < page.height:
                    page = page.rotate(90, expand=True)

                page = apply_contrast_and_mode(page, options)

                if fit_mode == "FIT_PAGE":
                    scale = min(printable_w / page.width, printable_h / page.height)
                    target_w = max(1, int(page.width * scale))
                    target_h = max(1, int(page.height * scale))
                else:
                    target_w = min(printable_w, page.width)
                    target_h = min(printable_h, page.height)

                x0 = (printable_w - target_w) // 2
                y0 = (printable_h - target_h) // 2

                hdc.StartPage()
                dib = ImageWin.Dib(page)
                dib.draw(hdc.GetHandleOutput(), (x0, y0, x0 + target_w, y0 + target_h))
                hdc.EndPage()
                printed_count += 1
        hdc.EndDoc()
        return printed_count
    finally:
        hdc.DeleteDC()


def process_and_print(file_path: str, is_pdf: bool, options: dict) -> int:
    printer_name = find_printer_name()
    if not printer_name:
        raise RuntimeError("الطابعة غير موجودة في ويندوز")

    dpi = 600 if int(options.get("dpi", 300)) == 600 else 300
    pages: list[Image.Image] = []

    if is_pdf:
        doc = fitz.open(file_path)
        try:
            indices = parse_page_range(options.get("pageRange", ""), len(doc))
            zoom = dpi / 72.0
            mat = fitz.Matrix(zoom, zoom)
            for idx in indices:
                pix = doc[idx].get_pixmap(matrix=mat, alpha=False)
                img = Image.frombytes("RGB", (pix.width, pix.height), pix.samples)
                pages.append(img)
        finally:
            doc.close()
    else:
        img = Image.open(file_path)
        pages.append(img.convert("RGB"))

    if not pages:
        raise RuntimeError("لا توجد صفحات للطباعة")

    return print_pil_pages(pages, printer_name, options)


class ServerController:
    def __init__(self, on_log, on_stats):
        self.pin = "1234"
        self.jobs_printed = 0
        self.httpd: ThreadingHTTPServer | None = None
        self.thread: threading.Thread | None = None
        self.on_log = on_log
        self.on_stats = on_stats

    def start(self, pin: str):
        if self.httpd is not None:
            return
        self.pin = pin.strip() or "1234"
        controller = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, format, *args):
                pass

            def _send_json(self, code: int, payload: dict):
                body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
                self.send_response(code)
                self.send_header("Content-Type", "application/json; charset=utf-8")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def do_GET(self):
                if self.path == "/status":
                    p = find_printer_name()
                    self._send_json(200, {
                        "app": "LaserJetBridge-PC",
                        "printerConnected": p is not None,
                        "printerLabel": p or "غير متصلة",
                        "jobsPrinted": controller.jobs_printed,
                    })
                else:
                    self._send_json(404, {"error": "Not found"})

            def do_POST(self):
                if self.path != "/print":
                    self._send_json(404, {"error": "Not found"})
                    return

                req_pin = self.headers.get("X-Pin", "")
                if req_pin != controller.pin:
                    controller.on_log("❌ محاولة طباعة مرفوضة (PIN خاطئ)")
                    self._send_json(401, {"error": "الرمز السري غير صحيح"})
                    return

                length = int(self.headers.get("Content-Length", "0"))
                if length <= 0 or length > 50 * 1024 * 1024:
                    self._send_json(400, {"error": "حجم الملف غير صالح"})
                    return

                file_type = self.headers.get("X-File-Type", "pdf").lower()
                is_pdf = file_type == "pdf"
                try:
                    options = json.loads(self.headers.get("X-Options", "{}"))
                except Exception:
                    options = {}

                data = self.rfile.read(length)
                suffix = ".pdf" if is_pdf else ".png"
                fd, tmp_path = tempfile.mkstemp(suffix=suffix, prefix="lj_pc_")
                os.close(fd)
                try:
                    with open(tmp_path, "wb") as f:
                        f.write(data)
                    controller.on_log(f"🖨️ جاري طباعة ملف ({'PDF' if is_pdf else 'صورة'})...")
                    printed = process_and_print(tmp_path, is_pdf, options)
                    controller.jobs_printed += 1
                    controller.on_stats(controller.jobs_printed)
                    controller.on_log(f"✅ تمت طباعة {printed} صفحة بنجاح!")
                    self._send_json(200, {"status": "ok", "pages": printed})
                except Exception as exc:
                    controller.on_log(f"❌ خطأ أثناء الطباعة: {exc}")
                    self._send_json(500, {"error": str(exc)})
                finally:
                    try:
                        os.remove(tmp_path)
                    except OSError:
                        pass

        self.httpd = ThreadingHTTPServer(("0.0.0.0", PORT), Handler)
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self.thread.start()
        ip = get_local_ip()
        self.on_log(f"🚀 الخادم يعمل الآن على {ip}:{PORT}")

    def stop(self):
        if self.httpd is not None:
            self.httpd.shutdown()
            self.httpd.server_close()
            self.httpd = None
            self.on_log("⏹️ تم إيقاف الخادم")


def main():
    root = tk.Tk()
    root.title("LaserJet Bridge — PC Print Server")
    root.geometry("460x430")
    root.configure(bg="#0B1117")
    root.resizable(False, False)

    style = ttk.Style()
    style.theme_use("clam")

    ip = get_local_ip()
    printer = find_printer_name()

    tk.Label(root, text="LaserJet Bridge (PC Server)", font=("Segoe UI", 16, "bold"), fg="#F8FAFC", bg="#0B1117").pack(pady=(16, 2))
    tk.Label(root, text="HP LaserJet 1010 • Wi-Fi Print Server", font=("Segoe UI", 10), fg="#F59E0B", bg="#0B1117").pack()

    card = tk.Frame(root, bg="#131D27", highlightbackground="#243547", highlightthickness=1)
    card.pack(fill="x", padx=20, pady=14)

    tk.Label(card, text=f"عنوان الخادم (اكتبه في الموبايل):  {ip}", font=("Segoe UI", 11, "bold"), fg="#10B981", bg="#131D27").pack(anchor="w", padx=14, pady=(12, 4))
    lbl_printer = tk.Label(card, text=f"الطابعة: {printer or 'غير متصلة'}", font=("Segoe UI", 10), fg="#F8FAFC", bg="#131D27")
    lbl_printer.pack(anchor="w", padx=14, pady=4)
    lbl_jobs = tk.Label(card, text="عدد المهام المطبوعة: 0", font=("Segoe UI", 10), fg="#94A3B8", bg="#131D27")
    lbl_jobs.pack(anchor="w", padx=14, pady=(4, 12))

    pin_frame = tk.Frame(root, bg="#0B1117")
    pin_frame.pack(fill="x", padx=20)
    tk.Label(pin_frame, text="الرمز السري (PIN):", font=("Segoe UI", 10), fg="#F8FAFC", bg="#0B1117").pack(side="left")
    pin_var = tk.StringVar(value="1234")
    tk.Entry(pin_frame, textvariable=pin_var, width=12, font=("Segoe UI", 11), bg="#192633", fg="#F8FAFC", insertbackground="#F8FAFC").pack(side="left", padx=10)

    lbl_log = tk.Label(root, text="الحالة: جاهز", font=("Segoe UI", 10), fg="#94A3B8", bg="#0B1117", wraplength=420, justify="left")
    lbl_log.pack(fill="x", padx=20, pady=12)

    def set_log(msg: str):
        root.after(0, lambda: lbl_log.config(text=msg))

    def set_stats(count: int):
        root.after(0, lambda: lbl_jobs.config(text=f"عدد المهام المطبوعة: {count}"))

    ctrl = ServerController(set_log, set_stats)

    btn_frame = tk.Frame(root, bg="#0B1117")
    btn_frame.pack(fill="x", padx=20, pady=4)

    def toggle_server():
        if ctrl.httpd is None:
            ctrl.start(pin_var.get())
            btn_toggle.config(text="إيقاف الخادم", bg="#EF4444")
        else:
            ctrl.stop()
            btn_toggle.config(text="تشغيل الخادم", bg="#10B981")

    def test_print():
        p = find_printer_name()
        if not p:
            messagebox.showerror("خطأ", "لم يتم العثور على طابعة HP LaserJet في ويندوز")
            return
        img = Image.new("RGB", (1200, 600), "white")
        from PIL import ImageDraw
        draw = ImageDraw.Draw(img)
        draw.rectangle((20, 20, 1180, 580), outline="black", width=4)
        draw.text((60, 80), "LaserJet Bridge - PC Server Test Page", fill="black")
        draw.text((60, 160), f"Printer: {p}", fill="black")
        draw.text((60, 240), f"Server IP: {get_local_ip()}:{PORT}", fill="black")
        draw.text((60, 340), "Copyright (c) Omar Mahmoud Kamal 2026", fill="black")
        print_pil_pages([img], p, {"copies": 1, "fitMode": "FIT_PAGE"})
        set_log("✅ تمت طباعة صفحة الاختبار بنجاح!")

    btn_toggle = tk.Button(btn_frame, text="إيقاف الخادم", command=toggle_server, font=("Segoe UI", 11, "bold"), bg="#EF4444", fg="#0B1117", relief="flat", height=2, width=18)
    btn_toggle.pack(side="left", expand=True, fill="x", padx=(0, 6))

    btn_test = tk.Button(btn_frame, text="صفحة اختبار", command=test_print, font=("Segoe UI", 11, "bold"), bg="#192633", fg="#F8FAFC", relief="flat", height=2, width=16)
    btn_test.pack(side="left", expand=True, fill="x", padx=(6, 0))

    tk.Label(root, text="Designed & Owned by Omar Mahmoud Kamal © 2026", font=("Segoe UI", 9, "bold"), fg="#F59E0B", bg="#0B1117").pack(side="bottom", pady=12)

    # Auto-start server on launch
    ctrl.start(pin_var.get())

    def poll_printer():
        p = find_printer_name()
        lbl_printer.config(text=f"الطابعة: {p or 'غير متصلة'}")
        root.after(3000, poll_printer)

    root.after(3000, poll_printer)

    def on_close():
        ctrl.stop()
        root.destroy()

    root.protocol("WM_DELETE_WINDOW", on_close)
    root.mainloop()


if __name__ == "__main__":
    main()
