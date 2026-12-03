"""Summarise a DesktopInsets logcat capture into per-window profiles.

Usage:  python analyze_insets_log.py <logfile> [out.md]

It prints, for every window that appeared in the log: the window fit state, the
flags, the APIs the app called, whether its process read status_bar_height, the
insets the framework consumed, and how much space the app itself left above its
content (the "B" value), which is what the classification needs.
"""
import re
import sys
import collections

LOGCAT = re.compile(r"^\S+ \S+\s+\d+\s+\d+\s+\w\s+DesktopInsets:\s?(.*)$")
VIEW = re.compile(
    r"^(?P<cls>\S+)\[(?P<top>-?\d+)\.\.(?P<bottom>-?\d+)"
    r" fits=(?P<fits>\w+) pad=(?P<ptop>\d+)/(?P<pbot>\d+)"
    r" marg=(?P<mtop>-?\d+)/(?P<mbot>-?\d+)"
    r" lp=(?P<w>-?\d+)x(?P<h>-?\d+)\](?P<gone> GONE)?")
DIMEN = re.compile(r"^dimen: process=(?P<proc>\S+) id=(?P<id>\S+) type=(?P<type>\d+) "
                   r"data=(?P<data>\d+) mode=(?P<mode>-?\d+)")
API = re.compile(r"^api: (?P<call>.+?) process=(?P<proc>\S+?)(?: view=(?P<view>\S+))?$")


class Window:
    def __init__(self, title):
        self.title = title
        self.pkg = title.split("/")[0]
        self.decor = {}
        self.apis = []
        self.tree = []
        self.listener_bypass = False
        self.vri = {}

    # --- derived -----------------------------------------------------------
    def consumed_top(self):
        m = re.search(r"consumed=Insets\{[^}]*top=(-?\d+)", self.decor.get("raw", ""))
        return int(m.group(1)) if m else None

    def app_b(self):
        """Best guess of the space the app itself leaves above its content."""
        candidates = []
        for v in self.tree:
            if v["gone"] or v["bottom"] - v["top"] <= 0:
                continue
            if v["top"] > 120:
                continue
            candidates.append(max(v["mtop"], v["ptop"]))
        return max(candidates) if candidates else 0

    def band_heights(self):
        """Fixed height views that could be a decorative band (20..80 px)."""
        return sorted({v["bottom"] - v["top"] for v in self.tree
                       if 20 <= v["bottom"] - v["top"] <= 80})


def parse(path):
    windows = collections.OrderedDict()
    cur_tree = None
    proc_dimen = collections.defaultdict(set)
    proc_apis = collections.defaultdict(list)

    with open(path, "r", encoding="utf-8", errors="replace") as f:
        for line in f:
            m = LOGCAT.match(line.rstrip("\n"))
            if not m:
                continue
            msg = m.group(1)

            if msg.startswith("dimen: "):
                d = DIMEN.match(msg)
                if d:
                    proc_dimen[d.group("proc")].add(int(d.group("data")))
                continue
            if msg.startswith("api: "):
                a = API.match(msg)
                if a:
                    proc_apis[a.group("proc")].append(
                        (a.group("call"), a.group("view") or ""))
                continue

            if msg.startswith("VRI["):
                name = msg[4:msg.find("]")]
                w = windows.get(name)
                if w is None:
                    w = windows[name] = Window(name)
                w.vri["raw"] = msg
                continue

            idx = msg.find(" decor: ")
            if idx > 0:
                title = msg[:idx]
                w = windows.get(title)
                if w is None:
                    w = windows[title] = Window(title)
                w.decor["raw"] = msg[idx + len(" decor: "):]
                for key in ("decorFits", "fullscreen"):
                    mm = re.search(key + r"=(\w+)", msg)
                    if mm:
                        w.decor[key] = mm.group(1)
                continue

            idx = msg.find(" tree:")
            if idx > 0:
                title = msg[:idx]
                cur_tree = windows.setdefault(title, Window(title))
                cur_tree.tree = []
                continue

            if "caption inset dispatch replaced by an app listener" in msg:
                continue

            if cur_tree is not None:
                v = VIEW.match(msg.strip())
                if v:
                    cur_tree.tree.append({
                        "cls": v.group("cls"),
                        "top": int(v.group("top")),
                        "bottom": int(v.group("bottom")),
                        "fits": v.group("fits") == "true",
                        "ptop": int(v.group("ptop")),
                        "mtop": int(v.group("mtop")),
                        "w": int(v.group("w")),
                        "h": int(v.group("h")),
                        "gone": bool(v.group("gone")),
                    })
                    continue
                if msg.strip().startswith("..."):
                    continue
                cur_tree = None

    # attach process level data
    for w in windows.values():
        apis = proc_apis.get(w.pkg, [])
        w.apis = apis
        w.reads_resource = any(d > 0 for d in proc_dimen.get(w.pkg, set())) or (
            w.pkg in proc_dimen)
    return windows


def classify(w):
    calls = " ".join(c for c, _ in w.apis)
    listener_decor = any("setOnApplyWindowInsetsListener" in c and "DecorView" in (v or "")
                         for c, v in w.apis)
    listener_other = any("setOnApplyWindowInsetsListener" in c and "DecorView" not in (v or "")
                         for c, v in w.apis)
    e2e_api = "setDecorFitsSystemWindows(false" in calls
    fits_api = "setFitsSystemWindows(true" in calls
    b = w.app_b()
    if listener_decor:
        return "3 listener@DecorView"
    if w.reads_resource:
        return "1 reads status_bar_height"
    if listener_other:
        return "2 insets listener (content)"
    if e2e_api and b <= 2:
        return "4 window position only"
    if not w.apis and b >= 20:
        return "5 hardcoded offset"
    if fits_api:
        return "6 fitsSystemWindows view"
    if b > 2:
        return "7 self padding %d" % b
    return "? unknown"


def main():
    path = sys.argv[1]
    out = sys.argv[2] if len(sys.argv) > 2 else None
    windows = parse(path)

    rows = []
    for w in windows.values():
        if "+" not in w.title and "/" not in w.title:
            continue
        if not w.decor:
            continue
        m = re.search(r"consumed=Insets\{[^}]*top=(-?\d+)", w.decor.get("raw", ""))
        consumed = int(m.group(1)) if m else -1
        rows.append((w.pkg, w.title.split("/")[-1], w.decor.get("decorFits", "?"),
                     consumed, w.app_b(), "yes" if w.reads_resource else "no",
                     classify(w), w.title))

    rows.sort()
    header = ("pkg", "activity", "decorFits", "consumed", "B", "reads_sbh", "class")
    widths = [max(len(str(r[i])) for r in rows + [header]) if rows else len(h)
              for i, h in enumerate(header)]
    lines = ["  ".join(str(h).ljust(widths[i]) for i, h in enumerate(header)),
             "  ".join("-" * widths[i] for i in range(len(header)))]
    for r in rows:
        lines.append("  ".join(str(r[i]).ljust(widths[i]) for i in range(len(header))))
    report = "\n".join(lines)
    print(report)

    stats = collections.Counter(r[6].split()[0] for r in rows)
    print("\nclasses:", dict(stats))

    if out:
        with open(out, "w", encoding="utf-8") as f:
            f.write("# DesktopInsets log summary\n\n")
            f.write("windows: %d\n\n```\n%s\n```\n\n" % (len(rows), report))
            f.write("classes: `%s`\n" % dict(stats))


if __name__ == "__main__":
    main()
