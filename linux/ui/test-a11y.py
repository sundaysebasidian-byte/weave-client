"""Real AT-SPI accessibility acceptance of the private synthetic GTK app."""
import subprocess
import base64
import os
import stat
from pathlib import Path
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

def dialog_window(title):
    result = subprocess.run(["xdotool","search","--onlyvisible","--name","^"+title+"$"],
                            capture_output=True,text=True)
    windows = result.stdout.splitlines()
    return windows[0] if len(windows) == 1 else None

def dialog_nodes(title):
    desktop=pyatspi.Registry.getDesktop(0)
    for app in desktop:
        for node in walk(app):
            if node.name==title and node.getRole() in (pyatspi.ROLE_FRAME,pyatspi.ROLE_DIALOG,pyatspi.ROLE_WINDOW):
                return list(walk(node))
    return []

def dialog_dump(title):
    window=dialog_window(title)
    if window is not None:
        capture=subprocess.run(["import","-window",window,"-resize","900x700","-strip","-quality","78","jpeg:-"],capture_output=True)
        if capture.returncode==0 and capture.stdout:
            print("WEAVE_CHOOSER_FAILURE_SCREEN_BEGIN")
            print(base64.b64encode(capture.stdout).decode("ascii"))
            print("WEAVE_CHOOSER_FAILURE_SCREEN_END")
    for node in dialog_nodes(title):
        try:
            if showing(node):
                value=""
                if state(node,pyatspi.STATE_EDITABLE):
                    text_interface=node.queryText()
                    value=text_interface.getText(0,text_interface.characterCount)
                print("CHOOSER",node.getRoleName(),repr(node.name),
                      "focused=",state(node,pyatspi.STATE_FOCUSED),
                      "sensitive=",state(node,pyatspi.STATE_SENSITIVE),"editable=",repr(value))
        except Exception:
            pass

def chooser_button(title, label):
    for node in dialog_nodes(title):
        if (node.name or "").replace("_","")==label and showing(node) and state(node,pyatspi.STATE_SENSITIVE) and node.getRole()==pyatspi.ROLE_PUSH_BUTTON:
            return node
    return None

def file_row(title,name):
    # Real native table row, not a coordinate derived from a nested cell.
    for node in dialog_nodes(title):
        actual=node.name or ""
        if node.getRole()==pyatspi.ROLE_TABLE_ROW and showing(node) and actual.startswith(name+" "):
            return node
    return None

def selected_row(title,name):
    row=file_row(title,name)
    if row is None:
        return None
    if state(row,pyatspi.STATE_SELECTED):
        return row
    try:
        selection=row.parent.querySelection()
        for i in range(selection.nSelectedChildren):
            selected=selection.getSelectedChild(i)
            if selected is not None and (selected.name or "").startswith(name+" "):
                return row
    except Exception:
        pass
    return None

def select_actual_row(title,name,dialog):
    row=wait_for(lambda:file_row(title,name),"actual named local file row")
    # GTK's actual selection interface if provided, otherwise native focused
    # file-list keyboard navigation. Require actual accessible selection of
    # the exact target before invoking the real acceptance action.
    try:
        row.parent.querySelection().selectChild(row.getIndexInParent())
    except Exception:
        pass
    time.sleep(0.15)
    if selected_row(title,name) is None:
        key(dialog,"Home")
        time.sleep(0.15)
        for _ in range(12):
            if selected_row(title,name) is not None:
                break
            key(dialog,"Down")
            time.sleep(0.12)
    selected=wait_for(lambda:selected_row(title,name),"actual exact file row selected")
    print("WEAVE_ATSPI_CHOOSER_ROW_OK",title,selected.getRoleName())
    return selected

def choose_path(button_name, title, path):
    # The isolated HOME is the only fixture directory. Use the actual
    # file row in the initial local directory. No synthetic chooser
    # callback or assumption about the location-entry activation behavior.
    assert path.parent == Path(os.environ["HOME"])
    activate(button_name)
    dialog=wait_for(lambda:dialog_window(title),"actual native file chooser "+title)
    try:
        if title=="选择本地标签文件":
            select_actual_row(title,path.name,dialog)
            label="预览文件"
        else:
            assert path.name=="weave-local-labels.txt", "expected displayed default fresh file name"
            label="保存新文件"
        accept=wait_for(lambda:chooser_button(title,label),"actual native chooser accept button")
        action=accept.queryAction()
        assert action.nActions>0 and action.doAction(0)
        wait_for(lambda:dialog_window(title) is None,"native chooser accepted selected local file",12)
    except Exception:
        dialog_dump(title)
        raise

