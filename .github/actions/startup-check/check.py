#!/usr/bin/env python3
"""Installs an APK in the running emulator and uses it as a person would: the keyboard opens, types a
word, swipes a word and opens the mic. Exits 1, naming the step, at the first one that fails.

    python3 check.py app.apk screenshots-folder
"""
import os
import re
import subprocess
import sys
import time

IME_CLASS = "/org.futo.inputmethod.latin.LatinIME"
TYPING_SCREEN = "/org.futo.inputmethod.latin.uix.TextEditPopupActivity"
# Each row of letters, and how many keys in from the left it starts.
ROWS = (("qwertyuiop", 0), ("asdfghjkl", 0.5), ("zxcvbnm", 1.5))


class Failed(Exception):
    pass


class Crashed(Exception):
    pass


def adb(*args, timeout=60):
    done = subprocess.run(["adb", *args], capture_output=True, text=True, errors="replace", timeout=timeout)
    return (done.stdout + done.stderr).replace("\r", "")


def screen():
    """Every element on screen as a dict of its attributes, the keyboard's window included.

    A crash fails the check here, as the app catches it and puts its own crash window up."""
    adb("shell", "rm -f /sdcard/window.xml; uiautomator dump --windows /sdcard/window.xml")
    xml = adb("shell", "cat /sdcard/window.xml")
    elements = [dict(re.findall(r'([\w-]+)="([^"]*)"', node)) for node in re.findall(r"<node [^>]*>", xml)]
    if find("text", "Crash Reporter", elements):
        raise Crashed("the keyboard crashed\n" + adb("logcat", "-d", "-s", "ACRA:E", "AndroidRuntime:E", "DEBUG:F")[-6000:])
    return elements


def box(element):
    return [int(n) for n in re.findall(r"\d+", element["bounds"])]


def find(attribute, value, elements):
    """The last match, as the innermost element comes last."""
    return next((e for e in reversed(elements) if e.get(attribute, "").endswith(value)), None)


def wait_for(what, check, seconds=30):
    end = time.monotonic() + seconds
    while True:
        found, seen = check()
        if found:
            return found
        if time.monotonic() > end:
            raise Failed(f"{what} (found {seen})")
        time.sleep(1)


def key(letter, keyboard):
    """Letter keys draw themselves, so their places come from the keyboard's frame: four rows of ten."""
    left, top, right, bottom = box(keyboard)
    row = next(i for i, (letters, _) in enumerate(ROWS) if letter in letters)
    letters, indent = ROWS[row]
    column = letters.index(letter) + indent + 0.5
    return round(left + (right - left) * column / 10), round(top + (bottom - top) * (row + 0.5) / 4)


def tap(x, y):
    adb("shell", f"input tap {x} {y}")


def swipe(points, steps=5):
    path = [points[0]]
    for (x1, y1), (x2, y2) in zip(points, points[1:]):
        path += [(x1 + (x2 - x1) * i // steps, y1 + (y2 - y1) * i // steps) for i in range(1, steps + 1)]
    events = ["DOWN %d %d" % path[0], *("MOVE %d %d" % p for p in path[1:]), "UP %d %d" % path[-1]]
    adb("shell", "; ".join(f"input motionevent {e}" for e in events))


def write(action, pattern, wanted):
    """Does `action` in an empty text box and returns the text it wrote.

    It gets three tries, as a busy emulator can hold a tap for the 300 ms that make it a long press."""
    def check():
        field = find("class", "EditText", screen())
        text = field["text"].strip() if field else "no text box"
        return re.fullmatch(pattern, text, re.I) and text, repr(text)

    for last in (False, False, True):
        adb("shell", "input keycombination KEYCODE_CTRL_LEFT KEYCODE_A; input keyevent KEYCODE_DEL")
        action()
        try:
            return wait_for(f"expected {wanted} in the text box", check, seconds=10)
        except Failed as failure:
            if last:
                raise
            print(f"Trying again: {failure}", flush=True)


def type_hello(keyboard):
    for letter in "hello":
        tap(*key(letter, keyboard))


def settle():
    """Waits for Android to finish the work a boot or an install starts. Until then it is slow, and it
    can put its own keyboard back."""
    adb("shell", "am wait-for-broadcast-idle", timeout=240)


def install(apk):
    settle()
    result = adb("install", "-r", "-g", apk, timeout=300)
    if "Success" not in result:
        raise Failed(result.strip())
    settle()

    def check():
        listed = adb("shell", "ime list -a -s").split()
        return next((i for i in listed if i.endswith(IME_CLASS)), None), listed
    ime = wait_for("Android does not list the app as a keyboard", check)
    adb("shell", f"settings put secure show_ime_with_hard_keyboard 1; ime enable {ime}; ime set {ime}")
    settle()
    selected = adb("shell", "settings get secure default_input_method").strip()
    if selected != ime:
        raise Failed(f"Android did not keep the keyboard selected (it uses {selected})")
    return ime.split("/")[0]


def process(package):
    return adb("shell", f"pidof {package}").strip()


def open_keyboard(package):
    adb("shell", f"am start -W -n {package}{TYPING_SCREEN}")

    def check():
        elements = screen()
        keyboard = find("resource-id", f"{package}:id/keyboard_view", elements)
        mic = find("content-desc", "Voice Input", elements)
        return keyboard and mic and (keyboard, mic), f"keys: {bool(keyboard)}, mic button: {bool(mic)}"
    return wait_for("the keyboard did not appear", check, seconds=90)


def expect_mic_open(package):
    def check():
        use = adb("shell", f"cmd appops get {package} RECORD_AUDIO").strip()
        return "(running)" in use, use
    wait_for("Android does not show the keyboard recording", check)


def run(apk):
    step = "install"
    try:
        package = install(apk)
        step = "open"
        keyboard, mic = open_keyboard(package)
        pid = process(package)
        step = "type"
        write(lambda: type_hello(keyboard), "hello", "'hello'")
        step = "swipe"
        # Any word will do: the emulator moves the finger too slowly and unevenly to always get the same one.
        because = [key(letter, keyboard) for letter in "because"]
        word = write(lambda: swipe(because), r"[\w']{3,}", "a swiped word")
        step = "open the mic"
        left, top, right, bottom = box(mic)
        tap((left + right) // 2, (top + bottom) // 2)
        expect_mic_open(package)
        # The speech model loads after the mic opens.
        time.sleep(8)
        screen()
        expect_mic_open(package)
        if process(package) != pid:
            raise Failed("the keyboard's process restarted during the check")
    except (Failed, Crashed) as failure:
        reason, _, log = str(failure).partition("\n")
        print(f"::error title=The keyboard failed its startup check::At the step \"{step}\": {reason}\n{log}")
        return 1
    print(f"The keyboard opens, types, swipes and opens the mic. Swiping 'because' wrote {word!r}")
    return 0


def save_evidence(folder):
    os.makedirs(folder, exist_ok=True)
    with open(f"{folder}/screen.png", "wb") as f:
        subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=f, timeout=60)
    with open(f"{folder}/logcat.txt", "w") as f:
        f.write(adb("logcat", "-d", timeout=120))


if __name__ == "__main__":
    apk, folder = sys.argv[1:3]
    try:
        sys.exit(run(apk))
    finally:
        save_evidence(folder)
