"""Первоначальная установка личного сервера в выбранный каталог; без API-запросов."""
import argparse
import os
from pathlib import Path
import subprocess
import sys

ROOT=Path(__file__).resolve().parent.parent


def create_desktop_shortcut():
    pythonw = ROOT / '.venv' / 'Scripts' / 'pythonw.exe'
    if not pythonw.is_file():
        raise RuntimeError('Сначала установите сервер Windows.')
    command = """
$ErrorActionPreference = 'Stop'
$shell = New-Object -ComObject WScript.Shell
$desktop = $shell.SpecialFolders.Item('Desktop')
$target = Join-Path $env:ECUMOTORS_SHORTCUT_ROOT '.venv\\Scripts\\pythonw.exe'
$arguments = '-X utf8 -m server.status_window'
$path = Join-Path $desktop 'ECUMOTORS AI.lnk'
$shortcut = $shell.CreateShortcut($path)
if ((Test-Path -LiteralPath $path) -and $shortcut.Arguments -ne $arguments) {
    throw 'The ECUMOTORS AI shortcut is already used by another application.'
}
$shortcut.TargetPath = $target
$shortcut.IconLocation = (Join-Path $env:ECUMOTORS_SHORTCUT_ROOT 'server/ecumotors-ai.ico') + ',0'
$shortcut.WorkingDirectory = $env:ECUMOTORS_SHORTCUT_ROOT
$shortcut.Arguments = $arguments
$shortcut.Save()

$oldPath = Join-Path $desktop 'Малина.lnk'
if (Test-Path -LiteralPath $oldPath) {
    $oldShortcut = $shell.CreateShortcut($oldPath)
    if ($oldShortcut.TargetPath -eq $target -and $oldShortcut.Arguments -eq $arguments) {
        $backupDir = Join-Path $env:ECUMOTORS_SHORTCUT_ROOT '.local-tmp'
        New-Item -ItemType Directory -Path $backupDir -Force | Out-Null
        $backupPath = Join-Path $backupDir ('Малина-' + [guid]::NewGuid().ToString('N') + '.lnk')
        Move-Item -LiteralPath $oldPath -Destination $backupPath
    }
}
"""
    # Windows PowerShell receives the complete command as Unicode.
    subprocess.run(
        ['powershell.exe', '-NoLogo', '-NoProfile', '-NonInteractive', '-Command', command],
        env=dict(os.environ, ECUMOTORS_SHORTCUT_ROOT=str(ROOT)), check=True,
    )


def open_control_window():
    pythonw = ROOT / '.venv' / 'Scripts' / 'pythonw.exe'
    subprocess.Popen([str(pythonw), '-X', 'utf8', '-m', 'server.status_window', '--auto-start'], cwd=ROOT)


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--install',action='store_true')
    mode.add_argument('--shortcut-only',action='store_true')
    args=parser.parse_args()
    if args.shortcut_only:
        if os.name != 'nt':
            parser.error('Ярлык создаётся только в Windows')
        create_desktop_shortcut()
        return
    if sys.version_info[:2]!=(3,12):raise RuntimeError('Для воспроизводимой установки используйте Python3.12')
    temporary=ROOT/'.local-tmp';temporary.mkdir(exist_ok=True)
    env=dict(os.environ,TEMP=str(temporary),TMP=str(temporary),PIP_CACHE_DIR=str(ROOT/'.cache/pip'),
             PIP_DISABLE_PIP_VERSION_CHECK='1',PIP_NO_INPUT='1')
    python=ROOT/'.venv'/('Scripts/python.exe' if os.name=='nt' else 'bin/python')
    if not python.is_file():subprocess.run([sys.executable,'-m','venv',str(ROOT/'.venv')],check=True,env=env)
    wheels=ROOT/'wheelhouse'
    options=['--no-index','--find-links',str(wheels)] if wheels.is_dir() else ['--timeout','20','--retries','2']
    if wheels.is_dir():
        env['PIP_NO_INDEX']='1'
    print('Установка библиотек сервера…',flush=True)
    subprocess.run([str(python),'-m','pip','install',*options,'-r',str(ROOT/'server/requirements.txt')],check=True,env=env)
    for script,options in [('bootstrap.py',[]),('setup_neural_voices.py',['--install']),
                           ('setup_ffmpeg.py',['--install']),('check_ready.py',['--installation-only'])]:
        subprocess.run([str(python),'-X','utf8',str(ROOT/'tools'/script),*options],check=True,env=env,cwd=ROOT)
    if os.name == 'nt':
        # Системный голос берётся из Windows, его пример создаётся только на ПК пользователя.
        sample=ROOT/'server/voice_previews/windows_irina-medium.wav'
        if not sample.is_file():
            sample.parent.mkdir(parents=True,exist_ok=True)
            subprocess.run([str(python),'-X','utf8','-m','tools.preview_voice',
                            '--voice','windows_irina','--output',str(sample)],env=env,cwd=ROOT)
        create_desktop_shortcut()
        print('На рабочем столе создан ярлык «ECUMOTORS AI».')
        open_control_window()
    print('Личный сервер установлен. Настройки помощника и подключение GigaChat доступны в окне «ECUMOTORS AI».')


if __name__=='__main__':main()
