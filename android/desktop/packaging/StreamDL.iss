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
const
  Files = '{app}\app\files.txt';
var
  Before: TStringList;

{ A folder of its own, whatever is chosen: nothing of the user's lies between the app's files. }
function NextButtonClick(Page: Integer): Boolean;
var
  Dir: String;
begin
  Result := True;
  if Page <> wpSelectDir then Exit;
  Dir := RemoveBackslashUnlessRoot(WizardForm.DirEdit.Text);
  if CompareText(ExtractFileName(Dir), 'StreamDL') <> 0 then
    WizardForm.DirEdit.Text := AddBackslash(Dir) + 'StreamDL';
end;

{ The app that is there ends as it does from its own menu: downloads keep what they have, and go on at the next start. }
procedure EndApp;
var
  Code: Integer;
begin
  if FileExists(ExpandConstant(Files)) then
    Exec(ExpandConstant('{app}\StreamDL.exe'), '--quit', '', SW_HIDE, ewWaitUntilTerminated, Code);
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
  EndApp;
  Result := '';
end;

{ What the version before had and this one has not (its jars have other names) goes, and nothing else. }
procedure DeleteOld;
var
  Now: TStringList;
  I: Integer;
  Path: String;
begin
  Now := TStringList.Create;
  Now.LoadFromFile(ExpandConstant(Files));
  for I := 0 to Before.Count - 1 do
    if (Before[I] <> '') and (Now.IndexOf(Before[I]) < 0) and (Pos('..', Before[I]) = 0) then
    begin
      Path := ExpandConstant('{app}\') + Before[I];
      DeleteFile(Path);
      { (Only when it is empty.) }
      RemoveDir(ExtractFileDir(Path));
    end;
  Now.Free;
end;

procedure CurStepChanged(Step: TSetupStep);
begin
  if Step = ssInstall then
  begin
    Before := TStringList.Create;
    if FileExists(ExpandConstant(Files)) then Before.LoadFromFile(ExpandConstant(Files));
  end;
  if Step = ssPostInstall then DeleteOld;
end;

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
  if Step = usUninstall then EndApp;
  if (Step = usUninstall) and LinksAreOurs then
    RegDeleteKeyIncludingSubkeys(HKCU, 'Software\Classes\stremio');
end;
