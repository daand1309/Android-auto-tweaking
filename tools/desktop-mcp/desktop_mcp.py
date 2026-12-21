"""Minimal desktop-control MCP server: screenshot, mouse, keyboard.

Install:  pip install "mcp[cli]<2" pyautogui pillow
          (mcp 2.x renamed FastMCP; this file is written for 1.x)
Run by OpenCode (see opencode.json), not by hand.

Needs an X11 session on Linux (pyautogui can't drive Wayland).
Typing assumes a US / US-International keyboard layout.

Safety: slam the mouse into a screen corner to stop the model; every
action after that is refused with a "stopped" message until you move the
mouse away again.
"""
import io
import os
import sys
import time

import pyautogui
from mcp.server.fastmcp import FastMCP, Image

pyautogui.FAILSAFE = True   # mouse in a corner = stop
pyautogui.PAUSE = 0.2       # small pause after every action

MAX_WIDTH = 1280            # screenshots scaled down to fit a local model's context
MAX_TEXT = 2000             # longest text type_text accepts
MAX_SCROLL = 25
BUTTONS = ("left", "right", "middle")
STOPPED = ("STOPPED: the user moved the mouse into a screen corner (emergency stop). "
           "Do not try again. Tell the user what you were doing and wait for them.")

mcp = FastMCP("desktop")


def log(msg: str) -> None:
    # stdout is the MCP channel - never print there.
    print(time.strftime("%H:%M:%S"), msg, file=sys.stderr, flush=True)


def wayland() -> bool:
    return (os.environ.get("XDG_SESSION_TYPE") == "wayland"
            or ("WAYLAND_DISPLAY" in os.environ and os.environ.get("XDG_SESSION_TYPE") != "x11"))


def shot_size() -> tuple[int, int, float]:
    """(width, height, scale) of the image the model sees. Based on the
    logical screen size, so HiDPI screenshots map back correctly."""
    w, h = pyautogui.size()
    s = min(1.0, MAX_WIDTH / w)
    return round(w * s), round(h * s), s


def to_screen(x: int, y: int) -> tuple[int, int]:
    """Screenshot pixels -> real screen pixels. Raises ValueError if off-image."""
    sw, sh, s = shot_size()
    if not (0 <= x < sw and 0 <= y < sh):
        raise ValueError(f"({x}, {y}) is outside the screenshot (0..{sw - 1}, 0..{sh - 1})")
    w, h = pyautogui.size()
    rx = min(w - 1, round(x / s))
    ry = min(h - 1, round(y / s))
    # Landing exactly on a corner would trip the emergency stop on the next action.
    rx = min(max(rx, 1), w - 2)
    ry = min(max(ry, 1), h - 2)
    return rx, ry


def guarded(fn):
    """Turn the emergency stop and bad arguments into clear tool answers."""
    import functools

    @functools.wraps(fn)
    def run(*args, **kwargs):
        try:
            if pyautogui.FAILSAFE and tuple(pyautogui.position()) in pyautogui.FAILSAFE_POINTS:
                log(f"refused {fn.__name__}: emergency stop")
                return STOPPED
            out = fn(*args, **kwargs)
            log(f"{fn.__name__}: {out if isinstance(out, str) else 'image'}")
            return out
        except pyautogui.FailSafeException:
            log(f"{fn.__name__}: emergency stop")
            return STOPPED
        except ValueError as e:
            log(f"{fn.__name__} refused: {e}")
            return f"Refused, nothing done: {e}"
    return run


@mcp.tool()
@guarded
def screenshot():
    """Take a screenshot of the whole screen. Call it before every click so
    you know where things are, and after every action to check it worked.
    Coordinates for the other tools are pixels in THIS image."""
    if wayland():
        raise ValueError("this is a Wayland session; screenshots and input need X11. "
                         "Ask the user to log in to an X11 session.")
    sw, sh, _ = shot_size()
    img = pyautogui.screenshot()
    if img.size != (sw, sh):
        img = img.resize((sw, sh))
    buf = io.BytesIO()
    img.convert("RGB").save(buf, format="PNG")
    return Image(data=buf.getvalue(), format="png")


