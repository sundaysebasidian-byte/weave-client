// Test-only core validation process: never opens a socket or enables TUN.
// The broker must terminate it when its authenticated connection is revoked.
if (!args.Contains("-t")) return 2;
var index = Array.IndexOf(args, "-d");
if (index < 0 || index + 1 >= args.Length) return 2;
var session = Path.GetFullPath(args[index + 1]);
var root = Directory.GetParent(session)?.FullName ?? throw new InvalidDataException();
if (!Path.GetFileName(root).StartsWith("weave-broker-session-", StringComparison.Ordinal)) return 2;
if (File.Exists(Path.Combine(root, "exit-after-validation.fixture"))) return 0;
// Readers treat existence of the marker as a synchronization barrier. Write and
// close on the same volume before publishing; no partial PID or writer-held handle.
var marker = Path.Combine(root, "probe.pid");
var staged = marker + "." + Environment.ProcessId.ToString(System.Globalization.CultureInfo.InvariantCulture) + ".pending";
File.WriteAllText(staged, Environment.ProcessId.ToString(System.Globalization.CultureInfo.InvariantCulture));
File.Move(staged, marker);
await Task.Delay(Timeout.Infinite);
return 0;
