"""
LaserJet Bridge — Windows PC Print Server & Local Web App
Designed & Owned by Omar Mahmoud Kamal © 2026
"""

import json
import os
import socket
import subprocess
import tempfile
import threading
import tkinter as tk
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from tkinter import messagebox

import fitz  # PyMuPDF
import win32con
import win32print
import win32ui
from PIL import Image, ImageDraw, ImageEnhance, ImageWin

PORT = 9191
TARGET_PRINTER = "HP LaserJet 3055 PCL5"

WEB_UI_HTML = r"""<!DOCTYPE html>
<html lang="ar" dir="rtl">
<head>
  <meta charset="UTF-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1.0" />
  <title>LaserJet Bridge — Omar Mahmoud Kamal</title>
  <style>
    :root {
      --bg: #0b1117;
      --card: #131d27;
      --card-alt: #192633;
      --border: #243547;
      --emerald: #10b981;
      --emerald-dark: #059669;
      --gold: #f59e0b;
      --text: #f8fafc;
      --muted: #94a3b8;
      --danger: #ef4444;
    }
    * { box-sizing: border-box; font-family: system-ui, -apple-system, "Segoe UI", Tahoma, sans-serif; }
    body {
      margin: 0; padding: 16px;
      background: radial-gradient(circle at top right, #102a27 0%, var(--bg) 55%);
      color: var(--text); min-height: 100vh;
      display: flex; justify-content: center;
    }
    .wrap { width: 100%; max-width: 520px; }
    .card {
      background: rgba(19, 29, 39, 0.92);
      border: 1px solid var(--border);
      border-radius: 18px;
      padding: 18px;
      margin-bottom: 14px;
      box-shadow: 0 12px 32px rgba(0, 0, 0, 0.35);
    }
    .header { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
    .brand h1 { margin: 0; font-size: 20px; color: var(--text); }
    .brand p { margin: 3px 0 0; font-size: 12px; color: var(--gold); }
    .badge {
      padding: 6px 12px; border-radius: 999px; font-size: 12px; font-weight: 700;
      background: rgba(16, 185, 129, 0.15); color: var(--emerald); border: 1px solid rgba(16, 185, 129, 0.4);
    }
    .badge.err { background: rgba(239, 68, 68, 0.15); color: var(--danger); border-color: rgba(239, 68, 68, 0.4); }
    h2 { margin: 0 0 12px; font-size: 14px; color: var(--emerald); }
    label { display: block; font-size: 12px; color: var(--muted); margin: 10px 0 5px; }
    input, select {
      width: 100%; padding: 11px 12px; border-radius: 12px;
      border: 1px solid var(--border); background: var(--card-alt); color: var(--text);
      font-size: 14px; outline: none;
    }
    input:focus, select:focus { border-color: var(--emerald); }
    .row { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; }
    .dropzone {
      border: 2px dashed var(--border); border-radius: 14px; padding: 20px;
      text-align: center; cursor: pointer; background: rgba(25, 38, 51, 0.5);
      transition: border-color .2s, background .2s;
    }
    .dropzone:hover { border-color: var(--emerald); background: rgba(16, 185, 129, 0.08); }
    .dropzone input { display: none; }
    .file-name { margin-top: 8px; font-size: 13px; color: var(--gold); word-break: break-word; }
    .btn {
      width: 100%; padding: 14px; border: none; border-radius: 14px;
      font-size: 16px; font-weight: 700; cursor: pointer; transition: transform .1s, opacity .2s;
    }
    .btn:active { transform: scale(0.99); }
    .btn:disabled { opacity: 0.55; cursor: not-allowed; }
    .btn-primary { background: linear-gradient(135deg, var(--emerald), var(--emerald-dark)); color: #062118; }
    .btn-secondary {
      background: var(--card-alt); color: var(--text); border: 1px solid var(--border);
      margin-top: 8px; font-size: 14px; padding: 11px;
    }
    .status-box {
      margin-top: 10px; padding: 10px 12px; border-radius: 12px;
      background: var(--card-alt); font-size: 13px; color: var(--muted); display: none;
    }
    .status-box.show { display: block; }
    .footer { text-align: center; font-size: 12px; color: var(--gold); font-weight: 700; padding: 6px 0 18px; }
  </style>
</head>
<body>
  <div class="wrap">
    <div class="card header">
      <div class="brand">
        <h1>LaserJet Bridge</h1>
        <p>HP LaserJet 1010 • بوابة الطباعة اللاسلكية</p>
      </div>
      <span id="statusBadge" class="badge">جاري الفحص...</span>
    </div>

    <div class="card">
      <h2>1. اختيار الملف والرمز السري</h2>
      <label class="dropzone" id="dropzone">
        <input type="file" id="fileInput" accept="application/pdf,image/*" />
        <div style="font-size:15px;font-weight:700;">اضغط هنا لاختيار PDF أو صورة</div>
        <div style="font-size:12px;color:var(--muted);margin-top:4px;">يدعم ملفات PDF وجميع الصور</div>
        <div class="file-name" id="fileName">لم يتم اختيار ملف بعد</div>
      </label>

      <label for="pinInput">الرمز السري (PIN)</label>
      <input type="password" id="pinInput" value="1234" placeholder="أدخل الرمز السري" />
    </div>

    <div class="card">
      <h2>2. تخصيص إعدادات الطباعة</h2>
      <div class="row">
        <div>
          <label for="paperSize">حجم الورق</label>
          <select id="paperSize">
            <option value="A4" selected>A4 (210 × 297 mm)</option>
            <option value="LETTER">Letter</option>
            <option value="LEGAL">Legal</option>
            <option value="A5">A5</option>
          </select>
        </div>
        <div>
          <label for="orientation">الاتجاه</label>
          <select id="orientation">
            <option value="PORTRAIT" selected>عمودي (Portrait)</option>
            <option value="LANDSCAPE">أفقي (Landscape)</option>
          </select>
        </div>
      </div>

      <div class="row">
        <div>
          <label for="dpi">الدقة (DPI)</label>
          <select id="dpi">
            <option value="300" selected>300 DPI (سريع)</option>
            <option value="600">600 DPI (دقة عالية)</option>
          </select>
        </div>
        <div>
          <label for="contrast">التباين</label>
          <select id="contrast">
            <option value="NORMAL" selected>عادي (متوازن)</option>
            <option value="DARK">داكن (أوضح للنصوص)</option>
            <option value="LIGHT">فاتح (توفير حبر)</option>
          </select>
        </div>
      </div>

      <div class="row">
        <div>
          <label for="fitMode">ملاءمة الصفحة</label>
          <select id="fitMode">
            <option value="FIT_PAGE" selected>ملاءمة الصفحة</option>
            <option value="ACTUAL_SIZE">الحجم الأصلي</option>
          </select>
        </div>
        <div>
          <label for="copies">عدد النسخ</label>
          <input type="number" id="copies" min="1" max="99" value="1" />
        </div>
      </div>

      <label for="pageRange">نطاق الصفحات (اختياري — مثال: 1-3, 5 أو اتركه فارغاً للكل)</label>
      <input type="text" id="pageRange" placeholder="الكل" />
    </div>

    <button class="btn btn-primary" id="btnPrint">طباعة الآن</button>
    <button class="btn btn-secondary" id="btnRefresh">تحديث حالة الطابعة</button>
    <div class="status-box" id="statusBox"></div>

    <div class="footer">Designed &amp; Owned by Omar Mahmoud Kamal © 2026</div>
  </div>

  <script>
    const fileInput = document.getElementById('fileInput');
    const fileNameEl = document.getElementById('fileName');
    const statusBadge = document.getElementById('statusBadge');
    const statusBox = document.getElementById('statusBox');
    const btnPrint = document.getElementById('btnPrint');

    function showMsg(msg, isErr = false) {
      statusBox.textContent = msg;
      statusBox.style.color = isErr ? '#ef4444' : '#10b981';
      statusBox.classList.add('show');
    }

    async function checkStatus() {
      try {
        const res = await fetch('/status');
        const data = await res.json();
        if (data.printerConnected) {
          statusBadge.textContent = 'متصلة وجاهزة';
          statusBadge.classList.remove('err');
        } else {
          statusBadge.textContent = 'الطابعة مفصولة';
          statusBadge.classList.add('err');
        }
      } catch (e) {
        statusBadge.textContent = 'الخادم غير متصل';
        statusBadge.classList.add('err');
      }
    }

    fileInput.addEventListener('change', () => {
      const f = fileInput.files[0];
      if (f) {
        const kb = Math.max(1, Math.round(f.size / 1024));
        fileNameEl.textContent = `${f.name} (${kb} KB)`;
      } else {
        fileNameEl.textContent = 'لم يتم اختيار ملف بعد';
      }
    });

    document.getElementById('btnRefresh').addEventListener('click', checkStatus);

    btnPrint.addEventListener('click', async () => {
      const f = fileInput.files[0];
      if (!f) {
        showMsg('يرجى اختيار ملف PDF أو صورة أولاً', true);
        return;
      }
      const isPdf = f.type.includes('pdf') || f.name.toLowerCase().endsWith('.pdf');
      const options = {
        paperSize: document.getElementById('paperSize').value,
        orientation: document.getElementById('orientation').value,
        dpi: parseInt(document.getElementById('dpi').value, 10),
        contrast: document.getElementById('contrast').value,
        fitMode: document.getElementById('fitMode').value,
        copies: Math.max(1, Math.min(99, parseInt(document.getElementById('copies').value || '1', 10))),
        pageRange: document.getElementById('pageRange').value.trim(),
      };

      btnPrint.disabled = true;
      btnPrint.textContent = 'جاري الإرسال والطباعة...';
      showMsg('جاري رفع الملف للطابعة...');

      try {
        const buf = await f.arrayBuffer();
        const res = await fetch('/print', {
          method: 'POST',
          headers: {
            'X-Pin': document.getElementById('pinInput').value.trim(),
            'X-File-Type': isPdf ? 'pdf' : 'image',
            'X-Options': JSON.stringify(options),
            'Content-Type': 'application/octet-stream'
          },
          body: buf
        });
        const data = await res.json();
        if (res.ok) {
          showMsg(`✅ تمت طباعة ${data.pages} صفحة بنجاح!`);
        } else {
          showMsg(`❌ ${data.error || 'فشلت الطباعة'}`, true);
        }
      } catch (e) {
        showMsg(`❌ تعذر الاتصال: ${e.message}`, true);
      } finally {
        btnPrint.disabled = false;
        btnPrint.textContent = 'طباعة الآن';
        checkStatus();
      }
    });

    checkStatus();
  </script>
</body>
</html>
"""


