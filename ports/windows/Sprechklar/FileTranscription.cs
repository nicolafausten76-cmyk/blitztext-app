using System;
using System.Collections.Generic;
using System.IO;
using System.Security.Cryptography;
using System.Threading;
using System.Threading.Tasks;
using NAudio.Wave;

namespace Sprechklar;

internal static class FileTranscription
{
    // Decoder input is the selected local file. Only a bounded PCM segment is held in RAM.
    internal static async Task<string> Read(string path, Settings settings, IProgress<string>? progress, CancellationToken token)
    {
        if (!Path.IsPathFullyQualified(path) || path.StartsWith(@"\\", StringComparison.Ordinal))
            throw new IOException("Bitte eine lokale Audiodatei auswählen.");
        var format = new WaveFormat(16000, 16, 1);
        using WaveStream input = Path.GetExtension(path).Equals(".wav", StringComparison.OrdinalIgnoreCase)
            ? new WaveFileReader(path) : new MediaFoundationReader(path);
        bool exact = input.WaveFormat.Encoding == WaveFormatEncoding.Pcm && input.WaveFormat.Channels == 1
            && input.WaveFormat.SampleRate == 16000 && input.WaveFormat.BitsPerSample == 16;
        using var converter = exact ? null : new MediaFoundationResampler(input, format);
        IWaveProvider pcm = (IWaveProvider?)converter ?? input;
        var parts = new List<string>();
        byte[] buffer = new byte[32000];
        try
        {
            bool end = false;
            while (!end)
            {
                using var memory = new MemoryStream();
                try
                {
                    using (var writer = new WaveFileWriter(memory, format))
                    {
                        for (int i = 0; i < 60; i++)
                        {
                            token.ThrowIfCancellationRequested();
                            int count = pcm.Read(buffer, 0, buffer.Length);
                            if (count == 0) { end = true; break; }
                            writer.Write(buffer, 0, count);
                        }
                        if (writer.Length == 0) break;
                    }
                    byte[] segment = memory.ToArray();
                    try
                    {
                        progress?.Report($"Lokale Transkription · {input.CurrentTime:mm\\:ss} von {input.TotalTime:mm\\:ss}");
                        string part = await Pipeline.Transcribe(segment, settings, token).ConfigureAwait(false);
                        if (part.Length > 0) parts.Add(part);
                    }
                    finally { CryptographicOperations.ZeroMemory(segment); }
                }
                finally { if (memory.TryGetBuffer(out var bytes)) CryptographicOperations.ZeroMemory(bytes.AsSpan()); }
            }
        }
        finally { CryptographicOperations.ZeroMemory(buffer); }
        return string.Join(Environment.NewLine + Environment.NewLine, parts);
    }
}