@mcp.tool()
@guarded
def screen_size() -> str:
    """Width x height of the screenshot image in pixels."""
    sw, sh, _ = shot_size()
    return f"{sw}x{sh}"


@mcp.tool()
@guarded
def click(x: int, y: int, button: str = "left", clicks: int = 1) -> str:
    """Click at (x, y) in screenshot pixels. button: left, right or middle.
    clicks: 1 = click, 2 = double-click, 3 = triple-click."""
    if button not in BUTTONS:
        raise ValueError(f"button must be one of {BUTTONS}")
    if not 1 <= clicks <= 3:
        raise ValueError("clicks must be 1, 2 or 3")
    pyautogui.click(*to_screen(x, y), clicks=clicks, interval=0.1, button=button)
    return f"clicked {button} x{clicks} at {x},{y}"


@mcp.tool()
@guarded
def move_mouse(x: int, y: int) -> str:
    """Move the mouse to (x, y) in screenshot pixels without clicking (hover)."""
    pyautogui.moveTo(*to_screen(x, y), duration=0.2)
    return f"moved to {x},{y}"


@mcp.tool()
@guarded
def drag(x1: int, y1: int, x2: int, y2: int) -> str:
    """Drag with the left button from (x1, y1) to (x2, y2), screenshot pixels."""
    start, end = to_screen(x1, y1), to_screen(x2, y2)
    pyautogui.moveTo(*start, duration=0.1)
    pyautogui.dragTo(*end, duration=0.5, button="left")
    return f"dragged {x1},{y1} -> {x2},{y2}"


@mcp.tool()
@guarded
def scroll(amount: int, x: int | None = None, y: int | None = None) -> str:
    """Scroll the mouse wheel. Positive = up, negative = down (-25..25 steps).
    Give x and y to scroll over a particular spot; otherwise where the mouse is."""
    if amount == 0 or abs(amount) > MAX_SCROLL:
        raise ValueError(f"amount must be between -{MAX_SCROLL} and {MAX_SCROLL}, not 0")
    if (x is None) != (y is None):
        raise ValueError("give both x and y, or neither")
    if x is not None:
        pyautogui.moveTo(*to_screen(x, y), duration=0.1)
    pyautogui.scroll(amount)
    return f"scrolled {amount}"


@mcp.tool()
@guarded
def type_text(text: str) -> str:
    """Type text into whatever has keyboard focus (click the field first).
    "\\n" presses Enter and "\\t" presses Tab. Only characters on a US
    keyboard can be typed: letters with accents (é, ë), other scripts and
    emoji are refused, and then nothing is typed."""
    if not text:
        raise ValueError("text is empty")
    if len(text) > MAX_TEXT:
        raise ValueError(f"text is longer than {MAX_TEXT} characters; type it in parts")
    bad = sorted({c for c in text if c not in pyautogui.KEYBOARD_KEYS})
    if bad:
        raise ValueError(f"these characters can't be typed: {bad!r}")
    pyautogui.write(text, interval=0.02)
    return f"typed {len(text)} characters"


@mcp.tool()
@guarded
def press_keys(keys: list[str]) -> str:
    """Press one key or a shortcut, all held together then released.
    One key: ["enter"]. Shortcut: ["ctrl", "c"], ["ctrl", "shift", "t"].
    Names: enter, tab, esc, backspace, delete, space, up, down, left, right,
    home, end, pageup, pagedown, ctrl, alt, shift, win, f1..f12, a..z, 0..9."""
    if not keys or len(keys) > 4:
        raise ValueError("give 1 to 4 key names")
    keys = [k.lower() for k in keys]
    bad = [k for k in keys if k not in pyautogui.KEYBOARD_KEYS]
    if bad:
        raise ValueError(f"unknown key name(s): {bad}")
    pyautogui.hotkey(*keys)
    return f"pressed {'+'.join(keys)}"


if __name__ == "__main__":
    if wayland():
        log("warning: Wayland session - pyautogui needs X11; tools will refuse")
    log("desktop MCP server started")
    mcp.run()
