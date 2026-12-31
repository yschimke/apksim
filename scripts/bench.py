#!/usr/bin/env python3
"""Times launches: Enter to window, and Enter to first app frame.
Usage: bench.py RUNS APK [APK...] [--engine apksim|art] [--allow-native] [--translate-arm64] [--cold|--warm] [--mem] [--headless] [--load N[,N...]]

Cold launches start a JVM (APKSIM_STANDBY=0). Warm ones are handed to a standby (Standby.java), the normal case on a
Mac once anything has launched from this folder: each waits until the standby is ready, as it is when launches are
seconds apart. Both are measured unless --cold or --warm is given.

--mem also reports memory: each launch then runs headless with a control port and, 5 s after its first frame, reads
`stats` footprintMb (the physical footprint, as `footprint PID` shows it) before quitting; with warm launches, the
standby's footprint too. With --engine art on a Mac, warm launches need --headless, or APKSIM_ART_WINDOW_STANDBY=1
for a window; otherwise a window measures cold ones. On Windows, where every launch is cold, the benchmark
starts the jar directly so a waiting PowerShell process is not needed per launch.
--allow-native opts into native code for a trusted ART APK. Host JNI has unrestricted access and drops --no-network.
Add --translate-arm64 to force ARM64 interpretation and keep --no-network. Any failed launch makes the benchmark exit nonzero.

--load N[,N...] also times launches on a busy machine: N processes each spinning on a core while the launch runs (N a
number, `cores` or `2x` for twice the cores), so the answer does not depend on what else the Mac happens to be doing.
Each round takes one quiet launch and one for each N, in turn, so a loaded figure always has a quiet one from the same
minute beside it; the standby for a loaded launch boots before the load starts, as one that waited for its launch has.
--load-qos background|utility|default starts the spinners at that QoS (default: default, what a build's compilers
and another session's JVMs run at; macOS only). --headless launches without a window."""
import os, re, socket, statistics, subprocess, sys, threading, time
root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
argv = sys.argv[1:]
cores = os.cpu_count() or 1


def option(name):
    """--name VALUE, taken out of argv; None when absent."""
    if name not in argv:
        return None
    i = argv.index(name)
    if i + 1 >= len(argv):
        sys.exit(f"{name} needs a value")
    value = argv[i + 1]
    del argv[i:i + 2]
    return value


def load_count(word):
    n = cores if word == "cores" else 2 * cores if word == "2x" else int(word) if word.isdigit() else 0
    if n < 1:
        sys.exit(f"--load {word}: a number of busy processes, `cores` or `2x`")
    return n


loads = [load_count(w) for w in (option("--load") or "").split(",") if w]
load_qos = option("--load-qos") or "default"
if load_qos not in ("default", "utility", "background"):
    sys.exit("--load-qos background|utility|default")
engine = option("--engine") or "apksim"
if engine not in ("apksim", "art"):
    sys.exit("--engine apksim|art")
native = "--allow-native" in argv
translate = "--translate-arm64" in argv
if native and engine != "art":
    sys.exit("--allow-native requires --engine art and a trusted APK")
if translate and not native:
    sys.exit("--translate-arm64 requires --allow-native")
if native and not translate and "--no-network" in argv:
    sys.exit("--allow-native cannot enforce --no-network")
if engine == "art":
    if "--headless" not in argv and "--mem" not in argv and (sys.platform != "linux" and os.environ.get("APKSIM_ART_WINDOW_STANDBY") != "1"):
        if "--warm" in argv:
            sys.exit("the art engine's standbys take headless launches here: add --headless")
        argv.append("--cold")
args = [a for a in argv if not a.startswith("--")]
headless = "--headless" in argv
if engine == "art" and os.name == "nt":
    argv.append("--cold")
modes = [m for m in ("cold", "warm") if "--" + m in argv] or ["cold", "warm"]
if len(args) < 2 or not args[0].isdigit() or int(args[0]) < 1:
    sys.exit("expected a positive run count and at least one APK")
