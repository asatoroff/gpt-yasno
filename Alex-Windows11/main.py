"""Alex wake-word helper for Windows 11. Local Vosk recognition + configurable ChatGPT hotkey."""
from __future__ import annotations
import json, queue, sys, threading, time, tkinter as tk
from pathlib import Path
from tkinter import messagebox

HOTKEY = "ctrl+shift+v"  # Set the same shortcut in ChatGPT, if available.
MODEL_RELATIVE = Path("models") / "vosk-model-small-ru-0.22"
SAMPLE_RATE = 16000

def app_dir():
    return Path(sys.executable).resolve().parent if getattr(sys, "frozen", False) else Path(__file__).resolve().parent

def startup_command():
    if getattr(sys, "frozen", False):
        return f'"{Path(sys.executable).resolve()}" --background'
    return f'"{sys.executable}" "{Path(__file__).resolve()}" --background'

class AlexApp:
    def __init__(self, root):
        self.root = root
        root.title("Алекс — голосовой помощник")
        root.geometry("440x320")
        root.resizable(False, False)
        root.protocol("WM_DELETE_WINDOW", self.hide_window)
        self.model_dir = app_dir() / MODEL_RELATIVE
        self.status = tk.StringVar(value="Готов к настройке")
        self.autostart_var = tk.BooleanVar(value=self.autostart_enabled())
        self.running = False
        self.paused = False
        self.last_trigger = 0.0
        self.audio_queue = queue.Queue(maxsize=30)
        self.tray_icon = None

        tk.Label(root, text="АЛЕКС", font=("Segoe UI", 24, "bold")).pack(pady=(14, 2))
        tk.Label(root, textvariable=self.status, font=("Segoe UI", 10), wraplength=400).pack(pady=8)
        tk.Button(root, text="Начать ожидание слова «Алекс»", command=self.start, height=2).pack(fill="x", padx=28, pady=5)
        row = tk.Frame(root); row.pack(fill="x", padx=28, pady=4)
        tk.Button(row, text="Пауза", command=self.pause).pack(side="left", expand=True, fill="x")
        tk.Button(row, text="Возобновить", command=self.resume).pack(side="left", expand=True, fill="x", padx=5)
        tk.Button(row, text="В трей", command=self.hide_window).pack(side="left", expand=True, fill="x")
        tk.Checkbutton(root, text="Запускать Алекс вместе с Windows", variable=self.autostart_var,
                       command=self.toggle_autostart).pack(pady=8)
        tk.Label(root, text="Фоновое распознавание выполняется локально. Горячая клавиша ChatGPT настраивается отдельно.",
                 font=("Segoe UI", 8), wraplength=390).pack(pady=5)
        self.setup_tray()
        if "--background" in sys.argv:
            root.after(700, self.hide_window)

    def status_text(self, value):
        self.root.after(0, lambda: self.status.set(value))

    def start(self):
        if self.running:
            self.resume(); return
        if not self.model_dir.exists():
            messagebox.showerror("Нет модели Vosk", f"Распакуйте русскую модель в папку:\n{self.model_dir}\n\nИнструкция — README_RU.md.")
            return
        self.running, self.paused = True, False
        threading.Thread(target=self.listen_loop, daemon=True).start()
        self.status_text("Слушаю кодовое слово «Алекс»")

    def pause(self):
        self.paused = True
        self.status_text("Пауза. Возобновите кнопкой или через меню значка в трее.")

    def resume(self):
        if not self.running:
            self.start(); return
        self.paused = False
        self.status_text("Слушаю кодовое слово «Алекс»")

    def stop(self):
        self.running = False
        self.paused = False
        self.status_text("Остановлено")

    def activate(self):
        if time.monotonic() - self.last_trigger < 5:
            return
        self.last_trigger = time.monotonic()
        try:
            import keyboard
            keyboard.send(HOTKEY)
            self.status_text("Горячая клавиша отправлена. Проверьте, открылся ли Voice в ChatGPT.")
        except Exception as exc:
            self.status_text(f"Не удалось отправить сочетание клавиш: {exc}")

    def listen_loop(self):
        try:
            import sounddevice as sd
            from vosk import Model, KaldiRecognizer
            model = Model(str(self.model_dir))
            grammar = json.dumps(["алекс", "алекс пауза", "алекс продолжай",
                                  "алекс возобнови", "алекс до свидания", "[unk]"], ensure_ascii=False)
            rec = KaldiRecognizer(model, SAMPLE_RATE, grammar)
            def callback(indata, frames, timing, status):
                try: self.audio_queue.put_nowait(bytes(indata))
                except queue.Full: pass
            with sd.RawInputStream(samplerate=SAMPLE_RATE, blocksize=4000, dtype="int16",
                                   channels=1, callback=callback):
                while self.running:
                    if self.paused:
                        time.sleep(.12); continue
                    try: data = self.audio_queue.get(timeout=.25)
                    except queue.Empty: continue
                    if rec.AcceptWaveform(data):
                        phrase = json.loads(rec.Result()).get("text", "").lower().strip()
                        if not phrase: continue
                        if "алекс пауза" in phrase or "алекс до свидания" in phrase:
                            self.pause()
                        elif "алекс продолжай" in phrase or "алекс возобнови" in phrase:
                            self.resume()
                        elif phrase == "алекс" or phrase.startswith("алекс "):
                            self.activate()
        except Exception as exc:
            self.running = False
            self.status_text(f"Ошибка микрофона или распознавания: {exc}")

    def autostart_enabled(self):
        if sys.platform != "win32": return False
        try:
            import winreg
            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, r"Software\Microsoft\Windows\CurrentVersion\Run") as key:
                value, _ = winreg.QueryValueEx(key, "AlexVoiceAssistant")
                return bool(value)
        except OSError: return False

    def toggle_autostart(self):
        if sys.platform != "win32":
            self.status_text("Автозапуск доступен только в Windows."); return
        try:
            import winreg
            path = r"Software\Microsoft\Windows\CurrentVersion\Run"
            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, path, 0, winreg.KEY_SET_VALUE) as key:
                if self.autostart_var.get():
                    winreg.SetValueEx(key, "AlexVoiceAssistant", 0, winreg.REG_SZ, startup_command())
                    self.status_text("Автозапуск Windows включён")
                else:
                    try: winreg.DeleteValue(key, "AlexVoiceAssistant")
                    except FileNotFoundError: pass
                    self.status_text("Автозапуск Windows выключен")
        except Exception as exc:
            self.autostart_var.set(False)
            messagebox.showerror("Автозапуск", str(exc))

    def setup_tray(self):
        try:
            import pystray
            from PIL import Image, ImageDraw
            img = Image.new("RGB", (64, 64), (25, 65, 105))
            ImageDraw.Draw(img).ellipse((8, 8, 56, 56), fill=(65, 160, 230))
            menu = pystray.Menu(
                pystray.MenuItem("Открыть Алекс", lambda: self.root.after(0, self.show), default=True),
                pystray.MenuItem("Начать / возобновить", lambda: self.root.after(0, self.resume)),
                pystray.MenuItem("Пауза", lambda: self.root.after(0, self.pause)),
                pystray.MenuItem("Остановить", lambda: self.root.after(0, self.stop)),
                pystray.MenuItem("Выход", lambda: self.root.after(0, self.quit)),
            )
            self.tray_icon = pystray.Icon("AlexVoiceAssistant", img, "Алекс", menu)
            threading.Thread(target=self.tray_icon.run, daemon=True).start()
        except Exception:
            self.tray_icon = None

    def hide_window(self):
        self.root.withdraw()
        if self.tray_icon is None:
            self.root.after(0, self.show)
            self.status_text("Трей недоступен: проверьте установку pystray и Pillow.")

    def show(self):
        self.root.deiconify(); self.root.lift()

    def quit(self):
        self.stop()
        if self.tray_icon:
            try: self.tray_icon.stop()
            except Exception: pass
        self.root.after(0, self.root.destroy)

if __name__ == "__main__":
    root = tk.Tk()
    AlexApp(root)
    root.mainloop()
