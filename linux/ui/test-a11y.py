"""Real AT-SPI accessibility acceptance of the private synthetic GTK app."""
import subprocess
import sys
import time

import pyatspi

def state(node, key):
    return node.getState().contains(key)

def walk(node, depth=0):
    if depth > 20:
        return
    yield node
    try:
        n = min(node.childCount, 200)
        for index in range(n):
            child = node[index]
            if child is not None:
                yield from walk(child, depth + 1)
    except Exception:
        return

def root_window():
    desktop = pyatspi.Registry.getDesktop(0)
    for app in desktop:
        for node in walk(app):
            if node.name == "Weave Linux" and node.getRole() in (pyatspi.ROLE_FRAME, pyatspi.ROLE_WINDOW):
                return node
    return None

def nodes():
    root = root_window()
    return list(walk(root)) if root is not None else []

def showing(node):
    return state(node, pyatspi.STATE_SHOWING) and state(node, pyatspi.STATE_VISIBLE)

def match(name, role=None):
    for node in nodes():
        try:
            if node.name == name and showing(node) and (role is None or node.getRole() == role):
                return node
        except Exception:
            continue
    return None

def status_match(name):
    # GTK exposes a status container and its real visible label children.
    # Never confuse the title with an action button or a disconnected label.
    for group in nodes():
        if group.getRole() == pyatspi.ROLE_STATUS_BAR and showing(group):
            for node in walk(group):
                if (node.getRole() == pyatspi.ROLE_LABEL and node.name == name
                        and showing(node)):
                    return node
    return None

def dump():
    for node in nodes():
        try:
            if showing(node):
                print("AT-SPI", node.getRoleName(), repr(node.name), repr(node.description),
                      "sensitive=", state(node, pyatspi.STATE_SENSITIVE),
                      "focused=", state(node, pyatspi.STATE_FOCUSED))
        except Exception:
            pass

def wait_for(check, detail, limit=7):
    end = time.monotonic() + limit
    while time.monotonic() < end:
        try:
            result = check()
            if result is not None and result is not False:
                return result
        except Exception:
            pass
        time.sleep(0.08)
    dump()
    raise AssertionError(detail)

def button(name):
    return wait_for(lambda: match(name, pyatspi.ROLE_PUSH_BUTTON), f"visible button {name}")

def activate(name):
    b = button(name)
    assert state(b, pyatspi.STATE_SENSITIVE), name
    action = b.queryAction()
    assert action.nActions > 0, name
    index = next((i for i in range(action.nActions)
                  if action.getName(i).lower() in ("click", "press", "activate")), 0)
    assert action.doAction(index), name

def expect_sensitive(name, expected):
    wait_for(lambda: state(button(name), pyatspi.STATE_SENSITIVE) == expected,
             f"sensitivity {name}={expected}")

def key(window, shortcut):
    subprocess.run(["xdotool", "windowfocus", window], check=True)
    subprocess.run(["xdotool", "key", "--clearmodifiers", shortcut], check=True)

def nav_current(name):
    wait_for(lambda: button(name).description == "当前页面", f"accessible current navigation {name}")

def focused():
    current = []
    for node in nodes():
        if showing(node) and state(node, pyatspi.STATE_FOCUSED) and state(node, pyatspi.STATE_FOCUSABLE):
            current.append(node)
    return current[-1] if current else None

def main(window):
    wait_for(root_window, "native accessibility window")
    nav_current("连接")
    wait_for(lambda: status_match("未连接"), "actual initial status text in status container")
    name = wait_for(lambda: match("选择演示项目", pyatspi.ROLE_COMBO_BOX), "named combo box")
    assert "不是实际订阅" in name.description
    expect_sensitive("模拟启动", False)
    expect_sensitive("模拟停止", False)
    expect_sensitive("模拟核验通过", False)
    key(window, "alt+2")
    nav_current("演示项目")
    key(window, "Tab")
    f = wait_for(focused, "real keyboard focusable accessible node")
    assert f.name, "keyboard focus must have an accessible name"
    print("WEAVE_ATSPI_FOCUS_OK", f.getRoleName(), f.name)
    activate("选择 本地演示 A")
    nav_current("连接")
    expect_sensitive("模拟启动", True)
    for _ in range(24):
        f = focused()
        if f is not None and f.name == "模拟启动":
            break
        key(window,"Tab")
        time.sleep(0.06)
    f = focused()
    assert f is not None and f.name == "模拟启动", "actual Tab traversal could not reach start"
    key(window,"space")
    wait_for(lambda: status_match("演示就绪，等待核验"), "actual accessible ready status")
    expect_sensitive("模拟核验通过", True)
    activate("模拟核验失败")
    wait_for(lambda: status_match("演示核验未通过"), "actual accessible failure status")
    activate("模拟核验通过")
    verified = wait_for(lambda: status_match("演示核验通过"), "actual accessible verified demo status")
    print("WEAVE_ATSPI_STATE_OK", verified.getRoleName(), verified.name)
    activate("模拟停止")
    wait_for(lambda: status_match("未连接"), "actual accessible stopped status")
    expect_sensitive("模拟停止", False)
    key(window, "alt+4")
    nav_current("本地资料")
    entry = wait_for(lambda: match("本地展示名称"), "named local label entry")
    print("WEAVE_ATSPI_ENTRY_OK", entry.getRoleName(), entry.name)
    activate("导入与导出")
    editor = wait_for(lambda: match("本地标签导入文本"), "named local import editor")
    assert "预览不会保存" in editor.description
    print("WEAVE_ATSPI_IMPORT_OK", editor.getRoleName(), editor.name)
    key(window, "alt+5")
    nav_current("诊断")
    expect_sensitive("复制完整报告", True)
    key(window, "alt+3")
    nav_current("设置")
    wait_for(lambda: match("外观主题", pyatspi.ROLE_COMBO_BOX), "named theme combo")
    expect_sensitive("收起到托盘", False)
    print("WEAVE_ATSPI_NATIVE_JOURNEY_OK native-keyboard-and-assistive-actions real-state-and-names")

if __name__ == "__main__":
    main(sys.argv[1])