runs = int(args[0])
launcher = os.path.join(root, "apksim")
client = os.path.join(root, "work", "runtime", "apksim-client")
mem = "--mem" in argv
launch_cmd = [launcher]
if engine == "art":
    if os.name == "nt":
        import art_jdk
        launch_cmd = art_jdk.windows_launcher(native, next((a for a in args[1:] if art_jdk.computes_natively(a)), None))
    launch_cmd += ["--engine", "art"]
if not native or translate:
    launch_cmd.append("--no-network")
if native:
    launch_cmd.append("--allow-native")
if translate:
    launch_cmd.append("--translate-arm64")


def ctl(port, cmd):
    with socket.create_connection(("127.0.0.1", port), timeout=10) as s:
        s.sendall((cmd + "\n").encode())
        return s.makefile().readline().strip()


def footprint_mb(pid):
    """A process's physical footprint (macOS `footprint`), or None."""
    out = subprocess.run(["footprint", str(pid)], capture_output=True, text=True).stdout
    m = re.search(r"Footprint: ([\d.]+) (MB|GB|KB)", out)
    return None if not m else float(m[1]) * {"KB": 1 / 1024, "MB": 1, "GB": 1024}[m[2]]


def launch_mem(apk, env):
    """One launch, held 5 s past its first frame: (window ms, first frame ms, footprint MB)."""
    p = subprocess.Popen(launch_cmd + ["--headless", "--control", "auto", apk], stderr=subprocess.PIPE,
                         stdout=subprocess.DEVNULL, text=True, env=env)
    marks = {}
    first_frame = threading.Event()

    def drain():
        # Read stderr for the whole launch: a pipe left full would block the app's logging, and `stats` or `quit` with it.
        for line in p.stderr:
            for key, pattern in (("port", r"control port (\d+)"), ("window", r"window-open\s+(\d+) ms"),
                                 ("frame", r"first-frame\s+(\d+) ms")):
                if key not in marks and (m := re.search(pattern, line)):
                    marks[key] = int(m[1])
            if "frame" in marks:
                first_frame.set()
        first_frame.set()  # the process ended without one

    reader = threading.Thread(target=drain, daemon=True)
    reader.start()
    fp = None
    try:
        first_frame.wait(120)
        if "port" in marks and "frame" in marks:
            time.sleep(5)
            fp = int(re.search(r"footprintMb=(-?\d+)", ctl(marks["port"], "stats"))[1])
            ctl(marks["port"], "quit")
            p.wait(10)
    except (OSError, subprocess.TimeoutExpired, TypeError):
        pass
    finally:
        if p.poll() is None:
            p.kill()
        p.wait()
        reader.join(5)
    if p.returncode or fp is None or fp < 0:
        return None, None, None
    return marks.get("window"), marks.get("frame"), fp


class Load:
    """N processes spinning, for the length of a `with`."""

    def __init__(self, n):
        self.n, self.procs = n, []

    def __enter__(self):
        cmd = [sys.executable, "-c", "while True: pass"]
        if load_qos != "default" and sys.platform == "darwin":
            cmd = ["taskpolicy", "-c", load_qos] + cmd
        self.procs = [subprocess.Popen(cmd, stdin=subprocess.DEVNULL) for _ in range(self.n)]
        if self.n:
            time.sleep(1.0)  # all of them started and spinning, the scheduler's view of them settled
        return self

    def __exit__(self, *exc):
        for p in self.procs:
            p.kill()
        for p in self.procs:
            p.wait()


# The standby's name (the launcher's FLAGS, or art_warm's for --engine art). Its key has the state folder in it.
flags = "n" if engine == "apksim" else "a" + ("n" if "--no-network" in launch_cmd else "") + ("c" if mem else "") + ("j" if native else "") + ("" if mem or "--headless" in argv else "d")
key = root + (":" + os.environ["APKSIM_HOME"] if os.environ.get("APKSIM_HOME") else "")


