using System.Diagnostics;

internal static class IsolatedChrome
{
    public static async Task<(int Exit, bool Nonce)> RenderAsync(string executable, int mixedPort, string url,
        string profile, string nonce, CancellationToken token)
    {
        var start = new ProcessStartInfo(executable)
        {
            UseShellExecute = false, CreateNoWindow = true, WindowStyle = ProcessWindowStyle.Hidden,
            RedirectStandardOutput = true, RedirectStandardError = true,
        };
        foreach (string arg in new[] { "--headless", "--dump-dom", "--no-first-run", "--no-default-browser-check",
            "--disable-background-networking", "--disable-sync", "--disable-extensions", "--disable-component-update",
            "--disable-default-apps", "--disable-breakpad", "--disable-crash-reporter", "--disable-gpu",
            "--disable-features=MediaRouter,OptimizationHints,Translate",
            "--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1", "--proxy-bypass-list=<-loopback>",
            $"--user-data-dir={profile}", $"--proxy-server=http://127.0.0.1:{mixedPort}", url })
            start.ArgumentList.Add(arg);
        using var browser = Process.Start(start) ?? throw new IOException("Isolated Chrome did not start.");
        var output = browser.StandardOutput.ReadToEndAsync(token);
        var errors = browser.StandardError.ReadToEndAsync(token);
        try
        {
            await browser.WaitForExitAsync(token).WaitAsync(TimeSpan.FromSeconds(25), token);
        }
        finally
        {
            if (!browser.HasExited)
            {
                browser.Kill(entireProcessTree: true); // Only the process started above, with a unique blank profile.
                await browser.WaitForExitAsync(CancellationToken.None).WaitAsync(TimeSpan.FromSeconds(5));
            }
        }
        string dom = await output.WaitAsync(TimeSpan.FromSeconds(5), token);
        _ = await errors.WaitAsync(TimeSpan.FromSeconds(5), token);
        return (browser.ExitCode, dom.Contains($">rendered:{nonce}</div>", StringComparison.Ordinal));
    }

    public static bool TryRemoveOwnedFixture(DirectoryInfo fixture)
    {
        string temp = Path.TrimEndingDirectorySeparator(Path.GetFullPath(Path.GetTempPath()));
        if (!string.Equals(Path.GetDirectoryName(fixture.FullName), temp, StringComparison.OrdinalIgnoreCase) ||
            !fixture.Name.StartsWith("Weave-BrowserPath-", StringComparison.Ordinal) ||
            string.Equals(fixture.FullName, temp, StringComparison.OrdinalIgnoreCase)) return false;
        for (int attempt = 0; attempt < 3; ++attempt)
        {
            try
            {
                fixture.Refresh();
                if (!fixture.Exists) return true;
                // Refuse reparse points instead of following anything outside this run's generated directory.
                var pending = new Stack<DirectoryInfo>(); pending.Push(fixture);
                while (pending.TryPop(out var dir))
                {
                    if ((dir.Attributes & FileAttributes.ReparsePoint) != 0) return false;
                    foreach (var child in dir.EnumerateFileSystemInfos())
                    {
                        if ((child.Attributes & FileAttributes.ReparsePoint) != 0) return false;
                        if (child is DirectoryInfo sub) pending.Push(sub);
                    }
                }
                Directory.Delete(fixture.FullName, recursive: true);
                return true;
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException) { Thread.Sleep(250); }
        }
        return false;
    }
}