def file_journey(work):
    home=Path(os.environ["HOME"])
    assert home.parent==work and home.name=="home"
    source=home/"labels input.txt"
    output=home/"weave-local-labels.txt"
    invalid=home/"invalid labels.txt"
    source.write_bytes(b"\xef\xbb\xbfWEAVE_LOCAL_LABELS_V1\r\nAlpha\r\nalpha\r\nBeta\r\n")
    invalid.write_text("WEAVE_LOCAL_LABELS_V1\nNew\nhttps://example.invalid\n", encoding="utf-8")
    catalog = Path(os.environ["XDG_CONFIG_HOME"])/"weave-linux-prototype"/"catalog-data"/"catalog"
    assert not catalog.exists(), "fixture starts empty"
    choose_path("选择标签文件", "选择本地标签文件", source)
    wait_for(lambda: match("将新增 2 项，跳过 1 项；尚未保存。"), "file review counts")
    for row in ("新增：Alpha","文件内重复：alpha","新增：Beta"):
        wait_for(lambda: match(row), "actual visible review row " + row)
    assert not catalog.exists(), "preview must not persist"
    expect_sensitive("确认保存", True)
    activate("确认保存")
    wait_for(lambda: match("已完整保存本地资料"), "confirmed durable local result")
    original=catalog.read_bytes()
    assert original == b"WEAVE_LOCAL_CATALOG_V1\n1002\n1000\tAlpha\n1001\tBeta\n"
    assert stat.S_IMODE(catalog.stat().st_mode)==0o600
    choose_path("导出新文件", "保存本地标签文件", output)
    wait_for(lambda: match("已保存本地标签文件；未覆盖原有文件。"), "actual file export confirmation")
    assert output.read_bytes()==b"WEAVE_LOCAL_LABELS_V1\nAlpha\nBeta\n"
    assert stat.S_IMODE(output.stat().st_mode)==0o600
    choose_path("选择标签文件", "选择本地标签文件", output)
    wait_for(lambda: match("将新增 0 项，跳过 2 项；尚未保存。"), "idempotent repeated import")
    for row in ("已存在：Alpha","已存在：Beta"):
        wait_for(lambda: match(row), "actual existing review row")
    expect_sensitive("确认保存",False)
    assert catalog.read_bytes()==original
    choose_path("选择标签文件", "选择本地标签文件", invalid)
    wait_for(lambda: match("第 3 行：名称仅允许文字、数字和常见分隔符。未保存任何资料。"),
             "actual rejected source error with line, no private content")
    expect_sensitive("确认保存",False)
    assert catalog.read_bytes()==original
    activate("选择标签文件")
    dialog=wait_for(lambda:dialog_window("选择本地标签文件"),"actual chooser for cancel")
    key(dialog,"Escape")
    time.sleep(0.3)
    if dialog_window("选择本地标签文件") is not None:
        cancel=wait_for(lambda:chooser_button("选择本地标签文件","取消"),"actual native cancel button")
        assert cancel.queryAction().doAction(0)
    wait_for(lambda:dialog_window("选择本地标签文件") is None,"actual chooser cancellation")
    wait_for(lambda:match("已取消文件选择；原资料未改变。"),"cancel feedback")
    assert catalog.read_bytes()==original
    print("WEAVE_ATSPI_LOCAL_FILE_OK actual-native-open-preview-confirm-export-reimport-reject-cancel private-data-and-mode")

def main(window,work):
    wait_for(root_window, "native accessibility window")
    nav_current("连接")
    wait_for(lambda: status_match("未连接"), "actual initial status text in status container")
    name = wait_for(lambda: match("选择演示项目", pyatspi.ROLE_COMBO_BOX), "named combo box")
    assert "不是实际订阅" in name.description
    expect_sensitive("核验选用模板 (Alt+J)",False)
    expect_sensitive("记住选用 (Alt+Y)",False)
    expect_sensitive("忘记选用 (Alt+G)",False)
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
    file_journey(work)
    key(window, "alt+5")
    nav_current("诊断")
    expect_sensitive("复制完整报告", True)
    assert match("选择本地配置 (Alt+O)",pyatspi.ROLE_PUSH_BUTTON) is None
    activate("管理本地配置 (Alt+6)")
    nav_current("本地配置")
    expect_sensitive("选择本地配置 (Alt+O)",True)
    expect_sensitive("查看已保存模板 (Alt+M)",True)
    assert match("复制完整报告",pyatspi.ROLE_PUSH_BUTTON) is None
    key(window, "alt+1")
    nav_current("连接")
    wait_for(lambda:status_match("未连接"),"demo state preserved across configuration navigation")
    expect_sensitive("核验选用模板 (Alt+J)",False)
    activate("打开本地配置 (Alt+6)")
    nav_current("本地配置")
    expect_sensitive("选择本地配置 (Alt+O)",True)
    print("WEAVE_ATSPI_CONFIGURATION_NAV_OK distinct-real-manager from-diagnostics-and-connection no-simulation-change")
    key(window, "alt+3")
    nav_current("设置")
    wait_for(lambda: match("外观主题", pyatspi.ROLE_COMBO_BOX), "named theme combo")
    expect_sensitive("收起到托盘", False)
    print("WEAVE_ATSPI_NATIVE_JOURNEY_OK native-keyboard-and-assistive-actions real-state-and-names")

if __name__ == "__main__":
    main(sys.argv[1],Path(sys.argv[2]))
