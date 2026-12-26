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
TimeStampsInUTC=yes
LZMAUseSeparateProcess=yes
CloseApplications=force
ChangesAssociations=yes
RestartApplications=no

[Tasks]
Name: desktopicon; Description: "{cm:CreateDesktopIcon}"

[InstallDelete]
; What an older version had: its jars have other names.
Type: filesandordirs; Name: "{app}\app"
Type: filesandordirs; Name: "{app}\runtime"

[Files]
; (Java looks at the dates of the jars: the same in every time zone, see TimeStampsInUTC.)
Source: "{#App}\*"; DestDir: "{app}"; Flags: recursesubdirs createallsubdirs ignoreversion

[Icons]
Name: "{autoprograms}\StreamDL"; Filename: "{app}\StreamDL.exe"
Name: "{autodesktop}\StreamDL"; Filename: "{app}\StreamDL.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\StreamDL.exe"; Description: "{cm:LaunchProgram,StreamDL}"; Flags: nowait postinstall skipifsilent

; stremio:// links (the "Install" buttons of addon pages): in Windows' list of default apps, and used at once when no other
; app has them yet.
[Registry]
Root: HKCU; Subkey: "Software\Classes\StreamDL.link"; ValueType: string; ValueData: "StreamDL"; Flags: uninsdeletekey
Root: HKCU; Subkey: "Software\Classes\StreamDL.link\DefaultIcon"; ValueType: string; ValueData: "{app}\StreamDL.exe,0"
Root: HKCU; Subkey: "Software\Classes\StreamDL.link\shell\open\command"; ValueType: string; ValueData: """{app}\StreamDL.exe"" ""%1"""
Root: HKCU; Subkey: "Software\StreamDL"; Flags: uninsdeletekey
Root: HKCU; Subkey: "Software\StreamDL\Capabilities"; ValueType: string; ValueName: "ApplicationName"; ValueData: "StreamDL"
Root: HKCU; Subkey: "Software\StreamDL\Capabilities"; ValueType: string; ValueName: "ApplicationDescription"; ValueData: "StreamDL"
Root: HKCU; Subkey: "Software\StreamDL\Capabilities\URLAssociations"; ValueType: string; ValueName: "stremio"; ValueData: "StreamDL.link"
Root: HKCU; Subkey: "Software\RegisteredApplications"; ValueType: string; ValueName: "StreamDL"; ValueData: "Software\StreamDL\Capabilities"; Flags: uninsdeletevalue
Root: HKCU; Subkey: "Software\Classes\stremio"; ValueType: string; ValueData: "URL:stremio"; Check: LinksAreFree
Root: HKCU; Subkey: "Software\Classes\stremio"; ValueType: string; ValueName: "URL Protocol"; ValueData: ""; Check: LinksAreFree
Root: HKCU; Subkey: "Software\Classes\stremio\shell\open\command"; ValueType: string; ValueData: """{app}\StreamDL.exe"" ""%1"""; Check: LinksAreFree

[Code]
function LinksAreOurs: Boolean;
var
  Command: String;
begin
  Result := RegQueryStringValue(HKCU, 'Software\Classes\stremio\shell\open\command', '', Command)
    and (Pos(Lowercase(ExpandConstant('{app}')), Lowercase(Command)) > 0);
end;

function LinksAreFree: Boolean;
begin
  Result := LinksAreOurs or not RegKeyExists(HKCR, 'stremio\shell\open\command');
end;

procedure CurUninstallStepChanged(Step: TUninstallStep);
begin
  if (Step = usUninstall) and LinksAreOurs then
    RegDeleteKeyIncludingSubkeys(HKCU, 'Software\Classes\stremio');
end;