def standby_socket():
    return subprocess.run([client, "sock", key, flags], capture_output=True, text=True).stdout.strip()


def standby_ready(timeout=20):
    sock = standby_socket()

    def ready():
        # The ART engine's has its name before its JVM has started. Its log says when it waits.
        try:
            return os.path.exists(sock) and (engine != "art" or "standby: ready" in open(sock + ".log", errors="replace").read())
        except OSError:
            return False

    if not os.path.exists(sock):
        subprocess.run([launcher, "--spawn-standby", flags])
    end = time.time() + timeout
    while time.time() < end and not ready():
        time.sleep(0.05)
    time.sleep(0.3)
    return ready()


def launch(apk, mode, load):
    """One launch under `load` spinners: (window ms, first frame ms, footprint MB, standby MB), each None if unknown."""
    env = dict(os.environ)
    standby = None
    if mode == "cold":
        env["APKSIM_STANDBY"] = "0"
    elif engine == "art":
        env["APKSIM_STANDBY"] = "1"  # on Linux only launches that ask for one use it
    if mode == "warm" and not standby_ready():
        print("standby did not come up", file=sys.stderr)
        return None
    if mem and mode == "warm":
        sock = standby_socket()
        try:
            standby = footprint_mb(int(open(sock + ".pid").read().strip()))
        except (OSError, ValueError):
            pass
    with Load(load):
        env["APKSIM_T0"] = str(int(time.time() * 1000))
        if mem:
            w, f, fp = launch_mem(apk, env)
        else:
            cmd = launch_cmd + ["--exit-after-first-frame"] + (["--headless"] if headless else []) + [apk]
            p = subprocess.run(cmd, capture_output=True, text=True, env=env)
            if p.returncode:
                print(f"launch exited {p.returncode}: {p.stderr.strip()[-500:]}", file=sys.stderr)
                return None
            w = re.search(r"window-open\s+(\d+) ms", p.stderr)
            f = re.search(r"first-frame\s+(\d+) ms", p.stderr)
            w, f, fp = w and int(w[1]), f and int(f[1]), None
    return w, f, fp, standby


failed = False
for apk in args[1:]:
    for mode in modes:
        if mode == "warm" and not os.path.exists(client):
            failed = True
            print(f"{os.path.basename(apk):32} warm: no standby client (scripts/build-native.sh)")
            continue
        conditions = [0] + loads
        window, frame, fps, standbys = ({c: [] for c in conditions} for _ in range(4))
        for _ in range(runs):
            for load in conditions:
                got = launch(apk, mode, load)
                if got is None:
                    break
                w, f, fp, standby = got
                if fp is not None and fp >= 0: fps[load].append(fp)
                if standby is not None: standbys[load].append(standby)
                # Headless (--mem, --headless, and Linux, which has no window) has no window-open mark.
                if f is not None and (w is not None or mem or headless or sys.platform != "darwin"):
                    frame[load].append(f)
                    if w is not None: window[load].append(w)
                time.sleep(0.5)
        for load in conditions:
            name = f"{os.path.basename(apk):32} {mode}" + (f"  load {load:<3}" if loads else "")
            if len(frame[load]) != runs:
                failed = True
            if not frame[load]:
                print(name, "FAILED"); continue
            shown = f"window median {statistics.median(window[load]):5.0f} ms   " if window[load] else ""
            line = (f"{name}  {shown}first frame median "
                    f"{statistics.median(frame[load]):5.0f} ms   min {min(frame[load])}  max {max(frame[load])}  ({len(frame[load])}/{runs} ok)")
            if load and frame[0] and statistics.median(frame[0]):
                line += f"   {statistics.median(frame[load]) / statistics.median(frame[0]):.2f}x quiet"
            if fps[load]:
                line += f"   footprint median {statistics.median(fps[load]):.0f} MB"
            if standbys[load]:
                line += f"   standby {statistics.median(standbys[load]):.0f} MB"
            print(line)
sys.exit(int(failed))
