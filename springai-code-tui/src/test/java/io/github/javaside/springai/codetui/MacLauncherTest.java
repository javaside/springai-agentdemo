package io.github.javaside.springai.codetui;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs({OS.MAC, OS.LINUX})
class MacLauncherTest {
    @Test
    void onlyMacHotkeyNoiseIsFiltered(@TempDir Path home) throws Exception {
        Path bin = Files.createDirectory(home.resolve("bin"));
        Path launcher = Files.copy(Path.of("src/package/bin/code-tui"), bin.resolve("code-tui"));
        Path uname = Files.writeString(bin.resolve("uname"), "#!/bin/sh\necho Darwin\n");
        Path java = Files.writeString(bin.resolve("java"), """
                #!/bin/sh
                echo '2026-12-26 19:47:01.576 java[7614:25757903] AdjustToIronwoodHotKeyChange - CG (hotmod:0) HotKey : hotKey enabled = 1' >&2
                echo '错误：AdjustToIronwoodHotKeyChange 初始化失败' >&2
                printf 'fatal' >&2
                echo stdout
                exit 17
                """);
        assertTrue(uname.toFile().setExecutable(true));
        assertTrue(java.toFile().setExecutable(true));
        ProcessBuilder pb = new ProcessBuilder("/bin/sh", launcher.toString());
        pb.environment().clear();
        pb.environment().put("PATH", bin + ":/usr/bin:/bin");
        pb.environment().put("HOME", home.toString());
        Path err = home.resolve("err");
        Process p = pb.redirectError(err.toFile()).start();
        assertEquals(17, p.waitFor());
        assertEquals("stdout\n", new String(p.getInputStream().readAllBytes()));
        // 过滤进程在 JVM 退出、管道 EOF 后才会转发末尾无换行的错误。
        long deadline = System.nanoTime() + 2_000_000_000L;
        while (!Files.readString(err).endsWith("fatal") && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertEquals("错误：AdjustToIronwoodHotKeyChange 初始化失败\nfatal", Files.readString(err));
    }
}
