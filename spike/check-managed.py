"""Exercise a disposable Kids Zone AVD after the operator starts lock task."""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PROBE = "space.opsio.kzprobe"
TARGET = "space.opsio.kzfixture"


def adb(*args):
    return subprocess.check_output(["adb", "-s", sys.argv[1], *args], text=True, timeout=30)


def shell(*args):
    return adb("shell", *args)


def check(condition, message):
    if not condition:
        raise SystemExit(message)


def focus():
    window = shell("dumpsys", "window")
    match = re.search(r"mCurrentFocus=Window\{\w+ u0 ([^}]+)", window)
    return match[1] if match else "no focus"


def state(step):
    time.sleep(0.8)
    # Activity transitions can temporarily leave mCurrentFocus null during boot.
    deadline = time.monotonic() + 5
    current = focus()
    while current == "no focus" and time.monotonic() < deadline:
        time.sleep(0.2)
        current = focus()
    check(current != "no focus", step + " focus did not settle")
    tasks = shell("dumpsys", "activity", "activities")
    check("mLockTaskModeState=LOCKED" in tasks, step + " lost lock task")
    print(step, current, flush=True)
    check(TARGET not in current, step + " reached fixture")
    check(PROBE in current or "BlockedAppActivity" in current, step + " exposed another window")
    return current


def buttons():
    dump = adb("exec-out", "uiautomator", "dump", "/dev/tty")
    root = ET.fromstring(dump.split("</hierarchy>")[0] + "</hierarchy>")
    result = {}
    for node in root.iter("node"):
        if node.get("package") == PROBE and node.get("class") == "android.widget.Button":
            x, y, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
            result[node.get("text")] = (str((x + right) // 2), str((y + bottom) // 2))
    return result


def main():
    check(len(sys.argv) == 2 and re.fullmatch(r"emulator-\d+", sys.argv[1]),
          "Pass the disposable emulator serial")
    check(adb("emu", "avd", "name").splitlines()[0] in ("KZManaged35", "KZManaged37") and
          shell("getprop", "ro.kernel.qemu").strip() == "1", "Wrong AVD")
    check(PROBE in state("start"), "Open the locked probe")
    controls = buttons()
    for label in ("Direct handoff", "Link handoff", "Separate task", "Adjacent task"):
        check(label in controls, label + " button unavailable")
        previous = shell("logcat", "-d", "-v", "raw", "-s", "KZSpike:I", "*:S")
        shell("input", "tap", *controls[label])
        check("BlockedAppActivity" in state(label), "Expected the Android blocked-app dialog")
        if label == "Direct handoff":
            for key in ("HOME", "APP_SWITCH"):
                shell("input", "keyevent", key)
                state("dialog " + key)
            shell("input", "swipe", "200", "0", "200", "800", "250")
            state("dialog shade")
        shell("input", "keyevent", "BACK")
        check(PROBE in state("return"), "Probe lost focus after " + label)
        log = shell("logcat", "-d", "-v", "raw", "-s", "KZSpike:I", "*:S")
        launches = re.findall(r"^launch \d+ lock=1$", log, re.MULTILINE)
        check(launches and launches[-1] not in previous, "Missing locked launch for " + label)
        check("resume " not in log.rsplit(launches[-1], 1)[1], "Fixture resumed during " + label)
    for key in ("HOME", "APP_SWITCH", "ASSIST", "BACK"):
        shell("input", "keyevent", key)
        check(PROBE in state(key), "Probe lost focus after " + key)
    shell("input", "swipe", "200", "0", "200", "800", "250")
    check(PROBE in state("shade"), "Probe lost focus after shade")
    home = shell("cmd", "package", "resolve-activity", "--brief", "-a",
                 "android.intent.action.MAIN", "-c", "android.intent.category.HOME")
    check(PROBE in home, "Managed Home did not resolve to the probe")


if __name__ == "__main__":
    main()
