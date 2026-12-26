; The installer for Windows (Inno Setup 6): for this user only, without administrator rights. packaging/pack.py runs it.
[Setup]
; Never change it: a new version finds the old one by this.
AppId={{02F8193E-F2FD-4AE5-8DBA-8AC7615E46B1}
AppName=StreamDL
AppVersion={#Version}
AppVerName=StreamDL {#Version}
AppPublisher=StreamDL
AppPublisherURL=https://github.com/AdamCelermajer/streamdl
VersionInfoVersion={#Version}
PrivilegesRequired=lowest
DefaultDirName={autopf}\StreamDL
DisableProgramGroupPage=yes
DisableDirPage=auto
DisableReadyPage=yes
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0.17763
SetupIconFile=StreamDL.ico
UninstallDisplayIcon={app}\StreamDL.exe
UninstallDisplayName=StreamDL
WizardStyle=modern
Compression=lzma2/max
SolidCompression=yes
LZMAUseSeparateProcess=yes
CloseApplications=yes
RestartApplications=no

[Tasks]
Name: desktopicon; Description: "{cm:CreateDesktopIcon}"

[InstallDelete]
; What an older version had: its jars have other names.
Type: filesandordirs; Name: "{app}\app"
Type: filesandordirs; Name: "{app}\runtime"

[Files]
Source: "{#App}\*"; DestDir: "{app}"; Flags: recursesubdirs createallsubdirs ignoreversion

[Icons]
Name: "{autoprograms}\StreamDL"; Filename: "{app}\StreamDL.exe"
Name: "{autodesktop}\StreamDL"; Filename: "{app}\StreamDL.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\StreamDL.exe"; Description: "{cm:LaunchProgram,StreamDL}"; Flags: nowait postinstall skipifsilent
