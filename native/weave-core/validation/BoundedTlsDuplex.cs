using System;
using System.IO;
using System.Net.Security;
using System.Threading;
using System.Threading.Tasks;

// QA-only host stream owner; authentication is completed by the existing
// strictly configured SslStream client before this owner is constructed.
// No endpoint selection, DNS, listener, proxy, or FFI pointer ownership here.
internal sealed class BoundedTlsDuplex
{
    internal const int MaxBlock = 64 * 1024;
    private readonly SslStream stream;
    private readonly object gate = new object();
    private readonly CancellationTokenSource stop = new CancellationTokenSource();
    private TaskCompletionSource<byte[]> read;
    private TaskCompletionSource<int> write;
    private TaskCompletionSource<bool> close;
    private bool closing;
    private bool readEof;

    internal BoundedTlsDuplex(SslStream authenticated)
    {
        if (authenticated == null || !authenticated.IsAuthenticated ||
            !authenticated.IsEncrypted || !authenticated.IsSigned)
            throw new ArgumentException("authenticated protected stream required");
        stream = authenticated;
    }

    internal Task<byte[]> Read(int maxBytes, CancellationToken deadline)
    {
        if (maxBytes < 1 || maxBytes > MaxBlock)
            throw new ArgumentOutOfRangeException(nameof(maxBytes));
        TaskCompletionSource<byte[]> op;
        lock (gate)
        {
            if (closing || readEof || read != null)
                throw new InvalidOperationException("read unavailable");
            op = read = new TaskCompletionSource<byte[]>(TaskCreationOptions.RunContinuationsAsynchronously);
        }
        _ = ReadCore(op, maxBytes, deadline);
        return op.Task;
    }

    internal Task<int> Write(ReadOnlySpan<byte> input, CancellationToken deadline)
    {
        if (input.Length < 1 || input.Length > MaxBlock)
            throw new ArgumentOutOfRangeException(nameof(input));
        TaskCompletionSource<int> op;
        byte[] owned;
        lock (gate)
        {
            if (closing || write != null)
                throw new InvalidOperationException("write unavailable");
            owned = input.ToArray(); // No caller storage survives this method.
            op = write = new TaskCompletionSource<int>(TaskCreationOptions.RunContinuationsAsynchronously);
        }
        _ = WriteCore(op, owned, deadline);
        return op.Task;
    }

    private async Task ReadCore(TaskCompletionSource<byte[]> op, int length, CancellationToken deadline)
    {
        try
        {
            byte[] bytes = new byte[length];
            int n;
            using (var linked = CancellationTokenSource.CreateLinkedTokenSource(stop.Token, deadline))
                n = await stream.ReadAsync(bytes.AsMemory(), linked.Token).ConfigureAwait(false);
            lock (gate)
            {
                if (closing)
                    op.TrySetCanceled();
                else
                {
                    if (n == 0) readEof = true;
                    if (n != bytes.Length) Array.Resize(ref bytes, n);
                    op.TrySetResult(bytes);
                }
                read = null;
            }
        }
        catch (Exception error)
        {
            lock (gate)
            {
                closing = true;
                if (error is OperationCanceledException) op.TrySetCanceled();
                else op.TrySetException(error);
                read = null;
            }
            _ = Close();
        }
    }

    private async Task WriteCore(TaskCompletionSource<int> op, byte[] bytes, CancellationToken deadline)
    {
        try
        {
            using (var linked = CancellationTokenSource.CreateLinkedTokenSource(stop.Token, deadline))
                await stream.WriteAsync(bytes.AsMemory(), linked.Token).ConfigureAwait(false);
            lock (gate)
            {
                if (closing) op.TrySetCanceled();
                else op.TrySetResult(bytes.Length);
                write = null;
            }
        }
        catch (Exception error)
        {
            lock (gate)
            {
                closing = true;
                if (error is OperationCanceledException) op.TrySetCanceled();
                else op.TrySetException(error);
                write = null;
            }
            _ = Close();
        }
    }

    // Close returns the SAME task on repeats. If a caller's external deadline
    // expires, retain this owner and wait for retirement: never free a live
    // operation or claim disposal. Cancellation/drain are verified natively.
    internal Task<bool> Close()
    {
        Task pendingRead;
        Task pendingWrite;
        TaskCompletionSource<bool> done;
        lock (gate)
        {
            if (close != null) return close.Task;
            closing = true;
            done = close = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
            pendingRead = (Task)read?.Task ?? Task.CompletedTask;
            pendingWrite = (Task)write?.Task ?? Task.CompletedTask;
        }
        _ = DrainAndClose(done, pendingRead, pendingWrite);
        return done.Task;
    }

    private async Task DrainAndClose(TaskCompletionSource<bool> done, Task reader, Task writer)
    {
        try
        {
            stop.Cancel();
            try { await Task.WhenAll(reader, writer).ConfigureAwait(false); }
            catch (Exception) { /* Retired error/cancel is still drained. */ }
            stream.Dispose();
            stop.Dispose();
            done.TrySetResult(true);
        }
        catch (Exception error)
        {
            done.TrySetException(error);
        }
    }
}
