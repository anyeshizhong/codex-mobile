"""Optional end-to-end browser check using a synthetic camera and isolated Edge."""
from pathlib import Path
import subprocess
import tempfile
from playwright.sync_api import sync_playwright

JDK = Path(r"C:\Program Files (x86)\Android\openjdk\jdk-17.0.14\bin")
ROOT = Path(__file__).resolve().parents[1]
HARNESS = """
package local.suixing.codex;
import java.nio.file.*;
import java.util.concurrent.*;
public class Lab {
    public static void main(String[] args)throws Exception{
        CountDownLatch done=new CountDownLatch(1);
        try(CameraPage server=new CameraPage(Files.readAllBytes(Paths.get(args[0])),frame->{
            System.out.println(frame.length);
            done.countDown();
        })){
            server.enabled=true;
            System.out.println(server.url);
            if(!done.await(40,TimeUnit.SECONDS))throw new AssertionError("no frame");
        }
    }
}
"""


def main():
    with tempfile.TemporaryDirectory() as d:
        src=Path(d)/"Lab.java"
        src.write_text(HARNESS,encoding="utf-8")
        subprocess.run([JDK/"javac.exe","--release","8","-encoding","UTF-8","-d",d,src,
                        ROOT/"android/chat/CameraPage.java"],check=True)
        with subprocess.Popen([JDK/"java.exe","-cp",d,"local.suixing.codex.Lab",
                               ROOT/"android/res/raw/camera.html"],stdout=subprocess.PIPE,text=True) as lab:
            try:
                url=lab.stdout.readline().strip()
                assert url.startswith("http://127.0.0.1:")
                with sync_playwright() as p:
                    browser=p.chromium.launch(channel="msedge",headless=True,args=[
                        "--use-fake-device-for-media-stream","--use-fake-ui-for-media-stream"])
                    try:
                        tab=browser.new_page(viewport={"width":360,"height":600})
                        tab.set_default_timeout(10000)
                        tab.on("pageerror",lambda e:print(e))
                        tab.goto(url)
                        tab.locator("#start").click()
                        tab.locator("#capture:enabled").wait_for()
                        print("Synthetic preview",tab.locator("#info").inner_text())
                        tab.locator("#stop").click()
                        assert tab.locator("#capture").is_disabled()
                        tab.locator("#start").click()
                        with tab.expect_response(lambda r:r.url==url+"shot") as response:
                            tab.locator("#capture").click()
                        assert response.value.ok
                        assert lab.wait(timeout=5)==0
                        size=int(lab.stdout.readline())
                        assert 4<size<=1000000
                        print("Loopback shot received",size,"bytes")
                    finally:
                        browser.close()
            finally:
                if lab.poll() is None:
                    lab.terminate()


if __name__=="__main__":
    main()