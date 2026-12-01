using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Windows.Media;

namespace TargetPC.Services;

public class AudioRecorderService
{
    [DllImport("winmm.dll", CharSet = CharSet.Unicode)]
    private static extern int mciSendString(string command, StringBuilder? buffer, int bufferSize, IntPtr hwndCallback);

    private readonly MediaPlayer _player = new();
    private bool _isRecording;
    private bool _isPlaying;
    private string? _recordingPath;
    private string? _currentPlaybackPath;
    private double _playbackSpeed = 1.0;
    private DateTime _recordStartUtc;

    public bool IsRecording => _isRecording;
    public bool IsPlaying => _isPlaying;
    public double PlaybackSpeed => _playbackSpeed;
    public string? CurrentPlaybackPath => _currentPlaybackPath;
    public event Action? PlaybackEnded;

    public AudioRecorderService()
    {
        _player.MediaEnded += (_, _) =>
        {
            _isPlaying = false;
            PlaybackEnded?.Invoke();
        };
        _player.MediaFailed += (_, _) =>
        {
            _isPlaying = false;
            PlaybackEnded?.Invoke();
        };
    }

    public bool StartRecording(string outputWavPath, out string? errorMessage)
    {
        errorMessage = null;
        if (_isRecording) return false;

        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(outputWavPath)!);
            if (File.Exists(outputWavPath)) File.Delete(outputWavPath);

            mciSendString("close targetrec", null, 0, IntPtr.Zero);
            int openRes = mciSendString("open new Type waveaudio Alias targetrec", null, 0, IntPtr.Zero);
            if (openRes != 0)
            {
                errorMessage = $"Could not access microphone (MCI error {openRes}).";
                return false;
            }

            mciSendString("set targetrec time format ms bitspersample 16 channels 1 samplespersec 16000 bytespersec 32000 alignment 2", null, 0, IntPtr.Zero);
            int recRes = mciSendString("record targetrec", null, 0, IntPtr.Zero);
            if (recRes != 0)
            {
                mciSendString("close targetrec", null, 0, IntPtr.Zero);
                errorMessage = $"Could not start recording (MCI error {recRes}).";
                return false;
            }

            _recordingPath = outputWavPath;
            _recordStartUtc = DateTime.UtcNow;
            _isRecording = true;
            return true;
        }
        catch (Exception ex)
        {
            errorMessage = ex.Message;
            return false;
        }
    }

    public (string? FilePath, long DurationMs) StopAndSaveRecording()
    {
        if (!_isRecording || _recordingPath == null) return (null, 0);

        _isRecording = false;
        var durationMs = Math.Max(1000L, (long)(DateTime.UtcNow - _recordStartUtc).TotalMilliseconds);
        try
        {
            mciSendString("stop targetrec", null, 0, IntPtr.Zero);
            mciSendString($"save targetrec \"{_recordingPath}\"", null, 0, IntPtr.Zero);
            mciSendString("close targetrec", null, 0, IntPtr.Zero);
        }
        catch
        {
        }

        if (File.Exists(_recordingPath) && new FileInfo(_recordingPath).Length > 44)
        {
            var path = _recordingPath;
            _recordingPath = null;
            return (path, durationMs);
        }

        _recordingPath = null;
        return (null, 0);
    }

    public void CancelRecording()
    {
        if (!_isRecording) return;
        _isRecording = false;
        try
        {
            mciSendString("stop targetrec", null, 0, IntPtr.Zero);
            mciSendString("close targetrec", null, 0, IntPtr.Zero);
            if (_recordingPath != null && File.Exists(_recordingPath))
                File.Delete(_recordingPath);
        }
        catch
        {
        }
        _recordingPath = null;
    }

    public bool TogglePlayAudio(string filePath)
    {
        if (!File.Exists(filePath)) return false;
        if (_isPlaying && string.Equals(_currentPlaybackPath, filePath, StringComparison.OrdinalIgnoreCase))
        {
            _player.Pause();
            _isPlaying = false;
            return false;
        }
        if (!string.Equals(_currentPlaybackPath, filePath, StringComparison.OrdinalIgnoreCase))
        {
            _player.Stop();
            _player.Open(new Uri(filePath, UriKind.Absolute));
            _currentPlaybackPath = filePath;
        }
        _player.SpeedRatio = _playbackSpeed;
        _player.Play();
        _isPlaying = true;
        return true;
    }

    public void PlayAudio(string filePath)
    {
        if (!File.Exists(filePath)) return;
        _player.Stop();
        _player.Open(new Uri(filePath, UriKind.Absolute));
        _currentPlaybackPath = filePath;
        _player.SpeedRatio = _playbackSpeed;
        _player.Play();
        _isPlaying = true;
    }

    public double CycleSpeed()
    {
        _playbackSpeed = _playbackSpeed switch
        {
            < 0.8 => 1.0,
            < 1.3 => 1.5,
            < 1.8 => 2.0,
            _ => 0.5
        };
        try { _player.SpeedRatio = _playbackSpeed; } catch { }
        return _playbackSpeed;
    }

    public double PositionRatio
    {
        get
        {
            try
            {
                if (_player.NaturalDuration.HasTimeSpan && _player.NaturalDuration.TimeSpan.TotalMilliseconds > 100)
                {
                    return Math.Clamp(_player.Position.TotalMilliseconds / _player.NaturalDuration.TimeSpan.TotalMilliseconds, 0.0, 1.0);
                }
            }
            catch { }
            return 0.0;
        }
    }

    public string FormattedTimeStatus
    {
        get
        {
            try
            {
                var pos = _player.Position;
                var dur = _player.NaturalDuration.HasTimeSpan ? _player.NaturalDuration.TimeSpan : TimeSpan.Zero;
                return $"{(int)pos.TotalMinutes:D2}:{pos.Seconds:D2} / {(int)dur.TotalMinutes:D2}:{dur.Seconds:D2}";
            }
            catch
            {
                return "00:00";
            }
        }
    }

    public void SeekRatio(double ratio)
    {
        try
        {
            if (_player.NaturalDuration.HasTimeSpan)
            {
                var targetMs = _player.NaturalDuration.TimeSpan.TotalMilliseconds * Math.Clamp(ratio, 0.0, 1.0);
                _player.Position = TimeSpan.FromMilliseconds(targetMs);
            }
        }
        catch { }
    }

    public void StopPlayback()
    {
        _isPlaying = false;
        _currentPlaybackPath = null;
        _player.Stop();
        _player.Close();
    }
}

