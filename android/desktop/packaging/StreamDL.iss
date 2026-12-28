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
#ifdef Quick
Compression=lzma2/fast
#else
Compression=lzma2/max
#endif
SolidCompression=yes
TimeStampsInUTC=yes
LZMAUseSeparateProcess=yes
; (In parts of 128 MB, side by side: a third quicker, and 0.1 MB larger.)
LZMANumBlockThreads=4
LZMABlockSize=131072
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
Name: "{autodesktop}\StreamDL"; Filename: "{app}\StreamDL.exe"; Tasks: desktopicon; Check: WantsIcon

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
  { What the version before consists of. }
  Before: TStringList;
  Done: Boolean;

{ The app started this installer to bring itself up to date (Installation.kt): the program to open at the end. }
function Reopen: String;
begin
  Result := ExpandConstant('{param:reopen|}');
end;

{ An update does not bring back an icon that was thrown away. }
function WantsIcon: Boolean;
begin
  Result := (Reopen = '') or FileExists(ExpandConstant('{autodesktop}\StreamDL.lnk'));
end;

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

{ Moves what the version before consists of, and nothing else, from one folder to another. False: a file is held by something. }
function MoveBefore(Source, Target: String): Boolean;
var
  I: Integer;
  Folder: String;
begin
  Result := True;
  for I := 0 to Before.Count - 1 do
    if (Before[I] <> '') and (Pos('..', Before[I]) = 0) and FileExists(Source + Before[I]) then
    begin
      ForceDirectories(ExtractFileDir(Target + Before[I]));
      { (The new version may have left one of its own there.) }
      DeleteFile(Target + Before[I]);
      if not RenameFile(Source + Before[I], Target + Before[I]) then Result := False;
      { (Only what is empty.) }
      Folder := ExtractFileDir(Source + Before[I]);
      while (Length(Folder) > Length(Source)) and RemoveDir(Folder) do Folder := ExtractFileDir(Folder);
    end;
end;

function Aside: String;
begin
  Result := ExpandConstant('{app}\StreamDL.before\');
end;

{ With its list, which is not in the list itself. }
function BringBack: Boolean;
begin
  Result := MoveBefore(Aside, ExpandConstant('{app}\'));
  CopyFile(Aside + 'files.txt', ExpandConstant(Files), False);
end;

{ The version before waits beside the new one until that is whole, and comes back when it is not. }
procedure PutAside;
begin
  Before := TStringList.Create;
  { (An installation that was cut off left it there.) }
  if FileExists(Aside + 'files.txt') then
  begin
    Before.LoadFromFile(Aside + 'files.txt');
    BringBack;
  end;
  Before.Clear;
  if not FileExists(ExpandConstant(Files)) then Exit;
  Before.LoadFromFile(ExpandConstant(Files));
  ForceDirectories(Aside);
  CopyFile(ExpandConstant(Files), Aside + 'files.txt', False);
  if not MoveBefore(ExpandConstant('{app}\'), Aside) then
    RaiseException('StreamDL is still running');
end;

procedure CurStepChanged(Step: TSetupStep);
begin
  if Step = ssInstall then PutAside;
  if Step = ssPostInstall then
  begin
    Done := True;
    if Before.Count > 0 then DelTree(Aside, True, True, True);
  end;
end;

procedure DeinitializeSetup;
var
  Code: Integer;
begin
  if not Done and (Before <> nil) and (Before.Count > 0) then
    if BringBack then DelTree(Aside, True, True, True);
  if (Reopen <> '') and FileExists(Reopen) then
    Exec(Reopen, '', ExtractFileDir(Reopen), SW_SHOWNORMAL, ewNoWait, Code);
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
  { (An update leaves them with whom they are.) }
  Result := LinksAreOurs or ((Reopen = '') and not RegKeyExists(HKCR, 'stremio\shell\open\command'));
end;

procedure CurUninstallStepChanged(Step: TUninstallStep);
begin
  if Step = usUninstall then EndApp;
  if (Step = usUninstall) and LinksAreOurs then
    RegDeleteKeyIncludingSubkeys(HKCU, 'Software\Classes\stremio');
end;
