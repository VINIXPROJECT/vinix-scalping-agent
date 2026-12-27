package com.marketai.autonomy;

import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;

/**
 * Keeps Windows from going to sleep while the app runs, so the agents and the evening stock scan are not cut off.
 * Locking the screen does not stop the app; sleep and hibernate do (a lid close, or a power plan that sleeps after a few minutes).
 * This starts a small PowerShell helper that asks Windows "do not sleep" every 30 seconds and exits by itself when the app is gone.
 * The screen may still turn off and lock. It cannot stop a manual Sleep, a closed laptop lid set to sleep, or a shutdown. Windows only; setting app.keep-awake=false turns it off.
 */
@Component
public class KeepAwake {
    private Process helper;
    private volatile String state = "off";

    public KeepAwake(@Value("${app.keep-awake:true}") boolean enabled) {
        if (!enabled) { state = "switched off"; return; }
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) { state = "not Windows: nothing to do"; return; }
        try {
            String encoded = Base64.getEncoder().encodeToString(script(ProcessHandle.current().pid()).getBytes(StandardCharsets.UTF_16LE));
            helper = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-EncodedCommand", encoded)
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            state = "on: Windows will not go to sleep while the app runs";
        } catch (Exception e) {
            state = "could not start: " + e.getMessage();
        }
    }

    /** Pure: the helper script. ES_CONTINUOUS | ES_SYSTEM_REQUIRED, repeated while the app's process exists. */
    static String script(long pid) {
        return "$sig='[DllImport(\"kernel32.dll\")] public static extern uint SetThreadExecutionState(uint f);'\n"
                + "Add-Type -MemberDefinition $sig -Name K -Namespace W\n"
                + "while (Get-Process -Id " + pid + " -ErrorAction SilentlyContinue) { [W.K]::SetThreadExecutionState(0x80000001) | Out-Null; Start-Sleep -Seconds 30 }\n";
    }

    public String state() { return state; }

    @PreDestroy
    public void stop() { if (helper != null) helper.destroy(); }
}
