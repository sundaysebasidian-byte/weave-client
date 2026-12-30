using Weave.Windows.Core;
using System.Diagnostics;
using System.Runtime.InteropServices.WindowsRuntime;
using Windows.Graphics.Imaging;
using Windows.Media.Capture;
using Windows.Media.Capture.Frames;
using Windows.Media.MediaProperties;

namespace Weave.Windows;

internal sealed class CameraQrScanner : IAsyncDisposable
{
    private readonly MediaCapture _capture = new();
    private readonly CameraFrameGate _frames = new();
    private MediaFrameReader? _reader;
    private bool _readerStartAttempted;
    private long _last;
    private long _lastDecode;
    public event Action<byte[], int, int>? Preview;
    public event Action<string>? Found;
    public async Task StartAsync(CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        await _capture.InitializeAsync(new MediaCaptureInitializationSettings
        {
            StreamingCaptureMode = StreamingCaptureMode.Video,
            MemoryPreference = MediaCaptureMemoryPreference.Cpu,
            SharingMode = MediaCaptureSharingMode.SharedReadOnly,
        }).AsTask(token);
        token.ThrowIfCancellationRequested();
        var source = _capture.FrameSources.Values.FirstOrDefault(item => item.Info.SourceKind == MediaFrameSourceKind.Color)
            ?? throw new InvalidOperationException(L.T("未找到可用摄像头，请改用二维码图片或链接"));
        // Own the returned reader even if cancellation won during creation;
        // never abandon a native resource returned by this in-flight operation.
        _reader = await _capture.CreateFrameReaderAsync(source, MediaEncodingSubtypes.Bgra8, new BitmapSize { Width = 640, Height = 480 });
        token.ThrowIfCancellationRequested();
        _reader.AcquisitionMode = MediaFrameReaderAcquisitionMode.Realtime;
        _reader.FrameArrived += FrameArrived;
        _readerStartAttempted = true;
        if (await _reader.StartAsync().AsTask(token) != MediaFrameReaderStartStatus.Success)
            throw new InvalidOperationException(L.T("摄像头启动失败，请检查 Windows 相机权限或改用图片"));
    }
    private void FrameArrived(MediaFrameReader sender, MediaFrameArrivedEventArgs args)
    {
        if (!_frames.TryEnter()) return;
        try
        {
            if (Stopwatch.GetElapsedTime(_last).TotalMilliseconds < 66) return;
            _last = Stopwatch.GetTimestamp();
            using var frame = sender.TryAcquireLatestFrame();
            var bitmap = frame?.VideoMediaFrame?.SoftwareBitmap;
            if (bitmap is null) return;
            using var converted = SoftwareBitmap.Convert(bitmap, BitmapPixelFormat.Bgra8, BitmapAlphaMode.Ignore);
            var bytes = new byte[checked(converted.PixelWidth * converted.PixelHeight * 4)];
            converted.CopyToBuffer(bytes.AsBuffer());
            if (!_frames.CanPublish) return;
            Preview?.Invoke(bytes, converted.PixelWidth, converted.PixelHeight);
            if (!_frames.CanPublish || Stopwatch.GetElapsedTime(_lastDecode).TotalMilliseconds < 250) return;
            _lastDecode = Stopwatch.GetTimestamp();
            var text = QrTransfer.Decode(bytes, converted.PixelWidth, converted.PixelHeight);
            if (text is not null && _frames.TryRetireForResult()) Found?.Invoke(text);
        }
        catch (Exception error) when (error is System.Runtime.InteropServices.COMException or ObjectDisposedException or InvalidOperationException) { }
        finally { _frames.Leave(); }
    }
    public async ValueTask DisposeAsync()
    {
        // Stop admission first; the current callback may still own its frame.
        // Even an exceptional native stop must attempt every owned cleanup.
        var drain = _frames.StopAndDrainAsync();
        var reader = _reader;
        _reader = null;
        try
        {
            if (reader is not null)
            {
                reader.FrameArrived -= FrameArrived;
                if (_readerStartAttempted) await reader.StopAsync();
            }
        }
        finally
        {
            await drain;
            try { reader?.Dispose(); }
            finally { _capture.Dispose(); }
        }
    }
}
