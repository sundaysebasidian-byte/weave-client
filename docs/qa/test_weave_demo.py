"""Public demo release smoke: python docs/qa/test_weave_demo.py [screenshot directory].
Requires Playwright+Chromium; optionally set CHROMIUM_EXECUTABLE to an existing browser.
Serves exactly docs/demo under the published GitHub project-site path, without external calls.
"""
import functools
import os
import sys
import threading
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from playwright.sync_api import sync_playwright, expect

REPO = Path(__file__).resolve().parents[2]
PREFIX = "/weave-client/demo/"
class LocalHandler(SimpleHTTPRequestHandler):
    def do_GET(self):
        if not self.path.startswith(PREFIX):
            self.send_error(404)
            return
        self.path = self.path[len(PREFIX)-1:]
        super().do_GET()
    def log_message(self, *args): pass

def main():
    handler = functools.partial(LocalHandler, directory=REPO/"docs/demo")
    server = ThreadingHTTPServer(("127.0.0.1", 0), handler)
    worker = threading.Thread(target=server.serve_forever, daemon=True)
    worker.start()
    try:
        url = f"http://127.0.0.1:{server.server_port}{PREFIX}"
        screenshots = Path(sys.argv[1]) if len(sys.argv)>1 else None
        if screenshots: screenshots.mkdir(parents=True, exist_ok=True)
        with sync_playwright() as p:
            browser=p.chromium.launch(executable_path=os.getenv("CHROMIUM_EXECUTABLE"), headless=True)
            for width,height,locale,color in [(1280,860,"zh-CN","light"),(390,844,"en-US","dark"),(320,720,"zh-CN","dark")]:
                ctx=browser.new_context(viewport={"width":width,"height":height},locale=locale,color_scheme=color,reduced_motion="reduce")
                page=ctx.new_page()
                page.clock.install()
                failures=[]; requests=[]
                page.on("pageerror",lambda e: failures.append(str(e)))
                page.on("console",lambda m: failures.append(m.text) if m.type=="error" else None)
                page.on("request",lambda r: requests.append(r.url))
                assert page.goto(url).ok
                def click(id):page.locator("#"+id).click()
                def shot(name):
                    if screenshots:page.screenshot(path=screenshots/f"{width}-{locale}-{name}.png",full_page=True)
                def state(z,e):expect(page.locator("#viewTitle")).to_have_text(z if locale.startswith("zh") else e)
                state("未连接","Disconnected")
                needs_tunnel = "先连接" if locale.startswith("zh") else "Connect first"
                ready = "未检测" if locale.startswith("zh") else "Not checked"
                assert page.locator("html").get_attribute("data-mode")==color
                assert page.evaluate("document.documentElement.scrollWidth<=innerWidth")
                assert page.locator("#badge").evaluate("node => node.getClientRects().length === 1 && node.clientHeight < 20")
                page.keyboard.press("Tab");expect(page.locator("#skip")).to_be_focused()
                click("pick");expect(page.locator("#n0")).to_be_focused()
                page.keyboard.press("Escape");expect(page.locator("#pick")).to_be_focused()
                click("pick");click("n1");expect(page.locator("#pick")).to_be_focused()
                click("v1");click("run");expect(page.get_by_text(needs_tunnel,exact=True)).to_have_count(4)
                expect(page.locator("#run")).to_be_focused()
                click("v0")
                # Same tick: the view changes while the connect timer is still pending.
                page.evaluate("() => { const click = id => document.getElementById(id).click(); click('power'); click('v1'); document.getElementById('run').focus(); click('run'); }")
                assert page.get_by_text(needs_tunnel,exact=True).count()==4
                page.clock.run_for(600)
                expect(page.get_by_text(ready,exact=True)).to_have_count(4)
                expect(page.locator("#run")).to_be_focused()
                click("v0");click("power")
                page.evaluate("() => { document.getElementById('power').click(); document.getElementById('power').click(); }")
                page.clock.run_for(650);state("未连接","Disconnected")
                click("power");page.clock.run_for(600);state("已连接","Connected");expect(page.locator("#power")).to_be_focused();assert "54" in page.locator(".metrics").inner_text()
                shot("connected");click("s1");assert "162" in page.locator(".metrics").inner_text()
                click("v1");page.locator("#run").focus();page.keyboard.press("Enter")
                expect(page.locator("#run")).to_be_focused()
                expect(page.locator("#run")).to_have_attribute("aria-disabled","true")
                page.keyboard.press("Enter")
                page.clock.run_for(500)
                expect(page.locator("#run")).to_be_focused()
                expect(page.get_by_text("超时" if locale.startswith("zh") else "Timed out",exact=True)).to_be_visible()
                assert page.locator("#recent li",has_text="示例检测已完成" if locale.startswith("zh") else "Demo checks complete").count()==1
                shot("checks")
                click("run");page.locator("#reset").focus();page.clock.run_for(500);expect(page.locator("#reset")).to_be_focused()
                click("s0");click("run");page.clock.run_for(500)
                expect(page.locator(".check dd").nth(2)).to_have_text("成功" if locale.startswith("zh") else "Resolved")
                click("s2");expect(page.get_by_text(ready,exact=True)).to_have_count(4)
                click("run");page.clock.run_for(500);expect(page.locator(".check dd").first).to_have_text("无网络" if locale.startswith("zh") else "Offline")
                assert page.locator(".check dd").nth(2).inner_text()==("不可用" if locale.startswith("zh") else "Unavailable")
                click("v0");state("连接中断","Connection lost");click("power");state("连接中断","Connection lost")
                click("s0");click("v1");click("run");expect(page.get_by_text(needs_tunnel,exact=True)).to_have_count(4)
                click("v2");expect(page.locator(".chart")).to_be_visible()
                assert page.locator("#screen li").count()>=5
                assert int(page.locator(".spark span").last.inner_text().split()[-2]) > 0
                shot("history");click("lang");expect(page.locator("html")).to_have_attribute("lang","en" if locale.startswith("zh") else "zh-CN")
                click("theme");expect(page.locator("html")).to_have_attribute("data-mode","light" if color=="dark" else "dark")
                click("reset");expect(page.locator("#recent .empty")).to_be_visible();click("s2");click("v1");click("run");click("reset")
                page.clock.run_for(550);expect(page.locator("#recent .empty")).to_be_visible()
                assert page.evaluate("document.documentElement.scrollWidth<=innerWidth")
                assets=[u.removeprefix(url) for u in requests]
                assert set(assets)<= {"","style.css","demo.js","weave-icon.png"},assets
                assert {"","style.css","demo.js","weave-icon.png"}<=set(assets),assets
                assert not failures,failures
                print(f"{width}x{height} {locale} {color}: pass (keyboard, timers, data, themes, responsive, four local assets)")
                ctx.close()
            browser.close()
    finally:
        server.shutdown();server.server_close();worker.join()

if __name__=="__main__":main()
