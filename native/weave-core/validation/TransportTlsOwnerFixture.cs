using System;
using System.IO;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Cryptography.X509Certificates;
using System.Threading;
using System.Threading.Tasks;

// QA-only fixed owned loopback fixture; no product transport or relay.
public static class TransportTlsOwnerFixture
{
    private static void Require(bool condition, string message)
    {
        if (!condition) throw new InvalidOperationException(message);
    }

    private static void Refused(Action action, bool range)
    {
        try { action(); }
        catch (ArgumentOutOfRangeException) when (range) { return; }
        catch (InvalidOperationException) when (!range) { return; }
        throw new InvalidOperationException("owner accepted forbidden operation");
    }

    public static void Run(int port, string rootFile, bool cancel, bool deadline)
    {
        RunAsync(port, rootFile, cancel, deadline).GetAwaiter().GetResult();
    }

    private static async Task RunAsync(int port, string rootFile, bool cancel, bool deadline)
    {
        using var root = X509Certificate2.CreateFromPem(File.ReadAllText(rootFile));
        using var budget = new CancellationTokenSource(TimeSpan.FromSeconds(8));
        var token = budget.Token;
        using var client = new TcpClient(AddressFamily.InterNetwork);
        await client.ConnectAsync(IPAddress.Loopback, port, token);
        var stream = new SslStream(client.GetStream(), false);
        BoundedTlsDuplex owner = null;
        try
        {
            await stream.AuthenticateAsClientAsync(TransportTlsFixture.Options("fixture.test", root), token);
            owner = new BoundedTlsDuplex(stream);
            Refused(() => owner.Read(0, token), true);
            Refused(() => owner.Read(BoundedTlsDuplex.MaxBlock + 1, token), true);
            Refused(() => owner.Write(Array.Empty<byte>(), token), true);
            Refused(() => owner.Write(new byte[BoundedTlsDuplex.MaxBlock + 1], token), true);
            using var operation = CancellationTokenSource.CreateLinkedTokenSource(token);
            var pending = owner.Read(BoundedTlsDuplex.MaxBlock, operation.Token);
            Require(!pending.IsCompleted, "owned read was not pending");
            Refused(() => owner.Read(1, token), false);

            if (cancel || deadline)
            {
                if (deadline) operation.CancelAfter(TimeSpan.FromMilliseconds(75));
                else _ = owner.Close();
                bool canceled = false;
                try { await pending.WaitAsync(token); }
                catch (OperationCanceledException) when (!token.IsCancellationRequested) { canceled = true; }
                Require(canceled && pending.IsCompleted, "pending read not retired");
                var close = owner.Close();
                Require(ReferenceEquals(close, owner.Close()), "different close task");
                Require(await close.WaitAsync(token), "close failed");
                Console.WriteLine(deadline ? "TLS_DUPLEX_OWNER_DEADLINE_GREEN" : "TLS_DUPLEX_OWNER_CANCEL_GREEN");
            }
            else
            {
                var payload = new byte[BoundedTlsDuplex.MaxBlock];
                for (int i = 0; i < payload.Length; i++) payload[i] = (byte)(i % 251);
                var write = owner.Write(payload, token);
                Array.Fill(payload, (byte)0); // Caller mutation after owned copy.
                Require(await write.WaitAsync(token) == BoundedTlsDuplex.MaxBlock, "write size");
                int count = 0;
                var part = await pending.WaitAsync(token);
                while (true)
                {
                    Require(part.Length > 0 && part.Length <= BoundedTlsDuplex.MaxBlock - count,
                        "unexpected read size");
                    foreach (byte value in part)
                        Require(value == (byte)(count++ % 251), "read data changed");
                    if (count == BoundedTlsDuplex.MaxBlock) break;
                    part = await owner.Read(BoundedTlsDuplex.MaxBlock - count, token).WaitAsync(token);
                }
                var close = owner.Close();
                Require(ReferenceEquals(close, owner.Close()), "different close task");
                Require(await close.WaitAsync(token), "close failed");
                Console.WriteLine("TLS_DUPLEX_OWNER_COPY_GREEN bytes=" + count);
            }
            Refused(() => owner.Read(1, token), false);
            Refused(() => owner.Write(new byte[1], token), false);
        }
        finally
        {
            if (owner == null)
                stream.Dispose();
            else
                await owner.Close().WaitAsync(token);
        }
        Console.WriteLine("TLS_DUPLEX_OWNER_CASE_GREEN");
    }
}
