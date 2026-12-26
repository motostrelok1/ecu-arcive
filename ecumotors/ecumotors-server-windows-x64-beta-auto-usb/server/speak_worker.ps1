$ErrorActionPreference = 'Stop'
[Console]::InputEncoding = New-Object Text.UTF8Encoding($false)
[Console]::OutputEncoding = New-Object Text.UTF8Encoding($false)
$synth = $null
try {
    Add-Type -AssemblyName System.Speech
    $synth = New-Object System.Speech.Synthesis.SpeechSynthesizer
    $synth.SelectVoice('Microsoft Irina Desktop')
    $format = New-Object System.Speech.AudioFormat.SpeechAudioFormatInfo(16000, [System.Speech.AudioFormat.AudioBitsPerSample]::Sixteen, [System.Speech.AudioFormat.AudioChannel]::Mono)
    [Console]::WriteLine('{"ready":true,"format":"pcm_s16le","rate":16000,"channels":1}')
    while ($null -ne ($line = [Console]::ReadLine())) {
        $stream = $null
        $request = $null
        try {
            $request = $line | ConvertFrom-Json
            if ($request.text -isnot [string] -or $request.text.Length -lt 1 -or $request.text.Length -gt 900) { throw 'Invalid input' }
            $language = if ($null -eq $request.language) { 'ru' } else { [string]$request.language }
            if ($language -notin @('ru','en')) { throw 'Invalid language' }
            $voiceName = if ($language -eq 'en') { 'Microsoft Zira Desktop' } else { 'Microsoft Irina Desktop' }
            if ($synth.Voice.Name -ne $voiceName) { $synth.SelectVoice($voiceName) }
            $stream = New-Object IO.MemoryStream
            $synth.SetOutputToAudioStream($stream, $format)
            $synth.Speak($request.text)
            $synth.SetOutputToNull()
            $pcm = $stream.ToArray()
            if ($pcm.Length -eq 0 -or $pcm.Length -gt 1920000 -or $pcm.Length % 2 -ne 0) { throw 'Invalid output' }
            $response = @{ id = $request.id; ok = $true; pcm = [Convert]::ToBase64String($pcm) }
            [Console]::WriteLine(($response | ConvertTo-Json -Compress))
        } catch {
            [Console]::WriteLine((@{ id = $request.id; ok = $false; error = 'tts_failed' } | ConvertTo-Json -Compress))
        } finally {
            if ($null -ne $stream) { $synth.SetOutputToNull(); $stream.Dispose() }
            $line = $null; $request = $null; $response = $null; $pcm = $null
        }
    }
} catch {
    [Console]::WriteLine('{"ready":false,"error":"tts_initialization_failed"}')
    exit 1
} finally {
    if ($null -ne $synth) { $synth.Dispose() }
}