def get_local_ip() -> str:
    try:
        hostname = socket.gethostname()
        for info in socket.getaddrinfo(hostname, None, socket.AF_INET):
            ip = info[4][0]
            if ip.startswith("192.168.") or ip.startswith("10."):
                return ip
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

            def _send_bytes(self, code: int, content_type: str, body: bytes):
                self.send_response(code)
                self.send_header("Content-Type", content_type)
                self.send_header("Content-Length", str(len(body)))
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                self.wfile.write(body)

            def _send_json(self, code: int, payload: dict):
                self._send_bytes(
                    code,
                    "application/json; charset=utf-8",
                    json.dumps(payload, ensure_ascii=False).encode("utf-8"),
                )

            def do_GET(self):
                if self.path == "/" or self.path.startswith("/?"):
                    self._send_bytes(200, "text/html; charset=utf-8", WEB_UI_HTML.encode("utf-8"))
                elif self.path == "/status":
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
        self.on_log(f"🚀 موقع الطباعة يعمل على: http://{ip}:{PORT}")

    def stop(self):
        if self.httpd is not None:
            self.httpd.shutdown()
            self.httpd.server_close()
            self.httpd = None
            self.on_log("⏹️ تم إيقاف الخادم")


def main():
    root = tk.Tk()
    root.title("LaserJet Bridge — Web & PC Print Server")
    root.geometry("480x480")
    root.configure(bg="#0B1117")
    root.resizable(False, False)

    ip = get_local_ip()
    printer = find_printer_name()

    tk.Label(root, text="LaserJet Bridge (Web Server)", font=("Segoe UI", 16, "bold"), fg="#F8FAFC", bg="#0B1117").pack(pady=(16, 2))
    tk.Label(root, text="HP LaserJet 1010 • Local Web Print Portal", font=("Segoe UI", 10), fg="#F59E0B", bg="#0B1117").pack()

    card = tk.Frame(root, bg="#131D27", highlightbackground="#243547", highlightthickness=1)
    card.pack(fill="x", padx=20, pady=12)

    tk.Label(card, text=f"افتح من متصفح الموبايل:\nhttp://{ip}:{PORT}", font=("Segoe UI", 11, "bold"), fg="#10B981", bg="#131D27", justify="left").pack(anchor="w", padx=14, pady=(12, 4))
    lbl_printer = tk.Label(card, text=f"الطابعة: {printer or 'غير متصلة'}", font=("Segoe UI", 10), fg="#F8FAFC", bg="#131D27")
    lbl_printer.pack(anchor="w", padx=14, pady=4)
    lbl_jobs = tk.Label(card, text="عدد المهام المطبوعة: 0", font=("Segoe UI", 10), fg="#94A3B8", bg="#131D27")
    lbl_jobs.pack(anchor="w", padx=14, pady=(4, 12))

    pin_frame = tk.Frame(root, bg="#0B1117")
    pin_frame.pack(fill="x", padx=20)
    tk.Label(pin_frame, text="الرمز السري (PIN):", font=("Segoe UI", 10), fg="#F8FAFC", bg="#0B1117").pack(side="left")
    pin_var = tk.StringVar(value="1234")
    tk.Entry(pin_frame, textvariable=pin_var, width=12, font=("Segoe UI", 11), bg="#192633", fg="#F8FAFC", insertbackground="#F8FAFC").pack(side="left", padx=10)

    lbl_log = tk.Label(root, text="الحالة: جاهز", font=("Segoe UI", 10), fg="#94A3B8", bg="#0B1117", wraplength=440, justify="left")
    lbl_log.pack(fill="x", padx=20, pady=10)

    def set_log(msg: str):
        root.after(0, lambda: lbl_log.config(text=msg))

    def set_stats(count: int):
        root.after(0, lambda: lbl_jobs.config(text=f"عدد المهام المطبوعة: {count}"))

    ctrl = ServerController(set_log, set_stats)

    btn_frame1 = tk.Frame(root, bg="#0B1117")
    btn_frame1.pack(fill="x", padx=20, pady=4)

    def toggle_server():
        if ctrl.httpd is None:
            ctrl.start(pin_var.get())
            btn_toggle.config(text="إيقاف الخادم", bg="#EF4444")
        else:
            ctrl.stop()
            btn_toggle.config(text="تشغيل الخادم", bg="#10B981")

    def open_web():
        webbrowser.open(f"http://{get_local_ip()}:{PORT}")

    def allow_firewall():
        ps_cmd = (
            "New-NetFirewallRule -DisplayName 'LaserJet Bridge Port 9191' "
            "-Direction Inbound -Protocol TCP -LocalPort 9191 -Action Allow -Profile Any -ErrorAction SilentlyContinue"
        )
        subprocess.Popen(
            ["powershell", "-NoProfile", "-Command", f'Start-Process powershell -Verb RunAs -ArgumentList "-NoProfile -Command {ps_cmd}"'],
            creationflags=0x08000000,
        )
        set_log("🛡️ وافق على نافذة الصلاحية (Yes) لفتح الاتصال للموبايل")

    def test_print():
        p = find_printer_name()
        if not p:
            messagebox.showerror("خطأ", "لم يتم العثور على طابعة HP LaserJet في ويندوز")
            return
        img = Image.new("RGB", (1200, 600), "white")
        draw = ImageDraw.Draw(img)
        draw.rectangle((20, 20, 1180, 580), outline="black", width=4)
        draw.text((60, 80), "LaserJet Bridge - Web Server Test Page", fill="black")
        draw.text((60, 160), f"Printer: {p}", fill="black")
        draw.text((60, 240), f"URL: http://{get_local_ip()}:{PORT}", fill="black")
        draw.text((60, 340), "Copyright (c) Omar Mahmoud Kamal 2026", fill="black")
        print_pil_pages([img], p, {"copies": 1, "fitMode": "FIT_PAGE"})
        set_log("✅ تمت طباعة صفحة الاختبار بنجاح!")

    btn_toggle = tk.Button(btn_frame1, text="إيقاف الخادم", command=toggle_server, font=("Segoe UI", 10, "bold"), bg="#EF4444", fg="#0B1117", relief="flat", height=2)
    btn_toggle.pack(side="left", expand=True, fill="x", padx=(0, 6))

    btn_web = tk.Button(btn_frame1, text="فتح صفحة الويب", command=open_web, font=("Segoe UI", 10, "bold"), bg="#10B981", fg="#0B1117", relief="flat", height=2)
    btn_web.pack(side="left", expand=True, fill="x", padx=(6, 0))

    btn_frame2 = tk.Frame(root, bg="#0B1117")
    btn_frame2.pack(fill="x", padx=20, pady=6)

    btn_fw = tk.Button(btn_frame2, text="السماح بالاتصال (Firewall)", command=allow_firewall, font=("Segoe UI", 10, "bold"), bg="#F59E0B", fg="#0B1117", relief="flat", height=2)
    btn_fw.pack(side="left", expand=True, fill="x", padx=(0, 6))

    btn_test = tk.Button(btn_frame2, text="صفحة اختبار", command=test_print, font=("Segoe UI", 10, "bold"), bg="#192633", fg="#F8FAFC", relief="flat", height=2)
    btn_test.pack(side="left", expand=True, fill="x", padx=(6, 0))

    tk.Label(root, text="Designed & Owned by Omar Mahmoud Kamal © 2026", font=("Segoe UI", 9, "bold"), fg="#F59E0B", bg="#0B1117").pack(side="bottom", pady=10)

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
